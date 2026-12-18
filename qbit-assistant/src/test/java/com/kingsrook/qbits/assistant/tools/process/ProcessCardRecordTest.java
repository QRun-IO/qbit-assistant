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


import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.processes.BackendStep;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.processes.ProcessMetaDataAdjustment;
import com.kingsrook.qqq.backend.core.model.actions.processes.ProcessSummaryLine;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunBackendStepInput;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunBackendStepOutput;
import com.kingsrook.qqq.backend.core.model.actions.processes.Status;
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
import com.kingsrook.qqq.backend.core.model.metadata.processes.QFunctionInputMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QRecordListMetaData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** A screen is passed for the person only against the record of what their
 ** card displayed, and a review only after its lines were judged. Each test
 ** here is a case an independent review proved against the first version of
 ** "one confirmation runs a process to its end", where a run went on to store
 ** past something the person never saw:
 ** - a screen outside the process's list of steps (core's optional steps),
 **   with a text and a defaulted option, which the card never displayed;
 ** - a review with an error and a warning in a process that is not core's
 **   streamed one, answered with "validate first" before its lines were read;
 ** - a review that counts the card's records and says nothing else;
 ** - a screen the process changed while it ran;
 ** - (second review) a review with an input whose value the process changed
 **   after the card was made, and a review with a value to read: its count and
 **   its lines agreed with the card, so it was passed, and the storing step
 **   ran with the option the card never showed.
 *******************************************************************************/
class ProcessCardRecordTest extends BaseAssistantTest
{
   private static final String RUNNER = "author-runner";

   private static final String TIDY    = "tidyArchive";
   private static final String RETAG   = "retagPosts";
   private static final String QUIET   = "quietReview";
   private static final String AGREED  = "agreedReview";
   private static final String REWRITE = "rewriteScreen";
   private static final String OPTION  = "reviewWithAnOption";
   private static final String CHANGED = "reviewWithAChangedOption";
   private static final String IMPACT  = "reviewWithAValueToRead";

   private static final String PURGE_TEXT = "Everything in the archive is purged as well, permanently.";



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   protected AssistantTestFixture.InstanceCustomizer instanceCustomizer()
   {
      return (ProcessCardRecordTest::customize);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void customize(QInstance qInstance)
   {
      ProcessFixture.customize(qInstance);

      ///////////////////////////////////////////////////////////////////////
      // a step sends the run through a screen that is not in the process's //
      // list of steps: a text, and an option that is on by default         //
      ///////////////////////////////////////////////////////////////////////
      QProcessMetaData tidy = process(TIDY, "Tidy Archive")
         .withStep(new QFrontendStepMetaData().withName("options").withLabel("Options")
            .withComponent(new QFrontendComponentMetaData().withType(QComponentType.EDIT_FORM))
            .withFormField(new QFieldMetaData("note", QFieldType.STRING).withLabel("Note").withIsRequired(true)))
         .withStep(new QBackendStepMetaData().withName("prepare").withCode(new QCodeReference(Reroute.class)))
         .withStep(new QBackendStepMetaData().withName("apply").withCode(new QCodeReference(ProcessFixture.Work.class)))
         .withStep(result());
      tidy.withOptionalStep(new QFrontendStepMetaData().withName("extra").withLabel("Extra")
         .withComponent(new QFrontendComponentMetaData().withType(QComponentType.HELP_TEXT).withValue("text", PURGE_TEXT))
         .withComponent(new QFrontendComponentMetaData().withType(QComponentType.EDIT_FORM))
         .withFormField(new QFieldMetaData("purgeEverything", QFieldType.BOOLEAN).withLabel("Purge Everything").withDefaultValue(true)));
      qInstance.addProcess(tidy);
      qInstance.getApp("content").withChild(tidy);

      ///////////////////////////////////////////////////////////////////////
      // processes over posts with a review that are not core's streamed    //
      // one: the step after the review is the one that stores             //
      ///////////////////////////////////////////////////////////////////////
      for(Object[] reviewed : new Object[][] { { RETAG, "Retag Posts", WarnPreview.class }, { QUIET, "Quiet Review", CountPreview.class }, { AGREED, "Agreed Review", FinePreview.class } })
      {
         qInstance.addProcess(process((String) reviewed[0], (String) reviewed[1]).withTableName("blog_post").withMinInputRecords(1)
            .withStep(new QBackendStepMetaData().withName("preview").withCode(new QCodeReference((Class<?>) reviewed[2]))
               .withInputData(new QFunctionInputMetaData().withRecordListMetaData(new QRecordListMetaData().withTableName("blog_post"))))
            .withStep(new QFrontendStepMetaData().withName("review").withLabel("Review").withComponent(new QFrontendComponentMetaData().withType(QComponentType.VALIDATION_REVIEW_SCREEN)))
            .withStep(new QBackendStepMetaData().withName("store").withCode(new QCodeReference(ProcessFixture.Work.class)))
            .withStep(result()));
      }

      ///////////////////////////////////////////////////////////////////////
      // reviews that have something of their own: an option with a default //
      // (which the preview of one of them changes), and a value to read    //
      ///////////////////////////////////////////////////////////////////////
      for(Object[] reviewed : new Object[][] { { OPTION, "Option Review", FinePreview.class, true }, { CHANGED, "Changed Option", ChangingPreview.class, true },
         { IMPACT, "Impact Review", ChangingPreview.class, false } })
      {
         QFrontendStepMetaData review = new QFrontendStepMetaData().withName("review").withLabel("Review").withComponent(new QFrontendComponentMetaData().withType(QComponentType.VALIDATION_REVIEW_SCREEN));
         if((Boolean) reviewed[3])
         {
            review.withComponent(new QFrontendComponentMetaData().withType(QComponentType.EDIT_FORM)).withFormField(new QFieldMetaData("mode", QFieldType.STRING).withLabel("Mode").withDefaultValue("soft"));
         }
         else
         {
            review.withComponent(new QFrontendComponentMetaData().withType(QComponentType.VIEW_FORM)).withViewField(new QFieldMetaData("impact", QFieldType.STRING).withLabel("Impact"));
         }
         qInstance.addProcess(process((String) reviewed[0], (String) reviewed[1]).withTableName("blog_post").withMinInputRecords(1)
            .withStep(new QBackendStepMetaData().withName("preview").withCode(new QCodeReference((Class<?>) reviewed[2]))
               .withInputData(new QFunctionInputMetaData().withRecordListMetaData(new QRecordListMetaData().withTableName("blog_post"))))
            .withStep(review)
            .withStep(new QBackendStepMetaData().withName("store").withCode(new QCodeReference(ProcessFixture.Work.class)))
            .withStep(result()));
      }

      ///////////////////////////////////////////////////////////////////////
      // a step replaces a screen that is on the card by one of its own     //
      ///////////////////////////////////////////////////////////////////////
      QProcessMetaData rewrite = process(REWRITE, "Rewrite Screen")
         .withStep(new QBackendStepMetaData().withName("prepare").withCode(new QCodeReference(Rewrite.class)))
         .withStep(new QFrontendStepMetaData().withName("terms").withLabel("Terms")
            .withComponent(new QFrontendComponentMetaData().withType(QComponentType.HELP_TEXT).withValue("text", "Nothing is deleted.")))
         .withStep(new QBackendStepMetaData().withName("apply").withCode(new QCodeReference(ProcessFixture.Work.class)));
      qInstance.addProcess(rewrite);
      qInstance.getApp("content").withChild(rewrite);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static QProcessMetaData process(String name, String label)
   {
      return (new QProcessMetaData().withName(name).withLabel(label).withPermissionRules(new QPermissionRules().withLevel(PermissionLevel.HAS_ACCESS_PERMISSION)));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static QFrontendStepMetaData result()
   {
      return (new QFrontendStepMetaData().withName("result").withLabel("Result").withComponent(new QFrontendComponentMetaData().withType(QComponentType.PROCESS_SUMMARY_RESULTS)));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      List<String> reviewed = new ArrayList<>(ProcessFixture.REVIEWED);
      reviewed.addAll(List.of(TIDY, RETAG, QUIET, AGREED, REWRITE, OPTION, CHANGED, IMPACT));
      config.withReviewedProcesses(reviewed);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @BeforeEach
   void grant()
   {
      ProcessFixture.grant(RUNNER);
      for(String name : List.of(TIDY, RETAG, QUIET, AGREED, REWRITE, OPTION, CHANGED, IMPACT))
      {
         AssistantTestFixture.grant(RUNNER, name + ".hasAccess");
      }
      ProcessFixture.RAN.clear();
   }



   /*******************************************************************************
    ** A screen the process reaches that is not in its list of steps was never
    ** on the card. It is not passed: the run stops at it with nothing after it
    ** done, and going on is a new card that shows its text and its option,
    ** which the person can then see is on.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void aScreenThatWasNeverOnTheCardIsNotPassed() throws Exception
   {
      ToolCallOutcome proposed = call(ProcessTools.RUN, Map.of("process", TIDY, "values", Map.of("note", "spring clean")));
      assertThat(lines(proposed)).as("the card says nothing of the screen outside the list").containsExactly("Process=Tidy Archive", "Note=spring clean", "Runs=When you confirm, to its end.");

      Map<String, Object> confirmed = confirm(proposed);
      Map<String, Object> stopped   = json(String.valueOf(confirmed.get("message")));
      assertThat(stopped).as(String.valueOf(confirmed.get("message"))).containsEntry("status", "WAITING").containsEntry("step", "Extra").containsEntry("whyItCameBack", "This screen was not on the card.");
      assertThat(String.valueOf(confirmed.get("resultSummary"))).doesNotContain("finished");
      assertThat(ProcessFixture.RAN).as("the storing step did not run").noneMatch(ran -> "apply".equals(ran.get("step")));

      ToolCallOutcome goingOn = call(ProcessTools.RUN, Map.of("run", String.valueOf(stopped.get("run"))));
      assertThat(lines(goingOn)).as("the second card shows what the screen shows").contains("Says=" + PURGE_TEXT, "Purge Everything=true", "Why it came back=This screen was not on the card.");
      assertThat(confirm(goingOn)).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(ProcessFixture.RAN).as("stored once the person confirmed the card that showed the option").anySatisfy(ran ->
      {
         assertThat(ran).containsEntry("step", "apply");
         assertThat(String.valueOf(((Map<String, Object>) ran.get("values")).get("purgeEverything"))).isEqualTo("true");
      });
   }



   /*******************************************************************************
    ** A review with an error and a warning, in a process that is not core's
    ** streamed one. Its lines are judged before any step is answered: the run
    ** stops at the review, and the step after it (which stores) does not run.
    ** The review is never answered with "validate first" there.
    *******************************************************************************/
   @Test
   void aReviewWithAWarningOrAnErrorIsJudgedBeforeAnyStepIsAnswered() throws Exception
   {
      assertThat(ProcessTools.validatesWithoutStoring(qInstance.getProcess(RETAG))).as("its next step is its own").isFalse();
      assertThat(ProcessTools.validatesWithoutStoring(qInstance.getProcess("blog_post.bulkEdit"))).as("core's streamed process validates without storing").isTrue();

      Map<String, Object> confirmed = confirm(call(ProcessTools.RUN, Map.of("process", RETAG, "recordIds", List.of("1", "2", "3"))));
      Map<String, Object> stopped   = json(String.valueOf(confirmed.get("message")));
      assertThat(stopped).as(String.valueOf(confirmed.get("message"))).containsEntry("status", "STOPPED_FOR_REVIEW").containsEntry("whyItCameBack", "The review has an error for 1 record.");
      assertThat(String.valueOf(stopped.get("review"))).contains("post is locked and will be skipped.").contains("posts are published and will be unpublished.");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).as("nothing was stored").doesNotContain("store");
   }



   /*******************************************************************************
    ** A review is passed only on evidence. One that counts the card's records
    ** and says nothing of what will happen to them, in a process that cannot
    ** validate them first, is the person's to read: the run stops. One whose
    ** lines are all fine and count every record of the card is passed.
    *******************************************************************************/
   @Test
   void aReviewThatSaysNothingOfTheRecordsIsNotPassedAndOneThatAgreesIs() throws Exception
   {
      Map<String, Object> quiet = json(String.valueOf(confirm(call(ProcessTools.RUN, Map.of("process", QUIET, "recordIds", List.of("1", "2", "3")))).get("message")));
      assertThat(quiet).containsEntry("status", "STOPPED_FOR_REVIEW").containsEntry("whyItCameBack", "The review does not say what will happen to the records.");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).as("nothing was stored").doesNotContain("store");

      Map<String, Object> agreed = confirm(call(ProcessTools.RUN, Map.of("process", AGREED, "recordIds", List.of("1", "2", "3"))));
      assertThat(agreed).as(String.valueOf(agreed.get("message"))).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(String.valueOf(agreed.get("resultSummary"))).startsWith("Agreed Review finished");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).contains("store");

      ProcessFixture.RAN.clear();
      Map<String, Object> fewer = json(String.valueOf(confirm(call(ProcessTools.RUN, Map.of("process", AGREED, "recordIds", List.of("1", "2")))).get("message")));
      assertThat(fewer).as("its lines count three records, the card two").containsEntry("status", "STOPPED_FOR_REVIEW");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).doesNotContain("store");
   }



   /*******************************************************************************
    ** A review is a screen too: what it has of its own is passed only against
    ** the record of what the card displayed, however well its count and its
    ** lines agree. The card said "Mode: soft (its default)" and the process
    ** holds "hard" at the review: the run stops there, nothing is stored, and
    ** going on is a new card that shows the value the process has. A review
    ** with a value to read ("Also unpublishes 250 linked pages") stops the
    ** same way and its card shows the value.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void aReviewsOwnInputsAndValuesAreHeldToWhatTheCardShowed() throws Exception
   {
      ToolCallOutcome proposed = call(ProcessTools.RUN, Map.of("process", CHANGED, "recordIds", List.of("1", "2", "3")));
      assertThat(lines(proposed)).contains("Mode=soft (its default)");
      Map<String, Object> stopped = json(String.valueOf(confirm(proposed).get("message")));
      assertThat(stopped).containsEntry("status", "STOPPED_FOR_REVIEW").containsEntry("whyItCameBack", "\"Mode\" has a value the card did not show.");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).as("nothing was stored").doesNotContain("store");

      ToolCallOutcome goOn = call(ProcessTools.RUN, Map.of("run", String.valueOf(stopped.get("run"))));
      assertThat(lines(goOn)).as("the card to go on with shows what the process holds now").contains("Mode=hard").contains("Why it came back=\"Mode\" has a value the card did not show.");
      assertThat(confirm(goOn)).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(ProcessFixture.RAN).as("and only then is it stored, with the value that card showed").anySatisfy(ran ->
      {
         assertThat(ran).containsEntry("step", "store");
         assertThat(String.valueOf(((Map<String, Object>) ran.get("values")).get("mode"))).isEqualTo("hard");
      });

      ProcessFixture.RAN.clear();
      ToolCallOutcome impact = call(ProcessTools.RUN, Map.of("process", IMPACT, "recordIds", List.of("1", "2", "3")));
      assertThat(lines(impact)).as("the card has nothing of the value: it did not exist yet").noneMatch(line -> line.contains("250"));
      Map<String, Object> read = json(String.valueOf(confirm(impact).get("message")));
      assertThat(read).containsEntry("status", "STOPPED_FOR_REVIEW").containsEntry("whyItCameBack", "It shows values to read that were not known when the card was made.");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).doesNotContain("store");
      assertThat(lines(call(ProcessTools.RUN, Map.of("run", String.valueOf(read.get("run")))))).contains("Impact=Also unpublishes 250 linked pages.");
   }



   /*******************************************************************************
    ** And a review whose own input has the value the card showed is passed on
    ** the one confirmation: the default the card named, or the value the
    ** person gave, which is the value the storing step then runs with. A value
    ** given for a review's input that the process then changes comes back.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void aReviewWhoseOwnInputIsAsTheCardShowedItIsPassed() throws Exception
   {
      Map<String, Object> byDefault = confirm(call(ProcessTools.RUN, Map.of("process", OPTION, "recordIds", List.of("1", "2", "3"))));
      assertThat(byDefault).as(String.valueOf(byDefault.get("message"))).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(String.valueOf(byDefault.get("resultSummary"))).startsWith("Option Review finished");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).contains("store");

      ProcessFixture.RAN.clear();
      ToolCallOutcome given = call(ProcessTools.RUN, Map.of("process", OPTION, "recordIds", List.of("1", "2", "3"), "values", Map.of("mode", "firm")));
      assertThat(lines(given)).contains("Mode=firm");
      assertThat(confirm(given)).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(ProcessFixture.RAN).anySatisfy(ran ->
      {
         assertThat(ran).containsEntry("step", "store");
         assertThat(String.valueOf(((Map<String, Object>) ran.get("values")).get("mode"))).isEqualTo("firm");
      });

      ProcessFixture.RAN.clear();
      Map<String, Object> overruled = json(String.valueOf(confirm(call(ProcessTools.RUN, Map.of("process", CHANGED, "recordIds", List.of("1", "2", "3"), "values", Map.of("mode", "firm")))).get("message")));
      assertThat(overruled).as("the person said firm, the process made it hard").containsEntry("status", "STOPPED_FOR_REVIEW").containsEntry("whyItCameBack", "\"Mode\" has a value the card did not show.");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).doesNotContain("store");
   }



   /*******************************************************************************
    ** A screen the process changed while it ran (here: the text of a screen
    ** that is on the card) is not the screen the card displayed, and what it
    ** shows now cannot be put on a card either: the run stops there and does
    ** not go on through the assistant.
    *******************************************************************************/
   @Test
   void aScreenTheProcessChangedWhileItRanIsNotPassed() throws Exception
   {
      ToolCallOutcome proposed = call(ProcessTools.RUN, Map.of("process", REWRITE));
      assertThat(lines(proposed)).contains("Says=Nothing is deleted.");

      Map<String, Object> confirmed = confirm(proposed);
      Map<String, Object> stopped   = json(String.valueOf(confirmed.get("message")));
      assertThat(stopped).as(String.valueOf(confirmed.get("message"))).containsEntry("status", "WAITING");
      assertThat(String.valueOf(stopped.get("next"))).contains("a screen the process changed while it ran").contains("does not go on through the assistant");
      assertThat(ProcessFixture.RAN).extracting(ran -> ran.get("step")).as("nothing after the screen ran").doesNotContain("apply");
      assertThat(call(ProcessTools.RUN, Map.of("run", String.valueOf(stopped.get("run")))).result().getOutcome()).as("and no card goes on with it").isEqualTo(AiToolOutcome.INVALID_INPUT);
   }



   /*******************************************************************************
    ** A step that sends the run through a screen that is not in the process's
    ** list of steps (core's optional steps).
    *******************************************************************************/
   public static class Reroute implements BackendStep
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         output.setProcessName(input.getProcessName());
         output.updateStepList(List.of("options", "prepare", "extra", "apply", "result"));
      }
   }



   /*******************************************************************************
    ** A step that replaces a screen of the process by one that says something
    ** else.
    *******************************************************************************/
   public static class Rewrite implements BackendStep
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         output.setProcessMetaDataAdjustment(new ProcessMetaDataAdjustment().withUpdatedFrontendStepList(new ArrayList<>(List.of(new QFrontendStepMetaData().withName("terms").withLabel("Terms")
            .withComponent(new QFrontendComponentMetaData().withType(QComponentType.HELP_TEXT).withValue("text", "Everything is deleted."))))));
      }
   }



   /*******************************************************************************
    ** A preview that counts three records, with an error and a warning.
    *******************************************************************************/
   public static class WarnPreview implements BackendStep
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         output.addValue("recordCount", 3);
         output.addValue("validationSummary", new ArrayList<>(List.of(new ProcessSummaryLine(Status.ERROR, 1, "post is locked and will be skipped."),
            new ProcessSummaryLine(Status.WARNING, 2, "posts are published and will be unpublished."))));
      }
   }



   /*******************************************************************************
    ** A preview that counts the records it was given and says nothing else.
    *******************************************************************************/
   public static class CountPreview implements BackendStep
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         output.addValue("recordCount", 3);
      }
   }



   /*******************************************************************************
    ** A preview that counts three records and finds all three fine.
    *******************************************************************************/
   public static class FinePreview implements BackendStep
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         output.addValue("recordCount", input.getRecords().size());
         output.addValue("validationSummary", new ArrayList<>(List.of(new ProcessSummaryLine(Status.OK, 3, "posts will be retagged."))));
      }
   }



   /*******************************************************************************
    ** A preview that finds all three records fine, and changes what the review
    ** after it has: an option of the review, and a value the review shows.
    *******************************************************************************/
   public static class ChangingPreview implements BackendStep
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         output.addValue("recordCount", input.getRecords().size());
         output.addValue("mode", "hard");
         output.addValue("impact", "Also unpublishes 250 linked pages.");
         output.addValue("validationSummary", new ArrayList<>(List.of(new ProcessSummaryLine(Status.OK, 3, "posts will be retagged."))));
      }
   }



   /*******************************************************************************
    ** One tool call of the person with no chat around it, logged.
    *******************************************************************************/
   private ToolCallOutcome call(String tool, Map<String, Object> input) throws Exception
   {
      return (config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, RUNNER, tool, input), null, false));
   }



   /*******************************************************************************
    ** Confirm a proposal as the person.
    *******************************************************************************/
   private Map<String, Object> confirm(ToolCallOutcome proposed) throws Exception
   {
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      QContext.init(qInstance, AssistantTestFixture.sessionFor(RUNNER));
      return (new AssistantApi(config.getRuntime(), QContext.getQSession()).confirmAction(proposed.extras().getPendingActionId()));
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
}
