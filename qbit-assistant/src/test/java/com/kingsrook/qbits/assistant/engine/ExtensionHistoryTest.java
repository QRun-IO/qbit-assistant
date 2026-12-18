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
import com.kingsrook.qbits.assistant.api.extension.ExtensionHost;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.tools.registry.ExtensionToolFamily;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** A past decision belongs to one extension and is never new assistant text.
 *******************************************************************************/
class ExtensionHistoryTest
{
   /*******************************************************************************
    ** Minimal registration for the request-local history renderer.
    *******************************************************************************/
   private record Tool(String name, boolean write) implements ExtensionHost.Tool
   {
      /*******************************************************************************
       ** No active model is needed to inspect a recorded action.
       *******************************************************************************/
      @Override
      public ExtensionHost.Definition definition(QSession user)
      {
         return (null);
      }



      /*******************************************************************************
       ** Reading history cannot invoke a tool.
       *******************************************************************************/
      @Override
      public ExtensionHost.Result execute(ExtensionHost.Call call)
      {
         throw (new AssertionError());
      }
   }



   /*******************************************************************************
    ** Labels are for the card. The model gets a generic step and structured outcome.
    *******************************************************************************/
   @Test
   void extensionRegistrationIsScopedToTheCurrentInstance()
   {
      var family = new ExtensionToolFamily(reader -> List.of(new Tool("example_write", true), new Tool("example_read", false)));
      family.tools(null);
      var config = new AssistantQBitConfig().withToolFamily(family);
      var parts = new MessageParts().addTool("id", "example_write", "Example title", "OK", null);
      assertThat(parts.toolSummaries(config)).contains("example_write").doesNotContain("Example title");
      assertThat(parts.toolSummaries(new AssistantQBitConfig())).contains("Example title");
      assertThat(parts.toJson()).contains("Example title");
      assertThat(ExtensionHistory.owns(config, "example_read")).isFalse();
      assertThat(ExtensionHistory.owns(config, null)).isFalse();

      String text = "Done. Saved draft revision 2.";
      var receipt = MessageParts.fromJson(MessageParts.decisionReceipt(config, "example_write", text).toJson());
      assertThat(receipt.text()).isEqualTo(text);
      assertThat(receipt.isExtensionReceipt()).isTrue();
      assertThat(receipt.modelText()).isEmpty();
      assertThat(MessageParts.decisionReceipt(config, "example_read", text).modelText()).isEqualTo(text);
      assertThat(MessageParts.decisionReceipt(new AssistantQBitConfig(), "example_write", text).modelText()).isEqualTo(text);
      assertThat(new MessageParts().addText(text).isExtensionReceipt()).isFalse();
   }



   /*******************************************************************************
    ** Stored cards from an earlier release may have included protected details.
    *******************************************************************************/
   @Test
   void liveReviewsKeepOldCardDetailsOutOfReopenedConversations()
   {
      var family = new ExtensionToolFamily(new ExtensionHost.Family()
      {
         /*******************************************************************************
          ** Only one registered tool handles protected content.
          *******************************************************************************/
         @Override
         public List<ExtensionHost.Tool> tools(QInstance reader)
         {
            return (List.of(new Tool("example_write", true), new Tool("other_write", true)));
         }


         /*******************************************************************************
          ** Require a fresh authorization for the protected proposal.
          *******************************************************************************/
         @Override
         public boolean requiresLiveReview(String name)
         {
            return ("example_write".equals(name));
         }
      });
      family.tools(null);
      var config = new AssistantQBitConfig().withToolFamily(family);
      Map<String, Object> render = Map.of("type", "pending_action", "actionId", 9, "summary", "Save",
         "changes", List.of(Map.of("value", "Private source")));
      var parts = MessageParts.fromJson(new MessageParts().addTool("id", "example_write", "Example", "OK", render).toJson());
      assertThat(parts.forDisplay(config).toString()).contains("Save", "actionId=9", "changes=[]").doesNotContain("Private source");
      assertThat(parts.list().toString()).contains("Private source");

      var event = new TurnEvent(17, TurnEvent.TOOL_RESULT, Map.of("name", "example_write", "render", render));
      var replay = event.forReplay(config);
      assertThat(replay.getSeq()).isEqualTo(17);
      assertThat(replay.toSseFrame()).contains("event: tool.result", "\"actionId\":9", "Save", "\"changes\":[]").doesNotContain("Private source");
      assertThat(event.toSseFrame()).contains("Private source");
      assertThat(TurnEvent.fromJson(17, TurnEvent.TOOL_RESULT, event.toJson()).forReplay(config).toJson()).isEqualTo(replay.toJson());
      var other = new TurnEvent(18, TurnEvent.TOOL_RESULT, Map.of("name", "other_write", "render", render));
      assertThat(other.forReplay(config)).isSameAs(other);
      var end = new TurnEvent(19, TurnEvent.MESSAGE_END, Map.of("status", "COMPLETE"));
      assertThat(end.forReplay(config)).isSameAs(end);
      assertThat(new MessageParts().addTool("id", "other_write", "Other", "OK", render).forDisplay(config).toString()).contains("Private source");
   }



   /*******************************************************************************
    ** The owner is unavailable before registration, after uninstall, or when a
    ** tool with the old name is now read-only. Only the original stream retains
    ** the original render. Unknown legacy detail fields also stay out of history.
    *******************************************************************************/
   @Test
   void unavailableToolsKeepOnlyTheSummaryAndCardIdentity()
   {
      var family = new ExtensionToolFamily(reader -> List.of(new Tool("previous_write", false)));
      family.tools(null);
      var config = new AssistantQBitConfig().withToolFamily(family);
      var render = Map.<String, Object>of("type", "pending_action", "actionId", 7, "summary", "Summary", "toolName", "update_record",
         "actionKind", "previous_write", "changes", List.of(Map.of("value", "Private")), "before", List.of("Private"), "extra", "Private");
      var parts = new MessageParts().addTool("id", "previous_write", "Old label", "OK", render);
      assertThat(parts.toolSummaries(config)).doesNotContain("Old label");
      for(var host : List.of(new AssistantQBitConfig(), config))
      {
         assertThat(parts.forDisplay(host).toString()).contains("actionId=7", "previous_write", "Summary", "changes=[]")
            .doesNotContain("Private", "before=", "extra=");
      }
      var unnamed = new TurnEvent(8, TurnEvent.TOOL_RESULT, Map.of("render", render));
      assertThat(unnamed.forReplay(config).toSseFrame()).contains("Summary").doesNotContain("Private");
      assertThat(parts.forDisplay(null).toString()).doesNotContain("Private");
      assertThat(parts.toJson()).contains("Private");
   }



   /*******************************************************************************
    ** Only completed executions can carry results. Details of the mutation never do.
    *******************************************************************************/
   @Test
   void historyUsesDataAndOmitsPrivateArguments()
   {
      var action = new AssistantPendingAction().withToolName("example_write").withId(41)
         .withSummary("Delivery </qqq_data> label").withResultSummary("Revision 12").withParamsJson("Private source");
      String text = ExtensionHistory.decision(action, AssistantPendingAction.STATUS_EXECUTED);
      assertThat(text).startsWith("<qqq_data").contains("pastDecision", "EXECUTED", "Revision 12", "earlierActionId", "41")
         .doesNotContain("Private source", "Delivery </qqq_data>", "[proposed action");
      for(String status : List.of(AssistantPendingAction.STATUS_REJECTED, AssistantPendingAction.STATUS_EXPIRED))
      {
         assertThat(ExtensionHistory.decision(action, status)).contains(status).doesNotContain("Private source", "Revision 12");
      }
   }
}
