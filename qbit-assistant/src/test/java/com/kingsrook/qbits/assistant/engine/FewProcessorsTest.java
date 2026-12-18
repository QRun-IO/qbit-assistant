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


import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.AUTHOR;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** Tool calls on a server with one or two processors.
 **
 ** A tool call is a virtual thread. The first call of a turn works out what
 ** the person is offered, which asks the UI API on another virtual thread and
 ** waits for it. When that wait is made while a monitor is held (and the
 ** other calls of the batch wait to enter the same monitor), every waiting
 ** thread keeps its carrier, there are only as many carriers as processors,
 ** and the thread waited for never runs: the calls wait out their time limit
 ** (60 seconds), and the person is then offered no write and no process tool
 ** for that turn.
 **
 ** The build runs this class three times: with the processors of the machine,
 ** and again in JVMs that have one and two (the surefire executions
 ** one-processor and two-processors, -XX:ActiveProcessorCount). With few
 ** processors it fails, by taking a minute and by the tools it then refuses,
 ** as soon as a monitor is held across such a wait again.
 *******************************************************************************/
class FewProcessorsTest extends BaseAssistantTest
{
   private static final long LIMIT_MILLIS = 30_000;



   /*******************************************************************************
    ** The executions that say they have few processors have them.
    *******************************************************************************/
   @Test
   void theJvmHasTheProcessorsItsExecutionNames()
   {
      Integer few = Integer.getInteger("assistant.fewProcessors");
      if(few != null)
      {
         assertThat(Runtime.getRuntime().availableProcessors()).isEqualTo(few);
      }
   }



   /*******************************************************************************
    ** One tool call, the first of its turn: it is answered at once, and what
    ** the person is offered was worked out (a write tool is offered to a
    ** person who may change something, so the proposal is made).
    *******************************************************************************/
   @Test
   void oneToolCallIsAnsweredAtOnce() throws Exception
   {
      provider.thenToolUse("update_record", Map.of("table", "blog_post", "id", "1", "values", Map.of("title", "A new title"))).thenText("Please confirm.");
      long               started = System.currentTimeMillis();
      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Rename the first post");
      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      assertThat(System.currentTimeMillis() - started).as("no call waited out its time limit").isLessThan(LIMIT_MILLIS);
      assertThat(outcome.toolCalls()).singleElement().satisfies(call ->
      {
         assertThat(call.getOutcome()).as("the write tool was offered: " + call.getResultSummary()).isEqualTo("OK");
         assertThat(call.getPendingActionId()).isNotNull();
      });
   }



   /*******************************************************************************
    ** A batch of tool calls in one reply, more of them than there are
    ** processors: all are answered at once, in order, and the write and the
    ** process tool among them were offered.
    *******************************************************************************/
   @Test
   void aBatchOfToolCallsIsAnsweredAtOnce() throws Exception
   {
      Map<String, Object> all   = Map.of("booleanOperator", "AND", "criteria", List.of());
      List<Object[]>      calls = new ArrayList<>();
      calls.add(new Object[] { "count_records", Map.of("table", "blog_post", "filter", all) });
      calls.add(new Object[] { "count_records", Map.of("table", "page", "filter", all) });
      calls.add(new Object[] { "list_tables", Map.of() });
      calls.add(new Object[] { "list_processes", Map.of() });
      calls.add(new Object[] { "update_record", Map.of("table", "blog_post", "id", "1", "values", Map.of("title", "A new title")) });
      calls.add(new Object[] { "count_records", Map.of("table", "media", "filter", all) });
      provider.thenToolUses("Checking.", calls).thenText("Done.");

      long               started = System.currentTimeMillis();
      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Counts, and rename the first post");
      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      assertThat(System.currentTimeMillis() - started).as("no call waited out its time limit").isLessThan(LIMIT_MILLIS);
      assertThat(outcome.toolCalls()).extracting(AssistantToolCall::getToolName).containsExactly("count_records", "count_records", "list_tables", "list_processes", "update_record", "count_records");
      assertThat(outcome.toolCalls()).as("every call ran, and the write and the process tool were offered").allSatisfy(call -> assertThat(call.getOutcome()).as(call.getToolName()).isEqualTo("OK"));
   }
}
