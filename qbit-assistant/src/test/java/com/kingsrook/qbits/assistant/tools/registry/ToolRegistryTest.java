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

package com.kingsrook.qbits.assistant.tools.registry;


import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import com.kingsrook.qbits.assistant.engine.KernelToolFamily;
import com.kingsrook.qbits.assistant.engine.PolicyService;
import com.kingsrook.qbits.assistant.engine.ToolCallService;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.tools.AnalysisTools;
import com.kingsrook.qbits.assistant.tools.KnowledgeTool;
import com.kingsrook.qbits.assistant.tools.PresentResultsTool;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.bulkload.BulkLoadTools;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** The registry itself: every tool the code has is in it once, with its kind
 ** and its checks; it refuses what it cannot hold; and a call or a
 ** confirmation for a name it has no tool for is refused, never run.
 *******************************************************************************/
class ToolRegistryTest extends BaseAssistantTest
{
   /////////////////////////////////////////////////////////////////////////
   // every tool of the code, by name, with what it does                  //
   /////////////////////////////////////////////////////////////////////////
   private static final Map<String, ToolKind> KINDS = new TreeMap<>(Map.ofEntries(
      Map.entry(UiApiToolbox.LIST_TABLES, ToolKind.READ),
      Map.entry(UiApiToolbox.DESCRIBE_TABLE, ToolKind.READ),
      Map.entry(UiApiToolbox.QUERY_RECORDS, ToolKind.READ),
      Map.entry(UiApiToolbox.COUNT_RECORDS, ToolKind.READ),
      Map.entry(UiApiToolbox.GET_RECORD, ToolKind.READ),
      Map.entry(UiApiToolbox.SEARCH_RECORDS, ToolKind.READ),
      Map.entry(UiApiToolbox.RENDER_WIDGET, ToolKind.READ),
      Map.entry(UiApiToolbox.RECORD_HISTORY, ToolKind.READ),
      Map.entry(AnalysisTools.ANALYZE_RECORDS, ToolKind.READ),
      Map.entry(KnowledgeTool.NAME, ToolKind.READ),
      Map.entry("search_help", ToolKind.READ),
      Map.entry(BulkLoadTools.LIST, ToolKind.READ),
      Map.entry(BulkLoadTools.DESCRIBE, ToolKind.READ),
      Map.entry(BulkLoadTools.ATTACH, ToolKind.READ),
      Map.entry(BulkLoadTools.SUGGEST, ToolKind.READ),
      Map.entry(BulkLoadTools.DRY_RUN, ToolKind.READ),
      Map.entry(UiApiToolbox.CREATE_RECORD, ToolKind.PROPOSE),
      Map.entry(UiApiToolbox.UPDATE_RECORD, ToolKind.PROPOSE),
      Map.entry(UiApiToolbox.DELETE_RECORD, ToolKind.PROPOSE),
      Map.entry(AnalysisTools.SAVE_ANALYSIS, ToolKind.PROPOSE),
      Map.entry(BulkLoadTools.SAVE, ToolKind.PROPOSE),
      Map.entry(BulkLoadTools.RUN, ToolKind.PROPOSE),
      Map.entry(PresentResultsTool.NAME, ToolKind.DISPLAY),
      Map.entry("navigate", ToolKind.DISPLAY)));



   /*******************************************************************************
    ** Exactly the tools the code had before the registry, each once, sorted by
    ** name, each with a kind and the checks it runs.
    *******************************************************************************/
   @Test
   void everyToolIsRegisteredOnceWithItsKindAndChecks()
   {
      List<AssistantTool> tools = config.getRuntime().getToolRegistry().tools();

      assertThat(tools).extracting(AssistantTool::name).containsExactlyElementsOf(KINDS.keySet());
      for(AssistantTool tool : tools)
      {
         assertThat(tool.kind()).as(tool.name()).isEqualTo(KINDS.get(tool.name()));
         assertThat(tool.checks()).as(tool.name()).isNotEmpty().doesNotHaveDuplicates();
         assertThat(tool.checks().contains(ToolCheck.CONFIRMATION)).as(tool.name() + " waits for a confirmation").isEqualTo(tool.kind() == ToolKind.PROPOSE);
         assertThat(config.getRuntime().getToolRegistry().find(tool.name())).isSameAs(tool);
      }
      assertThat(config.getRuntime().getToolRegistry().find("no_such_tool")).isNull();
      assertThat(config.getRuntime().getToolRegistry().find(null)).isNull();
      assertThat(config.getRuntime().getToolCalls().getRegistry()).isSameAs(config.getRuntime().getToolRegistry());
   }



   /*******************************************************************************
    ** The families under the tools package are found without being named; the
    ** kernel's two tools are the ones the runtime gives.
    *******************************************************************************/
   @Test
   void familiesUnderTheToolsPackageAreFound()
   {
      ToolRegistry withoutKernel = ToolRegistry.discover(config.getRuntime(), List.of());
      assertThat(withoutKernel.tools()).extracting(AssistantTool::name).doesNotContain("navigate", "search_help").hasSize(KINDS.size() - 2);

      ToolRegistry complete = ToolRegistry.discover(config.getRuntime(), List.of(new KernelToolFamily()));
      assertThat(complete.tools()).extracting(AssistantTool::name).containsExactlyElementsOf(KINDS.keySet());
   }



   /*******************************************************************************
    ** Two tools of one name, or a tool without a name, kind or checks, stop the
    ** runtime from starting.
    *******************************************************************************/
   @Test
   void aRegistryRefusesWhatItCannotHold()
   {
      List<AssistantTool> twice = new ArrayList<>(config.getRuntime().getToolRegistry().tools());
      twice.add(twice.get(0));
      assertThatThrownBy(() -> new ToolRegistry(twice)).isInstanceOf(IllegalStateException.class).hasMessageContaining(twice.get(0).name());

      assertThatThrownBy(() -> new ToolRegistry(List.of(new Unnamed()))).isInstanceOf(IllegalStateException.class).hasMessageContaining("name");
   }



   /*******************************************************************************
    ** A call to a name the registry has no tool for is refused like a tool that
    ** is not offered.
    *******************************************************************************/
   @Test
   void aCallToANameWithoutAToolIsRefused()
   {
      ToolCallService calls   = config.getRuntime().getToolCalls();
      ToolCallOutcome outcome = calls.execute(new ToolCallRequest(AssistantTestFixture.sessionFor(AssistantTestFixture.EDITOR), context(), "call-1", "no_such_tool", Map.of(), null));

      assertThat(outcome.extras()).isNull();
      assertThat(outcome.result().getOutcome()).isEqualTo(AiToolOutcome.INVALID_INPUT);
      assertThat(outcome.result().getSummary()).isEqualTo("Unknown tool");
      assertThat(outcome.result().getModelContent()).isEqualTo("Unknown tool \"no_such_tool\". Use only the tools provided.");
      assertThat(outcome.result().getToolCallId()).isEqualTo("call-1");
   }



   /*******************************************************************************
    ** A confirmation for a tool that proposes nothing (of any family, or of
    ** none) gets the refusal the confirm route always gave: the record write's
    ** own "not a write tool".
    *******************************************************************************/
   @Test
   void aToolThatProposesNothingCannotBeConfirmed()
   {
      for(String name : List.of(UiApiToolbox.LIST_TABLES, AnalysisTools.ANALYZE_RECORDS, BulkLoadTools.LIST, KnowledgeTool.NAME, PresentResultsTool.NAME, "navigate", "no_such_tool"))
      {
         UiApiToolbox.Outcome before = config.getRuntime().getToolbox().executeConfirmedWrite(context(), "call-1", name, "blog_post", "1", Map.of("title", "x"));
         UiApiToolbox.Outcome now    = config.getRuntime().getToolCalls().executeConfirmed(new ConfirmedToolCall(context(), "call-1", name, "blog_post", "1", Map.of("title", "x"), AssistantTestFixture.EDITOR));

         assertThat(now.getResult().getOutcome()).as(name).isEqualTo(before.getResult().getOutcome()).isEqualTo(AiToolOutcome.INVALID_INPUT);
         assertThat(now.getResult().getSummary()).as(name).isEqualTo(before.getResult().getSummary());
         assertThat(now.getResult().getModelContent()).as(name).isEqualTo(before.getResult().getModelContent()).isEqualTo("Not a write tool: " + name);
         assertThat(now.getResult().getToolCallId()).isEqualTo(before.getResult().getToolCallId());
         assertThat(now.getResult().getToolName()).isEqualTo(before.getResult().getToolName());
         assertThat(now.getResult().getTableName()).isEqualTo(before.getResult().getTableName());
         assertThat(now.getResult().getPermissionCheck()).isEqualTo(before.getResult().getPermissionCheck());
         assertThat(now.getOperation()).as(name).isEqualTo(before.getOperation()).isNull();
         assertThat(now.getHttpStatus()).isEqualTo(before.getHttpStatus()).isNull();
         assertThat(now.getPendingActionId()).isEqualTo(before.getPendingActionId()).isNull();
         assertThat(now.isFailed()).isEqualTo(before.isFailed());
      }
   }



   /*******************************************************************************
    ** An offer works a shared answer out once, also when the answer is null.
    *******************************************************************************/
   @Test
   void anOfferWorksASharedAnswerOutOnce()
   {
      ToolOffer     offer = new ToolOffer(null, null, "turn-1");
      List<String>  asked = new ArrayList<>();
      for(int i = 0; i < 3; i++)
      {
         assertThat(offer.<String>once("key", () ->
         {
            asked.add("key");
            return (null);
         })).isNull();
      }
      assertThat(asked).hasSize(1);
      assertThat(offer.allows("anything")).isTrue();
      assertThat(new ToolOffer(new PolicyService.ToolPolicy(true, java.util.Set.of("navigate"), 20, true), null, null).allows("anything")).isFalse();
      assertThat(offer.turnId()).isEqualTo("turn-1");
   }



   /*******************************************************************************
    ** A tool context of the editor, outside a turn.
    *******************************************************************************/
   private UiApiToolbox.Context context()
   {
      return (new UiApiToolbox.Context(AssistantTestFixture.EDITOR, "UTC", config.getRuntime().getUiApiGateway(), PolicyService.ToolPolicy.defaults(), null));
   }



   /*******************************************************************************
    ** A tool that says nothing about itself.
    *******************************************************************************/
   private static final class Unnamed implements AssistantTool
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String name()
      {
         return (" ");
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
         return (null);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         return (null);
      }
   }

}
