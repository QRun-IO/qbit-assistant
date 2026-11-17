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


import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.engine.PolicyService;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantModel;
import com.kingsrook.qbits.assistant.model.AssistantProvider;
import com.kingsrook.qbits.assistant.model.AssistantRagSource;
import com.kingsrook.qbits.assistant.provider.fake.ScriptedModelProvider;
import com.kingsrook.qbits.assistant.rag.InMemoryVectorStore;
import com.kingsrook.qbits.assistant.spi.AssistantModelProvider;
import com.kingsrook.qbits.assistant.spi.AssistantProviderType;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.testing.AnalysisTestFixture;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.tools.AnalysisTools;
import com.kingsrook.qbits.assistant.tools.KnowledgeTool;
import com.kingsrook.qbits.assistant.tools.PresentResultsTool;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.bulkload.BulkLoadTools;
import com.kingsrook.qbits.assistant.tools.process.ProcessTools;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.savedbulkloadprofiles.SavedBulkLoadProfileMetaDataProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** The chat is offered exactly the tools it was offered before the tool
 ** registry existed: the same names in the same order, with the same
 ** descriptions, input schemas and strict flags, for every way a tool can be
 ** switched on or off (the host's metadata, the administrator's policy, the
 ** data access, the strict tool names).
 **
 ** The expected value, chat-tools-before-registry.txt, is what
 ** ContextBuilder.tools returned on origin/develop at e02658d (the commit
 ** this refactor started from), written by this class's scenarios() before
 ** any production code changed. It is never regenerated from the code under
 ** test: a difference is a change of the cached request prefix.
 **
 ** Since the write tools follow the person (they are offered to a person who
 ** may change some table themselves, with no settings row, and to nobody
 ** else), who asks decides whether they are in the list. The definitions did
 ** not change, and neither did the file's lines; what changed is which person
 ** each scenario asks as, and one scenario's list:
 ** - the four "everything" scenarios used to ask as the editor, who may only
 **   read, with settings rows that opened four tables. They now ask as the
 **   author (who may change posts, pages and media and save analyses), with
 **   no settings row at all, and are offered exactly the lines they were.
 ** - "everythingAsAnotherPerson" asks as the analyst, who may not save an
 **   analysis: the line of save_analysis was taken out of that scenario's
 **   expected list by hand, and every other line is as it was. (The analyst
 **   is still offered the record write tools there: this host's saved bulk
 **   load profiles are a table anybody may change, and the tools follow that.)
 ** - "plainHost" asks as the editor, as before, and is unchanged.
 **
 ** The file changed once more, with the process tools, and the cached request
 ** prefix changes once with it. The new file was compared with the old one
 ** line by line, and differs in exactly two ways:
 ** - the descriptions of create_record, update_record and delete_record no
 **   longer end in "unless the administrator turned confirmation off":
 **   confirmation cannot be turned off. Nothing else of those lines changed.
 ** - list_processes, describe_process, run_process and get_run_status are
 **   offered to a person who may run at least one process through the
 **   assistant, and not when the policy leaves them out. This host registered
 **   no reviewed list of processes, so the only processes the assistant runs
 **   on it are a table's own bulk edit and bulk delete: the author, who may
 **   change tables, is offered the four; the analyst ("everythingAsAnother
 **   Person"), who may run processes of another QBit and change no table, is
 **   not, and neither is the editor of "plainHost", who may run nothing.
 *******************************************************************************/
class ChatToolSetTest extends BaseAssistantTest
{
   ///////////////////////////////////////////////////////////////////////////
   // The file changed a third time, with "one confirmation for a set", and //
   // the cached request prefix changes once with it. It differs from the   //
   // file before in exactly one way: the description of run_process, in    //
   // each of the three scenarios that offer it, now says that the user     //
   // confirms ONE card and the run then goes to its end, and that the same //
   // change to several records is one call of the table's own bulk action. //
   // The replacement was made in the file as text; nothing was generated.  //
   // With the review of that change, one more: the description of         //
   // get_run_status says "It reads only: it starts, steps and cancels      //
   // nothing" where it said "It changes nothing" (same three scenarios).   //
   // A fourth time, with read_file: one line more, the definition of that  //
   // tool, after query_records in each of the five scenarios whose policy  //
   // allows every tool (not in "restrictedByPolicy", whose list of allowed //
   // tools does not name it). The line was added to the file as text, the  //
   // same line five times; no other line changed.                         //
   ///////////////////////////////////////////////////////////////////////////

   private static final String EXPECTED = "/tool-registry/chat-tools-before-registry.txt";

   private static final Set<String> RESTRICTED = Set.of(UiApiToolbox.LIST_TABLES, UiApiToolbox.QUERY_RECORDS, UiApiToolbox.CREATE_RECORD, "navigate",
      KnowledgeTool.NAME, BulkLoadTools.LIST, AnalysisTools.SAVE_ANALYSIS);

   private static final Set<String> STRICT = Set.of(UiApiToolbox.QUERY_RECORDS, PresentResultsTool.NAME, "navigate", "search_help", KnowledgeTool.NAME, BulkLoadTools.RUN);



   /*******************************************************************************
    ** A keyless local provider type, so an embedding model can be registered.
    *******************************************************************************/
   static class Type implements AssistantProviderType
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String getType()
      {
         return ("tool-set-test");
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String getLabel()
      {
         return ("Tool set test");
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<String> getModels()
      {
         return (List.of("chat", "bge-m3"));
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String getDefaultApiKeyEnvName()
      {
         return (null);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String getDefaultBaseUrl()
      {
         return ("http://localhost:11434/v1");
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String getDefaultLocation(String kind)
      {
         return ("LOCAL");
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public AssistantModelProvider create(String key, String base)
      {
         return (new ScriptedModelProvider());
      }
   }



   /*******************************************************************************
    ** The data-analysis extension with its saved and schedule tables.
    *******************************************************************************/
   @Override
   protected AssistantTestFixture.InstanceCustomizer instanceCustomizer()
   {
      return (AnalysisTestFixture::customizeScheduled);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.withVectorStore(new InMemoryVectorStore()).withProviderType(new Type()).withRecordHistory(true);
   }



   /*******************************************************************************
    ** Everything a host can switch on (record history is on in the config): a
    ** knowledge source and the saved bulk load profiles. No data access row:
    ** the tables the assistant may propose changes to are the ones the person
    ** may change.
    *******************************************************************************/
   @BeforeEach
   void everythingOn() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.ADMIN, config));
      try
      {
         AssistantProvider embeddingProvider = config.getRuntime().getStore().insert(new AssistantProvider().withName("Local embeddings").withProviderType("tool-set-test")
            .withModel("chat").withEnabled(true).withHipaaEligible(false));
         AssistantModel model = config.getRuntime().getStore().insert(new AssistantModel().withProviderId(embeddingProvider.getId()).withModelId("bge-m3")
            .withModelKind("EMBEDDING").withEmbeddingDimensions(16).withEnabled(true));
         config.getRuntime().getStore().insert(new AssistantRagSource().withName("Blog knowledge").withTableName("blog_post")
            .withFieldNames("title,content").withTitleFieldName("title").withEmbeddingModelId(model.getId()));

         new SavedBulkLoadProfileMetaDataProvider().defineAll(qInstance, AssistantTestFixture.BACKEND, null);
         assertThat(config.getRuntime().getStore().query(AssistantDataAccess.TABLE_NAME, new QQueryFilter(), AssistantDataAccess.class)).as("no data access row").isEmpty();
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** Names, order, descriptions, input schemas and strict flags.
    *******************************************************************************/
   @Test
   void chatIsOfferedExactlyTheToolsItWasBeforeTheRegistry() throws Exception
   {
      Map<String, Object> actual = scenarios();

      assertThat(names(actual, "everything")).as("the scenario must offer every tool the code has").contains(
         UiApiToolbox.LIST_TABLES, UiApiToolbox.DESCRIBE_TABLE, UiApiToolbox.QUERY_RECORDS, UiApiToolbox.COUNT_RECORDS, UiApiToolbox.GET_RECORD, UiApiToolbox.SEARCH_RECORDS,
         UiApiToolbox.RENDER_WIDGET, UiApiToolbox.RECORD_HISTORY, UiApiToolbox.CREATE_RECORD, UiApiToolbox.UPDATE_RECORD, UiApiToolbox.DELETE_RECORD,
         AnalysisTools.ANALYZE_RECORDS, AnalysisTools.SAVE_ANALYSIS, KnowledgeTool.NAME, "search_help", PresentResultsTool.NAME, "navigate",
         BulkLoadTools.LIST, BulkLoadTools.DESCRIBE, BulkLoadTools.ATTACH, BulkLoadTools.SUGGEST, BulkLoadTools.DRY_RUN, BulkLoadTools.SAVE, BulkLoadTools.RUN);

      assertThat(names(actual, "everything")).as("a person who may run a process is offered the process tools")
         .contains(ProcessTools.LIST, ProcessTools.DESCRIBE, ProcessTools.RUN, ProcessTools.STATUS);
      for(String scenario : List.of("plainHost", "restrictedByPolicy", "everythingAsAnotherPerson"))
      {
         assertThat(names(actual, scenario)).as(scenario + ": a person who may run no process the assistant runs on this host, or a policy without the process tools")
            .doesNotContain(ProcessTools.LIST, ProcessTools.DESCRIBE, ProcessTools.RUN, ProcessTools.STATUS);
      }
      assertThat(canonical(actual)).as("no tool says confirmation can be turned off").doesNotContain("turned confirmation off").doesNotContain("unless the administrator");

      String expected;
      try(InputStream stream = ChatToolSetTest.class.getResourceAsStream(EXPECTED))
      {
         expected = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
      assertThat(canonical(actual)).isEqualTo(expected.replace("\r\n", "\n"));
   }



   /*******************************************************************************
    ** What the chat is offered, by scenario.
    *******************************************************************************/
   private Map<String, Object> scenarios() throws Exception
   {
      Map<String, Object> scenarios = new LinkedHashMap<>();
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.AUTHOR, config));
      try
      {
         scenarios.put("everything", describe(config.getRuntime().getContextBuilder().tools()));
         scenarios.put("everythingNoPolicy", describe(config.getRuntime().getContextBuilder().tools(null)));
         scenarios.put("restrictedByPolicy", describe(config.getRuntime().getContextBuilder().tools(new PolicyService.ToolPolicy(RESTRICTED, 20, true))));

         config.setStrictToolNames(STRICT);
         scenarios.put("strictToolNames", describe(config.getRuntime().getContextBuilder().tools()));
         config.setStrictToolNames(null);
      }
      finally
      {
         QContext.clear();
      }

      ///////////////////////////////////////////////////////////////////////
      // a person who may not read the knowledge source's table on screen, //
      // and may not save an analysis: no knowledge search, no save tool   //
      ///////////////////////////////////////////////////////////////////////
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.ANALYST, config));
      try
      {
         scenarios.put("everythingAsAnotherPerson", describe(config.getRuntime().getContextBuilder().tools()));
      }
      finally
      {
         QContext.clear();
      }

      ///////////////////////////////////////////////////////////////////////
      // a host with none of the optional metadata, as a person who may    //
      // change nothing                                                    //
      ///////////////////////////////////////////////////////////////////////
      AssistantQBitConfig plainConfig = new AssistantQBitConfig().withProviderName(ScriptedModelProvider.DEFAULT_NAME).withModelProvider(new ScriptedModelProvider());
      QInstance           plain       = AssistantTestFixture.build(plainConfig);
      QContext.init(plain, AssistantTestFixture.ownerSession(AssistantTestFixture.EDITOR, plainConfig));
      try
      {
         scenarios.put("plainHost", describe(plainConfig.getRuntime().getContextBuilder().tools()));
      }
      finally
      {
         QContext.clear();
         plainConfig.getRuntime().close();
      }
      return (scenarios);
   }



   /*******************************************************************************
    ** One scenario's definitions, in the order offered.
    *******************************************************************************/
   private static List<Map<String, Object>> describe(List<ModelToolDefinition> definitions)
   {
      List<Map<String, Object>> rs = new ArrayList<>();
      for(ModelToolDefinition definition : definitions)
      {
         Map<String, Object> one = new LinkedHashMap<>();
         one.put("name", definition.getName());
         one.put("description", definition.getDescription());
         one.put("strict", definition.getStrict());
         one.put("inputSchema", definition.getInputSchema());
         rs.add(one);
      }
      return (rs);
   }



   /*******************************************************************************
    ** The tool names of one scenario, in the order offered.
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private static List<String> names(Map<String, Object> scenarios, String scenario)
   {
      return (((List<Map<String, Object>>) scenarios.get(scenario)).stream().map(d -> String.valueOf(d.get("name"))).toList());
   }



   /*******************************************************************************
    ** One line per offered tool (its definition as JSON with every object's
    ** keys sorted), under a line naming the scenario: two equal tool sets always
    ** give the same text, and a difference names the tool.
    *******************************************************************************/
   private static String canonical(Map<String, Object> scenarios) throws Exception
   {
      ObjectMapper  mapper = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
      StringBuilder text   = new StringBuilder();
      for(Map.Entry<String, Object> scenario : scenarios.entrySet())
      {
         text.append("# ").append(scenario.getKey()).append('\n');
         for(Object definition : (List<?>) scenario.getValue())
         {
            text.append(mapper.writeValueAsString(definition)).append('\n');
         }
      }
      return (text.toString());
   }

}
