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
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.api.extension.ExtensionHost;
import com.kingsrook.qbits.assistant.spi.CacheHint;
import com.kingsrook.qbits.assistant.spi.ModelMessage;
import com.kingsrook.qbits.assistant.spi.ModelPart;
import com.kingsrook.qbits.assistant.spi.ModelRequest;
import com.kingsrook.qbits.assistant.spi.ModelResponse;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.tools.registry.ExtensionToolFamily;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** Tool display, retry and approval are separate decisions.
 *******************************************************************************/
class ExtensionRepliesTest
{
   private static final String PRINTED = "<function=example_check>secret</function></tool_call>";
   private final StringBuilder shown = new StringBuilder();
   private final ModelRequest request = new ModelRequest().withTools(List.of(
      new ModelToolDefinition().withName("example_check"), new ModelToolDefinition().withName("example_save")))
      .withMessages(List.of(ModelMessage.user("Review this").withCacheHint(CacheHint.SHORT)));


   /*******************************************************************************
    ** No provider or application access.
    *******************************************************************************/
   private record Tool(String name, boolean write, String proposalTool) implements ExtensionHost.Tool
   {
      /*******************************************************************************
       ** Only the publication tool is eligible for a publication reminder.
       *******************************************************************************/
      @Override
      public boolean publication()
      {
         return ("example_publish".equals(name));
      }


      /*******************************************************************************
       ** Request filtering is supplied by the fixture.
       *******************************************************************************/
      @Override
      public ExtensionHost.Definition definition(QSession user)
      {
         return (null);
      }



      /*******************************************************************************
       ** Text must never be dispatched.
       *******************************************************************************/
      @Override
      public ExtensionHost.Result execute(ExtensionHost.Call call)
      {
         throw (new AssertionError());
      }
   }



   /*******************************************************************************
    ** A family with a verified read to write mapping.
    *******************************************************************************/
   private ExtensionReplies replies()
   {
      var family = new ExtensionToolFamily(reader -> List.of(new Tool("example_check", false, "example_save"), new Tool("example_save", true, null), new Tool("example_publish", true, null)));
      family.tools(null);
      return (new ExtensionReplies(new AssistantQBitConfig().withToolFamily(family), request, request.getMessages().getLast().getParts().getFirst().getText()));
   }



   /*******************************************************************************
    ** Tag boundaries need not coincide with provider deltas.
    *******************************************************************************/
   private void stream(ExtensionReplies replies, String text)
   {
      var output = replies.output(shown::append);
      for(int i = 0; i < text.length(); i++)
      {
         output.onTextDelta(text.substring(i, i + 1));
      }
      output.finish(new ModelResponse().withParts(List.of(ModelPart.text(text))).withStopReason(ModelResponse.STOP_END_TURN));
      output.onTextDelta("late");
   }



   /*******************************************************************************
    ** Keep the newest message and its cache hint. No submitted arguments or
    ** additional user messages are created from simulated invocations.
    *******************************************************************************/
   @Test
   void markupIsWithheldAndRetriedOnce()
   {
      var replies = replies();
      stream(replies, PRINTED);
      assertThat(shown).isEmpty();
      assertThat(replies.retry(request)).isTrue();
      assertThat(request.getMessages()).hasSize(1);
      var user = request.getMessages().getFirst();
      assertThat(user.getCacheHint()).isEqualTo(CacheHint.SHORT);
      assertThat(user.getParts()).hasSize(2);
      assertThat(user.getParts().getLast().getText()).contains("native tool call").doesNotContain("secret");
      stream(replies, PRINTED);
      assertThat(replies.retry(request)).isFalse();
      assertThat(replies.incomplete()).isTrue();
      assertThat(shown).isEmpty();
   }



   /*******************************************************************************
    ** Genuine text, including examples, still reaches the client.
    *******************************************************************************/
   @Test
   void normalTextAndCodeExamplesSurvive()
   {
      var replies = replies();
      String example = "Here is an example.\n```xml\n" + PRINTED + "\n```";
      stream(replies, example);
      replies.completed("example_check", AiToolOutcome.OK, false);
      stream(replies, "Please confirm your preferred date.");
      assertThat(shown.toString()).isEqualTo(example + "Please confirm your preferred date.");
      assertThat(replies.notice()).contains("Preview only");
      assertThat(replies.retry(request)).isFalse();
   }



   /*******************************************************************************
    ** Only remind the model when the person explicitly asks for a publication
    ** proposal, the tool is offered, and no tool has run yet.
    *******************************************************************************/
   @Test
   void publicationReminderIsBoundedAndDoesNotRepeatCalls()
   {
      String prompt = "Propose publishing the current revision.";
      request.withMessages(List.of(ModelMessage.user(prompt)));
      var hidden = replies();
      stream(hidden, "Unavailable.");
      assertThat(hidden.retry(request)).isFalse();
      request.withTools(List.of(new ModelToolDefinition().withName("example_publish")));
      var attempted = replies();
      attempted.completed("example_publish", AiToolOutcome.DENIED, false);
      stream(attempted, "Access denied.");
      assertThat(attempted.retry(request)).isFalse();
      shown.setLength(0);
      var direct = replies();
      stream(direct, "I published it.");
      assertThat(shown).isEmpty();
      assertThat(direct.retry(request)).isTrue();
      assertThat(request.getMessages().getLast().getParts().getLast().getText()).contains("example_publish");
      stream(direct, "Which revision?");
      assertThat(direct.retry(request)).isFalse();
      assertThat(shown.toString()).isEqualTo("Which revision?");
      assertThat(direct.notice()).contains("No publication");
      request.withMessages(List.of(ModelMessage.user("Do not propose publishing anything.")));
      var negative = replies();
      stream(negative, "Understood.");
      assertThat(negative.retry(request)).isFalse();
      assertThat(negative.notice()).isNull();
   }



   /*******************************************************************************
    ** A failed preview or proposal must not turn an earlier success into a write reminder.
    ** A later successful correction can still produce its own review.
    *******************************************************************************/
   @Test
   void failedCallsDoNotInviteAWriteFromAnEarlierPreview()
   {
      request.withMessages(List.of(ModelMessage.user("Save a draft.")));
      for(var outcome : List.of(AiToolOutcome.DENIED, AiToolOutcome.INVALID_INPUT, AiToolOutcome.NOT_FOUND, AiToolOutcome.ERROR))
      {
         for(String name : List.of("example_check", "example_save"))
         {
            var result = replies();
            result.completed("example_check", AiToolOutcome.OK, false);
            result.completed(name, outcome, false);
            stream(result, "Check the requested change.");
            assertThat(result.retry(request)).isFalse();
            assertThat(result.notice()).isNull();
         }
      }

      var corrected = replies();
      corrected.completed("example_check", AiToolOutcome.INVALID_INPUT, false);
      corrected.completed("example_check", AiToolOutcome.OK, false);
      stream(corrected, "The corrected preview is ready.");
      assertThat(corrected.retry(request)).isTrue();
   }



   /*******************************************************************************
    ** A read-only policy or a missing family must not suggest a write.
    *******************************************************************************/
   @Test
   void unavailableProposalIsNeverSuggested()
   {
      request.withTools(List.of(request.getTools().getFirst()));
      var replies = replies();
      replies.completed("example_check", AiToolOutcome.OK, false);
      stream(replies, "Please confirm the draft.");
      assertThat(replies.retry(request)).isFalse();
      assertThat(replies.notice()).isNull();
      var other = new ExtensionReplies(new AssistantQBitConfig(), request, "Review this");
      stream(other, PRINTED);
      assertThat(other.retry(request)).isFalse();
      assertThat(shown.toString()).endsWith(PRINTED);
   }



   /*******************************************************************************
    ** A request for a draft review needs a real card. An unrelated preview
    ** should still show the model's question without asking for a write.
    *******************************************************************************/
   @Test
   void draftOfferAfterExplicitRequestGetsOneCorrection()
   {
      String question = "Would you like me to proceed with saving this revision as a draft?";
      request.withMessages(List.of(ModelMessage.user("Propose saving the draft for my confirmation. Do not publish."),
         ModelMessage.assistant("Previous answer"), ModelMessage.user("Preview only. Do not save a draft.")));
      var preview = replies();
      preview.completed("example_check", AiToolOutcome.OK, false);
      stream(preview, question);
      assertThat(preview.retry(request)).isFalse();
      assertThat(shown.toString()).isEqualTo(question);

      shown.setLength(0);
      request.withMessages(List.of(ModelMessage.user("Change the formula. Propose saving the draft for my confirmation. Do not publish.")));
      var requested = replies();
      requested.completed("example_check", AiToolOutcome.OK, false);
      stream(requested, question);
      assertThat(requested.retry(request)).isTrue();
      assertThat(request.getMessages().getLast().getParts().getLast().getText()).contains("example_save", "Do not publish");
      assertThat(shown).isEmpty();
      stream(requested, "Which date field do you mean?");
      assertThat(requested.retry(request)).isFalse();
      assertThat(shown.toString()).isEqualTo("Which date field do you mean?");
      assertThat(requested.notice()).contains("Preview only");

      // A preview description can also end the turn without ever proposing the requested draft.
      var description = replies();
      description.completed("example_check", AiToolOutcome.OK, false);
      stream(description, "The new calculation is visible in the preview.");
      assertThat(description.retry(request)).isTrue();
   }



   /*******************************************************************************
    ** A real card prevents a duplicate action even after an earlier correction.
    *******************************************************************************/
   @Test
   void onlyOneReviewCorrectionAndNoRetryAfterRealProposal()
   {
      var replies = replies();
      replies.completed("example_check", AiToolOutcome.OK, false);
      stream(replies, "Please confirm the draft.");
      assertThat(replies.retry(request)).isTrue();
      stream(replies, "I have saved the draft.");
      assertThat(replies.retry(request)).isFalse();
      assertThat(shown).isEmpty();
      var next = replies();
      next.completed("example_check", AiToolOutcome.OK, false);
      next.completed("example_save", AiToolOutcome.OK, true);
      stream(next, "Please confirm the draft.");
      assertThat(next.notice()).isNull();
      stream(next, PRINTED);
      assertThat(next.retry(request)).isFalse();
      assertThat(shown.toString()).isEqualTo("Please confirm the draft.");
   }
}
