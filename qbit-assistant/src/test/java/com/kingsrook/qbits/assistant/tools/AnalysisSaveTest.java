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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.RuntimeInternals;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.engine.MessageParts;
import com.kingsrook.qbits.assistant.engine.PolicyService;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantMessage;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.spi.ModelMessage;
import com.kingsrook.qbits.assistant.spi.ModelPart;
import com.kingsrook.qbits.assistant.spi.ModelRequest;
import com.kingsrook.qbits.assistant.testing.AnalysisTestFixture;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** save_analysis against the released data-analysis qbit served by the real
 ** UI API: one confirmation card for the saved analysis and its schedule,
 ** nothing created before the confirmation, both records created with the
 ** confirming user's session, the outcome told to the conversation, and a
 ** schedule that could not run refused with what is missing.
 *******************************************************************************/
class AnalysisSaveTest extends BaseAssistantTest
{
   private static final String SAVED    = AnalysisTools.SAVED_TABLE;
   private static final String SCHEDULE = AnalysisTools.SCHEDULE_TABLE;

   private final HttpClient   client   = HttpClient.newHttpClient();
   private final List<String> blockers = new CopyOnWriteArrayList<>();



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   protected AssistantTestFixture.InstanceCustomizer instanceCustomizer()
   {
      return (AnalysisTestFixture::customizeScheduled);
   }



   /*******************************************************************************
    ** The host's scheduled delivery check: what this test says is missing.
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.withScheduledDeliveryCheck(() -> new ArrayList<>(blockers));
   }



   /*******************************************************************************
    ** The print jobs, and an administrator who lets the assistant write saved
    ** analyses and schedules.
    *******************************************************************************/
   @BeforeEach
   void seed() throws Exception
   {
      AnalysisTestFixture.seed(qInstance);
      setAccess(SAVED, DataAccessMode.READ_WRITE);
      setAccess(SCHEDULE, DataAccessMode.READ_WRITE);
   }



   /*******************************************************************************
    ** The target sentence, as tool calls: one card lists the saved analysis, the
    ** schedule and the numbers right now; nothing exists until the user
    ** confirms; then both records exist, owned by and emailed to that user, and
    ** the saved definition runs (the relative date included).
    *******************************************************************************/
   @Test
   void oneConfirmationCreatesTheAnalysisAndItsSchedule() throws Exception
   {
      UiApiToolbox.Outcome proposed = tool(AnalysisTestFixture.REPORTER, PolicyService.ToolPolicy.defaults(), lastDayByFormat("09:00", "America/Chicago"));
      assertThat(proposed.getResult().getOutcome()).as(proposed.getResult().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat(proposed.getPendingActionId()).isNotNull();
      assertThat(count(SAVED)).as("nothing is created before the confirmation").isZero();
      assertThat(count(SCHEDULE)).isZero();

      Map<String, Object> render = proposed.getResult().getRender();
      assertThat(render).containsEntry("type", "pending_action").containsEntry("actionId", proposed.getPendingActionId()).containsEntry("toolName", "create_record")
         .containsEntry("summary", "Save the analysis \"Printed documents by format\" and email it to you every day at 09:00 (America/Chicago)");
      assertThat(changes(render)).containsEntry("Saved analysis", "Printed documents by format").containsEntry("Shows", "Count by Format of Print Job")
         .containsEntry("Filter", "Printed At greater than or equals NOW-1 DAYS").containsEntry("Schedule", "Every day at 09:00 (America/Chicago)").containsEntry("Emailed to", "You")
         .containsEntry("Right now", "PDF: " + AnalysisTestFixture.PDF_LAST_DAY + "; ZPL: " + AnalysisTestFixture.ZPL_LAST_DAY + " (total " + (AnalysisTestFixture.ZPL_LAST_DAY + AnalysisTestFixture.PDF_LAST_DAY) + ")");
      assertThat(proposed.getResult().getModelContent()).contains("Proposed, not done yet").contains("Nothing has been created");

      Map<String, Object> confirmed = confirm(AnalysisTestFixture.REPORTER, proposed.getPendingActionId());
      assertThat(confirmed).as(String.valueOf(confirmed)).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED).containsEntry("outcome", "OK");

      Map<String, Object> saved = onlyRecord(SAVED);
      assertThat(saved).containsEntry("name", "Printed documents by format").containsEntry("table_name", AnalysisTestFixture.TABLE).containsEntry("kind", "PIVOT")
         .containsEntry("owner_user_id", AnalysisTestFixture.REPORTER).containsEntry("shared", false);
      assertThat(String.valueOf(confirmed.get("href"))).isEqualTo("/app/" + SAVED + "/" + saved.get("id"));
      assertThat(String.valueOf(confirmed.get("message"))).contains("/app/" + SAVED + "/" + saved.get("id")).contains("/app/" + SCHEDULE + "/");

      Map<String, Object> schedule = onlyRecord(SCHEDULE);
      assertThat(schedule).containsEntry("saved_id", saved.get("id")).containsEntry("frequency", "DAILY").containsEntry("time", "09:00").containsEntry("time_zone", "America/Chicago")
         .containsEntry("format", "HTML_SUMMARY").containsEntry("recipients", "[\"" + AnalysisTestFixture.REPORTER + "\"]").containsEntry("enabled", true);
      assertThat(schedule.get("next_run_at")).as("the qbit computed the next 9am").isNotNull();

      ///////////////////////////////////////////////////////////////////
      // the stored definition is what the Analyses screen runs: the   //
      // last day's jobs, by format                                    //
      ///////////////////////////////////////////////////////////////////
      HttpResponse<String> run = ui("POST", "/qbit/data-analysis/saved/" + saved.get("id") + "/run", AnalysisTestFixture.REPORTER, "{}");
      assertThat(run.statusCode()).as(run.body()).isEqualTo(200);
      assertThat(run.body()).contains("\"ZPL\"").contains("\"PDF\"");

      List<AssistantToolCall> log = toolCalls(proposed.getPendingActionId());
      assertThat(log).hasSize(1);
      assertThat(log.get(0).getToolName()).isEqualTo(AnalysisTools.SAVE_ANALYSIS);
      assertThat(log.get(0).getUiApiOperation()).isEqualTo("POST /table/{tableName}");
      assertThat(log.get(0).getHttpStatus()).isBetween(200, 299);
   }



   /*******************************************************************************
    ** Never without the confirmation (no policy can switch it off, for this
    ** tool or any other); and saving alone needs no schedule.
    *******************************************************************************/
   @Test
   void alwaysAProposalAndSavingAloneWorks() throws Exception
   {
      Map<String, Object>  in       = lastDayByFormat(null, null);
      UiApiToolbox.Outcome proposed = tool(AnalysisTestFixture.REPORTER, PolicyService.ToolPolicy.defaults(), in);
      assertThat(proposed.getResult().getOutcome()).as(proposed.getResult().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat(proposed.getPendingActionId()).isNotNull();
      assertThat(count(SAVED)).isZero();
      assertThat(changes(proposed.getResult().getRender())).doesNotContainKeys("Schedule", "Emailed to");

      assertThat(confirm(AnalysisTestFixture.REPORTER, proposed.getPendingActionId())).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(count(SAVED)).isEqualTo(1);
      assertThat(count(SCHEDULE)).isZero();
   }



   /*******************************************************************************
    ** A schedule that could never run is refused when it is proposed, with what
    ** is missing in the host's own words, and nothing is proposed or created.
    ** The same check runs again at confirmation.
    *******************************************************************************/
   @Test
   void aScheduleThatCouldNotRunIsRefusedWithTheReason() throws Exception
   {
      blockers.add("the application has no service account to run schedules for signed-out users (QQQ_SERVICE_DATA_ANALYSIS_USERNAME)");
      UiApiToolbox.Outcome refused = tool(AnalysisTestFixture.REPORTER, null, lastDayByFormat("09:00", "America/Chicago"));
      assertThat(refused.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(refused.getPendingActionId()).isNull();
      assertThat(refused.getHttpStatus()).as("no request is made").isNull();
      assertThat(refused.getResult().getModelContent()).contains("it would never run").contains("QQQ_SERVICE_DATA_ANALYSIS_USERNAME").contains("without a schedule");
      assertThat(count(SAVED)).isZero();

      //////////////////////////////////////////////////////////////////////
      // proposed while it could run; the prerequisite goes away before    //
      // the user confirms: nothing is created                            //
      //////////////////////////////////////////////////////////////////////
      blockers.clear();
      UiApiToolbox.Outcome proposed = tool(AnalysisTestFixture.REPORTER, null, lastDayByFormat("9:00", "America/Chicago"));
      assertThat(proposed.getPendingActionId()).isNotNull();
      blockers.add("no mail provider is configured");
      Map<String, Object> confirmed = confirm(AnalysisTestFixture.REPORTER, proposed.getPendingActionId());
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("outcome", "DENIED");
      assertThat(String.valueOf(confirmed.get("message"))).contains("Nothing was created").contains("no mail provider is configured");
      assertThat(count(SAVED)).isZero();
      assertThat(count(SCHEDULE)).isZero();
   }



   /*******************************************************************************
    ** The assistant only narrows, and the user's own permissions decide: without
    ** the administrator's READ_WRITE the tool is not offered and refuses; a user
    ** who may not create saved analyses gets no card; a time with no time zone,
    ** or an invalid one, is sent back to be asked about, never guessed.
    *******************************************************************************/
   @Test
   void refusals() throws Exception
   {
      assertThat(toolNames()).contains(AnalysisTools.SAVE_ANALYSIS);

      UiApiToolbox.Outcome noPermission = tool(AnalysisTestFixture.GROUPER, null, lastDayByFormat(null, null));
      assertThat(noPermission.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(noPermission.getPendingActionId()).isNull();
      assertThat(noPermission.getResult().getModelContent()).contains("do not have permission to create");

      UiApiToolbox.Outcome noAnalyze = tool(AnalysisTestFixture.VIEWER, null, lastDayByFormat(null, null));
      assertThat(noAnalyze.getResult().getOutcome()).isIn(AiToolOutcome.DENIED, AiToolOutcome.NOT_FOUND);
      assertThat(noAnalyze.getPendingActionId()).isNull();

      for(String[] bad : new String[][] { { "09:00", null }, { "09:00", "Central" }, { "9am", "America/Chicago" }, { "25:00", "America/Chicago" } })
      {
         UiApiToolbox.Outcome invalid = tool(AnalysisTestFixture.REPORTER, null, lastDayByFormat(bad[0], bad[1] == null ? "" : bad[1]));
         assertThat(invalid.getResult().getOutcome()).as(bad[0] + " " + bad[1]).isEqualTo(AiToolOutcome.INVALID_INPUT);
         assertThat(invalid.getPendingActionId()).isNull();
      }
      assertThat(tool(AnalysisTestFixture.REPORTER, null, lastDayByFormat("09:00", "")).getResult().getModelContent()).contains("ask them; do not guess");

      Map<String, Object> hidden = lastDayByFormat(null, null);
      hidden.put("groupBy", List.of(Map.of("field", "operatorNote")));
      assertThat(tool(AnalysisTestFixture.REPORTER, null, hidden).getResult().getOutcome()).isEqualTo(AiToolOutcome.INVALID_INPUT);

      setAccess(SCHEDULE, DataAccessMode.READ);
      UiApiToolbox.Outcome readOnlySchedules = tool(AnalysisTestFixture.REPORTER, null, lastDayByFormat("09:00", "America/Chicago"));
      assertThat(readOnlySchedules.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(readOnlySchedules.getResult().getModelContent()).contains("assistant access READ").contains("administrator setting");

      setAccess(SAVED, DataAccessMode.READ);
      assertThat(toolNames()).doesNotContain(AnalysisTools.SAVE_ANALYSIS).contains(AnalysisTools.ANALYZE_RECORDS);
      UiApiToolbox.Outcome readOnly = tool(AnalysisTestFixture.REPORTER, null, lastDayByFormat(null, null));
      assertThat(readOnly.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(readOnly.getResult().getModelContent()).contains("assistant access READ").contains("administrator setting");

      assertThat(count(SAVED)).isZero();
      assertThat(count(SCHEDULE)).isZero();
   }



   /*******************************************************************************
    ** A whole conversation: the model analyzes and proposes in one turn; the
    ** user confirms; the outcome appears in the thread as a message of the
    ** assistant with links to both records, and the next question's request
    ** tells the model what was done. Before this, a confirmed action never
    ** reached the conversation, so anything after a confirmation stalled.
    *******************************************************************************/
   @Test
   void aConfirmedActionIsToldToTheConversation() throws Exception
   {
      Map<String, Object> in = lastDayByFormat("09:00", "America/Chicago");
      provider.thenToolUse(AnalysisTools.ANALYZE_RECORDS, input("table", in.get("table"), "groupBy", in.get("groupBy"), "filter", in.get("filter")))
         .thenToolUse(AnalysisTools.SAVE_ANALYSIS, in)
         .thenText("I prepared the report and its 9am email. Please confirm it on the card.");
      TurnRunner.Outcome first = runner.run(AnalysisTestFixture.REPORTER, "Create a report of printed documents from the last day by format and email it to me each morning at 9am Central");
      assertThat(first.end()).containsEntry("status", "COMPLETE");
      assertThat(first.toolCalls()).extracting(AssistantToolCall::getToolName).containsExactly(AnalysisTools.ANALYZE_RECORDS, AnalysisTools.SAVE_ANALYSIS);
      Integer actionId = first.toolCalls().get(1).getPendingActionId();
      assertThat(actionId).isNotNull();
      assertThat(count(SAVED)).isZero();

      assertThat(confirm(AnalysisTestFixture.REPORTER, actionId)).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      Object savedId    = onlyRecord(SAVED).get("id");
      Object scheduleId = onlyRecord(SCHEDULE).get("id");

      List<AssistantMessage> messages = messages(first.conversationId());
      AssistantMessage       report   = messages.get(messages.size() - 1);
      assertThat(report.getRole()).isEqualTo("ASSISTANT");
      assertThat(report.getStatus()).isEqualTo("COMPLETE");
      String text = MessageParts.fromJson(report.getPartsJson()).text();
      assertThat(text).startsWith("Done. Created the saved analysis \"Printed documents by format\" and its schedule: every day at 09:00 (America/Chicago), emailed to you.")
         .contains("](/app/" + SAVED + "/" + savedId + ")").contains("](/app/" + SCHEDULE + "/" + scheduleId + ")");
      assertThat(report.getPartsJson()).contains("record_refs");

      provider.thenText("Both exist; here they are.");
      TurnRunner.Outcome second = runner.run(AnalysisTestFixture.REPORTER, first.conversationId(), "Did that work?", null);
      assertThat(second.end()).containsEntry("status", "COMPLETE");
      String history = historyText(provider.getRequests().get(provider.getRequests().size() - 1));
      assertThat(history).contains("[proposed action " + actionId + ": The user confirmed it and it was done: Save the analysis \"Printed documents by format\"")
         .contains("Done. Created the saved analysis").contains("/app/" + SAVED + "/" + savedId).contains("/app/" + SCHEDULE + "/" + scheduleId);
   }



   /*******************************************************************************
    ** A proposal the user cancelled, or that expired, is told to the model too,
    ** so it does not think the card is still waiting; and nothing was created.
    *******************************************************************************/
   @Test
   void aCancelledOrExpiredProposalIsToldToTheModel() throws Exception
   {
      provider.thenToolUse(AnalysisTools.SAVE_ANALYSIS, lastDayByFormat(null, null)).thenText("Please confirm.");
      TurnRunner.Outcome first    = runner.run(AnalysisTestFixture.REPORTER, "Save a report of printed documents by format");
      Integer            actionId = first.toolCalls().get(0).getPendingActionId();
      assertThat(actionId).isNotNull();

      QContext.init(qInstance, AssistantTestFixture.sessionFor(AnalysisTestFixture.REPORTER));
      try
      {
         assertThat(new AssistantApi(config.getRuntime(), QContext.getQSession()).rejectAction(actionId)).containsEntry("status", AssistantPendingAction.STATUS_REJECTED);
      }
      finally
      {
         QContext.clear();
      }

      provider.thenToolUse(AnalysisTools.SAVE_ANALYSIS, lastDayByFormat(null, null)).thenText("Proposed again.");
      TurnRunner.Outcome second = runner.run(AnalysisTestFixture.REPORTER, first.conversationId(), "Actually, propose it again", null);
      assertThat(historyText(provider.getRequests().get(provider.getRequests().size() - 1)))
         .contains("[proposed action " + actionId + ": The user cancelled it; nothing changed: Save the analysis \"Printed documents by format\"]");

      //////////////////////////////////////////////////////////////////////
      // the second proposal passes its expiry without a decision         //
      //////////////////////////////////////////////////////////////////////
      Integer secondId = second.toolCalls().get(0).getPendingActionId();
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AnalysisTestFixture.REPORTER, config));
      try
      {
         new AssistantStore().updateFields(AssistantPendingAction.TABLE_NAME, new com.kingsrook.qqq.backend.core.model.data.QRecord().withValue("id", secondId)
            .withValue("expiresAt", java.time.Instant.now().minusSeconds(60)));
      }
      finally
      {
         QContext.clear();
      }
      provider.thenText("It expired.");
      runner.run(AnalysisTestFixture.REPORTER, first.conversationId(), "Is it saved?", null);
      assertThat(historyText(provider.getRequests().get(provider.getRequests().size() - 1)))
         .contains("[proposed action " + secondId + ": It expired before the user confirmed it; nothing changed:");
      assertThat(count(SAVED)).isZero();
   }



   /*******************************************************************************
    ** save_analysis input: printed documents of the last day, by format, with a
    ** daily schedule when a time is given.
    *******************************************************************************/
   private Map<String, Object> lastDayByFormat(String time, String timeZone)
   {
      Map<String, Object> in = input("name", "Printed documents by format", "table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")),
         "filter", filter("AND", "printedAt", "GREATER_THAN_OR_EQUALS", List.of("NOW-1 DAYS")));
      if(time != null)
      {
         in.put("schedule", input("time", time, "timeZone", timeZone));
      }
      return (in);
   }



   /*******************************************************************************
    ** The assistant's tool call, as the turn engine makes it.
    *******************************************************************************/
   private UiApiToolbox.Outcome tool(String user, PolicyService.ToolPolicy policy, Map<String, Object> in)
   {
      UiApiTestServer.serve(qInstance, config);
      QContext.init(qInstance, AssistantTestFixture.ownerSession(user, config));
      try
      {
         return (Toolboxes.execute(config.getRuntime(), Toolboxes.context(user, null, RuntimeInternals.gateway(config.getRuntime()), policy == null ? PolicyService.ToolPolicy.defaults() : policy,
            write -> config.getRuntime().getStore().insert(new AssistantPendingAction().withUserId(user).withToolCallId(write.toolCallId()).withToolName(write.toolName()).withTableName(write.tableName())
               .withRecordId(write.recordId()).withUiApiOperation(write.operation()).withParamsJson(com.kingsrook.qqq.backend.core.utils.JsonUtils.toJson(write.values()))
               .withSummary(write.summary()).withStatus(AssistantPendingAction.STATUS_PENDING)
               .withExpiresAt(java.time.Instant.now().plusSeconds(600))).getId()), "call-1", AnalysisTools.SAVE_ANALYSIS, in));
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** The tools a turn of the reporter would be offered.
    *******************************************************************************/
   private Set<String> toolNames()
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AnalysisTestFixture.REPORTER, config));
      try
      {
         return (config.getRuntime().getContextBuilder().toolNames());
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** POST /actions/{id}/confirm as the user.
    *******************************************************************************/
   private Map<String, Object> confirm(String user, Integer actionId) throws Exception
   {
      UiApiTestServer.serve(qInstance, config);
      QContext.init(qInstance, AssistantTestFixture.sessionFor(user));
      try
      {
         return (new AssistantApi(config.getRuntime(), QContext.getQSession()).confirmAction(actionId));
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** The audited tool calls of a confirmed action.
    *******************************************************************************/
   private List<AssistantToolCall> toolCalls(Integer actionId) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(AssistantTestFixture.ADMIN));
      try
      {
         return (config.getRuntime().getStore().query(AssistantToolCall.TABLE_NAME, new com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter()
            .withCriteria("pendingActionId", com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator.EQUALS, actionId), AssistantToolCall.class));
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** The stored messages of a conversation.
    *******************************************************************************/
   private List<AssistantMessage> messages(Integer conversationId) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AnalysisTestFixture.REPORTER, config));
      try
      {
         return (new AssistantStore().listMessages(AnalysisTestFixture.REPORTER, conversationId, null, 50));
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** Everything the model is shown of the earlier conversation in a request.
    *******************************************************************************/
   private static String historyText(ModelRequest request)
   {
      StringBuilder text = new StringBuilder();
      for(ModelMessage message : request.getMessages())
      {
         for(ModelPart part : message.getParts())
         {
            if(part.getText() != null)
            {
               text.append(part.getText()).append("\n");
            }
         }
      }
      return (text.toString());
   }



   /*******************************************************************************
    ** A request as the user's screen makes it (their session cookie).
    *******************************************************************************/
   private HttpResponse<String> ui(String method, String path, String user, String body) throws Exception
   {
      String base = UiApiTestServer.serve(qInstance, config);
      return (client.send(HttpRequest.newBuilder(URI.create(base + "/qqq/v1" + path)).header("Cookie", "sessionId=" + user).header("Content-Type", "application/json")
         .timeout(Duration.ofSeconds(30)).method(method, HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString()));
   }



   /*******************************************************************************
    ** How many records of a table the reporter sees through the UI API.
    *******************************************************************************/
   private int count(String tableName) throws Exception
   {
      HttpResponse<String> response = ui("POST", "/table/" + tableName + "/count", AnalysisTestFixture.REPORTER, "{}");
      assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
      return (((Number) new UiApiResult(response.statusCode(), response.body()).json().get("count")).intValue());
   }



   /*******************************************************************************
    ** The values of the one record of a table, as the reporter sees it.
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private Map<String, Object> onlyRecord(String tableName) throws Exception
   {
      HttpResponse<String> response = ui("POST", "/table/" + tableName + "/query", AnalysisTestFixture.REPORTER, "{}");
      assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
      List<Map<String, Object>> records = (List<Map<String, Object>>) new UiApiResult(response.statusCode(), response.body()).json().get("records");
      assertThat(records).as(tableName).hasSize(1);
      return ((Map<String, Object>) records.get(0).get("values"));
   }



   /*******************************************************************************
    ** The card's lines, label to value.
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private static Map<String, Object> changes(Map<String, Object> render)
   {
      return (((List<Map<String, Object>>) render.get("changes")).stream().collect(Collectors.toMap(change -> String.valueOf(change.get("label")), change -> change.get("value"))));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private void setAccess(String tableName, DataAccessMode mode) throws QException
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(AssistantTestFixture.ADMIN));
      try
      {
         AssistantStore store = config.getRuntime().getStore();
         for(AssistantDataAccess row : store.query(AssistantDataAccess.TABLE_NAME, new com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter()
            .withCriteria("objectName", com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator.EQUALS, tableName), AssistantDataAccess.class))
         {
            store.updateFields(AssistantDataAccess.TABLE_NAME, new com.kingsrook.qqq.backend.core.model.data.QRecord().withValue("id", row.getId()).withValue("mode", mode.name()));
            config.getRuntime().getDataAccessService().invalidate();
            return;
         }
         store.insert(new AssistantDataAccess().withObjectType(AssistantDataAccess.TYPE_TABLE).withObjectName(tableName).withMode(mode.name()));
         config.getRuntime().getDataAccessService().invalidate();
      }
      finally
      {
         QContext.clear();
      }
   }

}
