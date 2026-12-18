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
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.model.AssistantMessage;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.provider.RegistryModelProvider;
import com.kingsrook.qbits.assistant.spi.ModelMessage;
import com.kingsrook.qbits.assistant.spi.ModelPart;
import com.kingsrook.qbits.assistant.spi.ModelRequest;
import com.kingsrook.qbits.assistant.spi.ModelResponse;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import com.kingsrook.qqq.backend.core.context.QContext;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.AUTHOR;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** A reply that stops at the output ceiling of one reply never drops work
 ** silently:
 ** - the tool calls it had completely formed run like any other;
 ** - the call it was still writing never runs, however complete what a
 **   provider hands over of it looks, and the model is told so;
 ** - the turn goes on by itself, a bounded number of times, each a model call
 **   under the same limits as any other;
 ** - a turn that may not go on ends INCOMPLETE, never COMPLETE, says what was
 **   done and what was not, and the conversation goes on from it when the
 **   person says so.
 ** And a row of data cannot lower the ceiling below the floor in code.
 *******************************************************************************/
class OutputCeilingTest extends BaseAssistantTest
{
   private static final Map<String, Object> ALL_POSTS = Map.of("table", "blog_post", "filter", Map.of("booleanOperator", "AND", "criteria", List.of()));



   /*******************************************************************************
    ** A reply cut off at the ceiling held one complete tool call and, as its
    ** last part, another. The first runs. The last never does, although what
    ** the provider handed over of it is a well-formed delete: it was the part
    ** the model was writing when it was stopped. The model is told which did
    ** not run, issues it again, and the turn ends COMPLETE.
    *******************************************************************************/
   @Test
   void theCompleteToolCallsOfACutReplyRunAndTheOneItWasWritingNeverDoes() throws Exception
   {
      provider.thenRespond(request -> cut(ModelPart.text("Counting, then deleting."), ModelPart.toolUse("complete_1", "count_records", ALL_POSTS),
         ModelPart.toolUse("partial_1", "delete_record", Map.of("table", "page", "id", "12"))));
      provider.thenRespond(request ->
      {
         List<ModelPart> results = lastMessage(request).getParts();
         assertThat(results).as("every call of the reply has its result, in call order").extracting(ModelPart::getToolUseId).containsExactly("complete_1", "partial_1");
         assertThat(results.get(0).getIsError()).as("the complete call ran").isNotEqualTo(Boolean.TRUE);
         assertThat(results.get(1).getIsError()).as("the one that was cut off is an error result").isTrue();
         assertThat(results.get(1).getText()).isEqualTo(TurnEngine.CUT_OFF_RESULT);
         return (new ModelResponse().withParts(new ArrayList<>(List.of(ModelPart.toolUse("again_1", "count_records", ALL_POSTS)))).withStopReason(ModelResponse.STOP_TOOL_USE));
      });
      provider.thenText("There are posts; nothing was deleted.");

      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Count the posts and delete page 12");
      assertThat(outcome.end()).containsEntry("status", "COMPLETE").containsEntry("stopReason", "end_turn");
      assertThat(outcome.toolCalls()).as("the cut-off call has no row: it never ran").extracting(AssistantToolCall::getToolCallId).containsExactly("complete_1", "again_1");
      assertThat(outcome.events(TurnEvent.TOOL_START)).extracting(event -> event.get("toolCallId")).doesNotContain("partial_1");
      assertThat(pendingActions(AUTHOR)).as("the delete it was writing proposed nothing").isEmpty();
      assertThat(outcome.events(TurnEvent.NOTICE)).as("nothing to tell the person: the turn went on and finished").isEmpty();
      assertThat(provider.getCallCount()).isEqualTo(3);
   }



   /*******************************************************************************
    ** A tool call whose input a provider could not read (the reply was cut off
    ** inside it) is never run, wherever in the reply it stands.
    *******************************************************************************/
   @Test
   void aCallWhoseInputCouldNotBeReadIsNeverRun() throws Exception
   {
      provider.thenRespond(request -> cut(ModelPart.toolUse("broken_1", "delete_record", Map.of("_invalid_arguments", "{\"table\":\"page\",\"id\":\"1")),
         ModelPart.text("and so")));
      provider.thenRespond(request ->
      {
         assertThat(lastMessage(request).getParts()).singleElement().satisfies(result -> assertThat(result.getText()).isEqualTo(TurnEngine.CUT_OFF_RESULT));
         return (new ModelResponse().withParts(new ArrayList<>(List.of(ModelPart.text("Nothing was deleted.")))).withStopReason(ModelResponse.STOP_END_TURN));
      });

      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Delete page 1");
      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      assertThat(outcome.toolCalls()).isEmpty();
      assertThat(pendingActions(AUTHOR)).isEmpty();
   }



   /*******************************************************************************
    ** A reply cut off while it was writing text goes on from where it stopped:
    ** the model is given what it wrote and told to go on, and the person reads
    ** one answer.
    *******************************************************************************/
   @Test
   void aReplyCutOffInItsTextGoesOnFromWhereItStopped() throws Exception
   {
      provider.thenRespond(request -> cut(ModelPart.text("The first half")));
      provider.thenRespond(request ->
      {
         List<ModelMessage> messages = request.getMessages();
         assertThat(messages.get(messages.size() - 2).getRole()).isEqualTo(ModelMessage.Role.ASSISTANT);
         assertThat(messages.get(messages.size() - 2).getParts().get(0).getText()).isEqualTo("The first half");
         assertThat(lastMessage(request).getParts().get(0).getText()).isEqualTo(TurnEngine.CONTINUE_TEXT);
         return (new ModelResponse().withParts(new ArrayList<>(List.of(ModelPart.text(" and the second.")))).withStopReason(ModelResponse.STOP_END_TURN));
      });

      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Tell me something long");
      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      assertThat(outcome.text()).isEqualTo("The first half and the second.");
      assertThat(outcome.events(TurnEvent.NOTICE)).isEmpty();
   }



   /*******************************************************************************
    ** The turn goes on by itself only so many times. After that it ends
    ** INCOMPLETE, never COMPLETE: the complete calls of the last reply still
    ** ran, the person is told what was done and what was not, and saying
    ** "continue" goes on from it, with the unfinished answer in the
    ** conversation.
    *******************************************************************************/
   @Test
   void afterItsContinuationsTheTurnEndsIncompleteAndThePersonCanContinue() throws Exception
   {
      config.setMaxOutputContinuations(1);
      provider.thenRespond(request -> cut(ModelPart.toolUse("a_1", "count_records", ALL_POSTS), ModelPart.toolUse("a_2", "get_record", Map.of("table", "page", "id", "12"))));
      provider.thenRespond(request -> cut(ModelPart.toolUse("b_1", "get_record", Map.of("table", "page", "id", "12")), ModelPart.toolUse("b_2", "delete_record", Map.of("table", "page", "id", "12"))));

      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Look at everything and delete page 12");
      assertThat(outcome.end()).as("never COMPLETE with work cut off").containsEntry("status", TurnEngine.STATUS_INCOMPLETE).containsEntry("stopReason", "max_tokens");
      assertThat(outcome.errorCode()).as("it is not an error either").isNull();
      assertThat(outcome.toolCalls()).as("the complete call of each reply ran").extracting(AssistantToolCall::getToolCallId).containsExactly("a_1", "b_1");
      assertThat(pendingActions(AUTHOR)).as("the delete the last reply was writing proposed nothing").isEmpty();
      assertThat(outcome.events(TurnEvent.NOTICE)).singleElement().satisfies(notice ->
      {
         assertThat(notice).containsEntry("level", "warning");
         assertThat(String.valueOf(notice.get("text"))).contains("stopped before it was finished").contains("Done so far: 2 steps").contains("Not done: 2 steps that were cut off")
            .contains("nothing was changed by them").contains("Say \"continue\"");
      });
      assertThat(provider.getCallCount()).as("no model call after the last continuation").isEqualTo(2);
      AssistantMessage stored = runner.messagesAtEnd().get(runner.messagesAtEnd().size() - 1);
      assertThat(stored.getStatus()).isEqualTo(TurnEngine.STATUS_INCOMPLETE);

      provider.thenRespond(request ->
      {
         String history = historyText(request);
         assertThat(history).as("the unfinished answer is part of the conversation").contains(TurnEngine.UNFINISHED_NOTE).contains("[earlier step count_records:").contains("[earlier step get_record:");
         return (new ModelResponse().withParts(new ArrayList<>(List.of(ModelPart.text("Going on.")))).withStopReason(ModelResponse.STOP_END_TURN));
      });
      TurnRunner.Outcome next = runner.run(AUTHOR, outcome.conversationId(), "continue", null);
      assertThat(next.end()).containsEntry("status", "COMPLETE");
      assertThat(next.text()).isEqualTo("Going on.");
   }



   /*******************************************************************************
    ** A host that wants no continuation by itself sets none: the reply that
    ** was cut off ends the turn INCOMPLETE at once, and a reply that produced
    ** nothing at all before the ceiling is never continued.
    *******************************************************************************/
   @Test
   void withNoContinuationsTheTurnEndsIncompleteAtOnce() throws Exception
   {
      config.setMaxOutputContinuations(0);
      provider.thenRespond(request -> cut(ModelPart.text("Only the start")));
      TurnRunner.Outcome text = runner.run(AUTHOR, "Tell me something long");
      assertThat(text.end()).containsEntry("status", TurnEngine.STATUS_INCOMPLETE);
      assertThat(String.valueOf(text.events(TurnEvent.NOTICE).get(0).get("text"))).contains("The text above is not finished.").contains("Say \"continue\"");
      assertThat(provider.getCallCount()).isEqualTo(1);

      config.setMaxOutputContinuations(2);
      provider.thenRespond(request -> new ModelResponse().withParts(new ArrayList<>()).withStopReason(ModelResponse.STOP_MAX_TOKENS));
      TurnRunner.Outcome nothing = runner.run(AUTHOR, "Think for a long time");
      assertThat(nothing.end()).as("a reply with nothing in it has nothing to go on from").containsEntry("status", TurnEngine.STATUS_INCOMPLETE);
      assertThat(provider.getCallCount()).isEqualTo(2);
   }



   /*******************************************************************************
    ** Going on is a model call like any other: when the reply that was cut
    ** off took the person over their spending limit, the turn does not go on.
    *******************************************************************************/
   @Test
   void aContinuationIsAModelCallUnderTheSpendingLimit() throws Exception
   {
      config.getBudgets().setUserDailyTokensHard(1000L);
      provider.thenRespond(request -> cut(ModelPart.text("The first half")));
      provider.thenText(" and a second half that must not be asked for.");

      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Tell me something long");
      assertThat(outcome.end()).containsEntry("status", "ERROR");
      assertThat(outcome.errorCode()).isEqualTo("BUDGET");
      assertThat(provider.getCallCount()).as("no model call after the limit was passed").isEqualTo(1);
   }



   /*******************************************************************************
    ** The ceiling of one reply is what the host configured in code. A provider
    ** row may lower it, never raise it, and never below the floor in code (or
    ** below the configured ceiling, when that is lower than the floor).
    *******************************************************************************/
   @Test
   void aRowCannotLowerTheCeilingBelowTheFloorInCode()
   {
      AssistantQBitConfig host = new AssistantQBitConfig();
      assertThat(host.getModels().getMainMaxOutputTokens()).isEqualTo(16000);
      assertThat(host.getMinOutputTokensPerRequest()).isEqualTo(4096);

      assertThat(TurnEngine.outputCeiling(host, null)).as("no row").isEqualTo(16000);
      assertThat(TurnEngine.outputCeiling(host, 64000)).as("a row never raises it").isEqualTo(16000);
      assertThat(TurnEngine.outputCeiling(host, 8000)).as("a row may lower it").isEqualTo(8000);
      assertThat(TurnEngine.outputCeiling(host, 256)).as("but not below the floor").isEqualTo(4096);

      ///////////////////////////////////////////////////////////////////////
      // the model's row follows the same rule as the provider's row, and  //
      // a small request (the administrator's connection test) stays small //
      ///////////////////////////////////////////////////////////////////////
      assertThat(RegistryModelProvider.outputCeiling(16000, 256, 4096)).as("a model row below the floor").isEqualTo(4096);
      assertThat(RegistryModelProvider.outputCeiling(16000, 8000, 4096)).as("a model row above it").isEqualTo(8000);
      assertThat(RegistryModelProvider.outputCeiling(16000, 64000, 4096)).as("a model row never raises it").isEqualTo(16000);
      assertThat(RegistryModelProvider.outputCeiling(32, 8, 4096)).as("a request for less than the floor is not raised to it").isEqualTo(32);
      assertThat(RegistryModelProvider.outputCeiling(16000, 256, null)).as("no floor").isEqualTo(256);

      host.getModels().setMainMaxOutputTokens(2000);
      assertThat(TurnEngine.outputCeiling(host, 256)).as("the floor is never above what the host configured").isEqualTo(2000);
      host.getModels().setMainMaxOutputTokens(16000);
      host.setMinOutputTokensPerRequest(0);
      assertThat(TurnEngine.outputCeiling(host, 256)).as("a host may set no floor").isEqualTo(256);
   }



   /*******************************************************************************
    ** Which calls of a reply cannot be known to be complete.
    *******************************************************************************/
   @Test
   void onlyTheLastPartAndUnreadableCallsAreUnfinished()
   {
      ModelPart first = ModelPart.toolUse("t1", "count_records", ALL_POSTS);
      ModelPart last  = ModelPart.toolUse("t2", "count_records", Map.of());
      assertThat(TurnEngine.unfinishedToolUses(cut(ModelPart.text("x"), first, last))).as("the call the reply ends with").containsExactly("t2");
      assertThat(TurnEngine.unfinishedToolUses(cut(first, last, ModelPart.text("and then")))).as("a reply that ends in text closed all its calls").isEmpty();
      assertThat(TurnEngine.unfinishedToolUses(cut(ModelPart.toolUse("t3", "count_records", Map.of("_invalid_arguments", "{\"ta")), first, ModelPart.text("x")))).containsExactly("t3");
   }



   /*******************************************************************************
    ** A reply that stopped at the output ceiling.
    *******************************************************************************/
   private static ModelResponse cut(ModelPart... parts)
   {
      return (new ModelResponse().withParts(new ArrayList<>(List.of(parts))).withStopReason(ModelResponse.STOP_MAX_TOKENS));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static ModelMessage lastMessage(ModelRequest request)
   {
      return (request.getMessages().get(request.getMessages().size() - 1));
   }



   /*******************************************************************************
    ** Everything a request shows the model of the conversation.
    *******************************************************************************/
   private static String historyText(ModelRequest request)
   {
      StringBuilder text = new StringBuilder();
      for(ModelMessage message : request.getMessages())
      {
         for(ModelPart part : message.getParts())
         {
            if(part.getText() != null)
            {
               text.append(part.getText()).append("\n");
            }
         }
      }
      return (text.toString());
   }



   /*******************************************************************************
    ** A person's pending actions.
    *******************************************************************************/
   private List<AssistantPendingAction> pendingActions(String person) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(person, config));
      try
      {
         return (config.getRuntime().getStore().listOwnPendingActions(person, null, null, 100));
      }
      finally
      {
         QContext.clear();
      }
   }
}
