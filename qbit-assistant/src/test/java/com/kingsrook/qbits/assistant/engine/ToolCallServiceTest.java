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


import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.RuntimeInternals;
import com.kingsrook.qbits.assistant.SignedInPerson;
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
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.tools.Toolboxes;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ConfirmedToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallScope;
import com.kingsrook.qbits.assistant.tools.registry.ToolCheck;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.tools.registry.ToolKind;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;
import com.kingsrook.qbits.assistant.uiapi.UiApiGateway;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.security.DataClassification;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.middleware.javalin.specs.invoke.UiApiCredentials;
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
 ** it: everything a call needs is found out by the service itself (the policy,
 ** the gateway, whose the conversation is, the budget), before the tool is
 ** reached, and the call is logged by the service with its input redacted. A
 ** caller hands it a person and a call, or a person and a pending action's
 ** id, and nothing else. Each test calls the service directly, the way a later
 ** caller will, with nothing of the turn engine in between; the UI API test
 ** server sees every request the assistant makes, so "nothing ran" is what it
 ** did not see.
 *******************************************************************************/
class ToolCallServiceTest extends BaseAssistantTest
{
   /////////////////////////////////////////////////////////////////////////
   // an obviously made-up number in the shape the input redactor removes //
   /////////////////////////////////////////////////////////////////////////
   private static final String FAKE_SSN = "123-45-6789";

   private static final String THROWING_TOOL  = "throwing_tool";
   private static final String PROPOSING_TOOL = "proposing_tool";



   /*******************************************************************************
    ** A registered family with a tool that always throws, and one that
    ** proposes a write whose confirmation throws.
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
    ** The service refuses a tool the person is not offered now, whoever calls:
    ** a write tool for a person who may change no table, and a tool the administrator's
    ** policy switched off (the kernel's navigate has no policy check of its
    ** own). The refusal is the one of a name without a tool, and nothing is
    ** requested. A tool the same policy allows runs.
    *******************************************************************************/
   @Test
   void aToolThatIsNotOfferedIsRefusedByTheServiceItself() throws Exception
   {
      assertUnknownTool(execute(EDITOR, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "Never proposed"))), UiApiToolbox.CREATE_RECORD);

      policy(new AssistantPolicy().withName("default").withAllowedTools(UiApiToolbox.LIST_TABLES));
      assertUnknownTool(execute(EDITOR, "navigate", input("target", "blog_post")), "navigate");
      assertUnknownTool(execute(EDITOR, UiApiToolbox.COUNT_RECORDS, input("table", "blog_post", "filter", filter("AND"))), UiApiToolbox.COUNT_RECORDS);
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing was requested of a table (what the person may change is asked of the UI API, as the person, to decide the offer)")
         .noneMatch(seen -> seen.get("path").contains("/table/")).allSatisfy(seen -> assertThat(seen).containsEntry("session", EDITOR));
      UiApiTestServer.SCHEDULED_REQUESTS.clear();
      assertUnknownTool(execute(EDITOR, UiApiToolbox.COUNT_RECORDS, input("table", "blog_post", "filter", filter("AND"))), UiApiToolbox.COUNT_RECORDS);
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("with every write tool switched off by the policy, nothing at all is requested").isEmpty();

      ToolCallOutcome allowed = execute(EDITOR, UiApiToolbox.LIST_TABLES, Map.of());
      assertThat(allowed.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).isNotEmpty().allSatisfy(seen -> assertThat(seen).containsEntry("session", EDITOR));
   }



   /*******************************************************************************
    ** Review fix 1: a caller cannot supply a policy. What a caller hands the
    ** service has no place for one, and no entry point of the service takes a
    ** policy, a tool context or a gateway; the policy a call runs under is the
    ** administrator's row, read by the service.
    *******************************************************************************/
   @Test
   void aCallerCannotSupplyAPolicy() throws Exception
   {
      assertThat(Arrays.stream(ToolCall.class.getRecordComponents()).map(RecordComponent::getName)).containsExactly("person", "toolCallId", "toolName", "input");
      for(Method method : ToolCallService.class.getDeclaredMethods())
      {
         if(Modifier.isPublic(method.getModifiers()))
         {
            assertThat(method.getParameterTypes()).as(method.getName() + " takes nothing the service decides itself")
               .doesNotContain(PolicyService.ToolPolicy.class, PolicyService.EffectivePolicy.class, UiApiToolbox.Context.class, UiApiGateway.class, UiApiCredentials.class, QSession.class,
                  ToolCallRequest.class, ConfirmedToolCall.class, UiApiToolbox.PendingActions.class);
         }
      }

      ///////////////////////////////////////////////////////////////////////
      // the administrator's row decides: one row per call, two tools      //
      ///////////////////////////////////////////////////////////////////////
      policy(new AssistantPolicy().withName("default").withAllowedTools(UiApiToolbox.LIST_TABLES + "," + UiApiToolbox.QUERY_RECORDS).withMaxRowsPerCall(1));
      ToolCallOutcome queried = execute(EDITOR, UiApiToolbox.QUERY_RECORDS, input("table", "blog_post", "filter", filter("AND")));
      assertThat(queried.result().getOutcome()).as(queried.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat(queried.result().getRowCount()).as("the administrator's row cap").isEqualTo(1);
      assertUnknownTool(execute(EDITOR, UiApiToolbox.COUNT_RECORDS, input("table", "blog_post", "filter", filter("AND"))), UiApiToolbox.COUNT_RECORDS);
   }



   /*******************************************************************************
    ** Review fix 1: a write always produces a proposal. Nothing can switch the
    ** confirmation off: the administrator's old setting (the column is still
    ** there) is not read any more, so the write tool only records a pending
    ** action and the record is not created.
    *******************************************************************************/
   @Test
   void aWriteAlwaysProducesAProposal() throws Exception
   {
      writable("blog_post");
      policy(new AssistantPolicy().withName("default").withWritesRequireConfirmation(false));

      ToolCallOutcome outcome = service().executeAndLog(ToolCalls.call(config, ADMIN, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "Only proposed", "status", "DRAFT"))), null, false);
      assertThat(outcome.result().getOutcome()).as(outcome.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat(outcome.extras().getPendingActionId()).as("a proposal").isNotNull();
      assertThat(outcome.extras().getHttpStatus()).as("no write was made").isNull();
      assertThat(outcome.result().getModelContent()).contains("Proposed, not done yet");
      assertThat(requestsFor("blog_post")).as("nothing was written").isEmpty();

      assertThat(pendingAction(ADMIN, outcome.extras().getPendingActionId()).getStatus()).isEqualTo(AssistantPendingAction.STATUS_PENDING);
      assertThat(everyToolCall()).singleElement().satisfies(row -> assertThat(row.getPendingActionId()).isEqualTo(outcome.extras().getPendingActionId()));
   }



   /*******************************************************************************
    ** The tools that read the policy's switch themselves still refuse when they
    ** are handed a context without a policy (no policy is not "every tool").
    *******************************************************************************/
   @Test
   void aToolHandedNoPolicyRefuses()
   {
      UiApiToolbox.Context noPolicy = Toolboxes.context(EDITOR, "UTC", RuntimeInternals.gateway(config.getRuntime()), null, null);
      AssistantRuntime     runtime  = config.getRuntime();
      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));

      AiToolResult data = Toolboxes.execute(runtime, noPolicy, "call-1", UiApiToolbox.LIST_TABLES, Map.of()).getResult();
      assertThat(data.getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(data.getPermissionCheck()).isEqualTo("policy:tool");

      AiToolResult knowledge = Toolboxes.search(runtime, noPolicy, "call-2", Map.of("query", "posts"), DataClassification.PUBLIC, null, null);
      assertThat(knowledge.getOutcome()).isEqualTo(AiToolOutcome.DENIED);

      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing was requested").isEmpty();
   }



   /*******************************************************************************
    ** Review fix 2: one call cannot mix two people. A person is made from a
    ** session alone (no forwarded credentials: the UI API gets that session's
    ** own id) or by the route from one HTTP request; there is no constructor
    ** that takes a session and credentials, and the service takes neither
    ** loose (see aCallerCannotSupplyAPolicy). Every request of a call is made
    ** as the call's person.
    *******************************************************************************/
   @Test
   void aSessionWithAnotherPersonsCredentialsCannotBeMade() throws Exception
   {
      assertThat(SignedInPerson.class.getConstructors()).as("no public constructor").isEmpty();
      assertThat(Arrays.stream(SignedInPerson.class.getDeclaredMethods()).filter(method -> Modifier.isPublic(method.getModifiers()) && Modifier.isStatic(method.getModifiers())))
         .as("the only ways to get a person").allSatisfy(factory ->
         {
            assertThat(factory.getParameterTypes()).as(factory.getName() + " takes a request, or the instance and a session it then has resolved; never credentials")
               .doesNotContain(UiApiCredentials.class).hasSizeLessThanOrEqualTo(2);
         });

      QSession       analyst = AssistantTestFixture.ownerSession(ANALYST, config);
      SignedInPerson person  = SignedInPerson.ofSession(config.getRuntime().getQInstance(), analyst);
      assertThat(person.session()).as("the person is the session the authentication module resolved, not the object passed in").isNotSameAs(analyst);
      assertThat(person.session().getUuid()).isEqualTo(analyst.getUuid());
      assertThat(person.credentials()).as("the session's own id is the credential").isNull();
      assertThat(person.userId()).isEqualTo(ANALYST);
      assertThat(person.toString()).contains(ANALYST);
      assertThatThrownBy(() -> SignedInPerson.ofSession(config.getRuntime().getQInstance(), null)).isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> SignedInPerson.ofRequest(null)).isInstanceOf(IllegalArgumentException.class);

      ToolCallOutcome outcome = service().execute(new ToolCall(person, "call-1", UiApiToolbox.LIST_TABLES, Map.of()), ToolCalls.scope());
      assertThat(outcome.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).isNotEmpty().allSatisfy(seen -> assertThat(seen).containsEntry("session", ANALYST));
   }



   /*******************************************************************************
    ** executeAndLog runs the call and writes its row itself, with the input
    ** redacted, for a call that ran, for one that was refused and for one whose
    ** tool threw. The caller prepares nothing.
    *******************************************************************************/
   @Test
   void executeAndLogWritesTheRowWithRedactedInputAlsoForARefusedCall() throws Exception
   {
      Map<String, Object> input = input("table", "blog_post", "filter", filter("AND", "title", "EQUALS", List.of(FAKE_SSN)));

      ToolCallOutcome ran = service().executeAndLog(ToolCalls.call(config, EDITOR, UiApiToolbox.COUNT_RECORDS, input), null, false);
      assertThat(ran.result().getOutcome()).isEqualTo(AiToolOutcome.OK);

      ToolCallOutcome threw = service().executeAndLog(ToolCalls.call(config, EDITOR, THROWING_TOOL, input("note", FAKE_SSN)), null, false);
      assertThat(threw.result().getOutcome()).isEqualTo(AiToolOutcome.ERROR);
      assertThat(threw.result().getModelContent()).doesNotContain("boom");

      policy(new AssistantPolicy().withName("default").withAllowedTools(UiApiToolbox.LIST_TABLES));
      ToolCallOutcome refused = service().executeAndLog(ToolCalls.call(config, EDITOR, UiApiToolbox.COUNT_RECORDS, input), null, false);
      assertUnknownTool(refused, UiApiToolbox.COUNT_RECORDS);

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

      AssistantToolCall threwRow = rows.get(1);
      assertThat(threwRow.getToolName()).isEqualTo(THROWING_TOOL);
      assertThat(threwRow.getOutcome()).isEqualTo("ERROR");
      assertThat(threwRow.getResultSummary()).isEqualTo("Failed");

      AssistantToolCall refusedRow = rows.get(2);
      assertThat(refusedRow.getToolName()).isEqualTo(UiApiToolbox.COUNT_RECORDS);
      assertThat(refusedRow.getOutcome()).isEqualTo("INVALID_INPUT");
      assertThat(refusedRow.getResultSummary()).isEqualTo("Unknown tool");
      assertThat(refusedRow.getInputJson()).contains("blog_post");
      assertThat(refusedRow.getHttpStatus()).isNull();

      assertThat(requestsFor("blog_post")).as("only the call that was offered reached the UI API").hasSize(1);
   }



   /*******************************************************************************
    ** A call that names no person at all is refused and, having nobody to
    ** belong to, leaves no row; so is a call with no scope.
    *******************************************************************************/
   @Test
   void aCallThatNamesNoPersonIsRefusedAndHasNoRow() throws Exception
   {
      ToolCallOutcome nobody = service().executeAndLog(new ToolCall(null, "call-1", UiApiToolbox.LIST_TABLES, Map.of()), null, false);
      assertRefused(nobody, ToolCallService.CHECK_REQUEST);

      assertThat(service().executeAndLog(null, null, false).result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertRefused(service().execute(ToolCalls.call(config, EDITOR, UiApiToolbox.LIST_TABLES, Map.of()), null), ToolCallService.CHECK_REQUEST);
      assertThat(everyToolCall()).isEmpty();
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).isEmpty();
   }



   /*******************************************************************************
    ** Review fix 3: the hard budget stops a call that no turn admitted, for the
    ** person who is over it and for nobody else, and it is read on every call:
    ** a scope that was let through before the limit is refused after it.
    *******************************************************************************/
   @Test
   void theHardBudgetIsCheckedByTheServiceOnEveryCall() throws Exception
   {
      provider.thenText("Hello.");
      runner.run(EDITOR, "Hello");
      UiApiTestServer.SCHEDULED_REQUESTS.clear();

      ToolCall      call     = ToolCalls.call(config, EDITOR, UiApiToolbox.LIST_TABLES, Map.of());
      ToolCallScope admitted = ToolCalls.scope();
      assertThat(service().execute(call, admitted).result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      UiApiTestServer.SCHEDULED_REQUESTS.clear();

      config.getBudgets().withUserDailyTokensHard(1L);
      ToolCallOutcome afterTheLimit = service().execute(call, admitted);
      assertRefused(afterTheLimit, ToolCallService.CHECK_BUDGET);
      assertThat(afterTheLimit.result().getModelContent()).contains("daily assistant usage limit");

      assertRefused(execute(EDITOR, UiApiToolbox.LIST_TABLES, Map.of()), ToolCallService.CHECK_BUDGET);
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing was requested").isEmpty();

      assertThat(execute(LIMITED, UiApiToolbox.LIST_TABLES, Map.of()).result().getPermissionCheck())
         .as("a person who has used nothing").isNotEqualTo(ToolCallService.CHECK_BUDGET);
   }



   /*******************************************************************************
    ** Review fix 4: a write with no stored pending action cannot be executed.
    ** The one way to run a write is confirm(person, id): an id that names no
    ** action of that person (none at all, or another person's) is refused, and
    ** the other person's action stays pending and unwritten.
    *******************************************************************************/
   @Test
   void aWriteWithNoStoredPendingActionOfThePersonCannotBeExecuted() throws Exception
   {
      Integer actionId = proposeAPost();
      UiApiTestServer.SCHEDULED_REQUESTS.clear();

      assertConfirmationRefused(ADMIN, 987_654, ToolCallService.ConfirmationRefused.Reason.NOT_FOUND);
      assertConfirmationRefused(ADMIN, null, ToolCallService.ConfirmationRefused.Reason.NOT_FOUND);
      assertConfirmationRefused(EDITOR, actionId, ToolCallService.ConfirmationRefused.Reason.NOT_FOUND);

      assertThat(pendingAction(ADMIN, actionId).getStatus()).isEqualTo(AssistantPendingAction.STATUS_PENDING);
      assertThat(requestsFor("blog_post")).as("nothing was written").isEmpty();
      assertThat(everyToolCall()).as("only the proposal's row").hasSize(1);
   }



   /*******************************************************************************
    ** Review fix 4: a confirm runs the stored proposal (the caller names only
    ** the person and the id), marks the action and writes its own row; it runs
    ** once.
    *******************************************************************************/
   @Test
   void aConfirmRunsTheStoredProposalOnceAndWritesItsOwnRow() throws Exception
   {
      Integer actionId = proposeAPost();
      UiApiTestServer.SCHEDULED_REQUESTS.clear();

      ToolCallService.Confirmation confirmation = service().confirm(SignedInPerson.ofSession(config.getRuntime().getQInstance(), AssistantTestFixture.sessionFor(ADMIN)), actionId);
      assertThat(confirmation.outcome().getResult().getOutcome()).as(confirmation.outcome().getResult().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat(confirmation.action().getStatus()).isEqualTo(AssistantPendingAction.STATUS_EXECUTED);
      assertThat(requestsFor("blog_post")).as("the write, as the confirming person").isNotEmpty().allSatisfy(seen -> assertThat(seen).containsEntry("session", ADMIN));

      List<AssistantToolCall> rows = everyToolCall();
      assertThat(rows).as("the proposal's row and the confirmation's").hasSize(2);
      AssistantToolCall row = rows.get(1);
      assertThat(row.getPendingActionId()).isEqualTo(actionId);
      assertThat(row.getUserId()).isEqualTo(ADMIN);
      assertThat(row.getToolName()).isEqualTo(UiApiToolbox.CREATE_RECORD);
      assertThat(row.getTableName()).isEqualTo("blog_post");
      assertThat(row.getOutcome()).isEqualTo("OK");
      assertThat(row.getResultSummary()).startsWith("Confirmed: ");
      assertThat(row.getUiApiOperation()).isEqualTo("POST /table/{tableName}");
      assertThat(row.getHttpStatus()).isBetween(200, 299);
      assertThat(row.getInputJson()).contains("Proposed in a turn");

      assertConfirmationRefused(ADMIN, actionId, ToolCallService.ConfirmationRefused.Reason.NOT_PENDING);
      assertThat(everyToolCall()).as("no second write, no second row").hasSize(2);
   }



   /*******************************************************************************
    ** Review fix 7: a confirmed action never sticks in RUNNING. A tool that
    ** throws, and stored values that cannot be read, both end in FAILED with a
    ** log row; what went wrong is not shown.
    *******************************************************************************/
   @Test
   void aConfirmWhoseToolThrowsEndsFailedWithARow() throws Exception
   {
      ToolCallOutcome proposed = service().executeAndLog(ToolCalls.call(config, EDITOR, PROPOSING_TOOL, Map.of()), null, false);
      Integer         actionId = proposed.extras().getPendingActionId();
      assertThat(actionId).isNotNull();

      ToolCallService.Confirmation confirmation = service().confirm(SignedInPerson.ofSession(config.getRuntime().getQInstance(), AssistantTestFixture.sessionFor(EDITOR)), actionId);
      assertThat(confirmation.outcome().getResult().getOutcome()).isEqualTo(AiToolOutcome.ERROR);
      assertThat(confirmation.outcome().getResult().getModelContent()).doesNotContain("boom");
      assertThat(confirmation.action().getStatus()).isEqualTo(AssistantPendingAction.STATUS_FAILED);
      assertThat(pendingAction(EDITOR, actionId).getStatus()).isEqualTo(AssistantPendingAction.STATUS_FAILED);

      List<AssistantToolCall> rows = everyToolCall();
      assertThat(rows).hasSize(2);
      assertThat(rows.get(1).getPendingActionId()).isEqualTo(actionId);
      assertThat(rows.get(1).getOutcome()).isEqualTo("ERROR");
      assertThat(rows.get(1).getResultSummary()).isEqualTo("Confirmed: Failed");
      assertThat(rows.get(1).getResultJson()).doesNotContain("boom");

      ///////////////////////////////////////////////////////////////////////
      // stored values that are not JSON any more                          //
      ///////////////////////////////////////////////////////////////////////
      Integer unreadable = service().executeAndLog(ToolCalls.call(config, EDITOR, PROPOSING_TOOL, Map.of()), null, false).extras().getPendingActionId();
      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      try
      {
         config.getRuntime().getStore().updateFields(AssistantPendingAction.TABLE_NAME, new QRecord().withValue("id", unreadable).withValue("paramsJson", "{not json"));
      }
      finally
      {
         QContext.clear();
      }
      ToolCallService.Confirmation second = service().confirm(SignedInPerson.ofSession(config.getRuntime().getQInstance(), AssistantTestFixture.sessionFor(EDITOR)), unreadable);
      assertThat(second.outcome().getResult().getOutcome()).isEqualTo(AiToolOutcome.ERROR);
      assertThat(pendingAction(EDITOR, unreadable).getStatus()).isEqualTo(AssistantPendingAction.STATUS_FAILED);
      assertThat(everyToolCall()).filteredOn(row -> unreadable.equals(row.getPendingActionId()) && "ERROR".equals(row.getOutcome())).hasSize(1);
   }



   /*******************************************************************************
    ** A write the person confirms while the kill switch is on is refused before
    ** the pending action is claimed, so it stays pending and can be confirmed
    ** once the switch is off; through the route and by the service itself.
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
      QContext.clear();

      assertConfirmationRefused(ADMIN, actionId, ToolCallService.ConfirmationRefused.Reason.KILL_SWITCH);
      assertThat(pendingAction(ADMIN, actionId).getStatus()).isEqualTo(AssistantPendingAction.STATUS_PENDING);
      assertThat(requestsFor("blog_post")).as("nothing was written").isEmpty();
   }



   /*******************************************************************************
    ** So is a confirmation of a tool the policy has switched off since the
    ** write was proposed.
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
      QContext.clear();

      assertConfirmationRefused(ADMIN, actionId, ToolCallService.ConfirmationRefused.Reason.NOT_ALLOWED);
      assertThat(pendingAction(ADMIN, actionId).getStatus()).isEqualTo(AssistantPendingAction.STATUS_PENDING);
   }



   /*******************************************************************************
    ** With no chat turn around the call, the service itself requires assistant
    ** access, and checks it before the kill switch: a person without access is
    ** told so even while the switch is on. A confirmation needs it too.
    *******************************************************************************/
   @Test
   void assistantAccessIsRequiredByTheService() throws Exception
   {
      assertRefused(execute(NO_ACCESS, UiApiToolbox.LIST_TABLES, Map.of()), ToolCallService.CHECK_ACCESS);

      policy(new AssistantPolicy().withName("default").withKillSwitch(true));
      assertRefused(execute(NO_ACCESS, UiApiToolbox.LIST_TABLES, Map.of()), ToolCallService.CHECK_ACCESS);

      assertConfirmationRefused(NO_ACCESS, 1, ToolCallService.ConfirmationRefused.Reason.NO_ACCESS);
      assertThatThrownBy(() -> service().confirm(null, 1)).isInstanceOfSatisfying(ToolCallService.ConfirmationRefused.class,
         e -> assertThat(e.getReason()).isEqualTo(ToolCallService.ConfirmationRefused.Reason.NO_ACCESS));

      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing was requested").isEmpty();
   }



   /*******************************************************************************
    ** The kill switch stops a call that no turn admitted.
    *******************************************************************************/
   @Test
   void theKillSwitchIsCheckedByTheService() throws Exception
   {
      assertThat(execute(EDITOR, UiApiToolbox.LIST_TABLES, Map.of()).result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      UiApiTestServer.SCHEDULED_REQUESTS.clear();

      policy(new AssistantPolicy().withName("default").withKillSwitch(true));
      ToolCallOutcome outcome = execute(EDITOR, UiApiToolbox.LIST_TABLES, Map.of());
      assertRefused(outcome, ToolCallService.CHECK_KILL_SWITCH);
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing was requested").isEmpty();
   }



   /*******************************************************************************
    ** Review fix 8: the scope is checked, not believed. A call that names
    ** another person's conversation, or a turn that is not the person's, is
    ** refused before anything is requested, and its row does not carry the
    ** other person's conversation. The person's own conversation is accepted
    ** and is on the row.
    *******************************************************************************/
   @Test
   void aScopeNamingSomeoneElsesConversationIsRefused() throws Exception
   {
      Integer editors  = conversationOf(EDITOR);
      Integer analysts = conversationOf(ANALYST);

      ToolCallOutcome someoneElses = service().executeAndLog(ToolCalls.call(config, ANALYST, UiApiToolbox.LIST_TABLES, Map.of()), editors, false);
      assertRefused(someoneElses, ToolCallService.CHECK_REQUEST);
      assertThat(someoneElses.result().getModelContent()).contains("not this person's");

      assertRefused(service().execute(ToolCalls.call(config, ANALYST, UiApiToolbox.LIST_TABLES, Map.of()), ToolCalls.scope(editors, null)), ToolCallService.CHECK_REQUEST);
      assertRefused(service().execute(ToolCalls.call(config, ANALYST, UiApiToolbox.LIST_TABLES, Map.of()), ToolCalls.scope(analysts, 987_654)), ToolCallService.CHECK_REQUEST);
      assertRefused(service().execute(ToolCalls.call(config, ANALYST, UiApiToolbox.LIST_TABLES, Map.of()), ToolCalls.scope(null, 987_654)), ToolCallService.CHECK_REQUEST);
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing was requested").isEmpty();

      ToolCallOutcome own = service().executeAndLog(ToolCalls.call(config, ANALYST, UiApiToolbox.LIST_TABLES, Map.of()), analysts, false);
      assertThat(own.result().getOutcome()).isEqualTo(AiToolOutcome.OK);

      List<AssistantToolCall> rows = everyToolCall();
      assertThat(rows).hasSize(2).allSatisfy(row -> assertThat(row.getUserId()).isEqualTo(ANALYST));
      assertThat(rows.get(0).getConversationId()).as("a refused call's row never names another person's conversation").isNull();
      assertThat(rows.get(0).getOutcome()).isEqualTo("DENIED");
      assertThat(rows.get(1).getConversationId()).isEqualTo(analysts);
      assertThat(rows.get(1).getClientChannel()).isEqualTo("assistant");
   }



   /*******************************************************************************
    ** Review fix 9: a tool family registered after the QBit was produced would
    ** never be in the registry; the config says so instead of ignoring it.
    *******************************************************************************/
   @Test
   void aToolFamilyRegisteredAfterTheQBitIsProducedIsRefused()
   {
      assertThat(config.getRuntime()).isNotNull();
      assertThatThrownBy(() -> config.withToolFamily(new ThrowingFamily())).isInstanceOf(IllegalStateException.class).hasMessageContaining("before the QBit is produced");
      assertThat(config.getToolFamilies()).hasSize(1);

      assertThat(new AssistantQBitConfig().withToolFamily(new ThrowingFamily()).getToolFamilies()).hasSize(1);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private ToolCallService service()
   {
      return (config.getRuntime().getToolCalls());
   }



   /*******************************************************************************
    ** A call of a person's, in a scope of its own, with no turn and no row.
    *******************************************************************************/
   private ToolCallOutcome execute(String person, String toolName, Map<String, Object> input)
   {
      return (service().execute(ToolCalls.call(config, person, toolName, input), ToolCalls.scope()));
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
    ** A confirmation the service refuses, for that reason.
    *******************************************************************************/
   private void assertConfirmationRefused(String person, Integer actionId, ToolCallService.ConfirmationRefused.Reason reason)
   {
      assertThatThrownBy(() -> service().confirm(SignedInPerson.ofSession(config.getRuntime().getQInstance(), AssistantTestFixture.sessionFor(person)), actionId))
         .isInstanceOfSatisfying(ToolCallService.ConfirmationRefused.class, e -> assertThat(e.getReason()).isEqualTo(reason));
   }



   /*******************************************************************************
    ** Let the assistant write to a table.
    *******************************************************************************/
   private void writable(String tableName) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(ADMIN));
      try
      {
         config.getRuntime().getStore().insert(new AssistantDataAccess().withObjectType(AssistantDataAccess.TYPE_TABLE).withObjectName(tableName).withMode(DataAccessMode.READ_WRITE.name()));
         config.getRuntime().getDataAccessService().invalidate();
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** A write the administrator's turn proposed: the pending action's id.
    *******************************************************************************/
   private Integer proposeAPost() throws Exception
   {
      writable("blog_post");
      provider.thenToolUse(UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "Proposed in a turn", "status", "DRAFT"))).thenText("Please confirm.");
      TurnRunner.Outcome outcome = runner.run(ADMIN, "Create a draft post");
      assertThat(outcome.toolCalls()).hasSize(1);
      assertThat(outcome.toolCalls().get(0).getPendingActionId()).isNotNull();
      return (outcome.toolCalls().get(0).getPendingActionId());
   }



   /*******************************************************************************
    ** A new conversation of a person's: its id.
    *******************************************************************************/
   private Integer conversationOf(String person) throws Exception
   {
      QSession session = AssistantTestFixture.sessionFor(person);
      QContext.init(qInstance, session);
      try
      {
         return (((Number) new AssistantApi(config.getRuntime(), session).createConversation(Map.of("title", "Of " + person)).get("id")).intValue());
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** A person's pending action, as it is stored now.
    *******************************************************************************/
   private AssistantPendingAction pendingAction(String person, Integer actionId) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(person, config));
      try
      {
         return (config.getRuntime().getStore().getPendingAction(person, actionId));
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** The requests the UI API server saw for a table.
    *******************************************************************************/
   private static List<Map<String, String>> requestsFor(String tableName)
   {
      return (UiApiTestServer.SCHEDULED_REQUESTS.stream().filter(request -> request.get("path").contains("/table/" + tableName) && !request.get("path").contains("/metaData/")).toList());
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
    ** A registered family with two tools: one that throws, and one that
    ** proposes a write whose confirmation throws.
    *******************************************************************************/
   private static final class ThrowingFamily implements ToolFamily
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<AssistantTool> tools(AssistantRuntime runtime)
      {
         return (List.of(new TestTool(THROWING_TOOL), new TestTool(PROPOSING_TOOL)));
      }
   }



   /*******************************************************************************
    ** One of the family's tools.
    *******************************************************************************/
   private static final class TestTool implements AssistantTool
   {
      private final String name;



      /*******************************************************************************
       **
       *******************************************************************************/
      private TestTool(String name)
      {
         this.name = name;
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String name()
      {
         return (name);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ToolKind kind()
      {
         return (PROPOSING_TOOL.equals(name) ? ToolKind.PROPOSE : ToolKind.READ);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<ToolCheck> checks()
      {
         return (PROPOSING_TOOL.equals(name) ? List.of(ToolCheck.TOOL_SWITCH, ToolCheck.CONFIRMATION) : List.of(ToolCheck.TOOL_SWITCH));
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ModelToolDefinition definition(ToolOffer offer)
      {
         return (offer.allows(name) ? new ModelToolDefinition().withName(name).withDescription("For tests.").withStrict(false).withInputSchema(Map.of("type", "object")) : null);
      }



      /*******************************************************************************
       ** One throws; the other proposes a write in the store the service gave it.
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         if(THROWING_TOOL.equals(name))
         {
            throw (new IllegalStateException("boom"));
         }
         try
         {
            Integer actionId = request.context().pendingActions().propose(new UiApiToolbox.ProposedWrite(request.toolCallId(), name, "POST /nowhere", "blog_post", null, Map.of("title", "x"), "A write whose confirmation throws"));
            AiToolResult result = new AiToolResult().withToolCallId(request.toolCallId()).withToolName(name).withOutcome(AiToolOutcome.OK).withSummary("Proposed").withModelContent("Proposed.");
            return (ToolCallOutcome.of(UiApiToolbox.Outcome.of(result, "POST /nowhere", null, actionId)));
         }
         catch(QException e)
         {
            throw (new IllegalStateException(e));
         }
      }



      /*******************************************************************************
       ** The confirmation of the proposing tool's write throws.
       *******************************************************************************/
      @Override
      public UiApiToolbox.Outcome executeConfirmed(ConfirmedToolCall call)
      {
         throw (new IllegalStateException("boom"));
      }
   }
}
