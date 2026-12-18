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


import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.api.AssistantApiException;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantPolicy;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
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
 ** One tool call of the chat goes through the checks it always went through,
 ** in the order it always did, whichever family the registry hands it to:
 **
 ** 1. the person must hold assistant access (before the kill switch, and
 **    before a model is called or anything is logged);
 ** 2. the tool must be offered (the policy's allowed tools);
 ** 3. the assistant's data access for the table;
 ** 4. the /qqq/v1 operation, with the person's own session: its refusal is the
 **    tool's refusal;
 ** 5. a write waits for the person's confirmation and then runs with the
 **    confirming session.
 **
 ** A refused call leaves the tool-call log row it always left, and an earlier
 ** check refuses before a later one is reached: the UI API test server sees
 ** every request the assistant makes, so "nothing ran" is what it did not see.
 *******************************************************************************/
class ToolCallChecksTest extends BaseAssistantTest
{
   /*******************************************************************************
    **
    *******************************************************************************/
   @BeforeEach
   void forgetEarlierRequests()
   {
      UiApiTestServer.SCHEDULED_REQUESTS.clear();
   }



   /*******************************************************************************
    ** Without assistant access nothing starts: no conversation, no model call,
    ** no UI API request, no log row. The permission is checked before the
    ** policy: with the kill switch on, that person is still told "no access",
    ** and a person with access is told the assistant is switched off.
    *******************************************************************************/
   @Test
   void aPersonWithoutAssistantAccessIsRefusedBeforeAnythingRuns() throws Exception
   {
      provider.thenToolUse(UiApiToolbox.COUNT_RECORDS, input("table", "blog_post", "filter", filter("AND"))).thenText("never");

      assertThatThrownBy(() -> runner.run(NO_ACCESS, "How many posts are there?"))
         .isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.getStatus()).isEqualTo(403));

      policy(new AssistantPolicy().withName("default").withKillSwitch(true));
      assertThatThrownBy(() -> runner.run(NO_ACCESS, "How many posts are there?"))
         .isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.getStatus()).isEqualTo(403));
      assertThatThrownBy(() -> runner.run(EDITOR, "How many posts are there?"))
         .isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.getCode()).isEqualTo("KILL_SWITCH"));

      assertThat(provider.getRequests()).as("no model was called").isEmpty();
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("no UI API request was made").isEmpty();
      assertThat(everyToolCall()).as("nothing was logged").isEmpty();
   }



   /*******************************************************************************
    ** A tool the policy does not allow is not offered, and a call to it is
    ** refused before the tool is reached: no request, and the row of an unknown
    ** tool (no permission check, no operation, no status).
    *******************************************************************************/
   @Test
   void aToolThePolicySwitchedOffIsRefusedBeforeItRunsAndLogged() throws Exception
   {
      policy(new AssistantPolicy().withName("default").withAllowedTools(UiApiToolbox.LIST_TABLES));
      provider.thenToolUse(UiApiToolbox.COUNT_RECORDS, input("table", "blog_post", "filter", filter("AND"))).thenText("I cannot count them.");

      TurnRunner.Outcome outcome = runner.run(EDITOR, "How many posts are there?");

      assertThat(provider.getRequests().get(0).getTools()).extracting(tool -> tool.getName()).doesNotContain(UiApiToolbox.COUNT_RECORDS).contains(UiApiToolbox.LIST_TABLES);
      assertThat(requestsFor("blog_post")).isEmpty();
      assertThat(outcome.toolCalls()).hasSize(1);
      AssistantToolCall row = outcome.toolCalls().get(0);
      assertThat(row.getToolName()).isEqualTo(UiApiToolbox.COUNT_RECORDS);
      assertThat(row.getUserId()).isEqualTo(EDITOR);
      assertThat(row.getOutcome()).isEqualTo("INVALID_INPUT");
      assertThat(row.getResultSummary()).isEqualTo("Unknown tool");
      assertThat(row.getResultJson()).isEqualTo("Unknown tool \"count_records\". Use only the tools provided.");
      assertThat(row.getPermissionCheck()).isNull();
      assertThat(row.getUiApiOperation()).isNull();
      assertThat(row.getHttpStatus()).isNull();
      assertThat(row.getClientChannel()).isEqualTo("assistant/" + outcome.turnId());
   }



   /*******************************************************************************
    ** The assistant's data access is checked before the person's request is
    ** made: on a table the assistant may not use, a person who could read it on
    ** screen and one who could not get the same refusal, and no request is made.
    *******************************************************************************/
   @Test
   void dataAccessRefusesBeforeThePersonsRequestIsMade() throws Exception
   {
      setAccess("page", DataAccessMode.NONE);
      for(String person : List.of(EDITOR, LIMITED))
      {
         provider.thenToolUse(UiApiToolbox.GET_RECORD, input("table", "page", "id", "12")).thenText("I cannot open it.");

         TurnRunner.Outcome outcome = runner.run(person, "Open page 12");

         assertThat(requestsFor("page")).as(person).isEmpty();
         assertThat(outcome.toolCalls()).as(person).hasSize(1);
         AssistantToolCall row = outcome.toolCalls().get(0);
         assertThat(row.getUserId()).isEqualTo(person);
         assertThat(row.getOutcome()).as(person).isEqualTo("DENIED");
         assertThat(row.getPermissionCheck()).as(person).isEqualTo("dataAccess:NONE");
         assertThat(row.getTableName()).isEqualTo("page");
         assertThat(row.getUiApiOperation()).isEqualTo("GET /table/{tableName}/{primaryKey}");
         assertThat(row.getHttpStatus()).as("no request is made").isNull();
      }
   }



   /*******************************************************************************
    ** Past the assistant's own checks the call is the person's own request: it
    ** carries that person's session and the assistant's channel label, and what
    ** the operation answers that person is what the tool answers (a refusal for
    ** one who may not read the table on screen, the count for one who may).
    *******************************************************************************/
   @Test
   void aCallRunsAsThePersonAndItsRefusalIsTheOperationsOwn() throws Exception
   {
      provider.thenToolUse(UiApiToolbox.COUNT_RECORDS, input("table", "blog_post", "filter", filter("AND"))).thenText("I cannot count them.");
      TurnRunner.Outcome refused = runner.run(ANALYST, "How many posts are there?");

      assertThat(requestsFor("blog_post")).hasSize(1);
      assertThat(requestsFor("blog_post").get(0)).containsEntry("session", ANALYST).containsEntry("client", "assistant/" + refused.turnId());
      assertThat(requestsFor("blog_post").get(0).get("path")).endsWith("/table/blog_post/count");
      AssistantToolCall refusedRow = refused.toolCalls().get(0);
      assertThat(refusedRow.getUserId()).isEqualTo(ANALYST);
      assertThat(refusedRow.getOutcome()).isEqualTo("DENIED");
      assertThat(refusedRow.getHttpStatus()).isEqualTo(403);
      assertThat(refusedRow.getPermissionCheck()).startsWith("uiApi:").endsWith(":403");
      assertThat(refusedRow.getUiApiOperation()).isEqualTo("POST /table/{tableName}/count");
      assertThat(refusedRow.getClientChannel()).isEqualTo("assistant/" + refused.turnId());

      UiApiTestServer.SCHEDULED_REQUESTS.clear();
      provider.thenToolUse(UiApiToolbox.COUNT_RECORDS, input("table", "blog_post", "filter", filter("AND"))).thenText("There are some.");
      TurnRunner.Outcome allowed = runner.run(EDITOR, "How many posts are there?");

      assertThat(requestsFor("blog_post")).hasSize(1);
      assertThat(requestsFor("blog_post").get(0)).containsEntry("session", EDITOR).containsEntry("client", "assistant/" + allowed.turnId());
      AssistantToolCall allowedRow = allowed.toolCalls().get(0);
      assertThat(allowedRow.getUserId()).isEqualTo(EDITOR);
      assertThat(allowedRow.getOutcome()).isEqualTo("OK");
      assertThat(allowedRow.getHttpStatus()).isEqualTo(200);
      assertThat(allowedRow.getPermissionCheck()).startsWith("uiApi:").endsWith(":200");
   }



   /*******************************************************************************
    ** A write is only proposed in the turn (a pending action, its log row, no
    ** request); the person's confirmation then runs it once with the confirming
    ** session, and leaves the "Confirmed" row.
    *******************************************************************************/
   @Test
   void aWriteWaitsForThePersonAndRunsWithTheConfirmingSession() throws Exception
   {
      setAccess("blog_post", DataAccessMode.READ_WRITE);
      provider.thenToolUse(UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "Proposed in a turn", "status", "DRAFT"))).thenText("Please confirm.");

      TurnRunner.Outcome outcome = runner.run(ADMIN, "Create a draft post");

      assertThat(requestsFor("blog_post")).as("nothing runs before the confirmation").isEmpty();
      assertThat(outcome.toolCalls()).hasSize(1);
      AssistantToolCall proposed = outcome.toolCalls().get(0);
      assertThat(proposed.getOutcome()).isEqualTo("OK");
      assertThat(proposed.getPendingActionId()).isNotNull();
      assertThat(proposed.getPermissionCheck()).isEqualTo("pending:" + proposed.getPendingActionId());
      assertThat(proposed.getUiApiOperation()).isEqualTo("POST /table/{tableName}");
      assertThat(proposed.getHttpStatus()).isNull();

      QContext.init(qInstance, AssistantTestFixture.sessionFor(ADMIN));
      Map<String, Object> confirmed = new AssistantApi(config.getRuntime(), QContext.getQSession()).confirmAction(proposed.getPendingActionId());
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED).containsEntry("outcome", "OK");

      assertThat(requestsFor("blog_post")).hasSize(1);
      assertThat(requestsFor("blog_post").get(0)).containsEntry("session", ADMIN).containsEntry("client", "assistant/" + outcome.turnId());
      assertThat(requestsFor("blog_post").get(0).get("path")).endsWith("/table/blog_post");

      List<AssistantToolCall> rows = runner.toolCalls(ADMIN, outcome.turnId());
      assertThat(rows).hasSize(2);
      AssistantToolCall ran = rows.stream().filter(row -> row.getHttpStatus() != null).findFirst().orElseThrow();
      assertThat(ran.getToolName()).isEqualTo(UiApiToolbox.CREATE_RECORD);
      assertThat(ran.getUserId()).isEqualTo(ADMIN);
      assertThat(ran.getResultSummary()).startsWith("Confirmed: ");
      assertThat(ran.getOutcome()).isEqualTo("OK");
      assertThat(ran.getHttpStatus()).isBetween(200, 299);
      assertThat(ran.getUiApiOperation()).isEqualTo("POST /table/{tableName}");
      assertThat(ran.getPendingActionId()).isEqualTo(proposed.getPendingActionId());
      assertThat(ran.getTableName()).isEqualTo("blog_post");
      assertThat(ran.getClientChannel()).isEqualTo("assistant/" + outcome.turnId());
   }



   /*******************************************************************************
    ** The requests the UI API server saw for a table.
    *******************************************************************************/
   private static List<Map<String, String>> requestsFor(String tableName)
   {
      return (UiApiTestServer.SCHEDULED_REQUESTS.stream().filter(request -> request.get("path").contains("/table/" + tableName) && !request.get("path").contains("/metaData/")).toList());
   }



   /*******************************************************************************
    ** Every tool-call log row there is, whoever it belongs to.
    *******************************************************************************/
   private List<AssistantToolCall> everyToolCall() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(ADMIN));
      try
      {
         return (config.getRuntime().getStore().query(AssistantToolCall.TABLE_NAME, new QQueryFilter(), AssistantToolCall.class));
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
