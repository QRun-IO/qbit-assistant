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


import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.RuntimeInternals;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.uiapi.CoreUiApiGateway;
import com.kingsrook.qbits.assistant.uiapi.UiApiCall;
import com.kingsrook.qbits.assistant.uiapi.UiApiGateway;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** When the application hands the work of a confirmed run to a background
 ** job (core diverts the storing step of a large or always-durable process to
 ** a durable job), the job is the confirming person's, the assistant starts
 ** nothing and controls nothing, and the run's outcome is the job's: rows
 ** done, rows failed and why.
 **
 ** The application here is the fixture's own UI API with two things in front
 ** of it, as a host with durable jobs answers (the fixture has no durable
 ** jobs tables): the init of backgroundSync answers as core's diverted step
 ** does (the process ended, with the id of the job it became), and the job is
 ** read as its owner reads it, state by state. Every other call goes to the
 ** real UI API.
 *******************************************************************************/
class ProcessJobPathTest extends BaseAssistantTest
{
   private static final String RUNNER = "author-runner";

   private static final String DIVERTED = "{\"type\":\"COMPLETE\",\"processUUID\":\"p-41\",\"values\":{\"durableJobId\":41,\"processResults\":[{\"status\":\"INFO\","
      + "\"message\":\"This is running as a background job (job 41) over 3 rows. You can leave this page.\"}]}}";

   private final List<UiApiCall> jobCalls = new CopyOnWriteArrayList<>();
   private final List<String>    states   = new CopyOnWriteArrayList<>();
   private final AtomicInteger   reads    = new AtomicInteger();
   private volatile Integer      refused;
   private volatile boolean      startsSlowly;
   private CoreUiApiGateway      core;



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   protected AssistantTestFixture.InstanceCustomizer instanceCustomizer()
   {
      return (ProcessFixture::customize);
   }



   /*******************************************************************************
    ** The UI API, with the durable jobs of a host that has them.
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.withReviewedProcesses(ProcessFixture.REVIEWED);
      config.withUiApiGateway(new UiApiGateway()
      {
         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         public boolean isInvocable(String method, String pathTemplate)
         {
            return (pathTemplate.startsWith("/jobs") || core.isInvocable(method, pathTemplate));
         }



         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         public UiApiResult invoke(UiApiCall call) throws QException
         {
            if(call.getPathTemplate().contains("/jobs"))
            {
               jobCalls.add(call);
               if(refused != null)
               {
                  /////////////////////////////////////////////////////////////////
                  // a person without the read permission of the jobs table: core //
                  // refuses every jobs operation                                 //
                  /////////////////////////////////////////////////////////////////
                  return (new UiApiResult(refused, "{\"error\":\"Permission denied.\"}"));
               }
               return (new UiApiResult(200, states.get(Math.min(reads.getAndIncrement(), states.size() - 1))));
            }
            if(call.getPathTemplate().equals(ProcessTools.INIT_PATH) && "backgroundSync".equals(call.getPathParams().get("processName")))
            {
               return (new UiApiResult(200, startsSlowly ? "{\"type\":\"JOB_STARTED\",\"processUUID\":\"p-41\",\"jobUUID\":\"j-41\"}" : DIVERTED));
            }
            if(call.getPathTemplate().equals(ProcessTools.STATUS_PATH) && "backgroundSync".equals(call.getPathParams().get("processName")))
            {
               return (new UiApiResult(200, DIVERTED));
            }
            return (core.invoke(call));
         }
      });
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @BeforeEach
   void serve()
   {
      core = new CoreUiApiGateway(() -> UiApiTestServer.serve(qInstance, config), qInstance);
      UiApiTestServer.serve(qInstance, config);
      ProcessFixture.grant(RUNNER);
      ProcessFixture.RAN.clear();
      jobCalls.clear();
      states.clear();
      reads.set(0);
      refused = null;
      startsSlowly = false;
   }



   /*******************************************************************************
    ** A job the application started by itself is waited for like any step, and
    ** its outcome is on the card: how many rows were done, how many failed and
    ** why. The reasons are the lines of the job's summary; nothing else of the
    ** job (its rows) is passed on. The assistant only ever read the job, as
    ** the person.
    *******************************************************************************/
   @Test
   void aJobTheApplicationStartedIsWaitedForAndItsOutcomeIsOnTheCard() throws Exception
   {
      states.add(job("RUNNING", 1, 0, null));
      states.add(job("COMPLETED_WITH_ERRORS", 3, 1, "[{\"status\":\"OK\",\"count\":2,\"message\":\"2 posts were synced.\"},"
         + "{\"status\":\"ERROR\",\"count\":1,\"message\":\"1 post could not be synced: it is locked.\"},{\"rows\":[\"RECORD_DATA\"]}]"));

      ToolCallOutcome proposed = call(ProcessTools.RUN, Map.of("process", "backgroundSync", "recordIds", List.of("1", "2", "3")));
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat(jobCalls).as("nothing is asked of a job before the person confirms").isEmpty();

      Map<String, Object> confirmed = confirm(proposed);
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED).containsEntry("outcome", "OK");
      assertThat(String.valueOf(confirmed.get("resultSummary")))
         .isEqualTo("Background Sync finished as background job 41 with errors: 3 rows done, 1 failed. 1 post could not be synced: it is locked.");
      assertThat(String.valueOf(confirmed.get("message"))).contains("\"rowsFailed\":1").contains("2 posts were synced.").doesNotContain("RECORD_DATA");
      assertThat(String.valueOf(confirmed.get("href"))).startsWith("/app/");
      assertThat(jobCalls).as("the job was read, as the person, and nothing else was asked of it").hasSize(2).allSatisfy(read ->
      {
         assertThat(read.operation()).isEqualTo("GET " + ProcessTools.JOB_PATH);
         assertThat(read.getSessionUUID()).isEqualTo(RUNNER);
      });
   }



   /*******************************************************************************
    ** An application that does not let a job that came through the assistant
    ** start by itself (core's default) creates it waiting for a second action.
    ** That is not what the person confirmed. The assistant starts nothing: it
    ** cancels the job, as the person, so that none is left waiting (two of
    ** them would have the application refuse the person's next run), and the
    ** card says the run did not happen and why. It never says "done".
    *******************************************************************************/
   @Test
   void aJobTheApplicationCreatedWaitingIsCancelledAndTheCardSaysItDidNotRun() throws Exception
   {
      states.add(job("AWAITING_CONFIRMATION", 0, 0, null));

      Map<String, Object> confirmed = confirm(call(ProcessTools.RUN, Map.of("process", "backgroundSync", "recordIds", List.of("1", "2", "3"))));
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("outcome", "ERROR");
      assertThat(String.valueOf(confirmed.get("resultSummary"))).startsWith("Background Sync did not run: this application hands a run of this size to a background job")
         .contains("The job (41) was cancelled and nothing changed.").doesNotContain("finished");
      assertThat(jobCalls).extracting(UiApiCall::operation).as("read, then cancelled; nothing starts the job").containsExactly("GET " + ProcessTools.JOB_PATH, "POST " + ProcessTools.JOB_CANCEL_PATH);
      assertThat(jobCalls).allSatisfy(asked -> assertThat(asked.getSessionUUID()).as("as the person").isEqualTo(RUNNER));
      assertThat(ProcessFixture.RAN).as("the process itself did not run").isEmpty();
   }



   /*******************************************************************************
    ** A job that is still working when the confirmation has waited as long as
    ** it waits ends the action as running in the background, never as done;
    ** how it ended is read with get_run_status, with its counts and reasons.
    *******************************************************************************/
   @Test
   void aJobThatOutlastsTheWaitIsReportedAsRunningAndReadLater() throws Exception
   {
      for(ToolFamily family : RuntimeInternals.ownToolFamilies(config.getRuntime()))
      {
         if(family instanceof ProcessToolFamily processes)
         {
            processes.processTools().setWaitMillis(120);
         }
      }
      states.add(job("RUNNING", 1, 0, null));

      Map<String, Object> confirmed = confirm(call(ProcessTools.RUN, Map.of("process", "backgroundSync", "recordIds", List.of("1", "2", "3"))));
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED).containsEntry("outcome", "OK");
      assertThat(String.valueOf(confirmed.get("resultSummary"))).isEqualTo("Background Sync was started as background job 41 and has not finished (running, 1 row done).");
      assertThat(String.valueOf(confirmed.get("message"))).contains("never say it finished");

      states.clear();
      states.add(job("FAILED", 2, 2, "[{\"status\":\"ERROR\",\"count\":2,\"message\":\"2 posts are locked.\"}]"));
      ToolCallOutcome status = call(ProcessTools.STATUS, Map.of("jobId", 41));
      assertThat(status.result().getSummary()).isEqualTo("Job 41 is failed");
      assertThat(status.result().getModelContent()).contains("\"rowsFailed\":2").contains("2 posts are locked.").contains("\"percent\":50").doesNotContain("a text");
      assertThat(jobCalls).extracting(UiApiCall::operation).as("only reads").containsOnly("GET " + ProcessTools.JOB_PATH);
   }



   /*******************************************************************************
    ** A job the person may not read (core asks for the read permission of the
    ** jobs table on every jobs operation) is never reported as running or as
    ** done: nothing was read of it. The card says the outcome could not be
    ** read, that the job may be waiting to be started, and who can look. The
    ** action is not EXECUTED.
    *******************************************************************************/
   @Test
   void aJobThatCannotBeReadIsNeverReportedAsRunningOrDone() throws Exception
   {
      refused = 403;
      Map<String, Object> confirmed = confirm(call(ProcessTools.RUN, Map.of("process", "backgroundSync", "recordIds", List.of("1", "2", "3"))));
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("outcome", "ERROR");
      assertThat(String.valueOf(confirmed.get("resultSummary"))).startsWith("Background Sync was handed to background job 41, and its outcome could not be read (HTTP 403: you may not read jobs here)")
         .contains("It may be waiting to be started").contains("Ask an administrator to look at job 41").doesNotContain("which is running").doesNotContain("has not finished")
         .doesNotContain("finished as");
      assertThat(String.valueOf(confirmed.get("message"))).contains("\"status\":\"UNKNOWN\"").contains("Never say it is running");

      refused = null;
      jobCalls.clear();
      states.add("{\"jobId\":41,\"status\":\"SOMETHING_NEW\"}");
      Map<String, Object> unknown = confirm(call(ProcessTools.RUN, Map.of("process", "backgroundSync", "recordIds", List.of("1", "2", "3"))));
      assertThat(unknown).as("a state this version does not know").containsEntry("status", AssistantPendingAction.STATUS_FAILED);
      assertThat(String.valueOf(unknown.get("resultSummary"))).contains("its outcome could not be read");
   }



   /*******************************************************************************
    ** get_run_status reads. A run whose step went to the background and then
    ** became a job that waits is reported, on a status check, as a job that
    ** waits: the check cancels nothing.
    *******************************************************************************/
   @Test
   void aStatusCheckCancelsNothing() throws Exception
   {
      for(ToolFamily family : RuntimeInternals.ownToolFamilies(config.getRuntime()))
      {
         if(family instanceof ProcessToolFamily processes)
         {
            processes.processTools().setWaitMillis(0);
         }
      }
      startsSlowly = true;
      states.add(job("AWAITING_CONFIRMATION", 0, 0, null));
      Map<String, Object> confirmed = confirm(call(ProcessTools.RUN, Map.of("process", "backgroundSync", "recordIds", List.of("1", "2", "3"))));
      assertThat(String.valueOf(confirmed.get("resultSummary"))).startsWith("Background Sync was started and has not finished (run ");
      String run = String.valueOf(confirmed.get("resultSummary")).replaceAll("(?s).*\\(run ([0-9a-f]+)\\).*", "$1");

      ToolCallOutcome status = call(ProcessTools.STATUS, Map.of("run", run));
      assertThat(status.result().getSummary()).contains("waits on its job record").doesNotContain("was cancelled");
      assertThat(jobCalls).extracting(UiApiCall::operation).as("read, and nothing else").containsExactly("GET " + ProcessTools.JOB_PATH);
   }



   /*******************************************************************************
    ** A job as the application shows it to its owner.
    *******************************************************************************/
   private static String job(String status, int done, int failed, String summary)
   {
      return ("{\"jobId\":41,\"status\":\"" + status + "\",\"label\":\"Background Sync\",\"rowsTotal\":3,\"rowsDone\":" + done + ",\"rowsFailed\":" + failed
         + ",\"progress\":{\"percent\":50,\"note\":\"a text\"}" + (summary == null ? "" : ",\"summary\":" + summary) + "}");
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
    ** One tool call of the person with no chat around it, logged.
    *******************************************************************************/
   private ToolCallOutcome call(String tool, Map<String, Object> input) throws Exception
   {
      return (config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, RUNNER, tool, input), null, false));
   }
}
