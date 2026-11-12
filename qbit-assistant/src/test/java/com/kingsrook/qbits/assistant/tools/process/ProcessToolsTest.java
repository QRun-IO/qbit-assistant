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

package com.kingsrook.qbits.assistant.tools.process;


import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kingsrook.qbits.assistant.RuntimeInternals;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.engine.BudgetService;
import com.kingsrook.qbits.assistant.engine.PolicyService;
import com.kingsrook.qbits.assistant.engine.ToolCallService;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantScheduledTask;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.scheduled.ScheduledTurn;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.tools.registry.ActionKinds;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.uiapi.UiApiCall;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.tables.InsertAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ADMIN;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** The assistant runs a process the signed-in person may run themselves, and
 ** only after that person confirmed the run on a card.
 **
 ** The person of these tests may change posts, pages and media and holds the
 ** permission for every process of {@link ProcessFixture} but adminOnly; the
 ** fixture's editor holds none.
 *******************************************************************************/
class ProcessToolsTest extends BaseAssistantTest
{
   private static final String RUNNER = "author-runner";
   private static final String OTHER  = "author-other";

   private static final String NOT_AVAILABLE = "The process \"%s\" is not available to the assistant.";



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   protected AssistantTestFixture.InstanceCustomizer instanceCustomizer()
   {
      return (ProcessFixture::customize);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @BeforeEach
   void grant()
   {
      ProcessFixture.grant(RUNNER);
      ProcessFixture.grant(OTHER);
      ProcessFixture.RAN.clear();
      UiApiTestServer.SCHEDULED_REQUESTS.clear();
   }



   /*******************************************************************************
    ** The four tools are offered to a person who may run at least one process
    ** through the assistant, and to nobody else: the default (a process the
    ** person may run can be run through the assistant) needs no settings row,
    ** and it grants nothing to a person without the permission.
    *******************************************************************************/
   @Test
   void theProcessToolsAreOfferedOnlyToAPersonWhoMayRunAProcess() throws Exception
   {
      assertThat(dataAccessRows()).as("no settings row").isEmpty();
      assertThat(offered(RUNNER)).contains(ProcessTools.LIST, ProcessTools.DESCRIBE, ProcessTools.RUN, ProcessTools.STATUS);
      assertThat(offered(EDITOR)).as("a person who may run no process is offered what they were before")
         .containsExactly("count_records", "describe_table", "get_record", "list_tables", "navigate", "present_results", "query_records", "render_widget", "search_help", "search_records");
      assertThat(config.getRuntime().getToolCalls().offers(ToolCalls.call(config, RUNNER, "x", Map.of()).person(), ProcessTools.RUN)).isTrue();
      assertThat(config.getRuntime().getToolCalls().offers(ToolCalls.call(config, EDITOR, "x", Map.of()).person(), ProcessTools.RUN)).isFalse();

      ToolCallOutcome asked = call(EDITOR, ProcessTools.LIST, Map.of());
      assertThat(asked.result().getOutcome()).as("and a call by name is refused as an unknown tool").isEqualTo(AiToolOutcome.INVALID_INPUT);
      assertThat(asked.result().getModelContent()).startsWith("Unknown tool");

      ///////////////////////////////////////////////////////////////////////
      // the default is declared in code, and a host can close it there    //
      ///////////////////////////////////////////////////////////////////////
      config.setDefaultProcessAccess(DataAccessMode.NONE);
      assertThat(offered(RUNNER)).doesNotContain(ProcessTools.LIST, ProcessTools.DESCRIBE, ProcessTools.RUN, ProcessTools.STATUS);
   }



   /*******************************************************************************
    ** The list is the person's own: what they may run, less what can never be
    ** run through the assistant. A process they may not run, one denied to the
    ** assistant, a hidden one and the assistant's own are not in it, and are
    ** refused by name with one and the same answer, which does not say whether
    ** the process exists. A process denied to the assistant is not even asked
    ** for.
    *******************************************************************************/
   @Test
   void aPersonIsNeverToldAboutAProcessTheyMayNotRunOrThatIsDeniedToTheAssistant() throws Exception
   {
      ToolCallOutcome listed = call(RUNNER, ProcessTools.LIST, Map.of());
      assertThat(listed.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      List<String> names = names(listed);
      assertThat(names).contains("sendDigest", "publishPosts", "archivePosts", "askLater", "slowSync", "closeMonth")
         .doesNotContain("adminOnly", "secretOps", "hiddenTask", "importFile", "serviceCall", "GetAuditsForRecord").noneMatch(name -> name.startsWith("assistant"));

      UiApiTestServer.SCHEDULED_REQUESTS.clear();
      for(String name : List.of("adminOnly", "secretOps", "hiddenTask", "serviceCall", "GetAuditsForRecord", "assistantRetention", "noSuchProcess"))
      {
         for(String tool : List.of(ProcessTools.DESCRIBE, ProcessTools.RUN))
         {
            ToolCallOutcome refused = call(RUNNER, tool, input("process", name));
            assertThat(refused.result().getOutcome()).as(tool + " " + name).isEqualTo(AiToolOutcome.DENIED);
            assertThat(refused.result().getModelContent()).as(tool + " " + name).isEqualTo(NOT_AVAILABLE.formatted(name));
            assertThat(refused.extras().getPendingActionId()).isNull();
         }
      }
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("a process denied to the assistant, hidden, unknown or the assistant's own is refused before any request")
         .noneMatch(request -> request.get("path").contains("secretOps") || request.get("path").contains("hiddenTask") || request.get("path").contains("assistantRetention")
            || request.get("path").contains("noSuchProcess"));
      assertThat(pendingActions(RUNNER)).isEmpty();
      assertThat(ProcessFixture.RAN).isEmpty();

      ///////////////////////////////////////////////////////////////////////
      // a process whose screen the assistant cannot present: the person   //
      // may run it, so they are told why and where to run it themselves   //
      ///////////////////////////////////////////////////////////////////////
      ToolCallOutcome upload = call(RUNNER, ProcessTools.RUN, input("process", "importFile"));
      assertThat(upload.result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(upload.result().getPermissionCheck()).isEqualTo("process:undrivable");
      assertThat(upload.result().getModelContent()).contains("needs a file upload").contains("/app/importFile");
      assertThat(call(OTHER, ProcessTools.DESCRIBE, input("process", "importFile")).result().getModelContent()).contains("needs a file upload");
      AssistantTestFixture.revoke(OTHER, "importFile.hasAccess");
      assertThat(call(OTHER, ProcessTools.DESCRIBE, input("process", "importFile")).result().getModelContent()).as("and a person who may not run it is not told that").doesNotContain("file upload");
   }



   /*******************************************************************************
    ** describe_process gives the inputs as the process's screens declare them.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void aProcessIsDescribedWithItsInputsAndItsStops() throws Exception
   {
      Map<String, Object> digest = data(call(RUNNER, ProcessTools.DESCRIBE, input("process", "sendDigest")));
      assertThat(digest).containsEntry("label", "Send Digest").containsEntry("runs", "when the user confirms");
      List<Map<String, Object>> inputs = (List<Map<String, Object>>) ((List<Map<String, Object>>) digest.get("steps")).get(0).get("inputs");
      assertThat(inputs).extracting(field -> field.get("name")).containsExactly("note", "copies", "sendOn", "urgent");
      assertThat(inputs.get(0)).containsEntry("required", true).containsEntry("type", "STRING");

      Map<String, Object> archive = data(call(RUNNER, ProcessTools.DESCRIBE, input("process", "archivePosts")));
      assertThat((List<Map<String, Object>>) archive.get("steps")).singleElement().satisfies(step -> assertThat(step).containsEntry("stopsForReview", true));
      assertThat(String.valueOf(data(call(RUNNER, ProcessTools.DESCRIBE, input("process", "publishPosts"))).get("worksOnRecords"))).isEqualTo("at least 1 Blog Post records");
   }



   /*******************************************************************************
    ** Inputs are checked against the process's declared fields before a card
    ** exists: an unknown one, a value of the wrong type and a required one
    ** with no value are each refused, and nothing is proposed or run.
    *******************************************************************************/
   @Test
   void inputsAreValidatedBeforeACardExists() throws Exception
   {
      ToolCallOutcome unknown = call(RUNNER, ProcessTools.RUN, input("process", "sendDigest", "values", Map.of("note", "Hello", "recipient", "everyone")));
      assertThat(unknown.result().getOutcome()).isEqualTo(AiToolOutcome.INVALID_INPUT);
      assertThat(unknown.result().getModelContent()).contains("\"recipient\" is not an input of this process").contains("note, copies, sendOn, urgent");

      ToolCallOutcome wrongType = call(RUNNER, ProcessTools.RUN, input("process", "sendDigest", "values", Map.of("note", "Hello", "copies", "many", "sendOn", "tomorrow", "urgent", "maybe")));
      assertThat(wrongType.result().getOutcome()).isEqualTo(AiToolOutcome.INVALID_INPUT);
      assertThat(wrongType.result().getModelContent()).contains("\"Copies\" (copies) must be a whole number").contains("\"Send On\" (sendOn) must be a date").contains("\"Urgent\" (urgent) must be true or false");

      ToolCallOutcome missing = call(RUNNER, ProcessTools.RUN, input("process", "sendDigest", "values", Map.of("copies", 2)));
      assertThat(missing.result().getOutcome()).isEqualTo(AiToolOutcome.INVALID_INPUT);
      assertThat(missing.result().getModelContent()).contains("\"Note\" (note) is required and has no value").contains("never invent one");

      assertThat(call(RUNNER, ProcessTools.RUN, input("process", "sendDigest", "values", Map.of("note", "Hello"), "recordIds", List.of("1"))).result().getModelContent())
         .contains("does not work on records");
      assertThat(call(RUNNER, ProcessTools.RUN, input("process", "publishPosts")).result().getModelContent()).contains("pass recordIds, or a filter").contains("ask the user which");
      assertThat(call(RUNNER, ProcessTools.RUN, input("process", "publishPosts", "recordIds", List.of("1", "9999"))).result().getModelContent()).contains("1 of the 2 records named exist");

      assertThat(pendingActions(RUNNER)).as("no card").isEmpty();
      assertThat(ProcessFixture.RAN).as("nothing ran").isEmpty();
   }



   /*******************************************************************************
    ** The card shows the process and every input; nothing runs until the
    ** person confirms; the confirmed run is the person's, with the values of
    ** the card, and its result is the process's own summary. The action ends
    ** EXECUTED with a tool-call row.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void theCardShowsEveryInputAndTheConfirmedRunIsThePersons() throws Exception
   {
      ToolCallOutcome proposed = call(RUNNER, ProcessTools.RUN, input("process", "sendDigest", "values", input("note", "Monthly numbers", "copies", 3, "sendOn", "2026-12-01", "urgent", true)));
      assertThat(proposed.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      Integer actionId = proposed.extras().getPendingActionId();
      assertThat(actionId).isNotNull();

      Map<String, Object> render = proposed.result().getRender();
      assertThat(render).containsEntry("type", "pending_action").containsEntry("actionKind", ActionKinds.PROCESS_RUN).containsEntry("toolName", "update_record")
         .containsEntry("processLabel", "Send Digest").containsEntry("summary", "Run Send Digest");
      List<Map<String, Object>> card = (List<Map<String, Object>>) render.get("changes");
      assertThat(card).extracting(line -> line.get("label") + "=" + line.get("value"))
         .containsExactly("Process=Send Digest", "Note=Monthly numbers", "Copies=3", "Send On=2026-12-01", "Urgent=true", "Runs=When you confirm.");

      AssistantPendingAction pending = pendingActions(RUNNER).get(0);
      assertThat(pending.getStatus()).isEqualTo(AssistantPendingAction.STATUS_PENDING);
      assertThat(pending.getActionKind()).isEqualTo(ActionKinds.PROCESS_RUN);
      assertThat(pending.getToolName()).isEqualTo(ProcessTools.RUN);
      assertThat(ProcessFixture.RAN).as("nothing runs before the person confirms").isEmpty();
      assertThat((List<Map<String, Object>>) api(RUNNER).getAction(actionId).get("changes")).as("the card can be read again as it was shown").hasSize(card.size());

      Map<String, Object> confirmed = api(RUNNER).confirmAction(actionId);
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED).containsEntry("outcome", "OK");
      assertThat(String.valueOf(confirmed.get("resultSummary"))).isEqualTo("Send Digest finished: 0 records were handled by send.");
      assertThat(ProcessFixture.RAN).singleElement().satisfies(ran ->
      {
         assertThat(ran).containsEntry("process", "sendDigest").containsEntry("step", "send").containsEntry("user", RUNNER);
         assertThat((Map<String, Object>) ran.get("values")).containsEntry("note", "Monthly numbers").containsEntry("sendOn", "2026-12-01");
         assertThat(String.valueOf(((Map<String, Object>) ran.get("values")).get("copies"))).isEqualTo("3");
      });
      assertThat(toolCalls(RUNNER)).filteredOn(row -> actionId.equals(row.getPendingActionId())).extracting(AssistantToolCall::getOutcome).containsExactly("OK", "OK");
      assertThatThrownBy(() -> api(RUNNER).confirmAction(actionId)).as("one run per card").hasMessageContaining("already");
      assertThat(ProcessFixture.RAN).hasSize(1);
   }



   /*******************************************************************************
    ** The confirmed run is decided by the application with the person's
    ** permissions as they are when they confirm: a permission revoked after
    ** the proposal refuses the run, with the application's own answer.
    *******************************************************************************/
   @Test
   void aPersonWhosePermissionWasRevokedBetweenProposalAndConfirmIsRefused() throws Exception
   {
      Integer actionId = call(RUNNER, ProcessTools.RUN, input("process", "sendDigest", "values", Map.of("note", "Hello"))).extras().getPendingActionId();
      AssistantTestFixture.revoke(RUNNER, "sendDigest.hasAccess");

      Map<String, Object> confirmed = api(RUNNER).confirmAction(actionId);
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("outcome", "DENIED").containsEntry("httpStatus", 403);
      assertThat(String.valueOf(confirmed.get("message"))).contains("HTTP 403");
      assertThat(ProcessFixture.RAN).isEmpty();
      assertThat(toolCalls(RUNNER)).filteredOn(row -> actionId.equals(row.getPendingActionId())).extracting(AssistantToolCall::getOutcome).containsExactly("OK", "DENIED");
   }



   /*******************************************************************************
    ** A process that fails ends its action FAILED, with a tool-call row and the
    ** process's own message for the user.
    *******************************************************************************/
   @Test
   void aProcessThatThrowsEndsTheActionFailedWithARow() throws Exception
   {
      Integer             actionId  = call(RUNNER, ProcessTools.RUN, input("process", "closeMonth")).extras().getPendingActionId();
      Map<String, Object> confirmed = api(RUNNER).confirmAction(actionId);
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("outcome", "ERROR");
      assertThat(String.valueOf(confirmed.get("message"))).contains("Close Month failed").contains("The month is already closed.");
      assertThat(toolCalls(RUNNER)).filteredOn(row -> actionId.equals(row.getPendingActionId())).extracting(AssistantToolCall::getOutcome).containsExactly("OK", "ERROR");
      assertThat(pendingActions(RUNNER)).extracting(AssistantPendingAction::getStatus).containsExactly(AssistantPendingAction.STATUS_FAILED);
   }



   /*******************************************************************************
    ** A process that takes longer than the run is waited for leaves no action
    ** RUNNING: the action ends when the run was started, and where the run
    ** stands is asked separately. Another person cannot ask about it.
    *******************************************************************************/
   @Test
   void aLongRunningProcessLeavesNoActionRunning() throws Exception
   {
      tools().setWaitMillis(200);
      Integer             actionId  = call(RUNNER, ProcessTools.RUN, input("process", "slowSync")).extras().getPendingActionId();
      long                started   = System.currentTimeMillis();
      Map<String, Object> confirmed = api(RUNNER).confirmAction(actionId);
      assertThat(System.currentTimeMillis() - started).as("the confirmation did not wait for the run").isLessThan(ProcessFixture.SLOW_MILLIS);
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED).containsEntry("outcome", "OK");
      assertThat(String.valueOf(confirmed.get("resultSummary"))).startsWith("Slow Sync is still running (run ");
      assertThat(pendingActions(RUNNER)).extracting(AssistantPendingAction::getStatus).as("no action is left RUNNING").containsExactly(AssistantPendingAction.STATUS_EXECUTED);

      String run = String.valueOf(json(String.valueOf(confirmed.get("message"))).get("run"));
      assertThat(data(call(RUNNER, ProcessTools.STATUS, input("run", run)))).containsEntry("status", "RUNNING");
      assertThat(call(OTHER, ProcessTools.STATUS, input("run", run)).result().getModelContent()).as("a run is its person's").startsWith("That run is not known here");

      Thread.sleep(ProcessFixture.SLOW_MILLIS + 500);
      ToolCallOutcome finished = call(RUNNER, ProcessTools.STATUS, input("run", run));
      assertThat(data(finished)).containsEntry("status", "FINISHED");
      assertThat(finished.result().getSummary()).isEqualTo("Slow Sync finished: The sync is done.");
      assertThat(call(RUNNER, ProcessTools.STATUS, input("run", run)).result().getOutcome()).as("a run that ended is forgotten").isEqualTo(AiToolOutcome.INVALID_INPUT);
   }



   /*******************************************************************************
    ** A run stops at a review, before anything is stored. Going on is a new
    ** proposal with a card of its own, whose review text is what the server
    ** kept of the run; confirming it stores. Only the run's person can go on
    ** with it.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void aRunStopsAtAReviewAndGoesOnOnlyAfterASecondCard() throws Exception
   {
      ToolCallOutcome proposed = call(RUNNER, ProcessTools.RUN, input("process", "archivePosts"));
      assertThat((List<Map<String, Object>>) proposed.result().getRender().get("changes")).extracting(line -> line.get("label") + "=" + line.get("value"))
         .contains("Stops for you=At \"Review\", before anything is stored. You confirm again to go on.");
      Map<String, Object> confirmed = api(RUNNER).confirmAction(proposed.extras().getPendingActionId());
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      Map<String, Object> stopped = json(String.valueOf(confirmed.get("message")));
      assertThat(stopped).containsEntry("status", "STOPPED_FOR_REVIEW").containsEntry("canValidateFully", false);
      assertThat(String.valueOf(stopped.get("review"))).isEqualTo("3 records. This is a preview of the posts that will be archived.");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).as("only the preview ran").containsExactly("preview");

      String run = String.valueOf(stopped.get("run"));
      assertThat(call(OTHER, ProcessTools.RUN, input("run", run)).result().getModelContent()).startsWith("That run is not known here");
      assertThat(call(RUNNER, ProcessTools.RUN, input("run", run, "validateFully", true)).result().getModelContent()).contains("cannot validate every record");

      ToolCallOutcome goingOn = call(RUNNER, ProcessTools.RUN, input("run", run));
      assertThat(goingOn.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat((List<Map<String, Object>>) goingOn.result().getRender().get("changes")).extracting(line -> line.get("label") + "=" + line.get("value"))
         .containsExactly("Process=Archive Posts", "Goes on from=Review", "Review=3 records. This is a preview of the posts that will be archived.", "Then=The run goes on and stores its changes.");
      assertThat(ProcessFixture.RAN).as("proposing to go on runs nothing").hasSize(1);

      Map<String, Object> done = api(RUNNER).confirmAction(goingOn.extras().getPendingActionId());
      assertThat(done).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(String.valueOf(done.get("resultSummary"))).startsWith("Archive Posts finished");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).containsExactly("preview", "store");
      assertThat(ProcessFixture.RAN.get(1)).containsEntry("user", RUNNER);
   }



   /*******************************************************************************
    ** A run stops at a form with a required field that has no value: the
    ** assistant is told to ask, no value is made up, and the person's answer
    ** goes on with the same run after a second card.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void aRunStopsAtARequiredFieldWithNoValueAndNoValueIsInvented() throws Exception
   {
      ToolCallOutcome proposed = call(RUNNER, ProcessTools.RUN, input("process", "askLater"));
      assertThat((List<Map<String, Object>>) proposed.result().getRender().get("changes")).extracting(line -> line.get("label") + "=" + line.get("value")).contains("May stop to ask for=Reason");
      Map<String, Object> stopped = json(String.valueOf(api(RUNNER).confirmAction(proposed.extras().getPendingActionId()).get("message")));
      assertThat(stopped).containsEntry("status", "NEEDS_INPUT");
      assertThat(String.valueOf(stopped.get("next"))).contains("never invent one");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).containsExactly("prepare");

      String run = String.valueOf(stopped.get("run"));
      assertThat(call(RUNNER, ProcessTools.RUN, input("run", run)).result().getModelContent()).contains("\"Reason\" (reason) is required and has no value");
      ToolCallOutcome goingOn = call(RUNNER, ProcessTools.RUN, input("run", run, "values", Map.of("reason", "Year end")));
      assertThat((List<Map<String, Object>>) goingOn.result().getRender().get("changes")).extracting(line -> line.get("label") + "=" + line.get("value")).contains("Reason=Year end");
      assertThat(api(RUNNER).confirmAction(goingOn.extras().getPendingActionId())).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).containsExactly("prepare", "apply");
      assertThat((Map<String, Object>) ProcessFixture.RAN.get(1).get("values")).containsEntry("reason", "Year end");
   }



   /*******************************************************************************
    ** A process over records: the card says how many records of which table,
    ** counted as the person; the records are found again as the person when
    ** the run starts, and a run whose records are no longer the ones the card
    ** counted does not start.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void aRunOverRecordsShowsItsSizeAndIsResolvedAsThePersonAtConfirm() throws Exception
   {
      ToolCallOutcome byId = call(RUNNER, ProcessTools.RUN, input("process", "publishPosts", "recordIds", List.of("5", "6")));
      assertThat(byId.result().getRender()).containsEntry("summary", "Run Publish Posts on 2 Blog Post records").containsEntry("tableLabel", "Blog Post");
      assertThat((List<Map<String, Object>>) byId.result().getRender().get("changes")).extracting(line -> line.get("label") + "=" + line.get("value")).contains("Records=2 Blog Post records: ids 5, 6");
      assertThat(api(RUNNER).confirmAction(byId.extras().getPendingActionId())).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(ProcessFixture.RAN).singleElement().satisfies(ran -> assertThat(ran).containsEntry("records", 2).containsEntry("user", RUNNER));

      ProcessFixture.RAN.clear();
      ToolCallOutcome byFilter = call(RUNNER, ProcessTools.RUN, input("process", "publishPosts", "filter", filter("AND", "status", "EQUALS", List.of("DRAFT"))));
      assertThat((List<Map<String, Object>>) byFilter.result().getRender().get("changes")).extracting(line -> line.get("label") + "=" + line.get("value"))
         .contains("Records=2 Blog Post records: where Status equals DRAFT");
      QContext.init(qInstance, AssistantTestFixture.sessionFor("seeder-0"));
      new InsertAction().execute(new InsertInput("blog_post").withRecords(new ArrayList<>(List.of(new QRecord().withValue("title", "Another draft").withValue("status", "DRAFT")))));
      QContext.clear();

      Map<String, Object> stale = api(RUNNER).confirmAction(byFilter.extras().getPendingActionId());
      assertThat(stale).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("outcome", "INVALID_INPUT");
      assertThat(String.valueOf(stale.get("message"))).contains("2 then, 3 now").contains("Nothing ran");
      assertThat(ProcessFixture.RAN).isEmpty();

      assertThat(call(RUNNER, ProcessTools.RUN, input("process", "publishPosts", "filter", filter("AND", "apiSecret", "EQUALS", List.of("x")))).result().getOutcome())
         .as("a filter on a field the assistant may not see is refused").isEqualTo(AiToolOutcome.INVALID_INPUT);
   }



   /*******************************************************************************
    ** A table's own bulk edit (core's process, hidden, offered by the record
    ** list) is run the same way: only fields the assistant may see can be
    ** set, the run stops at core's review with nothing stored, and the records
    ** change only after the second card.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void aTablesBulkEditRunsOverTheRecordsOnlyAfterItsReview() throws Exception
   {
      assertThat(names(call(RUNNER, ProcessTools.LIST, Map.of()))).contains("blog_post.bulkEdit", "blog_post.bulkDelete").doesNotContain("blog_post.bulkInsert");
      String described = call(RUNNER, ProcessTools.DESCRIBE, input("process", "blog_post.bulkEdit")).result().getModelContent();
      assertThat(described).contains("\"status\"").doesNotContain("apiSecret").doesNotContain("internalNotes");
      assertThat(call(RUNNER, ProcessTools.RUN, input("process", "blog_post.bulkEdit", "values", Map.of("apiSecret", "mine"), "recordIds", List.of("5", "6"))).result().getModelContent())
         .as("a field the assistant may not see cannot be written through a bulk edit").contains("\"apiSecret\" is not an input of this process");

      ToolCallOutcome proposed = call(RUNNER, ProcessTools.RUN, input("process", "blog_post.bulkEdit", "values", Map.of("status", "ARCHIVED"), "recordIds", List.of("5", "6")));
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat((List<Map<String, Object>>) proposed.result().getRender().get("changes")).extracting(line -> line.get("label") + "=" + line.get("value"))
         .contains("Status=ARCHIVED", "Records=2 Blog Post records: ids 5, 6");

      Map<String, Object> stopped = json(String.valueOf(api(RUNNER).confirmAction(proposed.extras().getPendingActionId()).get("message")));
      assertThat(stopped).as(String.valueOf(stopped)).containsEntry("status", "STOPPED_FOR_REVIEW");
      assertThat(String.valueOf(stopped.get("review"))).startsWith("2 records.");
      assertThat(status("5")).as("nothing is stored at the review").isEqualTo("DRAFT");

      ToolCallOutcome goingOn = call(RUNNER, ProcessTools.RUN, input("run", String.valueOf(stopped.get("run"))));
      Map<String, Object> done = api(RUNNER).confirmAction(goingOn.extras().getPendingActionId());
      assertThat(done).as(String.valueOf(done.get("message"))).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(String.valueOf(done.get("resultSummary"))).startsWith("Blog Post Bulk Edit finished");
      assertThat(status("5")).isEqualTo("ARCHIVED");
      assertThat(status("6")).isEqualTo("ARCHIVED");
      assertThat(status("1")).as("a record that was not on the card").isEqualTo("PUBLISHED");
   }



   /*******************************************************************************
    ** An administrator's row narrows: NONE on a process takes it away, and a
    ** table the assistant may only read is not reached through one of its
    ** processes. A confirmation after the row was written is refused too.
    *******************************************************************************/
   @Test
   void anAdministratorsRowOnlyNarrows() throws Exception
   {
      Integer before = call(RUNNER, ProcessTools.RUN, input("process", "sendDigest", "values", Map.of("note", "Hello"))).extras().getPendingActionId();
      setAccess(AssistantDataAccess.TYPE_PROCESS, "sendDigest", DataAccessMode.NONE);
      setAccess(AssistantDataAccess.TYPE_TABLE, "blog_post", DataAccessMode.READ);
      setAccess(AssistantDataAccess.TYPE_PROCESS, "adminOnly", DataAccessMode.READ_WRITE);

      assertThat(names(call(RUNNER, ProcessTools.LIST, Map.of()))).doesNotContain("sendDigest", "publishPosts", "adminOnly").contains("archivePosts");
      ToolCallOutcome narrowed = call(RUNNER, ProcessTools.RUN, input("process", "sendDigest", "values", Map.of("note", "Hello")));
      assertThat(narrowed.result().getPermissionCheck()).isEqualTo("dataAccess:NONE");
      assertThat(call(RUNNER, ProcessTools.RUN, input("process", "publishPosts", "recordIds", List.of("1"))).result().getPermissionCheck()).isEqualTo("dataAccess:table:READ");

      Map<String, Object> confirmed = api(RUNNER).confirmAction(before);
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("outcome", "DENIED");
      assertThat(ProcessFixture.RAN).isEmpty();
   }



   /*******************************************************************************
    ** With no spending limit in force there is no process tool call.
    *******************************************************************************/
   @Test
   void noSpendingLimitMeansNoProcessToolCall() throws Exception
   {
      AssistantTestFixture.withoutSpendingLimit(config);
      for(String tool : ProcessTools.NAMES)
      {
         ToolCallOutcome refused = call(RUNNER, tool, input("process", "sendDigest", "values", Map.of("note", "Hello")));
         assertThat(refused.result().getOutcome()).as(tool).isEqualTo(AiToolOutcome.DENIED);
         assertThat(refused.result().getPermissionCheck()).as(tool).isEqualTo(ToolCallService.CHECK_BUDGET);
         assertThat(refused.result().getModelContent()).isEqualTo(BudgetService.NO_LIMIT_MESSAGE);
      }
      assertThat(pendingActions(RUNNER)).isEmpty();
   }



   /*******************************************************************************
    ** A scheduled task is offered run_process only with its write approval.
    *******************************************************************************/
   @Test
   void aScheduledTaskWithoutWriteApprovalIsNotOfferedRunProcess() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(RUNNER, config));
      try
      {
         PolicyService.ToolPolicy narrowed = ScheduledTurn.tools(config.getRuntime(), new AssistantScheduledTask(), config.getRuntime().getPolicyService().current(true).tools());
         assertThat(narrowed.allows(ProcessTools.LIST)).isTrue();
         assertThat(narrowed.allows(ProcessTools.RUN)).isFalse();
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** The reviewed list: what a host commits and asserts in its own build. It
    ** fails when a process became runnable through the assistant that is not
    ** on the list, and names it.
    *******************************************************************************/
   @Test
   void theReviewedListFailsOnANewRunnableProcess() throws Exception
   {
      QSession     person   = AssistantTestFixture.sessionFor(RUNNER);
      List<String> runnable = RunnableProcessReview.runnableProcesses(qInstance, person);
      assertThat(runnable).isSorted().contains("sendDigest", "publishPosts", "archivePosts", "askLater", "slowSync", "closeMonth", "backgroundSync")
         .doesNotContain("adminOnly", "secretOps", "hiddenTask", "importFile").noneMatch(name -> name.startsWith("assistant"));
      assertThat(runnable).as("the list is what the person is offered").containsExactlyElementsOf(names(call(RUNNER, ProcessTools.LIST, Map.of())));

      RunnableProcessReview.assertReviewed(qInstance, person, runnable);
      Path file = Files.createTempFile("assistant-runnable-processes", ".txt");
      Files.writeString(file, RunnableProcessReview.render(runnable));
      RunnableProcessReview.assertReviewed(qInstance, person, file);

      List<String> committed = new ArrayList<>(runnable);
      committed.remove("slowSync");
      committed.add("# a comment");
      committed.add("retiredProcess");
      assertThatThrownBy(() -> RunnableProcessReview.assertReviewed(qInstance, person, committed)).isInstanceOf(AssertionError.class)
         .hasMessageContaining("+ slowSync").hasMessageContaining("- retiredProcess").hasMessageContaining("withDeniedClients");
      Files.writeString(file, "");
      assertThatThrownBy(() -> RunnableProcessReview.assertReviewed(qInstance, person, file)).isInstanceOf(AssertionError.class).hasMessageContaining("+ sendDigest");

      ///////////////////////////////////////////////////////////////////////
      // for everybody: also what only another role may run, and never    //
      // what is denied to the assistant, hidden, or the assistant's own  //
      ///////////////////////////////////////////////////////////////////////
      assertThat(RunnableProcessReview.runnableProcesses(qInstance, null)).contains("adminOnly", "sendDigest").doesNotContain("secretOps", "hiddenTask", "importFile")
         .noneMatch(name -> name.startsWith("assistant"));
      assertThat(RunnableProcessReview.runnableProcesses(qInstance, AssistantTestFixture.sessionFor(EDITOR))).as("a person with no process permission").isEmpty();

      config.withProcessAccess("slowSync", DataAccessMode.NONE);
      assertThat(RunnableProcessReview.runnableProcesses(qInstance, person)).as("a pin in code takes a process off the list").doesNotContain("slowSync");
   }



   /*******************************************************************************
    ** A blog post's status, as an administrator reads it.
    *******************************************************************************/
   private String status(String id) throws Exception
   {
      UiApiResult record = RuntimeInternals.gateway(config.getRuntime()).invoke(new UiApiCall("GET", "/table/{tableName}/{primaryKey}").withPathParam("tableName", "blog_post")
         .withPathParam("primaryKey", id).withSessionUUID(ADMIN));
      return (String.valueOf(((Map<?, ?>) ((Map<?, ?>) record.json().get("record")).get("values")).get("status")));
   }



   /*******************************************************************************
    ** The process tools of the runtime.
    *******************************************************************************/
   private ProcessTools tools()
   {
      for(ToolFamily family : RuntimeInternals.ownToolFamilies(config.getRuntime()))
      {
         if(family instanceof ProcessToolFamily processes)
         {
            return (processes.processTools());
         }
      }
      throw (new IllegalStateException("The runtime has no process tools."));
   }



   /*******************************************************************************
    ** One tool call of a person with no chat around it, logged.
    *******************************************************************************/
   private ToolCallOutcome call(String person, String tool, Map<String, Object> input) throws Exception
   {
      return (config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, person, tool, input), null, false));
   }



   /*******************************************************************************
    ** The JSON object in a result.
    *******************************************************************************/
   private static Map<String, Object> data(ToolCallOutcome outcome) throws Exception
   {
      assertThat(outcome.result().getOutcome()).as(outcome.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      return (json(outcome.result().getModelContent()));
   }



   /*******************************************************************************
    ** The JSON object in a text.
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private static Map<String, Object> json(String text) throws Exception
   {
      return (new ObjectMapper().readValue(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1), Map.class));
   }



   /*******************************************************************************
    ** The process names of a list_processes result.
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private static List<String> names(ToolCallOutcome listed) throws Exception
   {
      return (((List<Map<String, Object>>) data(listed).get("processes")).stream().map(row -> String.valueOf(row.get("name"))).toList());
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
    ** The assistant API for a person, as a request of theirs.
    *******************************************************************************/
   private AssistantApi api(String person)
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(person));
      return (new AssistantApi(config.getRuntime(), QContext.getQSession()));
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
    ** A person's tool-call log rows, oldest first.
    *******************************************************************************/
   private List<AssistantToolCall> toolCalls(String person) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));
      try
      {
         return (config.getRuntime().getStore().query(AssistantToolCall.TABLE_NAME, new QQueryFilter(), AssistantToolCall.class).stream()
            .filter(row -> person.equals(row.getUserId())).sorted((a, b) -> a.getId().compareTo(b.getId())).toList());
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** The administrator's data access rows.
    *******************************************************************************/
   private List<AssistantDataAccess> dataAccessRows() throws Exception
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
    ** An administrator's data access row.
    *******************************************************************************/
   private void setAccess(String type, String name, DataAccessMode mode) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(ADMIN));
      try
      {
         config.getRuntime().getStore().insert(new AssistantDataAccess().withObjectType(type).withObjectName(name).withMode(mode.name()));
         config.getRuntime().getDataAccessService().invalidate();
      }
      finally
      {
         QContext.clear();
      }
   }
}
