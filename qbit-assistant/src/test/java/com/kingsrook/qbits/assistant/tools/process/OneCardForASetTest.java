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

package com.kingsrook.qbits.assistant.tools.process;


import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.api.AssistantApiException;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.ActionKinds;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.uiapi.CoreUiApiGateway;
import com.kingsrook.qbits.assistant.uiapi.UiApiCall;
import com.kingsrook.qbits.assistant.uiapi.UiApiGateway;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.customizers.AbstractPreDeleteCustomizer;
import com.kingsrook.qqq.backend.core.actions.customizers.TableCustomizers;
import com.kingsrook.qqq.backend.core.actions.tables.DeleteAction;
import com.kingsrook.qqq.backend.core.actions.tables.InsertAction;
import com.kingsrook.qqq.backend.core.actions.tables.QueryAction;
import com.kingsrook.qqq.backend.core.actions.tables.UpdateAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.processes.ProcessSummaryLine;
import com.kingsrook.qqq.backend.core.model.actions.processes.ProcessSummaryLineInterface;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunBackendStepInput;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunBackendStepOutput;
import com.kingsrook.qqq.backend.core.model.actions.processes.Status;
import com.kingsrook.qqq.backend.core.model.actions.tables.delete.DeleteInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QFilterCriteria;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QueryInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.PermissionLevel;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.QPermissionRules;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QBackendStepMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QComponentType;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QFrontendComponentMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QFrontendStepMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.model.statusmessages.BadInputStatusMessage;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.AbstractTransformStep;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.ExtractViaQueryStep;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.LoadViaUpdateStep;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.StreamedETLWithFrontendProcess;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** One confirmation for a set: a person asks for the same change to many
 ** records, sees ONE card that names the set and the change, and their one
 ** confirmation runs it to its end. The run does exactly what the card
 ** showed, to exactly the records it showed, as they were; anything else comes
 ** back to the person. And nobody is offered a card for a change they may not
 ** make.
 **
 ** The application has 34 pages of the scenario: 29 stale ones and 5 live
 ** ones. Its pages can be deleted with the table's own bulk delete and changed
 ** with its bulk edit (core's processes), and "retired" with a process of the
 ** host's own, on its reviewed list, that has a form (a reason, an option) and
 ** a review. A page whose title starts with "Locked" can be neither deleted
 ** nor retired: the application says so when it validates.
 **
 ** The UI API of these tests is the fixture's own, with every call noted, and
 ** with one thing a test can switch on: the count a review reports.
 *******************************************************************************/
class OneCardForASetTest extends BaseAssistantTest
{
   private static final String RUNNER = "author-runner";
   private static final String OTHER  = "author-other";

   private static final String BULK_DELETE = "page.bulkDelete";
   private static final String BULK_EDIT   = "page.bulkEdit";
   private static final String RETIRE      = "retirePages";
   private static final String LONG_NOTICE = "longNotice";
   private static final String LONG_TEXT   = "These are the terms of the change. ".repeat(80) + "The last sentence is the one that matters.";

   static final List<Map<String, Object>> RETIRED = new CopyOnWriteArrayList<>();

   private final List<UiApiCall>          calls         = new CopyOnWriteArrayList<>();
   private final AtomicReference<Integer> reviewedCount = new AtomicReference<>();
   private CoreUiApiGateway               core;



   /*******************************************************************************
    ** The host's own process over pages, and the rule about locked pages.
    *******************************************************************************/
   @Override
   protected AssistantTestFixture.InstanceCustomizer instanceCustomizer()
   {
      return (OneCardForASetTest::customize);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void customize(QInstance qInstance)
   {
      ProcessFixture.customize(qInstance);
      StreamedETLWithFrontendProcess.Builder builder = StreamedETLWithFrontendProcess.processMetaDataBuilder();
      builder.withSourceTable("page").withDestinationTable("page").withExtractStepClass(ExtractViaQueryStep.class).withTransformStepClass(RetireTransform.class)
         .withLoadStepClass(LoadViaUpdateStep.class).withSupportsFullValidation(true);
      QProcessMetaData retire = builder.getProcessMetaData().withName(RETIRE).withLabel("Retire Pages").withTableName("page").withMinInputRecords(1)
         .withPermissionRules(new QPermissionRules().withLevel(PermissionLevel.HAS_ACCESS_PERMISSION));
      retire.withStep(0, new QFrontendStepMetaData().withName("options").withLabel("Options")
         .withComponent(new QFrontendComponentMetaData().withType(QComponentType.HELP_TEXT).withValue("text", "A retired page stays, marked as retired."))
         .withComponent(new QFrontendComponentMetaData().withType(QComponentType.EDIT_FORM))
         .withFormField(new QFieldMetaData("reason", QFieldType.STRING).withLabel("Reason").withIsRequired(true))
         .withFormField(new QFieldMetaData("notify", QFieldType.BOOLEAN).withLabel("Notify Owners").withDefaultValue(false)));
      qInstance.addProcess(retire);
      QProcessMetaData notice = new QProcessMetaData().withName(LONG_NOTICE).withLabel("Long Notice").withPermissionRules(new QPermissionRules().withLevel(PermissionLevel.HAS_ACCESS_PERMISSION))
         .withStep(new QBackendStepMetaData().withName("prepare").withCode(new QCodeReference(ProcessFixture.Work.class)))
         .withStep(new QFrontendStepMetaData().withName("terms").withLabel("Terms").withComponent(new QFrontendComponentMetaData().withType(QComponentType.HELP_TEXT).withValue("text", LONG_TEXT)))
         .withStep(new QBackendStepMetaData().withName("apply").withCode(new QCodeReference(ProcessFixture.Work.class)));
      qInstance.addProcess(notice);
      qInstance.getApp("content").withChild(notice);
      qInstance.getTable("page").withCustomizer(TableCustomizers.PRE_DELETE_RECORD, new QCodeReference(NoLockedPages.class));
   }



   /*******************************************************************************
    ** The reviewed list of this host, and its UI API, noted.
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      List<String> reviewed = new ArrayList<>(ProcessFixture.REVIEWED);
      reviewed.add(RETIRE);
      reviewed.add(LONG_NOTICE);
      config.withReviewedProcesses(reviewed);
      config.withUiApiGateway(new UiApiGateway()
      {
         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         public boolean isInvocable(String method, String pathTemplate)
         {
            return (core.isInvocable(method, pathTemplate));
         }



         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         @SuppressWarnings("unchecked")
         public UiApiResult invoke(UiApiCall call) throws QException
         {
            calls.add(call);
            UiApiResult result = core.invoke(call);
            if(reviewedCount.get() != null && result.isSuccess() && call.getPathTemplate().startsWith("/processes/") && result.json().get("values") instanceof Map<?, ?> values
               && values.containsKey("recordCount"))
            {
               Map<String, Object> json = result.json();
               ((Map<String, Object>) json.get("values")).put("recordCount", reviewedCount.get());
               return (new UiApiResult(result.status(), JsonUtils.toJson(json)));
            }
            return (result);
         }
      });
   }



   /*******************************************************************************
    ** 29 stale pages and 5 live ones, beside the fixture's own.
    *******************************************************************************/
   @BeforeEach
   void pages() throws Exception
   {
      core = new CoreUiApiGateway(() -> UiApiTestServer.serve(qInstance, config), qInstance);
      UiApiTestServer.serve(qInstance, config);
      for(String person : List.of(RUNNER, OTHER))
      {
         ProcessFixture.grant(person);
         AssistantTestFixture.grant(person, RETIRE + ".hasAccess");
         AssistantTestFixture.grant(person, LONG_NOTICE + ".hasAccess");
      }
      List<QRecord> pages = new ArrayList<>();
      for(int i = 1; i <= 29; i++)
      {
         pages.add(new QRecord().withValue("title", "Stale page " + i).withValue("metaDescription", "Old " + i));
      }
      for(int i = 1; i <= 5; i++)
      {
         pages.add(new QRecord().withValue("title", "Live page " + i).withValue("metaDescription", "Current " + i));
      }
      insert(pages);
      ProcessFixture.RAN.clear();
      RETIRED.clear();
      calls.clear();
      reviewedCount.set(null);
   }



   /*******************************************************************************
    ** The scenario, end to end, through the table's own bulk delete: the
    ** person asks, the model proposes ONE run over the 29 pages, the person
    ** sees one card that names the set, and one confirmation deletes exactly
    ** those 29. The card keeps what the pages were: how many, and a capped
    ** sample. A second confirmation of the same card runs nothing.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void twentyNineOfThirtyFourAreDeletedOnOneConfirmationThroughTheTablesBulkDelete() throws Exception
   {
      provider.thenToolUse(ProcessTools.RUN, Map.of("process", BULK_DELETE, "filter", stale()))
         .thenText("I will delete the 29 stale pages (Stale page 1, Stale page 2 and 27 more). Please confirm the card.");
      TurnRunner.Outcome turn = runner.run(RUNNER, "Delete the pages that are stale.");
      assertThat(turn.end()).containsEntry("status", "COMPLETE");

      List<AssistantPendingAction> pending = pendingActions(RUNNER);
      assertThat(pending).as("ONE card for the whole set").hasSize(1);
      AssistantPendingAction action = pending.get(0);
      assertThat(action.getActionKind()).isEqualTo(ActionKinds.PROCESS_RUN);
      assertThat(action.getSummary()).isEqualTo("Run Page Bulk Delete on 29 Page records");
      assertThat(action.getRecordVersion()).as("the set is frozen by a digest of its records as they were").hasSize(64);
      assertThat(titles("Stale")).as("nothing is deleted before the person confirms").hasSize(29);

      Map<String, Object> card = api(RUNNER).getAction(action.getId());
      assertThat((List<Map<String, Object>>) card.get("changes")).extracting(line -> line.get("label") + "=" + line.get("value"))
         .contains("Process=Page Bulk Delete", "Runs=When you confirm, to its end.")
         .anyMatch(line -> line.startsWith("Records=29 Page records: Stale page 1, Stale page 2, Stale page 3, Stale page 4, Stale page 5 and 24 more (where Title starts with Stale)"));
      assertThat((List<Map<String, Object>>) card.get("records")).as("the card lists the whole set, by name, with links").hasSize(29)
         .allSatisfy(record -> assertThat(String.valueOf(record.get("href"))).startsWith("/app/")).extracting(record -> record.get("label")).contains("Stale page 1", "Stale page 29");
      Map<String, Object> before = (Map<String, Object>) card.get("recordsBefore");
      assertThat(before).containsEntry("count", 29).containsEntry("sampleCap", ProcessTools.MAX_BEFORE_SAMPLE);
      assertThat((List<Map<String, Object>>) before.get("sample")).as("a capped sample of what the pages were").hasSize(ProcessTools.MAX_BEFORE_SAMPLE)
         .first().satisfies(one -> assertThat((Map<String, Object>) one.get("values")).containsEntry("title", "Stale page 1").containsEntry("metaDescription", "Old 1"));

      Map<String, Object> done = api(RUNNER).confirmAction(action.getId());
      assertThat(done).as(String.valueOf(done.get("message"))).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED).containsEntry("outcome", "OK");
      assertThat(String.valueOf(done.get("resultSummary"))).isEqualTo("Page Bulk Delete finished: 29 Page records were deleted.");
      assertThat((Map<String, Object>) json(String.valueOf(done.get("message"))).get("counts")).containsEntry("ok", 29).containsEntry("failed", 0);
      assertThat(titles("Stale")).as("all 29 are gone").isEmpty();
      assertThat(titles("Live")).as("and nothing else").hasSize(5);
      assertThat(pendingActions(RUNNER)).as("no second card").hasSize(1);

      assertThatThrownBy(() -> api(RUNNER).confirmAction(action.getId())).as("the same card a second time").isInstanceOf(AssistantApiException.class).hasMessageContaining("already");
      assertThat(calls.stream().filter(call -> call.operation().equals("POST " + ProcessTools.INIT_PATH)).toList()).as("it ran once").hasSize(1);
      assertThat(calls).as("as the person, and nothing was asked of a job").allSatisfy(call -> assertThat(call.getSessionUUID()).isEqualTo(RUNNER))
         .noneMatch(call -> call.getPathTemplate().contains("/jobs"));
      assertThat(toolCalls(RUNNER)).filteredOn(row -> action.getId().equals(row.getPendingActionId())).extracting(AssistantToolCall::getOutcome).containsExactly("OK", "OK");
   }



   /*******************************************************************************
    ** The same scenario through a process of the host's own, on its reviewed
    ** list, which has a form of its own and a review: the card shows what its
    ** form says and asks for (the reason given, the option at its default) and
    ** the 29 pages, and the one confirmation takes the run through the form
    ** and the review to its end. What the process is sent is what the card
    ** showed: the 29 primary keys and the values of the card.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void twentyNineOfThirtyFourAreRetiredOnOneConfirmationThroughAProcessOfTheHostsWithAFormAndAReview() throws Exception
   {
      assertThat(call(RUNNER, ProcessTools.RUN, Map.of("process", RETIRE, "filter", stale())).result().getModelContent()).as("a required input is never invented")
         .contains("\"Reason\" (reason) is required and has no value");

      ToolCallOutcome proposed = call(RUNNER, ProcessTools.RUN, Map.of("process", RETIRE, "values", Map.of("reason", "No visits this year"), "filter", stale()));
      assertThat(lines(proposed)).startsWith("Process=Retire Pages", "Says=A retired page stays, marked as retired.", "Reason=No visits this year", "Notify Owners=false (its default)")
         .anyMatch(line -> line.startsWith("Records=29 Page records: Stale page 1,")).contains("Runs=When you confirm, to its end.");
      assertThat(RETIRED).as("proposing runs nothing").isEmpty();
      calls.clear();

      Map<String, Object> done = api(RUNNER).confirmAction(proposed.extras().getPendingActionId());
      assertThat(done).as(String.valueOf(done.get("message"))).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED).containsEntry("outcome", "OK");
      assertThat(String.valueOf(done.get("resultSummary"))).isEqualTo("Retire Pages finished: pages were retired.");
      assertThat(RETIRED).as("stored once, for the 29, as the person, with the reason of the card").hasSize(29)
         .allSatisfy(ran -> assertThat(ran).containsEntry("user", RUNNER).containsEntry("reason", "No visits this year"));
      assertThat(descriptions("Stale")).containsOnly("Retired: No visits this year");
      assertThat(descriptions("Live")).as("a page that was not on the card").noneMatch(text -> text.startsWith("Retired"));

      UiApiCall init = calls.stream().filter(call -> call.operation().equals("POST " + ProcessTools.INIT_PATH)).findFirst().orElseThrow();
      assertThat(init.getFormParams()).containsEntry("recordsParam", "recordIds").doesNotContainKey("filterJSON");
      assertThat(init.getFormParams().get("recordIds").split(",")).as("the primary keys of the card, never the filter").hasSize(29);
      for(UiApiCall step : calls.stream().filter(call -> call.getPathTemplate().startsWith("/processes/") && call.getFormParams().get("values") != null).toList())
      {
         Map<String, Object> values = new ObjectMapper().readValue(step.getFormParams().get("values"), Map.class);
         assertThat(values.keySet()).as(step.operation() + ": only what the card showed, and the review's own switch").allMatch(name -> List.of("reason", "doFullValidation").contains(name));
      }
      assertThat(calls.stream().filter(call -> call.operation().equals("POST " + ProcessTools.STEP_PATH)).map(call -> call.getPathParams().get("stepName")).toList())
         .as("the form, the review with every record validated first, the review").containsExactly("options", "review", "review");
   }



   /*******************************************************************************
    ** An edit of several hundred records is one card and one confirmation. The
    ** card keeps a sample of what the records were, capped, and says how many
    ** they are; only the field the card named changes.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void anEditOfSeveralHundredRecordsIsOneCardAndOneConfirmation() throws Exception
   {
      List<QRecord> pages = new ArrayList<>();
      for(int i = 1; i <= 300; i++)
      {
         pages.add(new QRecord().withValue("title", "Bulk page " + i).withValue("metaDescription", "Before " + i).withValue("content", "Body " + i));
      }
      insert(pages);

      ToolCallOutcome proposed = call(RUNNER, ProcessTools.RUN, Map.of("process", BULK_EDIT, "values", Map.of("metaDescription", "Reviewed"), "filter", startsWith("Bulk page")));
      assertThat(proposed.result().getRender()).containsEntry("summary", "Run Page Bulk Edit on 300 Page records").containsEntry("recordCount", 300);
      assertThat((List<Map<String, Object>>) proposed.result().getRender().get("records")).hasSize(300);
      Map<String, Object> before = (Map<String, Object>) proposed.result().getRender().get("recordsBefore");
      assertThat(before).containsEntry("count", 300);
      assertThat((List<Map<String, Object>>) before.get("sample")).hasSize(ProcessTools.MAX_BEFORE_SAMPLE)
         .first().satisfies(one -> assertThat((Map<String, Object>) one.get("values")).as("the field that changes, as it was").containsEntry("metaDescription", "Before 1").doesNotContainKey("content"));
      assertThat(proposed.result().getModelContent()).as("the model is told of a few by name, never of all 300").contains("Bulk page 1").doesNotContain("Bulk page 250");
      assertThat(pendingActions(RUNNER)).hasSize(1);

      Map<String, Object> done = api(RUNNER).confirmAction(proposed.extras().getPendingActionId());
      assertThat(done).as(String.valueOf(done.get("message"))).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat((Map<String, Object>) json(String.valueOf(done.get("message"))).get("counts")).containsEntry("ok", 300).containsEntry("failed", 0);
      assertThat(descriptions("Bulk page")).hasSize(300).containsOnly("Reviewed");
      assertThat(descriptions("Stale")).as("pages that were not on the card").noneMatch("Reviewed"::equals);
      assertThat(values("Bulk page", "content")).as("a field the card did not name").noneMatch(text -> text == null || !text.startsWith("Body"));
   }



   /*******************************************************************************
    ** The set is frozen when the card is made, by primary key and by version.
    ** A record of the card that somebody changed, one that is gone, and the
    ** set as a whole when a record joined what the filter finds: the first two
    ** refuse the run with nothing done, the third is not part of it.
    *******************************************************************************/
   @Test
   void aSetThatChangedBetweenTheCardAndTheConfirmationIsNotRun() throws Exception
   {
      ToolCallOutcome edited = call(RUNNER, ProcessTools.RUN, Map.of("process", BULK_DELETE, "filter", stale()));
      update(new QRecord().withValue("id", idOf("Stale page 7")).withValue("metaDescription", "Somebody needs this page after all"));
      Map<String, Object> stale = api(RUNNER).confirmAction(edited.extras().getPendingActionId());
      assertThat(stale).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("outcome", "INVALID_INPUT");
      assertThat(String.valueOf(stale.get("message"))).contains("one or more of the 29 records were changed").contains("Nothing ran").contains("the user confirms a new card");
      assertThat(titles("Stale")).as("nothing was deleted").hasSize(29);
      assertThat(calls).extracting(UiApiCall::operation).as("the process was not started").doesNotContain("POST " + ProcessTools.INIT_PATH);

      ToolCallOutcome gone = call(RUNNER, ProcessTools.RUN, Map.of("process", BULK_DELETE, "filter", stale()));
      delete(idOf("Stale page 9"));
      Map<String, Object> fewer = api(RUNNER).confirmAction(gone.extras().getPendingActionId());
      assertThat(fewer).containsEntry("status", AssistantPendingAction.STATUS_FAILED);
      assertThat(String.valueOf(fewer.get("message"))).contains("29 then, 28 of them now").contains("Nothing ran");
      assertThat(titles("Stale")).hasSize(28);

      ToolCallOutcome joined = call(RUNNER, ProcessTools.RUN, Map.of("process", BULK_DELETE, "filter", stale()));
      insert(List.of(new QRecord().withValue("title", "Stale page that came later")));
      assertThat(api(RUNNER).confirmAction(joined.extras().getPendingActionId())).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(titles("Stale")).as("the record the filter finds only now was not on the card").containsExactly("Stale page that came later");
   }



   /*******************************************************************************
    ** No card for what cannot happen. A person who may read pages and not
    ** delete them is told so, plainly, when a delete is asked for: by the
    ** table's bulk delete and by delete_record alike. Nothing is proposed, so
    ** there is nothing to confirm and be refused.
    *******************************************************************************/
   @Test
   void aPersonWhoMayNotMakeTheChangeIsToldSoAndGetsNoCard() throws Exception
   {
      AssistantTestFixture.revoke(OTHER, "page.delete");
      ToolCallOutcome set = call(OTHER, ProcessTools.RUN, Map.of("process", BULK_DELETE, "filter", stale()));
      assertThat(set.result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(set.extras().getPendingActionId()).isNull();

      String          id  = String.valueOf(idOf("Stale page 1"));
      ToolCallOutcome one = call(OTHER, UiApiToolbox.DELETE_RECORD, Map.of("table", "page", "id", id));
      assertThat(one.result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(one.result().getPermissionCheck()).isEqualTo("uiApi:GET /metaData/table/{tableName}:deletePermission");
      assertThat(one.result().getModelContent()).contains("does not have permission to delete Page records").contains("there is no card").contains("Tell the user that plainly");
      assertThat(one.extras().getPendingActionId()).isNull();

      ToolCallOutcome edit = call(OTHER, UiApiToolbox.UPDATE_RECORD, Map.of("table", "page", "id", id, "values", Map.of("metaDescription", "Mine")));
      assertThat(edit.result().getOutcome()).as("the change they may make still gets its card").isEqualTo(AiToolOutcome.OK);
      assertThat(pendingActions(OTHER)).as("one card: the edit").hasSize(1);

      AssistantTestFixture.revoke(OTHER, "page.edit");
      AssistantTestFixture.revoke(OTHER, "page.insert");
      assertThat(call(OTHER, UiApiToolbox.UPDATE_RECORD, Map.of("table", "page", "id", id, "values", Map.of("metaDescription", "Mine"))).result().getModelContent())
         .contains("does not have permission to change Page records");
      assertThat(call(OTHER, UiApiToolbox.CREATE_RECORD, Map.of("table", "page", "values", Map.of("title", "New"))).result().getModelContent())
         .contains("does not have permission to create Page records");
      assertThat(call(OTHER, ProcessTools.RUN, Map.of("process", BULK_EDIT, "values", Map.of("metaDescription", "Mine"), "filter", stale())).result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(pendingActions(OTHER)).as("still the one card").hasSize(1);
      assertThat(titles("Stale")).hasSize(29);
   }



   /*******************************************************************************
    ** Cancelling the card runs nothing, and a cancelled card cannot be
    ** confirmed afterwards. Another person cannot confirm or read the card.
    *******************************************************************************/
   @Test
   void aCancelledCardRunsNothingAndACardIsItsPersonsOnly() throws Exception
   {
      ToolCallOutcome proposed = call(RUNNER, ProcessTools.RUN, Map.of("process", BULK_DELETE, "filter", stale()));
      Integer         actionId = proposed.extras().getPendingActionId();
      assertThatThrownBy(() -> api(OTHER).confirmAction(actionId)).as("another person").isInstanceOf(AssistantApiException.class);
      assertThatThrownBy(() -> api(OTHER).getAction(actionId)).isInstanceOf(AssistantApiException.class);
      assertThat(titles("Stale")).hasSize(29);

      assertThat(api(RUNNER).rejectAction(actionId)).containsEntry("status", AssistantPendingAction.STATUS_REJECTED);
      assertThatThrownBy(() -> api(RUNNER).confirmAction(actionId)).isInstanceOf(AssistantApiException.class);
      assertThat(titles("Stale")).as("nothing ran").hasSize(29);
      assertThat(calls).extracting(UiApiCall::operation).doesNotContain("POST " + ProcessTools.INIT_PATH);
   }



   /*******************************************************************************
    ** When the application would do something the card did not show, the run
    ** comes back to the person with nothing stored. Here one page of the set
    ** is locked: every record is validated before the review is passed, the
    ** application reports an error for one of them, and the run stops at the
    ** review. Going on is a new card that shows what the review says and why
    ** the run came back; confirming it deletes the pages that can be deleted.
    ** Two cards made at the same stop: only the one confirmed first goes on.
    *******************************************************************************/
   @Test
   void aWarningOrAnErrorTheCardDidNotShowComesBackToThePersonWithNothingStored() throws Exception
   {
      update(new QRecord().withValue("id", idOf("Stale page 3")).withValue("title", "Locked stale page"));
      ToolCallOutcome proposed = call(RUNNER, ProcessTools.RUN, Map.of("process", BULK_DELETE, "filter", startsWithEither("Stale", "Locked")));
      assertThat(proposed.result().getRender()).containsEntry("summary", "Run Page Bulk Delete on 29 Page records");

      Map<String, Object> confirmed = api(RUNNER).confirmAction(proposed.extras().getPendingActionId());
      Map<String, Object> stopped   = json(String.valueOf(confirmed.get("message")));
      assertThat(stopped).as(String.valueOf(confirmed.get("message"))).containsEntry("status", "STOPPED_FOR_REVIEW").containsEntry("canValidateFully", false)
         .containsEntry("whyItCameBack", "The review has an error.");
      assertThat(String.valueOf(stopped.get("review"))).contains("28 Page records will be deleted.").contains("This page is locked.");
      assertThat(titles("Stale")).as("nothing is stored").hasSize(28);
      assertThat(titles("Locked")).hasSize(1);

      String          run   = String.valueOf(stopped.get("run"));
      ToolCallOutcome first = call(RUNNER, ProcessTools.RUN, Map.of("run", run));
      ToolCallOutcome other = call(RUNNER, ProcessTools.RUN, Map.of("run", run));
      assertThat(lines(first)).contains("Why it came back=The review has an error.").anyMatch(line -> line.startsWith("Review=29 records.") && line.contains("This page is locked."));
      assertThat(titles("Stale")).as("proposing to go on stores nothing").hasSize(28);

      assertThat(api(RUNNER).confirmAction(other.extras().getPendingActionId())).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(titles("Stale")).as("the 28 that can be deleted").isEmpty();
      assertThat(titles("Locked")).as("the locked one stays").hasSize(1);
      Map<String, Object> late = api(RUNNER).confirmAction(first.extras().getPendingActionId());
      assertThat(late).as("the other card of the same stop").containsEntry("status", AssistantPendingAction.STATUS_FAILED);
      assertThat(String.valueOf(late.get("message"))).as("the run ended under the other card").contains("That run is not known here");
   }



   /*******************************************************************************
    ** The same for the host's own process: an error for a record, and a line
    ** of its review that only informs, are both things the card did not show.
    *******************************************************************************/
   @Test
   void aReviewOfAHostsProcessThatSaysMoreThanTheCardComesBack() throws Exception
   {
      update(new QRecord().withValue("id", idOf("Stale page 3")).withValue("title", "Locked stale page"));
      ToolCallOutcome proposed = call(RUNNER, ProcessTools.RUN, Map.of("process", RETIRE, "values", Map.of("reason", "Old"), "filter", startsWithEither("Stale", "Locked")));
      Map<String, Object> stopped = json(String.valueOf(api(RUNNER).confirmAction(proposed.extras().getPendingActionId()).get("message")));
      assertThat(stopped).containsEntry("status", "STOPPED_FOR_REVIEW").containsEntry("whyItCameBack", "The review has an error for 1 record.");
      assertThat(RETIRED).as("nothing is stored").isEmpty();

      ToolCallOutcome informed = call(RUNNER, ProcessTools.RUN, Map.of("process", RETIRE, "values", Map.of("reason", "Tell me more"), "filter", stale()));
      Map<String, Object> more = json(String.valueOf(api(RUNNER).confirmAction(informed.extras().getPendingActionId()).get("message")));
      assertThat(more).containsEntry("status", "STOPPED_FOR_REVIEW").containsEntry("whyItCameBack", "The review says something the card did not.");
      assertThat(String.valueOf(more.get("review"))).contains("Linked menus will be rebuilt.");
      assertThat(RETIRED).isEmpty();
   }



   /*******************************************************************************
    ** A review that counts other records than the card comes back before
    ** every record is validated; the person can have them validated on a card
    ** of its own, and a card made before that no longer goes on.
    *******************************************************************************/
   @Test
   void aReviewThatCountsOtherRecordsThanTheCardComesBack() throws Exception
   {
      reviewedCount.set(31);
      ToolCallOutcome     proposed = call(RUNNER, ProcessTools.RUN, Map.of("process", BULK_DELETE, "filter", stale()));
      Map<String, Object> stopped  = json(String.valueOf(api(RUNNER).confirmAction(proposed.extras().getPendingActionId()).get("message")));
      assertThat(stopped).containsEntry("status", "STOPPED_FOR_REVIEW").containsEntry("canValidateFully", true)
         .containsEntry("whyItCameBack", "The process counts 31 records; the card counted 29.");
      assertThat(titles("Stale")).as("nothing is stored").hasSize(29);
      reviewedCount.set(null);

      String          run      = String.valueOf(stopped.get("run"));
      ToolCallOutcome store    = call(RUNNER, ProcessTools.RUN, Map.of("run", run));
      ToolCallOutcome validate = call(RUNNER, ProcessTools.RUN, Map.of("run", run, "validateFully", true));
      Map<String, Object> validated = api(RUNNER).confirmAction(validate.extras().getPendingActionId());
      assertThat(json(String.valueOf(validated.get("message")))).containsEntry("status", "STOPPED_FOR_REVIEW").containsEntry("canValidateFully", false).containsEntry("run", run);
      assertThat(titles("Stale")).as("validating stores nothing").hasSize(29);
      Map<String, Object> early = api(RUNNER).confirmAction(store.extras().getPendingActionId());
      assertThat(early).as("the card made before the run was validated").containsEntry("status", AssistantPendingAction.STATUS_FAILED);
      assertThat(String.valueOf(early.get("message"))).contains("no longer waiting where this card showed it");
      assertThat(titles("Stale")).hasSize(29);
   }



   /*******************************************************************************
    ** A screen is passed only when the card showed all of it. A screen that
    ** says more than a card shows (its card has the start of the text) is not
    ** passed: the run stops there, before the step after it.
    *******************************************************************************/
   @Test
   void aScreenThatSaysMoreThanACardShowsIsNotPassed() throws Exception
   {
      assertThat(LONG_TEXT.length()).isGreaterThan(ProcessTools.MAX_CARD_TEXT);
      ToolCallOutcome proposed = call(RUNNER, ProcessTools.RUN, Map.of("process", LONG_NOTICE));
      assertThat(lines(proposed)).anyMatch(line -> line.startsWith("Says=These are the terms of the change.") && line.endsWith("...") && !line.contains("the one that matters"));

      Map<String, Object> stopped = json(String.valueOf(api(RUNNER).confirmAction(proposed.extras().getPendingActionId()).get("message")));
      assertThat(stopped).containsEntry("status", "WAITING").containsEntry("whyItCameBack", "It says more than a card shows.");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).as("nothing after the screen ran").containsExactly("prepare");
   }



   /*******************************************************************************
    ** None of this lets the assistant act beyond the card or beyond the
    ** person: a stored proposal whose card showed less (made before this
    ** version) is not run, a proposal without the version of its set is not
    ** run, and a value the card could not have shown stops the run before it
    ** starts.
    *******************************************************************************/
   @Test
   void aProposalThatDoesNotSayWhatItsCardShowedIsNeverRun() throws Exception
   {
      for(String tampering : List.of("covers", "setVersion", "reserved"))
      {
         ToolCallOutcome proposed = call(RUNNER, ProcessTools.RUN, Map.of("process", BULK_EDIT, "values", Map.of("metaDescription", "X"), "filter", stale()));
         Integer         actionId = proposed.extras().getPendingActionId();
         QContext.init(qInstance, AssistantTestFixture.ownerSession(RUNNER, config));
         AssistantPendingAction stored = config.getRuntime().getStore().getPendingAction(RUNNER, actionId);
         Map<String, Object>    plan   = new LinkedHashMap<>(json(stored.getParamsJson()));
         switch(tampering)
         {
            case "covers" -> plan.remove("covers");
            case "setVersion" -> plan.remove("setVersion");
            default -> plan.put("values", Map.of("metaDescription", "X", "destinationTable", "blog_post"));
         }
         config.getRuntime().getStore().updateFields(AssistantPendingAction.TABLE_NAME, new QRecord().withValue("id", actionId).withValue("paramsJson", JsonUtils.toJson(plan)));
         QContext.clear();

         Map<String, Object> refused = api(RUNNER).confirmAction(actionId);
         assertThat(refused).as(tampering).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("outcome", "INVALID_INPUT");
         assertThat(String.valueOf(refused.get("message"))).as(tampering).containsAnyOf("nothing ran", "Nothing ran");
      }
      assertThat(descriptions("Stale")).as("nothing changed").noneMatch("X"::equals);
      assertThat(calls).extracting(UiApiCall::operation).as("no run was started").doesNotContain("POST " + ProcessTools.INIT_PATH);
   }



   /*******************************************************************************
    ** The host's process: it marks a page as retired, with the reason. A locked
    ** page cannot be retired, and a reason that asks for more makes its review
    ** say more.
    *******************************************************************************/
   public static class RetireTransform extends AbstractTransformStep
   {
      private int     fine;
      private int     locked;
      private boolean informs;



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void runOnePage(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         boolean storing = StreamedETLWithFrontendProcess.STEP_NAME_EXECUTE.equals(input.getStepName());
         informs = "Tell me more".equals(input.getValueString("reason"));
         for(QRecord record : input.getRecords())
         {
            if(String.valueOf(record.getValueString("title")).startsWith("Locked"))
            {
               locked++;
               continue;
            }
            fine++;
            record.setValue("metaDescription", "Retired: " + input.getValueString("reason"));
            output.addRecord(record);
            if(storing)
            {
               Map<String, Object> ran = new LinkedHashMap<>();
               ran.put("id", record.getValue("id"));
               ran.put("user", QContext.getQSession().getUser().getIdReference());
               ran.put("reason", input.getValueString("reason"));
               RETIRED.add(ran);
            }
         }
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ArrayList<ProcessSummaryLineInterface> getProcessSummary(RunBackendStepOutput output, boolean isForResultScreen)
      {
         ArrayList<ProcessSummaryLineInterface> lines = new ArrayList<>();
         lines.add(new ProcessSummaryLine(Status.OK, fine, isForResultScreen ? "pages were retired." : "pages will be retired."));
         if(locked > 0)
         {
            lines.add(new ProcessSummaryLine(Status.ERROR, locked, "pages are locked and cannot be retired."));
         }
         if(informs)
         {
            lines.add(new ProcessSummaryLine(Status.INFO, null, "Linked menus will be rebuilt."));
         }
         return (lines);
      }
   }



   /*******************************************************************************
    ** The application's rule: a locked page is not deleted.
    *******************************************************************************/
   public static class NoLockedPages extends AbstractPreDeleteCustomizer
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<QRecord> apply(List<QRecord> records)
      {
         for(QRecord record : records)
         {
            if(String.valueOf(record.getValueString("title")).startsWith("Locked"))
            {
               record.addError(new BadInputStatusMessage("This page is locked."));
            }
         }
         return (records);
      }
   }



   /*******************************************************************************
    ** The filter of the scenario: the stale pages.
    *******************************************************************************/
   private static Map<String, Object> stale()
   {
      return (startsWith("Stale"));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static Map<String, Object> startsWith(String title)
   {
      return (Map.of("booleanOperator", "AND", "criteria", List.of(Map.of("field", "title", "operator", "STARTS_WITH", "values", List.of(title)))));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static Map<String, Object> startsWithEither(String one, String other)
   {
      return (Map.of("booleanOperator", "OR", "criteria", List.of(Map.of("field", "title", "operator", "STARTS_WITH", "values", List.of(one)),
         Map.of("field", "title", "operator", "STARTS_WITH", "values", List.of(other)))));
   }



   /*******************************************************************************
    ** One tool call of a person with no chat around it, logged.
    *******************************************************************************/
   private ToolCallOutcome call(String person, String tool, Map<String, Object> input) throws Exception
   {
      return (config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, person, tool, input), null, false));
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
    ** The lines of a proposal's card, as "label=value".
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private static List<String> lines(ToolCallOutcome proposed)
   {
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      return (((List<Map<String, Object>>) proposed.result().getRender().get("changes")).stream().map(line -> line.get("label") + "=" + line.get("value")).toList());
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
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.ADMIN, config));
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
    ** The pages whose title starts with a text, as the application holds them.
    *******************************************************************************/
   private List<QRecord> pagesStartingWith(String title) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor("seeder-0"));
      try
      {
         return (new QueryAction().execute(new QueryInput("page").withFilter(new QQueryFilter(new QFilterCriteria("title", QCriteriaOperator.STARTS_WITH, title)))).getRecords());
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private List<String> titles(String startingWith) throws Exception
   {
      return (values(startingWith, "title"));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private List<String> descriptions(String startingWith) throws Exception
   {
      return (values(startingWith, "metaDescription"));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private List<String> values(String startingWith, String field) throws Exception
   {
      return (pagesStartingWith(startingWith).stream().map(record -> record.getValueString(field)).toList());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private Serializable idOf(String title) throws Exception
   {
      return (pagesStartingWith(title).get(0).getValue("id"));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private void insert(List<QRecord> pages) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor("seeder-0"));
      new InsertAction().execute(new InsertInput("page").withRecords(new ArrayList<>(pages)));
      QContext.clear();
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private void update(QRecord page) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor("seeder-0"));
      new UpdateAction().execute(new UpdateInput("page").withRecords(new ArrayList<>(List.of(page))));
      QContext.clear();
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private void delete(Serializable id) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor("seeder-0"));
      new DeleteAction().execute(new DeleteInput("page").withPrimaryKeys(new ArrayList<>(List.of(id))));
      QContext.clear();
   }
}
