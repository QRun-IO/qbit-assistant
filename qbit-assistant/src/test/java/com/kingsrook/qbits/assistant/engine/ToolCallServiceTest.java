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


import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.api.AssistantApiException;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantPolicy;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.bulkload.BulkLoadTools;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ConfirmedToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallScope;
import com.kingsrook.qbits.assistant.tools.registry.ToolCheck;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.tools.registry.ToolKind;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.actions.ai.DataClassification;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ADMIN;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ANALYST;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.LIMITED;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.NO_ACCESS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** The tool-call service is safe for a caller that has no chat turn around
 ** it: every check a call needs is made by the service itself, before the
 ** tool is reached, and the call is logged by the service with its input
 ** redacted. Each test calls the service directly, the way a later caller
 ** will, with nothing of the turn engine in between; the UI API test server
 ** sees every request the assistant makes, so "nothing ran" is what it did
 ** not see.
 *******************************************************************************/
class ToolCallServiceTest extends BaseAssistantTest
{
   /////////////////////////////////////////////////////////////////////////
   // an obviously made-up number in the shape the input redactor removes //
   /////////////////////////////////////////////////////////////////////////
   private static final String FAKE_SSN = "123-45-6789";

   private static final String THROWING_TOOL = "throwing_tool";



   /*******************************************************************************
    ** A registered family whose tool always throws.
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.withToolFamily(new ThrowingFamily());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @BeforeEach
   void forgetEarlierRequests()
   {
      UiApiTestServer.SCHEDULED_REQUESTS.clear();
   }



   /*******************************************************************************
    ** Fix 1: the service refuses a tool the person is not offered now, whoever
    ** calls: a tool the policy switched off (the kernel's navigate has no policy
    ** check of its own, and ran before), and a write tool while no table is
    ** writable. The refusal is the one of a name without a tool, and nothing is
    ** requested. A tool the same policy allows runs.
    *******************************************************************************/
   @Test
   void aToolThatIsNotOfferedIsRefusedByTheServiceItself()
   {
      PolicyService.ToolPolicy onlyListTables = new PolicyService.ToolPolicy(true, Set.of(UiApiToolbox.LIST_TABLES), 50, true);

      assertUnknownTool(service().execute(request(EDITOR, "navigate", input("target", "blog_post"), onlyListTables)), "navigate");
      assertUnknownTool(service().execute(request(EDITOR, UiApiToolbox.COUNT_RECORDS, input("table", "blog_post", "filter", filter("AND")), onlyListTables)), UiApiToolbox.COUNT_RECORDS);
      assertUnknownTool(service().execute(request(ADMIN, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "Never proposed")), PolicyService.ToolPolicy.defaults())),
         UiApiToolbox.CREATE_RECORD);
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing was requested").isEmpty();

      ToolCallOutcome allowed = service().execute(request(EDITOR, UiApiToolbox.LIST_TABLES, Map.of(), onlyListTables));
      assertThat(allowed.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).isNotEmpty().allSatisfy(seen -> assertThat(seen).containsEntry("session", EDITOR));
   }



   /*******************************************************************************
    ** Fix 2: no policy is not "every tool". The service refuses a request
    ** without one, and the three tools that read the switch themselves refuse
    ** too when they are handed a context without a policy.
    *******************************************************************************/
   @Test
   void aCallWithoutAPolicyIsRefused()
   {
      ToolCallOutcome outcome = service().execute(request(EDITOR, UiApiToolbox.LIST_TABLES, Map.of(), null));
      assertRefused(outcome, ToolCallService.CHECK_REQUEST);
      assertThat(outcome.result().getModelContent()).contains("no policy");

      UiApiToolbox.Context noPolicy = context(EDITOR, null);
      AssistantRuntime     runtime  = config.getRuntime();
      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));

      AiToolResult data = runtime.getToolbox().execute(noPolicy, "call-1", UiApiToolbox.LIST_TABLES, Map.of()).getResult();
      assertThat(data.getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(data.getPermissionCheck()).isEqualTo("policy:tool");

      AiToolResult knowledge = runtime.getKnowledgeTool().execute(noPolicy, "call-2", Map.of("query", "posts"), DataClassification.PUBLIC, null, null);
      assertThat(knowledge.getOutcome()).isEqualTo(AiToolOutcome.DENIED);

      AiToolResult bulkLoad = runtime.getBulkLoadTools().execute(noPolicy, "call-3", BulkLoadTools.LIST, Map.of("tableName", "blog_post"), false).getResult();
      assertThat(bulkLoad.getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(bulkLoad.getPermissionCheck()).isEqualTo("policy:tool");

      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing was requested").isEmpty();
   }



   /*******************************************************************************
    ** Fix 3: one call cannot mix two people. A session with a context made for
    ** another session is refused, for a call and for a confirmation, and so is
    ** a confirmation named for another person than its session's.
    *******************************************************************************/
   @Test
   void aCallWhoseSessionAndContextAreTwoPeopleIsRefused()
   {
      QSession analyst = AssistantTestFixture.ownerSession(ANALYST, config);

      ToolCallOutcome mixed = service().execute(new ToolCallRequest(analyst, context(EDITOR, PolicyService.ToolPolicy.defaults()), "call-1", UiApiToolbox.COUNT_RECORDS,
         input("table", "blog_post", "filter", filter("AND")), new Scope()));
      assertRefused(mixed, ToolCallService.CHECK_REQUEST);
      assertThat(mixed.result().getModelContent()).contains("not the same person");

      UiApiToolbox.Outcome mixedConfirmation = service().executeConfirmed(new ConfirmedToolCall(analyst, context(EDITOR, PolicyService.ToolPolicy.defaults()), "call-2",
         UiApiToolbox.CREATE_RECORD, "blog_post", null, Map.of("title", "Never created"), ANALYST));
      assertThat(mixedConfirmation.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(mixedConfirmation.getResult().getPermissionCheck()).isEqualTo(ToolCallService.CHECK_REQUEST);

      UiApiToolbox.Outcome namedForAnother = service().executeConfirmed(new ConfirmedToolCall(analyst, context(ANALYST, PolicyService.ToolPolicy.defaults()), "call-3",
         UiApiToolbox.CREATE_RECORD, "blog_post", null, Map.of("title", "Never created"), EDITOR));
      assertThat(namedForAnother.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(namedForAnother.getResult().getPermissionCheck()).isEqualTo(ToolCallService.CHECK_REQUEST);

      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing was requested").isEmpty();
   }



   /*******************************************************************************
    ** Fix 4: executeAndLog runs the call and writes its row itself, with the
    ** input redacted, for a call that ran, for one that was refused and for one
    ** whose tool threw. The caller prepares nothing.
    *******************************************************************************/
   @Test
   void executeAndLogWritesTheRowWithRedactedInputAlsoForARefusedCall() throws Exception
   {
      Map<String, Object> input = input("table", "blog_post", "filter", filter("AND", "title", "EQUALS", List.of(FAKE_SSN)));

      ToolCallOutcome ran = service().executeAndLog(request(EDITOR, UiApiToolbox.COUNT_RECORDS, input, PolicyService.ToolPolicy.defaults()));
      assertThat(ran.result().getOutcome()).isEqualTo(AiToolOutcome.OK);

      PolicyService.ToolPolicy onlyListTables = new PolicyService.ToolPolicy(true, Set.of(UiApiToolbox.LIST_TABLES), 50, true);
      ToolCallOutcome refused = service().executeAndLog(request(EDITOR, UiApiToolbox.COUNT_RECORDS, input, onlyListTables));
      assertUnknownTool(refused, UiApiToolbox.COUNT_RECORDS);

      ToolCallOutcome threw = service().executeAndLog(request(EDITOR, THROWING_TOOL, input("note", FAKE_SSN), PolicyService.ToolPolicy.defaults()));
      assertThat(threw.result().getOutcome()).isEqualTo(AiToolOutcome.ERROR);
      assertThat(threw.result().getModelContent()).doesNotContain("boom");

      List<AssistantToolCall> rows = everyToolCall();
      assertThat(rows).hasSize(3).allSatisfy(row ->
      {
         assertThat(row.getUserId()).isEqualTo(EDITOR);
         assertThat(row.getToolCallId()).isEqualTo("call-1");
         assertThat(row.getClientChannel()).isEqualTo("assistant");
         assertThat(row.getInputJson()).doesNotContain(FAKE_SSN);
      });

      AssistantToolCall ranRow = rows.get(0);
      assertThat(ranRow.getToolName()).isEqualTo(UiApiToolbox.COUNT_RECORDS);
      assertThat(ranRow.getOutcome()).isEqualTo("OK");
      assertThat(ranRow.getInputJson()).contains("blog_post").contains("title");
      assertThat(ranRow.getUiApiOperation()).isEqualTo("POST /table/{tableName}/count");
      assertThat(ranRow.getHttpStatus()).isEqualTo(200);

      AssistantToolCall refusedRow = rows.get(1);
      assertThat(refusedRow.getToolName()).isEqualTo(UiApiToolbox.COUNT_RECORDS);
      assertThat(refusedRow.getOutcome()).isEqualTo("INVALID_INPUT");
      assertThat(refusedRow.getResultSummary()).isEqualTo("Unknown tool");
      assertThat(refusedRow.getInputJson()).contains("blog_post");
      assertThat(refusedRow.getHttpStatus()).isNull();

      AssistantToolCall threwRow = rows.get(2);
      assertThat(threwRow.getToolName()).isEqualTo(THROWING_TOOL);
      assertThat(threwRow.getOutcome()).isEqualTo("ERROR");
      assertThat(threwRow.getResultSummary()).isEqualTo("Failed");

      assertThat(requestsFor("blog_post")).as("only the call that was offered reached the UI API").hasSize(1);
   }



   /*******************************************************************************
    ** Fix 4: a call that names no person at all is refused and, having nobody
    ** to belong to, leaves no row.
    *******************************************************************************/
   @Test
   void aCallThatNamesNoPersonIsRefusedAndHasNoRow() throws Exception
   {
      ToolCallOutcome nobody = service().executeAndLog(new ToolCallRequest(null, context(EDITOR, PolicyService.ToolPolicy.defaults()), "call-1", UiApiToolbox.LIST_TABLES, Map.of(), new Scope()));
      assertRefused(nobody, ToolCallService.CHECK_REQUEST);

      assertThat(service().executeAndLog(null).result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(everyToolCall()).isEmpty();
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).isEmpty();
   }



   /*******************************************************************************
    ** Fix 6: a write the person confirms while the kill switch is on is refused
    ** before the pending action is claimed, so it stays pending and can be
    ** confirmed once the switch is off. The service refuses it too when it is
    ** asked directly.
    *******************************************************************************/
   @Test
   void aConfirmationWhileTheKillSwitchIsOnIsRefusedAndTheActionStaysPending() throws Exception
   {
      Integer actionId = proposeAPost();
      policy(new AssistantPolicy().withName("default").withKillSwitch(true));
      UiApiTestServer.SCHEDULED_REQUESTS.clear();

      QSession     admin = AssistantTestFixture.sessionFor(ADMIN);
      AssistantApi api   = new AssistantApi(config.getRuntime(), admin);
      QContext.init(qInstance, admin);
      assertThatThrownBy(() -> api.confirmAction(actionId)).isInstanceOfSatisfying(AssistantApiException.class, e ->
      {
         assertThat(e.getStatus()).isEqualTo(503);
         assertThat(e.getCode()).isEqualTo("KILL_SWITCH");
      });

      QContext.init(qInstance, admin);
      assertThat(api.getAction(actionId)).containsEntry("status", AssistantPendingAction.STATUS_PENDING);
      assertThat(requestsFor("blog_post")).as("nothing was written").isEmpty();
      assertThat(everyToolCall()).as("only the proposal's row").hasSize(1);

      UiApiToolbox.Outcome direct = service().executeConfirmed(new ConfirmedToolCall(admin, context(ADMIN, PolicyService.ToolPolicy.defaults()), "call-1", UiApiToolbox.CREATE_RECORD,
         "blog_post", null, Map.of("title", "Never created"), ADMIN));
      assertThat(direct.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(direct.getResult().getPermissionCheck()).isEqualTo(ToolCallService.CHECK_KILL_SWITCH);
      assertThat(requestsFor("blog_post")).as("nothing was written").isEmpty();
   }



   /*******************************************************************************
    ** Fix 6: so is a confirmation of a tool the policy has switched off since
    ** the write was proposed.
    *******************************************************************************/
   @Test
   void aConfirmationOfAToolThePolicySwitchedOffIsRefusedAndTheActionStaysPending() throws Exception
   {
      Integer actionId = proposeAPost();
      policy(new AssistantPolicy().withName("default").withAllowedTools(UiApiToolbox.LIST_TABLES));
      UiApiTestServer.SCHEDULED_REQUESTS.clear();

      QSession     admin = AssistantTestFixture.sessionFor(ADMIN);
      AssistantApi api   = new AssistantApi(config.getRuntime(), admin);
      QContext.init(qInstance, admin);
      assertThatThrownBy(() -> api.confirmAction(actionId)).isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.getStatus()).isEqualTo(403));

      QContext.init(qInstance, admin);
      assertThat(api.getAction(actionId)).containsEntry("status", AssistantPendingAction.STATUS_PENDING);
      assertThat(requestsFor("blog_post")).as("nothing was written").isEmpty();

      UiApiToolbox.Outcome direct = service().executeConfirmed(new ConfirmedToolCall(admin, context(ADMIN, PolicyService.ToolPolicy.defaults()), "call-1", UiApiToolbox.CREATE_RECORD,
         "blog_post", null, Map.of("title", "Never created"), ADMIN));
      assertThat(direct.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(direct.getResult().getPermissionCheck()).isEqualTo(ToolCallService.CHECK_TOOL_SWITCH);
   }



   /*******************************************************************************
    ** Fix 9: with no chat turn around the call, the service itself requires
    ** assistant access, and checks it before the kill switch: a person without
    ** access is told so even while the switch is on.
    *******************************************************************************/
   @Test
   void assistantAccessIsRequiredByTheService() throws Exception
   {
      assertRefused(service().execute(request(NO_ACCESS, UiApiToolbox.LIST_TABLES, Map.of(), PolicyService.ToolPolicy.defaults())), ToolCallService.CHECK_ACCESS);

      policy(new AssistantPolicy().withName("default").withKillSwitch(true));
      assertRefused(service().execute(request(NO_ACCESS, UiApiToolbox.LIST_TABLES, Map.of(), PolicyService.ToolPolicy.defaults())), ToolCallService.CHECK_ACCESS);

      UiApiToolbox.Outcome confirmation = service().executeConfirmed(new ConfirmedToolCall(AssistantTestFixture.sessionFor(NO_ACCESS), context(NO_ACCESS, PolicyService.ToolPolicy.defaults()),
         "call-1", UiApiToolbox.CREATE_RECORD, "blog_post", null, Map.of("title", "Never created"), NO_ACCESS));
      assertThat(confirmation.getResult().getPermissionCheck()).isEqualTo(ToolCallService.CHECK_ACCESS);

      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing was requested").isEmpty();
   }



   /*******************************************************************************
    ** Fix 9: the kill switch stops a call that no turn admitted.
    *******************************************************************************/
   @Test
   void theKillSwitchIsCheckedByTheService() throws Exception
   {
      assertThat(service().execute(request(EDITOR, UiApiToolbox.LIST_TABLES, Map.of(), PolicyService.ToolPolicy.defaults())).result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      UiApiTestServer.SCHEDULED_REQUESTS.clear();

      policy(new AssistantPolicy().withName("default").withKillSwitch(true));
      ToolCallOutcome outcome = service().execute(request(EDITOR, UiApiToolbox.LIST_TABLES, Map.of(), PolicyService.ToolPolicy.defaults()));
      assertRefused(outcome, ToolCallService.CHECK_KILL_SWITCH);
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing was requested").isEmpty();
   }



   /*******************************************************************************
    ** Fix 9: the hard budget stops a call that no turn admitted, for the person
    ** who is over it and for nobody else; a scope that was let through is not
    ** asked again (the check is made when a scope's first call arrives).
    *******************************************************************************/
   @Test
   void theHardBudgetIsCheckedByTheService() throws Exception
   {
      provider.thenText("Hello.");
      runner.run(EDITOR, "Hello");
      UiApiTestServer.SCHEDULED_REQUESTS.clear();

      ToolCallRequest admitted = request(EDITOR, UiApiToolbox.LIST_TABLES, Map.of(), PolicyService.ToolPolicy.defaults());
      assertThat(service().execute(admitted).result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      UiApiTestServer.SCHEDULED_REQUESTS.clear();

      config.getBudgets().withUserDailyTokensHard(1L);
      ToolCallOutcome outcome = service().execute(request(EDITOR, UiApiToolbox.LIST_TABLES, Map.of(), PolicyService.ToolPolicy.defaults()));
      assertRefused(outcome, ToolCallService.CHECK_BUDGET);
      assertThat(outcome.result().getModelContent()).contains("daily assistant usage limit");
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing was requested").isEmpty();

      assertThat(service().execute(request(LIMITED, UiApiToolbox.LIST_TABLES, Map.of(), PolicyService.ToolPolicy.defaults())).result().getPermissionCheck())
         .as("a person who has used nothing").isNotEqualTo(ToolCallService.CHECK_BUDGET);
      assertThat(service().execute(admitted).result().getOutcome()).as("the scope admitted before the limit").isEqualTo(AiToolOutcome.OK);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private ToolCallService service()
   {
      return (config.getRuntime().getToolCalls());
   }



   /*******************************************************************************
    ** A call of a person's, in a scope of its own, with no turn.
    *******************************************************************************/
   private ToolCallRequest request(String person, String toolName, Map<String, Object> input, PolicyService.ToolPolicy policy)
   {
      return (new ToolCallRequest(AssistantTestFixture.ownerSession(person, config), context(person, policy), "call-1", toolName, input, new Scope()));
   }



   /*******************************************************************************
    ** A person's tool context, outside a turn.
    *******************************************************************************/
   private UiApiToolbox.Context context(String person, PolicyService.ToolPolicy policy)
   {
      return (new UiApiToolbox.Context(person, "UTC", config.getRuntime().getUiApiGateway(), policy, null));
   }



   /*******************************************************************************
    ** A refusal by one of the service's own checks.
    *******************************************************************************/
   private static void assertRefused(ToolCallOutcome outcome, String check)
   {
      assertThat(outcome.extras()).isNull();
      assertThat(outcome.result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(outcome.result().getPermissionCheck()).isEqualTo(check);
   }



   /*******************************************************************************
    ** The refusal of a tool that is not offered: the one of an unknown name.
    *******************************************************************************/
   private static void assertUnknownTool(ToolCallOutcome outcome, String toolName)
   {
      assertThat(outcome.extras()).as(toolName).isNull();
      assertThat(outcome.result().getOutcome()).as(toolName).isEqualTo(AiToolOutcome.INVALID_INPUT);
      assertThat(outcome.result().getSummary()).as(toolName).isEqualTo("Unknown tool");
      assertThat(outcome.result().getModelContent()).isEqualTo("Unknown tool \"" + toolName + "\". Use only the tools provided.");
   }



   /*******************************************************************************
    ** A write the administrator's turn proposed: the pending action's id.
    *******************************************************************************/
   private Integer proposeAPost() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(ADMIN));
      try
      {
         config.getRuntime().getStore().insert(new AssistantDataAccess().withObjectType(AssistantDataAccess.TYPE_TABLE).withObjectName("blog_post").withMode(DataAccessMode.READ_WRITE.name()));
         config.getRuntime().getDataAccessService().invalidate();
      }
      finally
      {
         QContext.clear();
      }
      provider.thenToolUse(UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "Proposed in a turn", "status", "DRAFT"))).thenText("Please confirm.");
      TurnRunner.Outcome outcome = runner.run(ADMIN, "Create a draft post");
      assertThat(outcome.toolCalls()).hasSize(1);
      assertThat(outcome.toolCalls().get(0).getPendingActionId()).isNotNull();
      return (outcome.toolCalls().get(0).getPendingActionId());
   }



   /*******************************************************************************
    ** The requests the UI API server saw for a table.
    *******************************************************************************/
   private static List<Map<String, String>> requestsFor(String tableName)
   {
      return (UiApiTestServer.SCHEDULED_REQUESTS.stream().filter(request -> request.get("path").contains("/table/" + tableName)).toList());
   }



   /*******************************************************************************
    ** Every tool-call log row there is, whoever it belongs to, oldest first.
    *******************************************************************************/
   private List<AssistantToolCall> everyToolCall() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(ADMIN));
      try
      {
         return (config.getRuntime().getStore().query(AssistantToolCall.TABLE_NAME, new QQueryFilter(), AssistantToolCall.class).stream()
            .sorted((a, b) -> a.getId().compareTo(b.getId())).toList());
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** The administrator's policy row.
    *******************************************************************************/
   private void policy(AssistantPolicy policy) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(ADMIN));
      try
      {
         config.getRuntime().getStore().insert(policy);
         config.getRuntime().getPolicyService().invalidate();
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** A scope with no turn: what a caller outside the chat gives the service.
    *******************************************************************************/
   private static final class Scope implements ToolCallScope
   {
      private final Map<Class<?>, Object> state = new HashMap<>();



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public DataClassification classification()
      {
         return (DataClassification.PUBLIC);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public Integer conversationId()
      {
         return (null);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public Integer turnId()
      {
         return (null);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public boolean hipaaRoute()
      {
         return (false);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public <T> T state(Class<T> type, Supplier<T> create)
      {
         return (type.cast(state.computeIfAbsent(type, key -> create.get())));
      }
   }



   /*******************************************************************************
    ** A registered family with one tool, which throws.
    *******************************************************************************/
   private static final class ThrowingFamily implements ToolFamily
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<AssistantTool> tools(AssistantRuntime runtime)
      {
         return (List.of(new AssistantTool()
         {
            /*******************************************************************************
             **
             *******************************************************************************/
            @Override
            public String name()
            {
               return (THROWING_TOOL);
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
               return (offer.allows(THROWING_TOOL) ? new ModelToolDefinition().withName(THROWING_TOOL).withDescription("Throws.").withStrict(false).withInputSchema(Map.of("type", "object")) : null);
            }



            /*******************************************************************************
             **
             *******************************************************************************/
            @Override
            public ToolCallOutcome execute(ToolCallRequest request)
            {
               throw (new IllegalStateException("boom"));
            }
         }));
      }
   }
}
