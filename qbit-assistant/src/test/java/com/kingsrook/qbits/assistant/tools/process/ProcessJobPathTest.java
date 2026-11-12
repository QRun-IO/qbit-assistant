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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.uiapi.CoreUiApiGateway;
import com.kingsrook.qbits.assistant.uiapi.UiApiCall;
import com.kingsrook.qbits.assistant.uiapi.UiApiGateway;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** A process the application says may run as a durable job is run as one:
 ** the confirmed run creates the job, and never starts it. Core creates a job
 ** launched from the assistant channel waiting for the person and refuses to
 ** start it from that channel; the assistant sends nothing that would make
 ** core start it, and calls no operation that starts one.
 **
 ** The application here is the fixture's own UI API with two things in front
 ** of it: backgroundSync is reported as eligible to run as a job, and the job
 ** operations answer as core answers the assistant channel (the fixture has
 ** no durable jobs tables). Every other call goes to the real UI API.
 *******************************************************************************/
class ProcessJobPathTest extends BaseAssistantTest
{
   private static final String RUNNER = "author-runner";

   private final List<UiApiCall> jobCalls = new CopyOnWriteArrayList<>();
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
            return (pathTemplate.equals(ProcessTools.LAUNCH_PATH) || pathTemplate.startsWith("/jobs") || core.isInvocable(method, pathTemplate));
         }



         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         @SuppressWarnings("unchecked")
         public UiApiResult invoke(UiApiCall call) throws QException
         {
            if(call.getPathTemplate().equals(ProcessTools.LAUNCH_PATH) || call.getPathTemplate().startsWith("/jobs"))
            {
               jobCalls.add(call);
               return (new UiApiResult(200, call.getPathTemplate().equals(ProcessTools.LAUNCH_PATH) ? "{\"jobId\":41,\"status\":\"AWAITING_CONFIRMATION\"}"
                  : "{\"id\":41,\"status\":\"AWAITING_CONFIRMATION\",\"statusReason\":\"Waiting for you to confirm it in the app.\",\"label\":\"Background Sync (assistant)\","
                     + "\"progress\":{\"percent\":0,\"note\":\"a text\"},\"summary\":{\"rows\":[\"RECORD_DATA\"]}}"));
            }
            UiApiResult result = core.invoke(call);
            if(result.isSuccess() && call.getPathTemplate().startsWith("/metaData"))
            {
               Map<String, Object> json = result.json();
               Object              one  = call.getPathTemplate().equals("/metaData") ? ((Map<String, Object>) json.getOrDefault("processes", Map.of())).get("backgroundSync")
                  : ("backgroundSync".equals(call.getPathParams().get("processName")) ? json : null);
               if(one instanceof Map<?, ?> process)
               {
                  ((Map<String, Object>) process).put("durableJobEligible", true);
                  return (new UiApiResult(result.status(), JsonUtils.toJson(json)));
               }
            }
            return (result);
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
   }



   /*******************************************************************************
    ** The card says the run is a background job that the person starts; the
    ** confirmed run creates the job with the values and records of the card,
    ** sends no expected row count, starts nothing, and ends its action. The
    ** job's state is then read with get_run_status, without its result rows.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void aDurableJobIsCreatedForThePersonToStartAndNeverStartedByTheAssistant() throws Exception
   {
      assertThat(String.valueOf(json(call(ProcessTools.DESCRIBE, Map.of("process", "backgroundSync")).result().getModelContent()).get("runs")))
         .isEqualTo("as a background job the user starts on its job record");

      ToolCallOutcome proposed = call(ProcessTools.RUN, Map.of("process", "backgroundSync", "recordIds", List.of("1", "2", "3")));
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat((List<Map<String, Object>>) proposed.result().getRender().get("changes")).extracting(line -> line.get("label") + "=" + line.get("value"))
         .containsExactly("Process=Background Sync", "Records=3 Blog Post records: ids 1, 2, 3",
            "Runs=As a background job. It is created waiting, and starts when you start it on its job record.");
      assertThat(jobCalls).as("nothing is created before the person confirms").isEmpty();

      QContext.init(qInstance, AssistantTestFixture.sessionFor(RUNNER));
      Map<String, Object> confirmed = new AssistantApi(config.getRuntime(), QContext.getQSession()).confirmAction(proposed.extras().getPendingActionId());
      assertThat(confirmed).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED).containsEntry("outcome", "OK");
      assertThat(String.valueOf(confirmed.get("resultSummary"))).isEqualTo("Job 41 for Background Sync is created and waits for you: open it and start it. The assistant cannot start a job.");
      assertThat(String.valueOf(confirmed.get("href"))).startsWith("/app/");

      assertThat(jobCalls).as("one call: the launch. Nothing starts the job").singleElement().satisfies(launch ->
      {
         assertThat(launch.operation()).isEqualTo("POST " + ProcessTools.LAUNCH_PATH);
         assertThat(launch.getPathParams()).containsEntry("processName", "backgroundSync");
         assertThat(launch.getSessionUUID()).as("as the person").isEqualTo(RUNNER);
         Map<String, Object> body = (Map<String, Object>) launch.getJsonBody();
         assertThat(body).containsEntry("recordIds", List.of("1", "2", "3")).doesNotContainKey("expectedRows").doesNotContainKey("filter");
      });
      assertThat(ProcessFixture.RAN).as("the process itself did not run").isEmpty();

      ToolCallOutcome status = call(ProcessTools.STATUS, Map.of("jobId", 41));
      assertThat(status.result().getSummary()).isEqualTo("Job 41 is awaiting confirmation");
      assertThat(status.result().getModelContent()).contains("\"percent\":0").doesNotContain("RECORD_DATA").doesNotContain("a text");
      assertThat(jobCalls).extracting(UiApiCall::operation).containsExactly("POST " + ProcessTools.LAUNCH_PATH, "GET " + ProcessTools.JOB_PATH);
   }



   /*******************************************************************************
    ** One tool call of the person with no chat around it, logged.
    *******************************************************************************/
   private ToolCallOutcome call(String tool, Map<String, Object> input) throws Exception
   {
      return (config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, RUNNER, tool, input), null, false));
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
