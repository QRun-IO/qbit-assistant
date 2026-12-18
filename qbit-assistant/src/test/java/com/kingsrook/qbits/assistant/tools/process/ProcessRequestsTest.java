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
 ** What the process tools send to the application, call by call.
 **
 ** The application here is the fixture's own UI API with every call noted on
 ** its way. It reports backgroundSync as a process that may run as a durable
 ** job.
 *******************************************************************************/
class ProcessRequestsTest extends BaseAssistantTest
{
   private static final String RUNNER = "author-runner";

   private final List<UiApiCall> calls = new CopyOnWriteArrayList<>();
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
    ** The UI API, noted.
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
      calls.clear();
   }



   /*******************************************************************************
    ** An input is only ever a field one of the process's screens asks a person
    ** for. The media table has an editable field named sourceTable, which its
    ** bulk edit keeps for its own working: it is not an input, the person is
    ** told it cannot be set through the assistant, the process stays runnable
    ** for its other fields, and no request ever carries a value for it.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void aFieldWhoseNameTheProcessKeepsForItselfIsNeverSent() throws Exception
   {
      assertThat(qInstance.getTable("media").getField("sourceTable").getIsEditable()).as("the fixture's field").isTrue();

      Map<String, Object>       described = json(call(ProcessTools.DESCRIBE, Map.of("process", "media.bulkEdit")).result().getModelContent());
      List<Map<String, Object>> steps     = (List<Map<String, Object>>) described.get("steps");
      Map<String, Object>       edit      = steps.stream().filter(step -> step.containsKey("cannotBeSetThroughTheAssistant")).findFirst().orElseThrow();
      assertThat((List<Map<String, Object>>) edit.get("inputs")).extracting(field -> field.get("name")).contains("fileName", "mimeType", "width").doesNotContain("sourceTable");
      assertThat((List<Map<String, Object>>) edit.get("cannotBeSetThroughTheAssistant")).containsExactly(Map.of("name", "sourceTable", "label", "Source Table"));

      ToolCallOutcome refused = call(ProcessTools.RUN, Map.of("process", "media.bulkEdit", "values", Map.of("sourceTable", "blog_post", "mimeType", "image/webp"), "recordIds", List.of("1")));
      assertThat(refused.result().getOutcome()).isEqualTo(AiToolOutcome.INVALID_INPUT);
      assertThat(refused.result().getModelContent()).contains("\"Source Table\" (sourceTable) cannot be set through the assistant");
      assertThat(refused.extras().getPendingActionId()).as("no card").isNull();

      ToolCallOutcome proposed = call(ProcessTools.RUN, Map.of("process", "media.bulkEdit", "values", Map.of("mimeType", "image/webp"), "recordIds", List.of("1")));
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      Map<String, Object> done = confirm(proposed);
      assertThat(done).as(String.valueOf(done.get("message"))).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(String.valueOf(done.get("resultSummary"))).as("the process runs for its other fields, to its end").startsWith("Media Bulk Edit finished");

      List<UiApiCall> runs = calls.stream().filter(call -> call.getPathTemplate().startsWith("/processes/")).toList();
      assertThat(runs).extracting(UiApiCall::operation).contains("POST " + ProcessTools.INIT_PATH, "POST " + ProcessTools.STEP_PATH);
      for(UiApiCall run : runs)
      {
         assertThat(run.getFormParams().keySet()).as(run.operation()).doesNotContain("sourceTable", "destinationTable", "transform", "load", "extract");
         if(run.getFormParams().get("values") != null)
         {
            Map<String, Object> values = new ObjectMapper().readValue(run.getFormParams().get("values"), Map.class);
            assertThat(values.keySet()).as(run.operation() + " values").doesNotContain("sourceTable").allMatch(name -> List.of("mimeType", "bulkEditEnabledFields", "doFullValidation").contains(name));
         }
      }
   }



   /*******************************************************************************
    ** A run proposed with a filter is sent with the primary keys the filter
    ** found for the card: the application is never asked to find the records
    ** again by the filter.
    *******************************************************************************/
   @Test
   void aRunProposedWithAFilterIsSentWithTheRecordsOfItsCard() throws Exception
   {
      ToolCallOutcome proposed = call(ProcessTools.RUN, Map.of("process", "publishPosts", "filter", Map.of("booleanOperator", "AND",
         "criteria", List.of(Map.of("field", "status", "operator", "EQUALS", "values", List.of("DRAFT"))))));
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat(confirm(proposed)).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);

      UiApiCall init = calls.stream().filter(call -> call.operation().equals("POST " + ProcessTools.INIT_PATH)).findFirst().orElseThrow();
      assertThat(init.getFormParams()).containsEntry("recordsParam", "recordIds").containsEntry("recordIds", "5,6").doesNotContainKey("filterJSON");
      assertThat(ProcessFixture.RAN).singleElement().satisfies(ran -> assertThat(ran).containsEntry("records", 2));
   }



   /*******************************************************************************
    ** A process that may run as a durable job is run like every other: through
    ** its own init and step operations, as the person, when they confirm. The
    ** assistant calls no operation that creates, starts or controls a job: if
    ** work goes to a job, it is the application that sends it there.
    *******************************************************************************/
   @Test
   void aProcessThatMayRunAsAJobRunsThroughItsOwnOperationsAndNoJobOperationIsCalled() throws Exception
   {
      assertThat(String.valueOf(json(call(ProcessTools.DESCRIBE, Map.of("process", "backgroundSync")).result().getModelContent()).get("runs")))
         .isEqualTo("when the user confirms, to its end on that one confirmation (the application may hand a large run to a background job of the user's)");

      ToolCallOutcome proposed = call(ProcessTools.RUN, Map.of("process", "backgroundSync", "recordIds", List.of("1", "2")));
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat(ProcessFixture.RAN).as("nothing runs before the person confirms").isEmpty();
      assertThat(calls).extracting(UiApiCall::operation).doesNotContain("POST " + ProcessTools.INIT_PATH);

      Map<String, Object> done = confirm(proposed);
      assertThat(done).as(String.valueOf(done.get("message"))).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(ProcessFixture.RAN).singleElement().satisfies(ran -> assertThat(ran).containsEntry("process", "backgroundSync").containsEntry("records", 2).containsEntry("user", RUNNER));
      assertThat(calls).extracting(UiApiCall::operation).contains("POST " + ProcessTools.INIT_PATH);
      assertThat(calls).as("no operation on a job, and none that creates one").noneMatch(call -> call.getPathTemplate().contains("/jobs"));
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



   /*******************************************************************************
    ** The JSON object in a text.
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private static Map<String, Object> json(String text) throws Exception
   {
      return (new ObjectMapper().readValue(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1), Map.class));
   }
}
