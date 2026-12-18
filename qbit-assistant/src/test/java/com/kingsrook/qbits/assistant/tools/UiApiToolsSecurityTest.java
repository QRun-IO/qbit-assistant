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


import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.kingsrook.qbits.assistant.RuntimeInternals;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.engine.PolicyService;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.uiapi.UiApiCall;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.actions.ai.AiExposure;
import com.kingsrook.qqq.backend.core.actions.ai.AiFieldMetaData;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.audits.AuditsMetaDataProvider;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.ClientChannelsMetaData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** The owner's rule (2026-10-13): the assistant goes through the same API the
 ** UI does, so it is held to the same security boundaries. For each case the
 ** UI's own request (a direct /qqq/v1 call with the user's session cookie) and
 ** the assistant's tool call are made side by side: the status and the error
 ** message must be identical, and the assistant may only ever be narrower
 ** (data access NONE / READ).
 *******************************************************************************/
class UiApiToolsSecurityTest extends BaseAssistantTest
{
   private static final String OWNER = "author-owner";

   /*******************************************************************************
    ** Flat v1 metadata is described without exposing hidden or NONE fields.
    *******************************************************************************/
   @Test
   void describeReadsFlatMetadataAndKeepsExposureFiltering() throws Exception
   {
      qInstance.getTable("blog_post").getField("metaDescription")
         .withSupplementalMetaData(new AiFieldMetaData().withExposure(AiExposure.NONE));
      HttpResponse<String> response = ui("GET", "/metaData/table/blog_post", AssistantTestFixture.EDITOR, null);
      assertThat(response.statusCode()).isEqualTo(200);
      Map<String, Object> metadata = new UiApiResult(response.statusCode(), response.body()).json();
      assertThat(metadata).containsKeys("name", "fields").doesNotContainKey("table");
      UiApiToolbox.Outcome outcome = tool(AssistantTestFixture.EDITOR, null, UiApiToolbox.DESCRIBE_TABLE, input("table", "blog_post"));
      assertThat(outcome.getResult().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(outcome.getResult().getModelContent()).contains("\"name\":\"title\"", "\"type\":\"STRING\"")
         .doesNotContain("metaDescription", "internalNotes", "apiSecret");
   }



   /*******************************************************************************
    ** The default channel wall hides history, even when the user can read audits.
    *******************************************************************************/
   @Test
   void historyHiddenByDefault() throws Exception
   {
      assertThat(config.getRecordHistory()).isFalse();
      UiApiTestServer.serve(qInstance, config);
      for(String table : List.of("auditTable", "audit", "auditDetail"))
      {
         UiApiResult result = RuntimeInternals.gateway(config.getRuntime()).invoke(new UiApiCall("POST", "/table/{tableName}/query")
            .withPathParam("tableName", table).withJsonBody(Map.of()).withSessionUUID(AssistantTestFixture.EDITOR));
         assertThat(result.status()).isEqualTo(403);
      }
      assertThat(Toolboxes.data(config.getRuntime()).definitions()).extracting(definition -> definition.getName()).doesNotContain(UiApiToolbox.RECORD_HISTORY);
      assertThat(tool(AssistantTestFixture.EDITOR, null, UiApiToolbox.RECORD_HISTORY, input("table", "page", "id", "12")).getHttpStatus()).isEqualTo(403);
   }



   /*******************************************************************************
    ** A host opt-in offers history and reads it through the real UI API.
    *******************************************************************************/
   @Test
   void historyOfferedAndReadableAfterHostOptIn() throws Exception
   {
      config.getRuntime().close();
      qInstance = AssistantTestFixture.build(config.withRecordHistory(true));
      assertThat(Toolboxes.data(config.getRuntime()).definitions()).extracting(definition -> definition.getName()).contains(UiApiToolbox.RECORD_HISTORY);
      UiApiToolbox.Outcome outcome = tool(AssistantTestFixture.EDITOR, null, UiApiToolbox.RECORD_HISTORY, input("table", "page", "id", "12", "since", "THIS_WEEK"));
      assertThat(outcome.getResult().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(outcome.getHttpStatus()).isEqualTo(200);
      assertThat(outcome.getResult().getModelContent()).contains("title", "metaDescription", "/app/page/12");
   }



   /*******************************************************************************
    ** Each audit table's explicit or inherited channel denial still hides history.
    *******************************************************************************/
   @ParameterizedTest
   @ValueSource(strings = { AuditsMetaDataProvider.TABLE_NAME_AUDIT_TABLE, AuditsMetaDataProvider.TABLE_NAME_AUDIT, AuditsMetaDataProvider.TABLE_NAME_AUDIT_DETAIL })
   void historyRespectsEachAuditTableDenial(String name) throws Exception
   {
      config.getRuntime().close();
      qInstance = AssistantTestFixture.build(config.withRecordHistory(true));
      ClientChannelsMetaData channels = ClientChannelsMetaData.ofOrWithNew(qInstance);
      channels.withDeniedObject("assistant", name);
      assertThat(Toolboxes.data(config.getRuntime()).definitions()).extracting(definition -> definition.getName()).doesNotContain(UiApiToolbox.RECORD_HISTORY);
      channels.getDeniedObjects().get("assistant").remove(name);
      qInstance.getTable(name).getPermissionRules().withDeniedClients(Set.of("assistant"));
      assertThat(Toolboxes.data(config.getRuntime()).definitions()).extracting(definition -> definition.getName()).doesNotContain(UiApiToolbox.RECORD_HISTORY);
      qInstance.setDefaultPermissionRules(qInstance.getTable(name).getPermissionRules());
      qInstance.getTable(name).setPermissionRules(null);
      assertThat(Toolboxes.data(config.getRuntime()).definitions()).extracting(definition -> definition.getName()).doesNotContain(UiApiToolbox.RECORD_HISTORY);
   }



   private final HttpClient client = HttpClient.newHttpClient();



   /*******************************************************************************
    **
    *******************************************************************************/
   @AfterEach
   void clear()
   {
      QContext.clear();
   }



   /*******************************************************************************
    ** The UI's request: METHOD /qqq/v1{path} as the user's browser sends it.
    *******************************************************************************/
   private HttpResponse<String> ui(String method, String path, String user, String body) throws Exception
   {
      String              base    = UiApiTestServer.serve(qInstance, config);
      HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + "/qqq/v1" + path)).header("Cookie", "sessionId=" + user).timeout(Duration.ofSeconds(30));
      if(body != null)
      {
         builder.header("Content-Type", "application/json");
      }
      builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
      return (client.send(builder.build(), HttpResponse.BodyHandlers.ofString()));
   }



   /*******************************************************************************
    ** The assistant's tool call, as the turn engine makes it.
    *******************************************************************************/
   private UiApiToolbox.Outcome tool(String user, PolicyService.ToolPolicy policy, String toolName, Map<String, Object> in)
   {
      UiApiTestServer.serve(qInstance, config);
      QContext.init(qInstance, AssistantTestFixture.ownerSession(user, config));
      try
      {
         return (Toolboxes.execute(config.getRuntime(), Toolboxes.context(user, null, RuntimeInternals.gateway(config.getRuntime()), policy == null ? PolicyService.ToolPolicy.defaults() : policy,
            write -> config.getRuntime().getStore().insert(new AssistantPendingAction().withUserId(user).withToolName(write.toolName()).withTableName(write.tableName())
               .withRecordId(write.recordId()).withUiApiOperation(write.operation()).withParamsJson(com.kingsrook.qqq.backend.core.utils.JsonUtils.toJson(write.values()))
               .withSummary(write.summary()).withStatus(AssistantPendingAction.STATUS_PENDING).withActionKind(write.kind()).withRecordVersion(write.recordVersion())
               .withExpiresAt(java.time.Instant.now().plusSeconds(600))).getId()), "call-1", toolName, in));
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private void setAccess(String tableName, DataAccessMode mode) throws QException
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(AssistantTestFixture.ADMIN));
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



   /*******************************************************************************
    ** A write the way it always runs now: the tool call only proposes it (no
    ** request is made), and the person's confirmation runs it through the UI
    ** API with their own session. The answer is the confirm route's: the
    ** action's status, the HTTP status of the write, the outcome and message.
    *******************************************************************************/
   private Map<String, Object> proposedThenConfirmed(String user, String toolName, Map<String, Object> in) throws Exception
   {
      UiApiToolbox.Outcome proposed = tool(user, null, toolName, in);
      if(proposed.getResult().getOutcome() != AiToolOutcome.OK && !"GET /table/{tableName}/{primaryKey}".equals(proposed.getOperation()))
      {
         ///////////////////////////////////////////////////////////////////////
         // no card for what cannot happen: the application told the person's //
         // own screens that they may not make this kind of change to the     //
         // table (or may not see the table at all), so nothing is proposed   //
         ///////////////////////////////////////////////////////////////////////
         assertThat(proposed.getPendingActionId()).as("a refused proposal makes no card").isNull();
         assertThat(proposed.getOperation()).as("refused by what the application says of the table to this person").isEqualTo("GET " + TablePermissions.PATH);
         Map<String, Object> refused = new LinkedHashMap<>();
         refused.put("beforeACard", true);
         refused.put("httpStatus", proposed.getHttpStatus());
         refused.put("outcome", proposed.getResult().getOutcome().name());
         refused.put("message", proposed.getResult().getModelContent());
         return (refused);
      }
      if(!UiApiToolbox.CREATE_RECORD.equals(toolName) && proposed.getResult().getOutcome() != AiToolOutcome.OK)
      {
         ///////////////////////////////////////////////////////////////////////
         // an update or a delete is proposed for the record as the person   //
         // can read it: one they cannot read is refused when it is proposed, //
         // with the answer of the UI API's own read, and there is no card    //
         ///////////////////////////////////////////////////////////////////////
         assertThat(proposed.getPendingActionId()).as("a refused proposal makes no card").isNull();
         assertThat(proposed.getOperation()).as("refused by the read of the record").isEqualTo("GET /table/{tableName}/{primaryKey}");
         Map<String, Object> refused = new LinkedHashMap<>();
         refused.put("httpStatus", proposed.getHttpStatus());
         refused.put("outcome", proposed.getResult().getOutcome().name());
         refused.put("message", proposed.getResult().getModelContent());
         return (refused);
      }
      assertThat(proposed.getResult().getOutcome()).as(toolName + " proposes").isEqualTo(AiToolOutcome.OK);
      assertThat(proposed.getPendingActionId()).as(toolName + " proposes").isNotNull();
      assertThat(proposed.getHttpStatus()).as("nothing runs before confirmation").isNull();

      QContext.init(qInstance, AssistantTestFixture.sessionFor(user));
      try
      {
         return (new AssistantApi(config.getRuntime(), QContext.getQSession()).confirmAction(proposed.getPendingActionId()));
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** No read permission: the UI gets 403; the assistant gets the same 403 and
    ** the same message, as a DENIED tool result.
    *******************************************************************************/
   @Test
   void testReadDeniedIsTheSameDenial() throws Exception
   {
      String               body = "{\"filter\":{\"criteria\":[],\"booleanOperator\":\"AND\"}}";
      HttpResponse<String> ui   = ui("POST", "/table/blog_post/query", AssistantTestFixture.ANALYST, body);
      assertThat(ui.statusCode()).isEqualTo(403);

      UiApiToolbox.Outcome outcome = tool(AssistantTestFixture.ANALYST, PolicyService.ToolPolicy.defaults(), UiApiToolbox.QUERY_RECORDS,
         input("table", "blog_post", "filter", filter("AND")));
      assertThat(outcome.getHttpStatus()).isEqualTo(ui.statusCode());
      assertThat(outcome.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(outcome.getOperation()).isEqualTo("POST /table/{tableName}/query");
      assertThat(outcome.getResult().getModelContent()).contains(new UiApiResult(ui.statusCode(), ui.body()).errorMessage());

      ////////////////////////////////////////////
      // get and count: the same, by status    //
      ////////////////////////////////////////////
      assertThat(tool(AssistantTestFixture.ANALYST, null, UiApiToolbox.GET_RECORD, input("table", "blog_post", "id", "1")).getHttpStatus())
         .isEqualTo(ui("GET", "/table/blog_post/1", AssistantTestFixture.ANALYST, null).statusCode());
      assertThat(tool(AssistantTestFixture.ANALYST, null, UiApiToolbox.COUNT_RECORDS, input("table", "blog_post", "filter", filter("AND"))).getHttpStatus())
         .isEqualTo(ui("POST", "/table/blog_post/count", AssistantTestFixture.ANALYST, body).statusCode());

      ////////////////////////////////////////////////////////////
      // and the table the user may read works, with no change  //
      ////////////////////////////////////////////////////////////
      UiApiToolbox.Outcome ok = tool(AssistantTestFixture.ANALYST, null, UiApiToolbox.COUNT_RECORDS, input("table", "analytics_daily_stat", "filter", filter("AND")));
      assertThat(ok.getResult().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(ok.getHttpStatus()).isEqualTo(200);
   }



   /*******************************************************************************
    ** No insert permission: even with data access READ_WRITE, a person the
    ** UI refuses is refused by the assistant. Where the application says so
    ** beforehand (what it tells that person's screens about the table), they
    ** are told so and get no card; and a write that was proposed while they
    ** had the permission and is confirmed after they lost it gets the UI's
    ** own 403, with the UI's own message.
    *******************************************************************************/
   @Test
   void testWriteDeniedIsTheSameDenial() throws Exception
   {
      setAccess("blog_post", DataAccessMode.READ_WRITE);
      HttpResponse<String> ui = ui("POST", "/table/blog_post", AssistantTestFixture.EDITOR, "{\"title\":\"From the UI\"}");
      assertThat(ui.statusCode()).isEqualTo(403);

      Map<String, Object> refused = proposedThenConfirmed(AssistantTestFixture.EDITOR, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "From the assistant")));
      assertThat(refused).as("refused before a card").containsEntry("beforeACard", true).containsEntry("outcome", AiToolOutcome.DENIED.name());
      assertThat(String.valueOf(refused.get("message"))).contains("does not have permission to create Blog Post records");
      assertThat(proposedThenConfirmed(AssistantTestFixture.EDITOR, UiApiToolbox.DELETE_RECORD, input("table", "blog_post", "id", "1"))).containsEntry("beforeACard", true)
         .containsEntry("outcome", AiToolOutcome.DENIED.name());
      assertThat(ui("DELETE", "/table/blog_post/1", AssistantTestFixture.EDITOR, null).statusCode()).as("as the UI refuses it").isEqualTo(403);

      ///////////////////////////////////////////////////////////////////////
      // the permission goes between the card and the confirmation: the    //
      // confirmed write is the person's own request, and the UI decides   //
      ///////////////////////////////////////////////////////////////////////
      String               author   = "author-denied";
      UiApiToolbox.Outcome proposed = tool(author, null, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "From the assistant")));
      assertThat(proposed.getPendingActionId()).as("the author may create posts: a card").isNotNull();
      AssistantTestFixture.revoke(author, "blog_post.insert");
      HttpResponse<String> now = ui("POST", "/table/blog_post", author, "{\"title\":\"From the UI\"}");
      assertThat(now.statusCode()).isEqualTo(403);
      QContext.init(qInstance, AssistantTestFixture.sessionFor(author));
      Map<String, Object> outcome = new AssistantApi(config.getRuntime(), QContext.getQSession()).confirmAction(proposed.getPendingActionId());
      assertThat(outcome.get("httpStatus")).isEqualTo(403);
      assertThat(outcome.get("status")).isEqualTo(AssistantPendingAction.STATUS_FAILED);
      assertThat(outcome.get("outcome")).isEqualTo(AiToolOutcome.DENIED.name());
      assertThat(String.valueOf(outcome.get("message"))).contains(new UiApiResult(now.statusCode(), now.body()).errorMessage());
   }



   /*******************************************************************************
    ** Data access only narrows: NONE hides a table the user can read; READ
    ** refuses writes the user could make; nothing raises a permission.
    *******************************************************************************/
   @Test
   void testDataAccessOnlyNarrows() throws Exception
   {
      assertThat(ui("POST", "/table/page/count", AssistantTestFixture.EDITOR, "{}").statusCode()).isEqualTo(200);
      setAccess("page", DataAccessMode.NONE);
      UiApiToolbox.Outcome hidden = tool(AssistantTestFixture.EDITOR, null, UiApiToolbox.COUNT_RECORDS, input("table", "page", "filter", filter("AND")));
      assertThat(hidden.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(hidden.getHttpStatus()).as("no request is made").isNull();

      UiApiToolbox.Outcome list = tool(AssistantTestFixture.EDITOR, null, UiApiToolbox.LIST_TABLES, Map.of());
      assertThat(list.getResult().getModelContent()).contains("\"blog_post\"").doesNotContain("\"page\"").doesNotContain("analytics_daily_stat").doesNotContain("assistant_");

      //////////////////////////////////////////////////////////////////
      // the admin may insert in the UI, but an administrator's row    //
      // keeps blog_post READ: the assistant refuses before any request //
      //////////////////////////////////////////////////////////////////
      setAccess("blog_post", DataAccessMode.READ);
      UiApiToolbox.Outcome readOnly = tool(AssistantTestFixture.ADMIN, null, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "x")));
      assertThat(readOnly.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(readOnly.getHttpStatus()).isNull();
      assertThat(readOnly.getResult().getModelContent()).contains("READ");

      ///////////////////////////////////////////////////////////////////
      // a sensitive table (AI exposure NONE) cannot be raised         //
      ///////////////////////////////////////////////////////////////////
      setAccess("assistant_policy", DataAccessMode.READ_WRITE);
      assertThat(config.getRuntime().getDataAccessService().forTable("assistant_policy").mode()).isEqualTo(DataAccessMode.NONE);
   }



   /*******************************************************************************
    ** With confirmation on (the default) a write only proposes; confirming runs
    ** it through the UI API with the confirming user's session, once, and logs
    ** the operation, status and audit link.
    *******************************************************************************/
   @Test
   void testConfirmedWriteRunsThroughTheUiApi() throws Exception
   {
      setAccess("blog_post", DataAccessMode.READ_WRITE);
      UiApiToolbox.Outcome proposed = tool(AssistantTestFixture.ADMIN, PolicyService.ToolPolicy.defaults(), UiApiToolbox.CREATE_RECORD,
         input("table", "blog_post", "values", Map.of("title", "Proposed by the assistant", "status", "DRAFT")));
      assertThat(proposed.getResult().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(proposed.getHttpStatus()).as("nothing runs before confirmation").isNull();
      assertThat(proposed.getPendingActionId()).isNotNull();
      assertThat(String.valueOf(proposed.getResult().getRender())).contains("pending_action");

      QContext.init(qInstance, AssistantTestFixture.sessionFor(AssistantTestFixture.ADMIN));
      AssistantApi api = new AssistantApi(config.getRuntime(), QContext.getQSession());
      String byTitle = "{\"filter\":{\"booleanOperator\":\"AND\",\"criteria\":[{\"fieldName\":\"title\",\"operator\":\"EQUALS\",\"values\":[\"Proposed by the assistant\"]}]}}";
      assertThat(ui("POST", "/table/blog_post/count", AssistantTestFixture.ADMIN, byTitle).body()).contains("\"count\":0");

      Map<String, Object> confirmed = api.confirmAction(proposed.getPendingActionId());
      assertThat(confirmed.get("status")).isEqualTo(AssistantPendingAction.STATUS_EXECUTED);
      assertThat(confirmed.get("outcome")).isEqualTo("OK");
      assertThat(ui("POST", "/table/blog_post/count", AssistantTestFixture.ADMIN, byTitle).body()).contains("\"count\":1");

      assertThatThrownBy(() -> api.confirmAction(proposed.getPendingActionId())).hasMessageContaining("already");

      List<AssistantToolCall> log = config.getRuntime().getStore().query(AssistantToolCall.TABLE_NAME,
         new QQueryFilter().withCriteria("pendingActionId", QCriteriaOperator.EQUALS, proposed.getPendingActionId()), AssistantToolCall.class);
      assertThat(log).hasSize(1);
      assertThat(log.get(0).getUiApiOperation()).isEqualTo("POST /table/{tableName}");
      assertThat(log.get(0).getHttpStatus()).isBetween(200, 299);
      assertThat(log.get(0).getAuditHref()).startsWith("/app/audit?filter=");
      QContext.clear();
   }



   /*******************************************************************************
    ** The user who did not propose an action cannot see or confirm it (the
    ** owner record lock), and a rejected action never runs.
    *******************************************************************************/
   @Test
   void testOnlyTheOwnerDecides() throws Exception
   {
      setAccess("blog_post", DataAccessMode.READ_WRITE);
      UiApiToolbox.Outcome proposed = tool(OWNER, PolicyService.ToolPolicy.defaults(), UiApiToolbox.UPDATE_RECORD,
         input("table", "blog_post", "id", "1", "values", Map.of("title", "Changed")));
      Integer actionId = proposed.getPendingActionId();
      assertThat(actionId).isNotNull();

      QContext.init(qInstance, AssistantTestFixture.sessionFor(AssistantTestFixture.OTHER_EDITOR));
      AssistantApi other = new AssistantApi(config.getRuntime(), QContext.getQSession());
      assertThatThrownBy(() -> other.confirmAction(actionId)).hasMessageContaining("not found");
      QContext.clear();

      QContext.init(qInstance, AssistantTestFixture.sessionFor(OWNER));
      AssistantApi owner = new AssistantApi(config.getRuntime(), QContext.getQSession());
      assertThat(owner.rejectAction(actionId).get("status")).isEqualTo(AssistantPendingAction.STATUS_REJECTED);
      assertThatThrownBy(() -> owner.confirmAction(actionId)).hasMessageContaining("already");
      QContext.clear();
   }



   /*******************************************************************************
    ** Only spec'd /qqq/v1 operations can be invoked (the assistant's own raw
    ** routes are not reachable), and never without a session.
    *******************************************************************************/
   @Test
   void testOnlySpecdOperationsWithASession()
   {
      UiApiTestServer.serve(qInstance, config);
      assertThatThrownBy(() -> RuntimeInternals.gateway(config.getRuntime()).invoke(new UiApiCall("POST", "/assistant/conversations").withSessionUUID(AssistantTestFixture.ADMIN)))
         .hasMessageContaining("Not a spec'd");
      assertThatThrownBy(() -> RuntimeInternals.gateway(config.getRuntime()).invoke(new UiApiCall("GET", "/metaData")))
         .hasMessageContaining("session");
      for(String[] operation : UiApiToolbox.OPERATIONS.values())
      {
         assertThat(RuntimeInternals.gateway(config.getRuntime()).isInvocable(operation[0], operation[1])).as(operation[0] + " " + operation[1]).isTrue();
      }
   }



   /*******************************************************************************
    ** A tool of an optional UI API extension (analyze_records: the data-analysis
    ** pivot) is neither offered nor invocable where the extension is not
    ** registered: the model never sees it, and a call is refused before any request.
    *******************************************************************************/
   @Test
   void extensionToolsNeedTheirExtension()
   {
      UiApiTestServer.serve(qInstance, config);
      assertThat(config.getRuntime().getContextBuilder().toolNames()).doesNotContainAnyElementsOf(UiApiToolbox.EXTENSION_OPERATIONS.keySet());
      assertThat(UiApiToolbox.OPERATIONS.keySet()).doesNotContainAnyElementsOf(UiApiToolbox.EXTENSION_OPERATIONS.keySet());
      for(String[] operation : UiApiToolbox.EXTENSION_OPERATIONS.values())
      {
         assertThat(RuntimeInternals.gateway(config.getRuntime()).isInvocable(operation[0], operation[1])).as(operation[0] + " " + operation[1]).isFalse();
      }
      UiApiToolbox.Outcome outcome = tool(AssistantTestFixture.ADMIN, null, AnalysisTools.ANALYZE_RECORDS, input("table", "blog_post", "groupBy", List.of(Map.of("field", "status")), "filter", filter("AND")));
      assertThat(outcome.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(outcome.getHttpStatus()).as("no request is made").isNull();
      assertThat(outcome.getResult().getModelContent()).contains("not a spec'd UI API operation");
   }



   /*******************************************************************************
    ** The policy narrows the tools, and caps rows.
    *******************************************************************************/
   @Test
   void testPolicy()
   {
      PolicyService.ToolPolicy onlyCount = new PolicyService.ToolPolicy(Set.of(UiApiToolbox.COUNT_RECORDS), 2, true);
      assertThat(tool(AssistantTestFixture.EDITOR, onlyCount, UiApiToolbox.QUERY_RECORDS, input("table", "blog_post", "filter", filter("AND"))).getResult().getOutcome())
         .isEqualTo(AiToolOutcome.DENIED);

      PolicyService.ToolPolicy twoRows = new PolicyService.ToolPolicy(Set.of(), 2, true);
      UiApiToolbox.Outcome     capped  = tool(AssistantTestFixture.EDITOR, twoRows, UiApiToolbox.QUERY_RECORDS, input("table", "blog_post", "filter", filter("AND"), "limit", 50));
      assertThat(capped.getResult().getRowCount()).isEqualTo(2);
      assertThat(capped.getResult().getModelContent()).contains("\"hasMore\":true").doesNotContain(AssistantTestFixture.HIDDEN_SENTINEL).doesNotContain(AssistantTestFixture.PASSWORD_SENTINEL);
   }



   /*******************************************************************************
    ** The owner's matrix: a user without permission on a table gets the
    ** identical denial (status and message) from the UI API and through the
    ** assistant, for query, get, insert, update and delete. The table is
    ** READ_WRITE, so nothing on the assistant's side stops a read first, and a
    ** write is proposed and then confirmed (a write never runs without that):
    ** the UI API decides. Processes: the assistant has no process tool, so it
    ** can run none (the matrix row asserts that); its own processes are NONE
    ** whatever is declared, and an application's follow the code default.
    *******************************************************************************/
   @Test
   void testDenialMatrix() throws Exception
   {
      setAccess("blog_post", DataAccessMode.READ_WRITE);
      String user   = AssistantTestFixture.ANALYST;
      String filter = "{\"filter\":{\"criteria\":[],\"booleanOperator\":\"AND\"}}";

      Object[][] matrix = {
         {"query", ui("POST", "/table/blog_post/query", user, filter), UiApiToolbox.QUERY_RECORDS, input("table", "blog_post", "filter", filter("AND"))},
         {"get", ui("GET", "/table/blog_post/1", user, null), UiApiToolbox.GET_RECORD, input("table", "blog_post", "id", "1")},
         {"insert", ui("POST", "/table/blog_post", user, "{\"title\":\"x\"}"), UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "x"))},
         {"update", ui("PATCH", "/table/blog_post/1", user, "{\"title\":\"x\"}"), UiApiToolbox.UPDATE_RECORD, input("table", "blog_post", "id", "1", "values", Map.of("title", "x"))},
         {"delete", ui("DELETE", "/table/blog_post/1", user, null), UiApiToolbox.DELETE_RECORD, input("table", "blog_post", "id", "1")},
      };
      for(Object[] row : matrix)
      {
         @SuppressWarnings("unchecked")
         HttpResponse<String> direct    = (HttpResponse<String>) row[1];
         String               toolName  = (String) row[2];
         Integer              httpStatus;
         String               outcome;
         String               content;
         boolean              beforeACard = false;
         if(UiApiToolbox.WRITE_TOOLS.contains(toolName))
         {
            Map<String, Object> confirmed = proposedThenConfirmed(user, toolName, (Map<String, Object>) row[3]);
            beforeACard = Boolean.TRUE.equals(confirmed.get("beforeACard"));
            httpStatus = (Integer) confirmed.get("httpStatus");
            outcome = (String) confirmed.get("outcome");
            content = String.valueOf(confirmed.get("message"));
         }
         else
         {
            UiApiToolbox.Outcome assistant = tool(user, null, toolName, (Map<String, Object>) row[3]);
            httpStatus = assistant.getHttpStatus();
            outcome = assistant.getResult().getOutcome().name();
            content = assistant.getResult().getModelContent();
         }
         assertThat(direct.statusCode()).as(row[0] + " via the UI").isBetween(400, 499);
         assertThat(outcome).as(String.valueOf(row[0])).isIn(AiToolOutcome.DENIED.name(), AiToolOutcome.NOT_FOUND.name());
         if(beforeACard)
         {
            /////////////////////////////////////////////////////////////////
            // a write the application said beforehand it will refuse: the //
            // person is refused without a card, by the application's own  //
            // answer about the table (a 4xx, or its "may not" flag)       //
            /////////////////////////////////////////////////////////////////
            assertThat(httpStatus == 200 ? content : String.valueOf(httpStatus)).as(row[0] + " via the assistant").matches("(?s)4\\d\\d|.*does not have permission.*");
            continue;
         }
         assertThat(httpStatus).as(row[0] + " via the assistant").isEqualTo(direct.statusCode());
         String message = new UiApiResult(direct.statusCode(), direct.body()).errorMessage();
         if(message != null)
         {
            assertThat(content).as(row[0] + " message").contains(message);
         }
      }

      //////////////////////////////////////////////////////////////////
      // process: no tool runs one. The assistant's own are NONE; the  //
      // application's have the code default (READ_WRITE: a process    //
      // tool, when there is one, may propose what the person may run) //
      //////////////////////////////////////////////////////////////////
      assertThat(config.getRuntime().getContextBuilder().toolNames()).noneMatch(name -> name.contains("process") || name.contains("report"));
      String assistantQBit = qInstance.getTable(AssistantDataAccess.TABLE_NAME).getSourceQBitName();
      for(String processName : qInstance.getProcesses().keySet())
      {
         boolean own = assistantQBit.equals(qInstance.getProcess(processName).getSourceQBitName()) || String.valueOf(qInstance.getProcess(processName).getTableName()).startsWith("assistant_");
         assertThat(config.getRuntime().getDataAccessService().forProcess(processName).mode()).as(processName).isEqualTo(own ? DataAccessMode.NONE : DataAccessMode.READ_WRITE);
      }
   }

}
