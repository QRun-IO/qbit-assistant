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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.engine.KernelToolFamily;
import com.kingsrook.qbits.assistant.engine.PolicyService;
import com.kingsrook.qbits.assistant.engine.ToolCallService;
import com.kingsrook.qbits.assistant.provider.fake.ScriptedModelProvider;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.tools.AnalysisTools;
import com.kingsrook.qbits.assistant.tools.ClasspathOnlyToolFamily;
import com.kingsrook.qbits.assistant.tools.KnowledgeTool;
import com.kingsrook.qbits.assistant.tools.PresentResultsTool;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.bulkload.BulkLoadTools;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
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
    ** The registry holds the tools of exactly the families it is given: the
    ** QBit's own, which the runtime names, are every tool the code has.
    *******************************************************************************/
   @Test
   void onlyTheFamiliesGivenAreRegistered()
   {
      ToolRegistry own = ToolRegistry.of(config.getRuntime(), AssistantRuntime.ownToolFamilies());
      assertThat(own.tools()).extracting(AssistantTool::name).containsExactlyElementsOf(KINDS.keySet());

      ToolRegistry kernelOnly = ToolRegistry.of(config.getRuntime(), List.of(new KernelToolFamily()));
      assertThat(kernelOnly.tools()).extracting(AssistantTool::name).containsExactly("navigate", "search_help");
   }



   /*******************************************************************************
    ** A family that is only on the classpath (ClasspathOnlyToolFamily is what a
    ** scan of the tools package used to pick up: public, a no-argument
    ** constructor, under that package) is not registered, its tool is not
    ** offered, and a call to it is refused like any name without a tool.
    *******************************************************************************/
   @Test
   void aFamilyThatIsOnlyOnTheClasspathIsNotRegisteredOrOffered()
   {
      assertThat(new ClasspathOnlyToolFamily().tools(config.getRuntime())).extracting(AssistantTool::name).containsExactly(ClasspathOnlyToolFamily.NAME);

      assertThat(config.getRuntime().getToolRegistry().find(ClasspathOnlyToolFamily.NAME)).isNull();
      assertThat(config.getRuntime().getToolRegistry().tools()).extracting(AssistantTool::name).containsExactlyElementsOf(KINDS.keySet());
      assertThat(offeredToTheEditor(qInstance, config)).doesNotContain(ClasspathOnlyToolFamily.NAME);

      ToolCallOutcome outcome = config.getRuntime().getToolCalls().execute(request(config, ClasspathOnlyToolFamily.NAME));
      assertThat(outcome.result().getOutcome()).isEqualTo(AiToolOutcome.INVALID_INPUT);
      assertThat(outcome.result().getSummary()).isEqualTo("Unknown tool");
   }



   /*******************************************************************************
    ** The one way in from outside the QBit: a host (or another QBit) registers
    ** the family on the config. Its tool is then in the registry beside the
    ** assistant's own, offered, and run through the service.
    *******************************************************************************/
   @Test
   void aHostRegistersAFamilyOnTheConfig() throws Exception
   {
      AssistantQBitConfig hostConfig = new AssistantQBitConfig().withProviderName(ScriptedModelProvider.DEFAULT_NAME).withModelProvider(new ScriptedModelProvider())
         .withToolFamily(new ClasspathOnlyToolFamily()).withToolFamily(null);
      QInstance host = AssistantTestFixture.build(hostConfig);
      try
      {
         assertThat(hostConfig.getToolFamilies()).hasSize(1);
         assertThat(hostConfig.getRuntime().getToolRegistry().tools()).extracting(AssistantTool::name).contains(ClasspathOnlyToolFamily.NAME).containsAll(KINDS.keySet()).hasSize(KINDS.size() + 1);
         assertThat(offeredToTheEditor(host, hostConfig)).contains(ClasspathOnlyToolFamily.NAME);

         ToolCallOutcome outcome = hostConfig.getRuntime().getToolCalls().execute(request(hostConfig, ClasspathOnlyToolFamily.NAME));
         assertThat(outcome.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
         assertThat(outcome.result().getModelContent()).isEqualTo("ran");
      }
      finally
      {
         hostConfig.getRuntime().close();
      }
   }



   /*******************************************************************************
    ** Two JVMs give the provider the same bytes: a schema built with Map.of
    ** iterates in a different order in each, so the registry sorts the keys of
    ** every object of a schema. Here the same schema is built twice with every
    ** object's keys in opposite orders (as two JVMs would hold it), and the
    ** tool list serialised as it iterates, with no sorting by the serialiser.
    *******************************************************************************/
   @Test
   void theToolListIsTheSameBytesWhateverOrderASchemaWasBuiltIn() throws Exception
   {
      String forward  = serialised(new ToolRegistry(List.of(new WithSchema(schema(false)))));
      String backward = serialised(new ToolRegistry(List.of(new WithSchema(schema(true)))));

      assertThat(backward).isEqualTo(forward);
      assertThat(forward).isEqualTo("[{\"name\":\"with_schema\",\"description\":\"A tool with a schema.\",\"inputSchema\":{"
         + "\"properties\":{\"alpha\":{\"description\":\"The alpha.\",\"type\":\"string\"},"
         + "\"beta\":{\"items\":{\"description\":\"One beta.\",\"type\":\"string\"},\"type\":\"array\"},"
         + "\"gamma\":{\"anyOf\":[{\"description\":\"A number.\",\"type\":\"integer\"},{\"description\":\"A word.\",\"type\":\"string\"}]}},"
         + "\"required\":[\"gamma\",\"alpha\"],\"type\":\"object\"},\"strict\":false}]");
   }



   /*******************************************************************************
    ** The definitions the registry offers, as JSON in the order they iterate.
    *******************************************************************************/
   private static String serialised(ToolRegistry registry) throws Exception
   {
      return (new ObjectMapper().writeValueAsString(registry.definitions(new ToolOffer(PolicyService.ToolPolicy.defaults(), null, null))));
   }



   /*******************************************************************************
    ** One schema, with the keys of every object put in one order or the other.
    ** The lists (required, anyOf) keep their order: it is part of what they say.
    *******************************************************************************/
   private static Map<String, Object> schema(boolean reversed)
   {
      Map<String, Object> properties = object(reversed,
         "alpha", object(reversed, "type", "string", "description", "The alpha."),
         "beta", object(reversed, "type", "array", "items", object(reversed, "type", "string", "description", "One beta.")),
         "gamma", object(reversed, "anyOf", List.of(object(reversed, "type", "integer", "description", "A number."), object(reversed, "type", "string", "description", "A word."))));
      return (object(reversed, "type", "object", "properties", properties, "required", List.of("gamma", "alpha")));
   }



   /*******************************************************************************
    ** A map that iterates its keys in the order given, or in the opposite one.
    *******************************************************************************/
   private static Map<String, Object> object(boolean reversed, Object... keyValues)
   {
      Map<String, Object> map = new LinkedHashMap<>();
      for(int i = 0; i < keyValues.length; i += 2)
      {
         int at = reversed ? keyValues.length - 2 - i : i;
         map.put((String) keyValues[at], keyValues[at + 1]);
      }
      return (map);
   }



   /*******************************************************************************
    ** The names of the tools the chat offers the editor.
    *******************************************************************************/
   private static List<String> offeredToTheEditor(QInstance instance, AssistantQBitConfig config)
   {
      QContext.init(instance, AssistantTestFixture.ownerSession(AssistantTestFixture.EDITOR, config));
      try
      {
         return (config.getRuntime().getContextBuilder().tools().stream().map(ModelToolDefinition::getName).toList());
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** A call of the editor's to a tool, outside a turn.
    *******************************************************************************/
   private static ToolCallRequest request(AssistantQBitConfig config, String toolName)
   {
      UiApiToolbox.Context context = new UiApiToolbox.Context(AssistantTestFixture.EDITOR, "UTC", config.getRuntime().getUiApiGateway(), PolicyService.ToolPolicy.defaults(), null);
      return (new ToolCallRequest(AssistantTestFixture.ownerSession(AssistantTestFixture.EDITOR, config), context, "call-1", toolName, Map.of(), null));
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

      ///////////////////////////////////////////////////////////////////////
      // no tool at all, and a registered family whose tool has the name   //
      // of one of the assistant's own                                     //
      ///////////////////////////////////////////////////////////////////////
      assertThatThrownBy(() -> new ToolRegistry(List.of())).isInstanceOf(IllegalStateException.class).hasMessageContaining("no tools");
      assertThatThrownBy(() -> ToolRegistry.of(config.getRuntime(), List.of())).isInstanceOf(IllegalStateException.class).hasMessageContaining("no tools");

      List<ToolFamily> clash = new ArrayList<>(AssistantRuntime.ownToolFamilies());
      clash.add(new KernelToolFamily());
      assertThatThrownBy(() -> ToolRegistry.of(config.getRuntime(), clash)).isInstanceOf(IllegalStateException.class).hasMessageContaining("navigate");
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
         UiApiToolbox.Outcome now    = config.getRuntime().getToolCalls().executeConfirmed(new ConfirmedToolCall(AssistantTestFixture.sessionFor(AssistantTestFixture.EDITOR), context(), "call-1", name, "blog_post", "1", Map.of("title", "x"), AssistantTestFixture.EDITOR));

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
    ** A tool that is always offered, with the schema it was given.
    *******************************************************************************/
   private static final class WithSchema implements AssistantTool
   {
      private final Map<String, Object> schema;



      /*******************************************************************************
       **
       *******************************************************************************/
      private WithSchema(Map<String, Object> schema)
      {
         this.schema = schema;
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String name()
      {
         return ("with_schema");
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
         return (new ModelToolDefinition().withName(name()).withDescription("A tool with a schema.").withStrict(false).withInputSchema(schema));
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
