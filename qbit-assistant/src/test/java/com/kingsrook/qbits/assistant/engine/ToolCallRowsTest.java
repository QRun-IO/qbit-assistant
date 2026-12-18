/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

/*
 * Copyright 2026 Kingsrook, LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.kingsrook.qbits.assistant.engine;


import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCheck;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.tools.registry.ToolKind;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** Review fix 6: a tool call of a turn that ran has its tool-call log row,
 ** with what it in fact did, however the turn's batch of calls ended: the
 ** call ran past its time limit, its row could not be prepared the usual way,
 ** or the engine was interrupted while it ran. The three tools of the family
 ** registered here each do their work (a result that names an operation, its
 ** status and a pending action) and then make one of those happen.
 *******************************************************************************/
class ToolCallRowsTest extends BaseAssistantTest
{
   private static final String LATE_TOOL     = "late_tool";
   private static final String BAD_LOG_TOOL  = "bad_log_tool";
   private static final String STOPPING_TOOL = "stopping_tool";

   /////////////////////////////////////////////////////////////////////////
   // what each tool leaves behind: an obviously made-up pending action   //
   /////////////////////////////////////////////////////////////////////////
   private static final Integer LEFT_BEHIND = 424_242;



   /*******************************************************************************
    ** A one-second tool limit and the family of this test.
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.withToolCallTimeoutSeconds(1);
      config.withToolFamily(new RowsFamily());
   }



   /*******************************************************************************
    ** A call that did its work and then ran out of time: the model and the
    ** panel are told it took too long, and the row says what it did (before:
    ** "Timed out", with no operation, status or pending action).
    *******************************************************************************/
   @Test
   void aCallThatRanAndThenTimedOutHasARowOfWhatItDid() throws Exception
   {
      provider.thenToolUse(LATE_TOOL, Map.of()).thenText("That took too long.");
      TurnRunner.Outcome outcome = runner.run(EDITOR, "do the slow thing");

      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      assertThat(outcome.events(TurnEvent.TOOL_RESULT)).singleElement().satisfies(result -> assertThat(result).containsEntry("outcome", "ERROR").containsEntry("summary", "Timed out"));

      assertThat(outcome.toolCalls()).singleElement().satisfies(row ->
      {
         assertThat(row.getToolName()).isEqualTo(LATE_TOOL);
         assertThat(row.getOutcome()).isEqualTo("OK");
         assertThat(row.getResultSummary()).isEqualTo("Did it");
         assertDidItsWork(row);
      });
   }



   /*******************************************************************************
    ** A runtime exception while a row is prepared (here the tool's own
    ** inputForLog throws) costs neither that row nor the rows of the calls
    ** after it, and the turn goes on (before: the exception left the batch, so
    ** that call and every later one had no row).
    *******************************************************************************/
   @Test
   void aRuntimeExceptionWhileLoggingCostsNoRow() throws Exception
   {
      provider.thenToolUses("Two steps.", List.of(new Object[] {BAD_LOG_TOOL, Map.of("note", "kept nowhere")}, new Object[] {UiApiToolbox.LIST_TABLES, Map.of()})).thenText("Done.");
      TurnRunner.Outcome outcome = runner.run(EDITOR, "do both");

      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      List<AssistantToolCall> rows = outcome.toolCalls().stream().sorted((a, b) -> a.getId().compareTo(b.getId())).toList();
      assertThat(rows).extracting(AssistantToolCall::getToolName).containsExactly(BAD_LOG_TOOL, UiApiToolbox.LIST_TABLES);

      assertThat(rows.get(0).getOutcome()).isEqualTo("OK");
      assertThat(rows.get(0).getResultSummary()).isEqualTo("Did it");
      assertThat(rows.get(0).getInputJson()).as("the input the tool could not prepare is not kept").isEqualTo("{}");
      assertDidItsWork(rows.get(0));
      assertThat(rows.get(1).getOutcome()).isEqualTo("OK");
   }



   /*******************************************************************************
    ** The engine is interrupted while a call runs (the person stops the
    ** answer): the call that ran still has its row, of what it did, and the
    ** turn ends as stopped (before: the interruption left the batch at once
    ** and no row was written).
    *******************************************************************************/
   @Test
   void aCallThatRanWhileTheEngineWasInterruptedHasARow() throws Exception
   {
      provider.thenToolUse(STOPPING_TOOL, Map.of()).thenText("Never said.");
      TurnRunner.Outcome outcome = runner.run(EDITOR, "do it, then I stop you");

      assertThat(outcome.end()).containsEntry("status", "CANCELLED");
      assertThat(outcome.toolCalls()).singleElement().satisfies(row ->
      {
         assertThat(row.getToolName()).isEqualTo(STOPPING_TOOL);
         assertThat(row.getOutcome()).isEqualTo("OK");
         assertThat(row.getResultSummary()).isEqualTo("Did it");
         assertDidItsWork(row);
      });
   }



   /*******************************************************************************
    ** The row carries what the call left behind.
    *******************************************************************************/
   private static void assertDidItsWork(AssistantToolCall row)
   {
      assertThat(row.getUserId()).isEqualTo(EDITOR);
      assertThat(row.getTurnId()).isNotNull();
      assertThat(row.getUiApiOperation()).isEqualTo("POST /somewhere");
      assertThat(row.getHttpStatus()).isEqualTo(201);
      assertThat(row.getPendingActionId()).isEqualTo(LEFT_BEHIND);
   }



   /*******************************************************************************
    ** The three tools.
    *******************************************************************************/
   private static final class RowsFamily implements ToolFamily
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<AssistantTool> tools(AssistantRuntime runtime)
      {
         return (List.of(new RowsTool(runtime, LATE_TOOL), new RowsTool(runtime, BAD_LOG_TOOL), new RowsTool(runtime, STOPPING_TOOL)));
      }
   }



   /*******************************************************************************
    ** A tool that does its work, then makes its call end badly.
    *******************************************************************************/
   private static final class RowsTool implements AssistantTool
   {
      private final AssistantRuntime runtime;
      private final String           name;



      /*******************************************************************************
       **
       *******************************************************************************/
      private RowsTool(AssistantRuntime runtime, String name)
      {
         this.runtime = runtime;
         this.name = name;
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String name()
      {
         return (name);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ToolKind kind()
      {
         return (ToolKind.READ);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<ToolCheck> checks()
      {
         return (List.of(ToolCheck.TOOL_SWITCH));
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ModelToolDefinition definition(ToolOffer offer)
      {
         return (offer.allows(name) ? new ModelToolDefinition().withName(name).withDescription("For tests.").withStrict(false).withInputSchema(Map.of("type", "object")) : null);
      }



      /*******************************************************************************
       ** The work is done first; then the late tool outlives its time limit (and
       ** hands its outcome back when it is interrupted), and the stopping tool
       ** stops its own turn, as the person's Stop does.
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         AiToolResult    result = new AiToolResult().withToolCallId(request.toolCallId()).withToolName(name).withOutcome(AiToolOutcome.OK).withSummary("Did it").withModelContent("Done.");
         ToolCallOutcome done   = ToolCallOutcome.of(UiApiToolbox.Outcome.of(result, "POST /somewhere", 201, LEFT_BEHIND));
         if(LATE_TOOL.equals(name))
         {
            try
            {
               Thread.sleep(30_000);
            }
            catch(InterruptedException e)
            {
               Thread.currentThread().interrupt();
            }
         }
         if(STOPPING_TOOL.equals(name))
         {
            runtime.getRunningTurn(request.scope().turnId()).cancel("USER");
         }
         return (done);
      }



      /*******************************************************************************
       ** One tool cannot say what its row keeps as input.
       *******************************************************************************/
      @Override
      public Map<String, Object> inputForLog(Map<String, Object> input, AiToolResult result)
      {
         if(BAD_LOG_TOOL.equals(name))
         {
            throw (new IllegalStateException("boom"));
         }
         return (input);
      }
   }
}
