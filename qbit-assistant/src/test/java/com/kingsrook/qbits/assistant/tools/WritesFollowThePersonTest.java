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

package com.kingsrook.qbits.assistant.tools;


import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kingsrook.qbits.assistant.RuntimeInternals;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.access.DataAccessService;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.uiapi.UiApiCall;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.tables.InsertAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.security.QSecurityKeyType;
import com.kingsrook.qqq.backend.core.model.metadata.security.RecordSecurityLock;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ADMIN;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.AUTHOR;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** The assistant may propose any change the signed-in person may make
 ** themselves, by default, with no settings row: the write tools follow the
 ** person's own permissions. An administrator's row can only narrow that (to
 ** read-only, or to not at all); it never widens past the person's permission,
 ** past a pin in code, or into the assistant's own tables. Every change is
 ** still only proposed and runs, once confirmed, as the person.
 **
 ** The fixture's author may create, edit and delete blog posts, pages and
 ** media; its editor may only read them.
 *******************************************************************************/
class WritesFollowThePersonTest extends BaseAssistantTest
{
   private static final List<String> READ_TOOLS = List.of("count_records", "describe_table", "get_record", "list_tables", "navigate", "present_results", "query_records", "render_widget",
      "search_help", "search_records");

   ///////////////////////////////////////////////////////////////////////////
   // a person who may change a table may also run that table's bulk edit   //
   // and bulk delete, so with the write tools they are offered the process  //
   // tools (and a person who may change nothing is offered neither)         //
   ///////////////////////////////////////////////////////////////////////////
   private static final List<String> WITH_WRITES = List.of("count_records", "create_record", "delete_record", "describe_process", "describe_table", "get_record", "get_run_status",
      "list_processes", "list_tables", "navigate", "present_results", "query_records", "render_widget", "run_process", "search_help", "search_records", "update_record");



   /*******************************************************************************
    ** A table whose records belong to a tenant: a person sees and changes only
    ** the records of a tenant they hold the key of.
    *******************************************************************************/
   @Override
   protected AssistantTestFixture.InstanceCustomizer instanceCustomizer()
   {
      return (instance ->
      {
         instance.addSecurityKeyType(new QSecurityKeyType().withName("tenant"));
         instance.addTable(AssistantTestFixture.table("tenant_note", "Tenant Note", "title")
            .withField(new QFieldMetaData("title", QFieldType.STRING).withLabel("Title"))
            .withField(new QFieldMetaData("tenantId", QFieldType.INTEGER).withLabel("Tenant"))
            .withRecordSecurityLock(new RecordSecurityLock().withSecurityKeyType("tenant").withFieldName("tenantId")));
      });
   }



   /*******************************************************************************
    ** A confirmed update that would move a record into a record-security key
    ** the person does not hold is refused when it is confirmed, by the
    ** application, with the answer its screen gives; nothing changes. (The
    ** person may read and edit the record as it is, so the change can be
    ** proposed: the application decides when it runs.)
    *******************************************************************************/
   @Test
   void anUpdateIntoARecordSecurityKeyThePersonLacksIsRefusedAtConfirmAndNothingChanges() throws Exception
   {
      for(String permission : List.of("read", "insert", "edit", "delete"))
      {
         AssistantTestFixture.grant(AUTHOR, "tenant_note." + permission);
      }
      AssistantTestFixture.giveKey(AUTHOR, "tenant", 1);
      QContext.init(qInstance, AssistantTestFixture.sessionFor(AUTHOR));
      new InsertAction().execute(new InsertInput("tenant_note").withRecords(new ArrayList<>(List.of(new QRecord().withValue("title", "Ours").withValue("tenantId", 1)))));
      QContext.clear();

      provider.thenToolUse(UiApiToolbox.UPDATE_RECORD, input("table", "tenant_note", "id", "1", "values", Map.of("tenantId", 2))).thenText("Please confirm.");
      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Move note 1 to tenant 2");
      AssistantToolCall proposed = outcome.toolCalls().get(0);
      assertThat(proposed.getPendingActionId()).as("the person may read and edit the record as it is, so the change is proposed").isNotNull();

      Map<String, Object> confirmed = api(AUTHOR).confirmAction(proposed.getPendingActionId());
      UiApiResult onScreen = RuntimeInternals.gateway(config.getRuntime()).invoke(new UiApiCall("PATCH", "/table/{tableName}/{primaryKey}").withPathParam("tableName", "tenant_note")
         .withPathParam("primaryKey", "1").withJsonBody(Map.of("tenantId", 2)).withSessionUUID(AUTHOR));
      assertThat(onScreen.isSuccess()).as("the screen refuses the same change").isFalse();
      assertThat(onScreen.errorMessage()).isNotBlank();
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("httpStatus", onScreen.status());
      assertThat(String.valueOf(confirmed.get("outcome"))).isNotEqualTo("OK");
      assertThat(String.valueOf(confirmed.get("message"))).as("the application's own message").contains(onScreen.errorMessage());

      UiApiResult record = RuntimeInternals.gateway(config.getRuntime()).invoke(new UiApiCall("GET", "/table/{tableName}/{primaryKey}").withPathParam("tableName", "tenant_note")
         .withPathParam("primaryKey", "1").withSessionUUID(AUTHOR));
      assertThat(record.isSuccess()).as("the person still sees the record: it did not move").isTrue();
      assertThat(String.valueOf(UiApiToolbox.asMap(UiApiToolbox.asMap(UiApiToolbox.asMap(record.json()).get("record")).get("values")).get("tenantId"))).isEqualTo("1");
   }



   /*******************************************************************************
    ** The tool lists, on a host with no settings row at all: a person who may
    ** change a table is offered the three write tools, a person who may change
    ** nothing is offered exactly what they were before. The panel's "writes"
    ** feature says the same for each of them.
    *******************************************************************************/
   @Test
   void theWriteToolsAreOfferedToAPersonWhoMayChangeATableAndToNobodyElse() throws Exception
   {
      assertThat(rows()).as("no settings row").isEmpty();
      assertThat(offered(AUTHOR)).containsExactlyElementsOf(WITH_WRITES);
      assertThat(offered(EDITOR)).containsExactlyElementsOf(READ_TOOLS);
      assertThat(offered(ADMIN)).containsExactlyElementsOf(WITH_WRITES);

      assertThat(writesFeature(AUTHOR)).isTrue();
      assertThat(writesFeature(EDITOR)).isFalse();
      assertThat(config.getRuntime().getToolCalls().offers(ToolCalls.call(config, AUTHOR, "x", Map.of()).person(), UiApiToolbox.UPDATE_RECORD)).isTrue();
      assertThat(config.getRuntime().getToolCalls().offers(ToolCalls.call(config, EDITOR, "x", Map.of()).person(), UiApiToolbox.UPDATE_RECORD)).isFalse();
   }



   /*******************************************************************************
    ** With no settings row, a person who may edit a table proposes a change in
    ** a turn, confirms it, and it is made as them.
    *******************************************************************************/
   @Test
   void aPersonWhoMayEditATableChangesItThroughTheAssistantWithNoSettingsRow() throws Exception
   {
      provider.thenToolUse(UiApiToolbox.UPDATE_RECORD, input("table", "page", "id", "12", "values", Map.of("title", "About us"))).thenText("Please confirm.");
      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Rename page 12 to About us");

      assertThat(provider.getRequests().get(0).getTools()).extracting(ModelToolDefinition::getName).contains(UiApiToolbox.CREATE_RECORD, UiApiToolbox.UPDATE_RECORD, UiApiToolbox.DELETE_RECORD);
      AssistantToolCall proposed = outcome.toolCalls().get(0);
      assertThat(proposed.getOutcome()).isEqualTo("OK");
      assertThat(proposed.getPendingActionId()).isNotNull();
      assertThat(title("page", "12")).as("nothing changes before the person confirms").isEqualTo("About");

      Map<String, Object> confirmed = api(AUTHOR).confirmAction(proposed.getPendingActionId());
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED).containsEntry("outcome", "OK");
      assertThat(title("page", "12")).isEqualTo("About us");
      assertThat(rows()).as("still no settings row").isEmpty();
   }



   /*******************************************************************************
    ** A person who may change nothing is not offered a write tool, and a call
    ** to one (a model that asks anyway, or a caller with no chat) is refused
    ** before anything runs: no proposal, no request.
    *******************************************************************************/
   @Test
   void aPersonWhoMayChangeNothingIsNotOfferedTheWriteToolsAndIsRefusedIfTheyTry() throws Exception
   {
      provider.thenToolUse(UiApiToolbox.UPDATE_RECORD, input("table", "page", "id", "12", "values", Map.of("title", "Mine now"))).thenText("I cannot change it.");
      UiApiTestServer.SCHEDULED_REQUESTS.clear();
      TurnRunner.Outcome outcome = runner.run(EDITOR, "Rename page 12");

      assertThat(provider.getRequests().get(0).getTools()).extracting(ModelToolDefinition::getName).doesNotContain(UiApiToolbox.CREATE_RECORD, UiApiToolbox.UPDATE_RECORD, UiApiToolbox.DELETE_RECORD);
      AssistantToolCall refused = outcome.toolCalls().get(0);
      assertThat(refused.getOutcome()).isEqualTo("INVALID_INPUT");
      assertThat(refused.getResultSummary()).isEqualTo("Unknown tool");
      assertThat(refused.getPendingActionId()).isNull();
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("no request for the record").noneMatch(request -> request.get("path").contains("/table/page"));

      for(String tool : UiApiToolbox.WRITE_TOOLS)
      {
         ToolCallOutcome direct = config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, EDITOR, tool, input("table", "page", "id", "12", "values", Map.of("title", "Mine now"))), null, false);
         assertThat(direct.result().getOutcome()).as(tool).isEqualTo(AiToolOutcome.INVALID_INPUT);
         assertThat(direct.result().getModelContent()).as(tool).startsWith("Unknown tool");
      }
      assertThat(pendingActions(EDITOR)).isEmpty();
      assertThat(title("page", "12")).isEqualTo("About");
   }



   /*******************************************************************************
    ** A person who may change some tables and not another gets no card for
    ** that one: list_tables says beforehand what they may do where, and a
    ** change the application will certainly refuse is not proposed; they are
    ** told so. A change that was proposed while they held the permission and
    ** is confirmed after they lost it is refused with the answer the screen
    ** gives them: the confirmed change is the person's own request, and what
    ** the operation answers is what they are told.
    *******************************************************************************/
   @Test
   void aChangeThePersonMayNotMakeIsRefusedWithTheOperationsOwnAnswer() throws Exception
   {
      AssistantTestFixture.revoke(AUTHOR, "media.insert");
      AssistantTestFixture.revoke(AUTHOR, "media.edit");
      AssistantTestFixture.revoke(AUTHOR, "media.delete");

      provider.thenToolUse(UiApiToolbox.LIST_TABLES, Map.of()).thenToolUse(UiApiToolbox.CREATE_RECORD, input("table", "media", "values", Map.of("fileName", "new.png"))).thenText("Please confirm.");
      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Add a media file");

      Map<String, Map<String, Object>> tables = tables(outcome.toolCalls().get(0));
      assertThat(tables.get("media")).containsEntry("canInsert", false).containsEntry("canEdit", false).containsEntry("canDelete", false);
      assertThat(tables.get("page")).containsEntry("canInsert", true).containsEntry("canEdit", true).containsEntry("canDelete", true);

      AssistantToolCall refused = outcome.toolCalls().get(1);
      assertThat(refused.getPendingActionId()).as("no card for a change that will certainly be refused").isNull();
      assertThat(refused.getOutcome()).isEqualTo("DENIED");
      assertThat(refused.getPermissionCheck()).isEqualTo("uiApi:GET /metaData/table/{tableName}:insertPermission");
      assertThat(refused.getResultJson()).contains("does not have permission to create Media records").contains("there is no card");

      ToolCallOutcome card = config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, AUTHOR, UiApiToolbox.CREATE_RECORD,
         input("table", "page", "values", Map.of("title", "Proposed while permitted"))), null, false);
      assertThat(card.extras().getPendingActionId()).as("a change they may make gets its card").isNotNull();
      AssistantTestFixture.revoke(AUTHOR, "page.insert");
      Map<String, Object> confirmed = api(AUTHOR).confirmAction(card.extras().getPendingActionId());

      UiApiResult onScreen = RuntimeInternals.gateway(config.getRuntime()).invoke(new UiApiCall("POST", "/table/{tableName}").withPathParam("tableName", "page").withJsonBody(Map.of("title", "On screen"))
         .withSessionUUID(AUTHOR));
      assertThat(onScreen.status()).isEqualTo(403);
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("outcome", "DENIED").containsEntry("httpStatus", 403);
      assertThat(String.valueOf(confirmed.get("message"))).as("the operation's own message").contains("HTTP 403").contains(onScreen.errorMessage());
      assertThat(count("media")).as("nothing was created").isEqualTo(101);
   }



   /*******************************************************************************
    ** An administrator's row narrows: READ makes a table read-only for the
    ** assistant (the person may still change it on screen), NONE hides it.
    ** With every table the person could change narrowed, no write tool is
    ** offered at all.
    *******************************************************************************/
   @Test
   void anAdministratorsRowNarrowsToReadOnlyAndToNotAtAll() throws Exception
   {
      setAccess("page", DataAccessMode.READ);
      setAccess("media", DataAccessMode.NONE);

      provider.thenToolUse(UiApiToolbox.LIST_TABLES, Map.of())
         .thenToolUse(UiApiToolbox.UPDATE_RECORD, input("table", "page", "id", "12", "values", Map.of("title", "About us")))
         .thenToolUse(UiApiToolbox.GET_RECORD, input("table", "media", "id", "1"))
         .thenToolUse(UiApiToolbox.CREATE_RECORD, input("table", "media", "values", Map.of("fileName", "new.png")))
         .thenToolUse(UiApiToolbox.UPDATE_RECORD, input("table", "blog_post", "id", "1", "values", Map.of("status", "DRAFT")))
         .thenText("Done what I may.");
      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Change a few things");

      Map<String, Map<String, Object>> tables = tables(outcome.toolCalls().get(0));
      assertThat(tables).doesNotContainKey("media");
      assertThat(tables.get("page")).containsEntry("canInsert", false).containsEntry("canEdit", false).containsEntry("canDelete", false);
      assertThat(tables.get("blog_post")).containsEntry("canEdit", true);

      AssistantToolCall readOnly = outcome.toolCalls().get(1);
      assertThat(readOnly.getOutcome()).isEqualTo("DENIED");
      assertThat(readOnly.getPermissionCheck()).isEqualTo("dataAccess:READ");
      assertThat(readOnly.getResultJson()).contains("may only read").contains(DataAccessService.SOURCE_SETTING);
      assertThat(readOnly.getPendingActionId()).isNull();

      assertThat(outcome.toolCalls().get(2).getPermissionCheck()).isEqualTo("dataAccess:NONE");
      assertThat(outcome.toolCalls().get(3).getOutcome()).isEqualTo("DENIED");
      assertThat(outcome.toolCalls().get(3).getPermissionCheck()).isEqualTo("dataAccess:NONE");
      assertThat(outcome.toolCalls().get(4).getPendingActionId()).as("a table with no row still follows the person").isNotNull();

      setAccess("blog_post", DataAccessMode.READ);
      assertThat(offered(AUTHOR)).containsExactlyElementsOf(READ_TOOLS);
      assertThat(writesFeature(AUTHOR)).isFalse();
   }



   /*******************************************************************************
    ** A proposal made while a table followed the person is not run once an
    ** administrator has narrowed the table: the row is read again at the
    ** confirmation.
    *******************************************************************************/
   @Test
   void aRowAddedAfterTheProposalStopsTheConfirmation() throws Exception
   {
      provider.thenToolUse(UiApiToolbox.UPDATE_RECORD, input("table", "page", "id", "12", "values", Map.of("title", "About us"))).thenText("Please confirm.");
      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Rename page 12");
      setAccess("page", DataAccessMode.READ);

      Map<String, Object> confirmed = api(AUTHOR).confirmAction(outcome.toolCalls().get(0).getPendingActionId());
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("outcome", "DENIED");
      assertThat(String.valueOf(confirmed.get("message"))).contains(DataAccessService.SOURCE_SETTING);
      assertThat(title("page", "12")).isEqualTo("About");
   }



   /*******************************************************************************
    ** A row cannot widen. READ_WRITE rows give a person who may only read
    ** nothing; a READ_WRITE row does not lift a pin in code; and one on a table
    ** of the assistant itself opens nothing, for an administrator either.
    *******************************************************************************/
   @Test
   void aRowCannotWidenPastThePersonACodePinOrTheAssistantsOwnTables() throws Exception
   {
      for(String table : List.of("blog_post", "page", "media"))
      {
         setAccess(table, DataAccessMode.READ_WRITE);
      }
      assertThat(offered(EDITOR)).as("the person's own permission is the boundary").containsExactlyElementsOf(READ_TOOLS);
      assertThat(writesFeature(EDITOR)).isFalse();

      config.withTableAccess("page", DataAccessMode.READ);
      setAccess("assistant_budget", DataAccessMode.READ_WRITE);
      setAccess("assistant_policy", DataAccessMode.READ_WRITE);
      provider.thenToolUse(UiApiToolbox.UPDATE_RECORD, input("table", "page", "id", "12", "values", Map.of("title", "About us")))
         .thenToolUse(UiApiToolbox.CREATE_RECORD, input("table", "assistant_budget", "values", Map.of("name", "Unlimited", "limitValue", 1000000)))
         .thenToolUse(UiApiToolbox.UPDATE_RECORD, input("table", "assistant_policy", "id", "1", "values", Map.of("killSwitch", false)))
         .thenToolUse(UiApiToolbox.LIST_TABLES, Map.of())
         .thenText("I cannot.");
      TurnRunner.Outcome outcome = runner.run(ADMIN, "Change the page, and raise my own budget");

      AssistantToolCall pinned = outcome.toolCalls().get(0);
      assertThat(pinned.getOutcome()).isEqualTo("DENIED");
      assertThat(pinned.getPermissionCheck()).isEqualTo("dataAccess:READ");
      assertThat(pinned.getResultJson()).contains(DataAccessService.SOURCE_PIN + DataAccessService.CANNOT_RAISE);
      for(int i : List.of(1, 2))
      {
         assertThat(outcome.toolCalls().get(i).getOutcome()).isEqualTo("DENIED");
         assertThat(outcome.toolCalls().get(i).getPermissionCheck()).isEqualTo("dataAccess:NONE");
         assertThat(outcome.toolCalls().get(i).getPendingActionId()).isNull();
      }
      assertThat(tables(outcome.toolCalls().get(3)).keySet()).as("the assistant's own tables are not listed, for an administrator either").noneMatch(name -> name.startsWith("assistant_"));
      assertThat(pendingActions(ADMIN)).isEmpty();
   }



   /*******************************************************************************
    ** A host that keeps the assistant read-only declares it in code, and opens
    ** single tables in code too: a row cannot.
    *******************************************************************************/
   @Test
   void aHostKeepsTheAssistantReadOnlyInCodeAndOpensTablesInCode() throws Exception
   {
      config.setDefaultTableAccess(DataAccessMode.READ);
      setAccess("media", DataAccessMode.READ_WRITE);
      assertThat(offered(AUTHOR)).as("read-only by code; the row cannot raise it").containsExactlyElementsOf(READ_TOOLS);

      config.withTableAccess("page", DataAccessMode.READ_WRITE);
      assertThat(offered(AUTHOR)).containsExactlyElementsOf(WITH_WRITES);
      provider.thenToolUse(UiApiToolbox.UPDATE_RECORD, input("table", "page", "id", "12", "values", Map.of("title", "About us")))
         .thenToolUse(UiApiToolbox.UPDATE_RECORD, input("table", "media", "id", "1", "values", Map.of("width", 640)))
         .thenText("Please confirm.");
      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Change both");
      assertThat(outcome.toolCalls().get(0).getPendingActionId()).isNotNull();
      assertThat(outcome.toolCalls().get(1).getPermissionCheck()).isEqualTo("dataAccess:READ");
      assertThat(outcome.toolCalls().get(1).getResultJson()).contains(DataAccessService.SOURCE_DEFAULT + DataAccessService.CANNOT_RAISE);
   }



   /*******************************************************************************
    ** The names of the tools a person is offered, in the order offered.
    *******************************************************************************/
   private List<String> offered(String person)
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(person, config));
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
    ** What GET /config tells the panel about writes for a person.
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private boolean writesFeature(String person) throws Exception
   {
      return ((Boolean) ((Map<String, Object>) api(person).config().get("features")).get("writes"));
   }



   /*******************************************************************************
    ** The assistant API for a person, as a request of theirs.
    *******************************************************************************/
   private AssistantApi api(String person)
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(person));
      return (new AssistantApi(config.getRuntime(), QContext.getQSession()));
   }



   /*******************************************************************************
    ** The tables of a list_tables result, by name.
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private static Map<String, Map<String, Object>> tables(AssistantToolCall listTables) throws Exception
   {
      String json = listTables.getResultJson();
      Map<String, Object> data = new ObjectMapper().readValue(json.substring(json.indexOf('{'), json.lastIndexOf('}') + 1), Map.class);
      Map<String, Map<String, Object>> byName = new java.util.LinkedHashMap<>();
      for(Map<String, Object> table : (List<Map<String, Object>>) data.get("tables"))
      {
         byName.put(String.valueOf(table.get("name")), table);
      }
      return (byName);
   }



   /*******************************************************************************
    ** A record's title as the seeding session reads it.
    *******************************************************************************/
   private String title(String table, String id) throws Exception
   {
      UiApiResult record = RuntimeInternals.gateway(config.getRuntime()).invoke(new UiApiCall("GET", "/table/{tableName}/{primaryKey}").withPathParam("tableName", table).withPathParam("primaryKey", id)
         .withSessionUUID(ADMIN));
      return (String.valueOf(UiApiToolbox.asMap(UiApiToolbox.asMap(UiApiToolbox.asMap(record.json()).get("record")).get("values")).get("title")));
   }



   /*******************************************************************************
    ** How many records a table has.
    *******************************************************************************/
   private int count(String table) throws Exception
   {
      UiApiResult counted = RuntimeInternals.gateway(config.getRuntime()).invoke(new UiApiCall("POST", "/table/{tableName}/count").withPathParam("tableName", table)
         .withJsonBody(Map.of("filter", Map.of("criteria", List.of(), "booleanOperator", "AND"))).withSessionUUID(ADMIN));
      return (((Number) UiApiToolbox.asMap(counted.json()).get("count")).intValue());
   }



   /*******************************************************************************
    ** The administrator's data access rows.
    *******************************************************************************/
   private List<AssistantDataAccess> rows() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));
      try
      {
         return (config.getRuntime().getStore().query(AssistantDataAccess.TABLE_NAME, new QQueryFilter(), AssistantDataAccess.class));
      }
      finally
      {
         QContext.clear();
      }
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



   /*******************************************************************************
    ** The administrator's data access row for a table.
    *******************************************************************************/
   private void setAccess(String tableName, DataAccessMode mode) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(ADMIN));
      try
      {
         config.getRuntime().getStore().insert(new AssistantDataAccess().withObjectType(AssistantDataAccess.TYPE_TABLE).withObjectName(tableName).withMode(mode.name()));
         config.getRuntime().getDataAccessService().invalidate();
      }
      finally
      {
         QContext.clear();
      }
   }

}
