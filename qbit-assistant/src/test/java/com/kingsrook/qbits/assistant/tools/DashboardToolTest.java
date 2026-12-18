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
import java.util.Set;
import java.util.UUID;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.SignedInPerson;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.engine.ToolCallService;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;
import com.kingsrook.qbits.assistant.uiapi.UiApiCall;
import com.kingsrook.qbits.assistant.uiapi.UiApiGateway;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QBackendStepMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;


/*******************************************************************************
 ** Exercise the actual registry, access, audit, approval and confirmation path.
 *******************************************************************************/
class DashboardToolTest extends BaseAssistantTest implements UiApiGateway
{
   private static final String USER = AssistantTestFixture.EDITOR;
   private final List<String> calls = new ArrayList<>();
   private boolean conflict;
   private boolean revokeApi;


   /*******************************************************************************
    ** Set up the opt-in host.
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.withUiApiGateway(this).withToolFamily(new DashboardToolFamily(Set.of("blog_post"))
         .withReport("dispatch", "summary").withSavedReport(7).withApi("exceptions"));
   }


   /*******************************************************************************
    ** Metadata of the installed dashboard library. No runtime dependency.
    *******************************************************************************/
   @Override
   protected AssistantTestFixture.InstanceCustomizer instanceCustomizer()
   {
      return (instance ->
      {
         instance.addTable(new QTableMetaData().withName("myDashboard").withBackendName(AssistantTestFixture.BACKEND)
            .withField(new QFieldMetaData("id", QFieldType.STRING)).withField(new QFieldMetaData("name", QFieldType.STRING))
            .withField(new QFieldMetaData("revision", QFieldType.INTEGER)).withPrimaryKeyField("id"));
         for(String name : List.of("dashboardsBrowse", "dashboardsCreate", "dashboardsEdit"))
         {
            instance.addProcess(new QProcessMetaData().withName(name).withIsHidden(true)
               .withStep(new QBackendStepMetaData().withName("execute")
                  .withCode(new com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference(com.kingsrook.qbits.assistant.processes.AssistantRetentionStep.class))));
         }
      });
   }


   /*******************************************************************************
    ** The family is bounded to a single registered operation.
    *******************************************************************************/
   @Override
   public boolean isInvocable(String method, String path)
   {
      return ("POST".equals(method) && "/qbit/dashboards/workspace".equals(path));
   }


   /*******************************************************************************
    ** Supply the workspace vocabulary, including private data to be discarded.
    *******************************************************************************/
   @Override
   public UiApiResult invoke(UiApiCall call)
   {
      assertThat(isInvocable(call.getMethod(), call.getPathTemplate())).isTrue();
      assertThat(call.getSessionUUID()).isEqualTo(USER);
      var body = UiApiToolbox.asMap(call.getJsonBody());
      String action = body.get("action").toString();
      calls.add(action);
      var card = Map.of("title", "Open orders", "subtitle", "table:blog_post", "kind", "bar", "rows", List.of("PRIVATE"),
         "actions", List.of(Map.of("id", "open:one"), Map.of("id", "edit:widget")));
      if((action.equals("editDraft") || action.equals("previewEdit")) && conflict)
      {
         return (new UiApiResult(409, "{}"));
      }
      if(action.equals("createDraft") && revokeApi)
      {
         return (new UiApiResult(403, "{}"));
      }
      var response = switch(action)
      {
         case "sourceCatalog" -> Map.of("fields", List.of(
            Map.of("key", "table:blog_post", "label", "Orders", "value", "blog_post"),
            Map.of("key", "report:dispatch:summary", "label", "Dispatch summary", "value", ""),
            Map.of("key", "report:7", "label", "Saved orders", "value", "blog_post"),
            Map.of("key", "api:exceptions", "label", "Exceptions", "value", ""),
            Map.of("key", "api:private", "label", "PRIVATE", "value", "")));
         case "describeSource:report:dispatch:summary", "describeSource:api:exceptions" -> Map.of(
            "fields", List.of(Map.of("key", "placed", "fieldType", "DATE", "label", "Placed date")), "rows", List.of("PRIVATE"));
         case "describeSource:report:7" -> Map.of("subtitle", "blog_post", "fields", List.of(
            Map.of("key", "status", "fieldType", "STRING"), Map.of("key", "apiSecret", "fieldType", "PASSWORD")));
         case "outline:mixed" -> Map.of("title", "Operations", "state", "{\"revision\":\"2\"}", "actions", List.of("edit"),
            "fields", List.of(Map.of("key", "report:7", "value", "blog_post")),
            "cards", List.of(Map.of("title", "Summary", "kind", "bar", "subtitle", "report:dispatch:summary"),
               Map.of("title", "Exceptions", "kind", "kpi", "subtitle", "api:exceptions", "actions", List.of(Map.of("id", "edit:flagged"))),
               Map.of("title", "Saved", "kind", "table", "subtitle", "report:7"),
               Map.of("title", "PRIVATE", "kind", "kpi", "subtitle", "api:private")));
         case "sourceFields:blog_post" -> Map.of("fields", List.of(Map.of("key", "status", "fieldType", "STRING"),
            Map.of("key", "apiSecret", "fieldType", "PASSWORD")));
         case "list", "search" -> Map.of("cards", List.of(card));
         case "outline:one" -> Map.of("title", "Orders", "cards", List.of(card), "state", "{\"revision\":\"3\"}", "actions", List.of("edit"));
         case "previewCreate" -> Map.of("view", "draftPreview", "title", "Orders", "cards", List.of(Map.of("title", "All"), Map.of("title", "By status")));
         case "previewEdit" -> Map.of("view", "draftPreview", "title", "Orders", "cards", List.of(card));
         case "createDraft", "editDraft" -> Map.of("view", "draftSaved", "dashboardId", "one");
         default -> throw new AssertionError(action);
      };
      return (new UiApiResult(200, JsonUtils.toJson(response)));
   }


   /*******************************************************************************
    ** Resolve current grants as the application would.
    *******************************************************************************/
   private SignedInPerson person()
   {
      return (SignedInPerson.ofSession(qInstance, AssistantTestFixture.ownerSession(USER, config)));
   }


   /*******************************************************************************
    ** Grant dashboard access as an administrator before an authorized call.
    *******************************************************************************/
   private ToolCallOutcome run(String tool, Map<String, Object> input) throws Exception
   {
      AssistantTestFixture.grant(USER, "dashboards.read");
      AssistantTestFixture.grant(USER, "dashboards.create");
      var answer = config.getRuntime().getToolCalls().executeAndLog(new ToolCall(person(), UUID.randomUUID().toString(), tool, input), null, false);
      assertThat(answer.result().getOutcome()).as("%s %s %s", answer.result().getSummary(), answer.result().getPermissionCheck(), calls).isNotEqualTo(AiToolOutcome.ERROR);
      return (answer);
   }


   /*******************************************************************************
    ** The offer checks permissions. A returned outline never contains records.
    *******************************************************************************/
   @Test
   void scopedMetadataOnly() throws Exception
   {
      assertThat(config.getRuntime().getToolCalls().offers(person(), DashboardTool.LIST)).isFalse();
      assertThat(run(DashboardTool.LIST, Map.of()).result().getModelContent()).contains("one").doesNotContain("PRIVATE");
      assertThat(run(DashboardTool.INSPECT, Map.of("id", "one")).result().getModelContent()).contains("widget", "Open orders").doesNotContain("PRIVATE");
      assertThat(run(DashboardTool.SOURCE, Map.of("table", "blog_post")).result().getModelContent()).contains("status").doesNotContain("apiSecret");
      assertThat(run(DashboardTool.SOURCE, Map.of("table", "page")).result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
   }


   /*******************************************************************************
    ** A model must be able to submit catalog IDs without a conflicting table.
    *******************************************************************************/
   @Test
   void widgetSchemaAcceptsCatalogSourcesWithoutTable()
   {
      AssistantTestFixture.grant(USER, "dashboards.read");
      AssistantTestFixture.grant(USER, "dashboards.create");
      var session = AssistantTestFixture.ownerSession(USER, config);
      QContext.init(qInstance, session);
      var tool = new DashboardTool(config.getRuntime(), Set.of("api:exceptions", "report:dispatch:summary"), DashboardTool.SAVE);
      var schema = tool.definition(new ToolOffer(null, session, null)).getInputSchema();
      var changes = UiApiToolbox.asMap(UiApiToolbox.asMap(schema.get("properties")).get("changes"));
      var widget = UiApiToolbox.asMap(changes.get("items"));
      assertThat(UiApiToolbox.asMap(widget.get("properties"))).containsKeys("source", "table");
      assertThat(widget.get("required")).isEqualTo(List.of("action"));
   }


   /*******************************************************************************
    ** Only approved report and API metadata should ever reach the model.
    *******************************************************************************/
   @Test
   void discoverAndInspectMixedSources() throws Exception
   {
      var catalog = run(DashboardTool.CATALOG, Map.of("query", "orders")).result().getModelContent();
      assertThat(catalog).contains("table:blog_post", "report:dispatch:summary", "report:7", "api:exceptions").doesNotContain("PRIVATE");
      for(String source : List.of("api:exceptions", "report:dispatch:summary"))
      {
         assertThat(run(DashboardTool.SOURCE, Map.of("source", source)).result().getModelContent())
            .contains("placed", "DATE", "Placed date").doesNotContain("PRIVATE");
      }
      assertThat(run(DashboardTool.SOURCE, Map.of("source", "report:7")).result().getModelContent())
         .contains("status").doesNotContain("apiSecret");
      assertThat(run(DashboardTool.INSPECT, Map.of("id", "mixed")).result().getModelContent())
         .contains("report:dispatch:summary", "report:7", "api:exceptions", "flagged").doesNotContain("PRIVATE");
      config.withTableAccess("blog_post", DataAccessMode.NONE);
      assertThat(run(DashboardTool.CATALOG, Map.of()).result().getModelContent())
         .contains("api:exceptions", "report:dispatch:summary").doesNotContain("report:7", "table:blog_post");
      assertThat(run(DashboardTool.SOURCE, Map.of("source", "report:7")).result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(run(DashboardTool.INSPECT, Map.of("id", "mixed")).result().getModelContent()).doesNotContain("report:7");
   }


   /*******************************************************************************
    ** Keep the source key through preview and confirmation. Fail closed on access changes.
    *******************************************************************************/
   @Test
   void reportAndApiDraft() throws Exception
   {
      var report = Map.of("action", "add", "source", "report:dispatch:summary", "display", "table", "title", "Dispatch");
      var api = Map.of("action", "add", "source", "api:exceptions", "display", "kpi", "title", "Exceptions", "dateField", "placed", "period", "week");
      var draft = Map.<String, Object>of("name", "Operations", "changes", List.of(report, api));
      var pending = run(DashboardTool.SAVE, draft);
      assertThat(pending.result().getRender().toString()).contains("report:dispatch:summary", "api:exceptions", "week");
      assertThat(calls).containsExactly("previewCreate");
      var service = config.getRuntime().getToolCalls();
      assertThat(service.confirm(person(), pending.extras().getPendingActionId()).action().getStatus()).isEqualTo(AssistantPendingAction.STATUS_EXECUTED);
      var second = run(DashboardTool.SAVE, draft);
      revokeApi = true;
      assertThat(service.confirm(person(), second.extras().getPendingActionId()).action().getStatus()).isEqualTo(AssistantPendingAction.STATUS_FAILED);
      assertThat(calls).containsExactly("previewCreate", "createDraft", "previewCreate", "createDraft");
   }


   /*******************************************************************************
    ** Reject unapproved sources and all attempts to replace fixed report or API inputs.
    *******************************************************************************/
   @Test
   void neverAcceptsRawOperationsOrConflictingSources() throws Exception
   {
      for(String key : List.of("https://example.org/orders", "report:dispatch:unapproved", "api:private"))
      {
         assertThat(run(DashboardTool.SOURCE, Map.of("source", key)).result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
         var widget = Map.of("action", "add", "source", key);
         assertThat(run(DashboardTool.SAVE, Map.of("name", "Test", "changes", List.of(widget))).result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      }
      for(String key : List.of("url", "path", "headers", "inputs", "table"))
      {
         var widget = Map.of("action", "add", "source", "api:exceptions", key, "blog_post");
         assertThat(run(DashboardTool.SAVE, Map.of("name", "Test", "changes", List.of(widget))).result().getOutcome()).isEqualTo(AiToolOutcome.INVALID_INPUT);
      }
      assertThat(calls).isEmpty();
      var restricted = Map.of("action", "add", "source", "report:7", "filter", "apiSecret", "match", "value");
      assertThat(run(DashboardTool.SAVE, Map.of("name", "Test", "changes", List.of(restricted))).result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(calls).containsExactly("describeSource:report:7");
   }


   /*******************************************************************************
    ** A private draft may be created once and only after confirmation.
    *******************************************************************************/
   @Test
   void oneApprovalForAWholeDraft() throws Exception
   {
      var outcome = run(DashboardTool.SAVE, draft());
      assertThat(outcome.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(outcome.result().getRender()).containsEntry("type", "pending_action");
      assertThat(calls).containsExactly("previewCreate");
      int pending = outcome.extras().getPendingActionId();
      var service = config.getRuntime().getToolCalls();
      var confirmed = service.confirm(person(), pending);
      assertThat(confirmed.action().getStatus()).isEqualTo(AssistantPendingAction.STATUS_EXECUTED);
      assertThat(confirmed.outcome().getResult().getRecordRefs().getFirst().getHref()).contains("myDashboard", "one");
      assertThatThrownBy(() -> service.confirm(person(), pending)).isInstanceOf(ToolCallService.ConfirmationRefused.class);
      assertThat(calls).containsExactly("previewCreate", "createDraft");
      com.kingsrook.qqq.backend.core.context.QContext.init(qInstance, AssistantTestFixture.sessionFor(AssistantTestFixture.ADMIN));
      try
      {
         var logs = config.getRuntime().getStore().recentToolCalls(USER, "myDashboard", 10);
         assertThat(logs).hasSize(2).allSatisfy(row -> assertThat(row.getInputJson()).isEqualTo("{}"));
      }
      finally
      {
         com.kingsrook.qqq.backend.core.context.QContext.clear();
      }
   }


   /*******************************************************************************
    ** A different client can review the same proposal without writing or re-proposing.
    *******************************************************************************/
   @Test
   void reviewAcrossClients() throws Exception
   {
      var outcome = run(DashboardTool.SAVE, draft());
      int id = outcome.extras().getPendingActionId();
      var user = person();
      var api = new AssistantApi(config.getRuntime(), user);
      QContext.init(qInstance, user.session());
      try
      {
         assertThat(api.actionState(id)).containsEntry("status", "PENDING").doesNotContainKey("changes");
         assertThat(calls).containsExactly("previewCreate");
         var card = api.actionCard(id);
         assertThat(card).containsEntry("status", "PENDING").containsEntry("changes", outcome.result().getRender().get("changes"));
         assertThat(card.toString()).doesNotContain("PRIVATE", "paramsJson");
         var other = SignedInPerson.ofSession(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.OTHER_EDITOR, config));
         assertThatThrownBy(() -> new AssistantApi(config.getRuntime(), other).getAction(id))
            .isInstanceOf(com.kingsrook.qbits.assistant.api.AssistantApiException.class);
         assertThat(calls).containsExactly("previewCreate", "previewCreate");
         config.withTableAccess("blog_post", DataAccessMode.NONE);
         assertThat(api.getAction(id)).containsEntry("changes", List.of());
         config.getRuntime().getToolCalls().cancel(user, id);
         assertThat(api.getAction(id)).containsEntry("status", "REJECTED").doesNotContainKey("changes");
         assertThat(calls).hasSize(2);
      }
      finally
      {
         QContext.clear();
      }
   }


   /*******************************************************************************
    ** A stale revision must not disclose the old design or permit a silent rebase.
    *******************************************************************************/
   @Test
   void reviewStaleDraft() throws Exception
   {
      var edit = Map.of("action", "edit", "table", "blog_post", "id", "widget", "title", "New");
      int id = run(DashboardTool.SAVE, Map.of("id", "one", "revision", 3, "changes", List.of(edit))).extras().getPendingActionId();
      var user = person();
      QContext.init(qInstance, user.session());
      try
      {
         conflict = true;
         var api = new AssistantApi(config.getRuntime(), user);
         assertThat(api.getAction(id)).containsEntry("status", "PENDING").containsEntry("changes", List.of());
         assertThat(calls).containsExactly("previewEdit", "previewEdit");
      }
      finally
      {
         QContext.clear();
      }
   }


   /*******************************************************************************
    ** Host restrictions must apply even after a card exists.
    *******************************************************************************/
   @Test
   void deniedInputAndRevocation() throws Exception
   {
      var forbidden = Map.of("action", "add", "table", "blog_post", "filter", "apiSecret", "match", "x");
      assertThat(run(DashboardTool.SAVE, Map.of("name", "Test", "changes", List.of(forbidden))).result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(run(DashboardTool.SAVE, Map.of("action", "publish")).result().getOutcome()).isEqualTo(AiToolOutcome.INVALID_INPUT);
      var pending = run(DashboardTool.SAVE, draft()).extras().getPendingActionId();
      config.withTableAccess("blog_post", DataAccessMode.NONE);
      var answer = config.getRuntime().getToolCalls().confirm(person(), pending);
      assertThat(answer.action().getStatus()).isEqualTo(AssistantPendingAction.STATUS_FAILED);
      assertThat(calls).containsExactly("previewCreate");
   }


   /*******************************************************************************
    ** The confirmed call cannot substitute a new revision after a conflict.
    *******************************************************************************/
   @Test
   void staleEdit() throws Exception
   {
      var edit = Map.of("action", "edit", "table", "blog_post", "id", "widget", "title", "New");
      int pending = run(DashboardTool.SAVE, Map.of("id", "one", "revision", 3, "changes", List.of(edit))).extras().getPendingActionId();
      conflict = true;
      var answer = config.getRuntime().getToolCalls().confirm(person(), pending);
      assertThat(answer.action().getStatus()).isEqualTo(AssistantPendingAction.STATUS_FAILED);
      assertThat(answer.outcome().getHttpStatus()).isEqualTo(409);
      assertThat(calls).containsExactly("previewEdit", "editDraft");
   }


   /*******************************************************************************
    ** Settings for two widgets in the test application.
    *******************************************************************************/
   private Map<String, Object> draft()
   {
      return (Map.of("name", "Orders", "changes", List.of(
         Map.of("action", "add", "table", "blog_post", "display", "kpi", "title", "All", "width", 4),
         Map.of("action", "add", "table", "blog_post", "display", "bar", "title", "By status", "category", "status",
            "bindings", List.of(Map.of("slot", 1, "field", "status"))))));
   }
}
