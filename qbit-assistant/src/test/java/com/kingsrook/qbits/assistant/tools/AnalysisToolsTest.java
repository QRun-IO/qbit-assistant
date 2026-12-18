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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.kingsrook.qbits.assistant.RuntimeInternals;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.engine.PolicyService;
import com.kingsrook.qbits.assistant.engine.TurnEvent;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.testing.AnalysisTestFixture;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.EvalSupport;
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
 ** analyze_records against the released data-analysis qbit, served by the real
 ** UI API: the grouped numbers are right, relative dates filter, and the
 ** assistant is refused exactly where the Analyses screen is (the same status
 ** and message), and only ever narrower.
 *******************************************************************************/
class AnalysisToolsTest extends BaseAssistantTest
{
   private final HttpClient client = HttpClient.newHttpClient();



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   protected AssistantTestFixture.InstanceCustomizer instanceCustomizer()
   {
      return (AnalysisTestFixture::customize);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @BeforeEach
   void seed() throws Exception
   {
      AnalysisTestFixture.seed(qInstance);
   }



   /*******************************************************************************
    ** "How many documents were printed, by format?": one pivot call, the right
    ** counts, a total, and a link that opens each group's records.
    *******************************************************************************/
   @Test
   void countsGroupedByOneField() throws Exception
   {
      UiApiToolbox.Outcome outcome = tool(AnalysisTestFixture.REPORTER, null, input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")), "filter", filter("AND")));
      assertThat(outcome.getResult().getOutcome()).as(outcome.getResult().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat(outcome.getOperation()).isEqualTo("POST /qbit/data-analysis/tables/{table}/pivot");
      assertThat(outcome.getHttpStatus()).isEqualTo(200);

      Map<String, Object> data = EvalSupport.unwrap(outcome.getResult().getModelContent());
      assertThat(counts(data)).containsOnly(Map.entry("PDF", AnalysisTestFixture.PDF_LAST_DAY + AnalysisTestFixture.PDF_OLDER), Map.entry("ZPL", AnalysisTestFixture.ZPL_LAST_DAY));
      assertThat(((Number) data.get("total")).intValue()).isEqualTo(AnalysisTestFixture.PDF_LAST_DAY + AnalysisTestFixture.PDF_OLDER + AnalysisTestFixture.ZPL_LAST_DAY);
      assertThat(data).containsEntry("measureLabel", "Count").containsEntry("hasMore", false);
      assertThat(String.valueOf(data.get("openHref"))).startsWith("/app/print_job");
      assertThat(rows(data)).allSatisfy(row -> assertThat(String.valueOf(row.get("href"))).startsWith("/app/print_job?filter="));
      assertThat(outcome.getResult().getSummary()).contains("Print Job").contains("Count by Format").contains("2 groups");
      assertThat(outcome.getResult().getModelContent()).doesNotContain(AnalysisTestFixture.NOTE_SENTINEL);
   }



   /*******************************************************************************
    ** "...from the last day": the relative date expression is evaluated by the
    ** server on the real date-time field, so the older jobs are left out.
    *******************************************************************************/
   @Test
   void relativeDateFilterNarrowsTheGroups() throws Exception
   {
      UiApiToolbox.Outcome outcome = tool(AnalysisTestFixture.REPORTER, null, input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")),
         "filter", filter("AND", "printedAt", "GREATER_THAN_OR_EQUALS", List.of("NOW-1 DAYS"))));
      assertThat(outcome.getResult().getOutcome()).as(outcome.getResult().getModelContent()).isEqualTo(AiToolOutcome.OK);
      Map<String, Object> data = EvalSupport.unwrap(outcome.getResult().getModelContent());
      assertThat(counts(data)).containsOnly(Map.entry("PDF", AnalysisTestFixture.PDF_LAST_DAY), Map.entry("ZPL", AnalysisTestFixture.ZPL_LAST_DAY));
   }



   /*******************************************************************************
    ** A sum per group, and two group-by fields (the second a date bucket).
    *******************************************************************************/
   @Test
   void sumsAndTwoGroupByFields() throws Exception
   {
      UiApiToolbox.Outcome sum = tool(AnalysisTestFixture.REPORTER, null, input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")),
         "measure", Map.of("operator", "SUM", "field", "pages"), "filter", filter("AND")));
      assertThat(sum.getResult().getOutcome()).as(sum.getResult().getModelContent()).isEqualTo(AiToolOutcome.OK);
      Map<String, Object> sums = EvalSupport.unwrap(sum.getResult().getModelContent());
      assertThat(counts(sums)).containsOnly(Map.entry("PDF", AnalysisTestFixture.PDF_LAST_DAY * 2 + AnalysisTestFixture.PDF_OLDER * 4), Map.entry("ZPL", AnalysisTestFixture.ZPL_LAST_DAY));
      assertThat(sums).containsEntry("measureLabel", "Sum of Pages");

      UiApiToolbox.Outcome two = tool(AnalysisTestFixture.REPORTER, null, input("table", AnalysisTestFixture.TABLE,
         "groupBy", List.of(Map.of("field", "format"), Map.of("field", "printedAt", "dateBucket", "YEAR")), "filter", filter("AND")));
      assertThat(two.getResult().getOutcome()).as(two.getResult().getModelContent()).isEqualTo(AiToolOutcome.OK);
      Map<String, Object> data = EvalSupport.unwrap(two.getResult().getModelContent());
      assertThat(rows(data)).isNotEmpty().allSatisfy(row -> assertThat((List<?>) row.get("keys")).hasSize(2));
      assertThat(rows(data).stream().mapToInt(row -> ((Number) row.get("value")).intValue()).sum())
         .isEqualTo(AnalysisTestFixture.PDF_LAST_DAY + AnalysisTestFixture.PDF_OLDER + AnalysisTestFixture.ZPL_LAST_DAY);
   }



   /*******************************************************************************
    ** No analyze permission: the Analyses screen's own request is refused, and
    ** the assistant gets the identical status and message. A user who cannot
    ** read the table at all gets the UI's denial as well.
    *******************************************************************************/
   @Test
   void theSameDenialAsTheAnalysesScreen() throws Exception
   {
      String body = "{\"rows\":[{\"field\":\"format\"}],\"values\":[{\"operator\":\"COUNT\"}]}";
      for(String user : List.of(AnalysisTestFixture.VIEWER, AssistantTestFixture.EDITOR))
      {
         HttpResponse<String> ui = ui("/qbit/data-analysis/tables/print_job/pivot", user, body);
         assertThat(ui.statusCode()).as(user + " via the UI").isBetween(400, 499);

         UiApiToolbox.Outcome outcome = tool(user, null, input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")), "filter", filter("AND")));
         assertThat(outcome.getHttpStatus()).as(user + " via the assistant").isEqualTo(ui.statusCode());
         assertThat(outcome.getResult().getOutcome()).isIn(AiToolOutcome.DENIED, AiToolOutcome.NOT_FOUND);
         String message = new UiApiResult(ui.statusCode(), ui.body()).errorMessage();
         if(message != null)
         {
            assertThat(outcome.getResult().getModelContent()).contains(message);
         }
         assertThat(outcome.getResult().getModelContent()).doesNotContain("PDF").doesNotContain("ZPL");
      }
   }



   /*******************************************************************************
    ** The assistant only narrows: a hidden field cannot be grouped, measured or
    ** filtered on (it is refused as an unknown field, before any request); bad
    ** shapes are refused; the policy's allowed tools and row cap hold; data
    ** access NONE hides the table.
    *******************************************************************************/
   @Test
   void theAssistantOnlyNarrows() throws Exception
   {
      for(Map<String, Object> hidden : List.of(
         input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "operatorNote")), "filter", filter("AND")),
         input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")), "measure", Map.of("operator", "COUNT_DISTINCT", "field", "operatorNote"), "filter", filter("AND")),
         input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")), "filter", filter("AND", "operatorNote", "EQUALS", List.of(AnalysisTestFixture.NOTE_SENTINEL)))))
      {
         UiApiToolbox.Outcome outcome = tool(AnalysisTestFixture.REPORTER, null, hidden);
         assertThat(outcome.getResult().getOutcome()).isEqualTo(AiToolOutcome.INVALID_INPUT);
         assertThat(outcome.getHttpStatus()).as("no request is made").isNull();
         assertThat(outcome.getResult().getModelContent()).doesNotContain(AnalysisTestFixture.NOTE_SENTINEL);
      }

      for(Map<String, Object> invalid : List.of(
         input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(), "filter", filter("AND")),
         input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format"), Map.of("field", "status"), Map.of("field", "title")), "filter", filter("AND")),
         input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format", "dateBucket", "DAY")), "filter", filter("AND")),
         input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")), "measure", Map.of("operator", "SUM"), "filter", filter("AND")),
         input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")), "measure", Map.of("operator", "MEDIAN", "field", "pages"), "filter", filter("AND"))))
      {
         UiApiToolbox.Outcome outcome = tool(AnalysisTestFixture.REPORTER, null, invalid);
         assertThat(outcome.getResult().getOutcome()).as(String.valueOf(invalid)).isEqualTo(AiToolOutcome.INVALID_INPUT);
         assertThat(outcome.getHttpStatus()).as("no request is made").isNull();
      }

      PolicyService.ToolPolicy oneRow = new PolicyService.ToolPolicy(Set.of(), 1, true);
      UiApiToolbox.Outcome     capped = tool(AnalysisTestFixture.REPORTER, oneRow, input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")), "filter", filter("AND"), "limit", 100));
      assertThat(capped.getResult().getOutcome()).as(capped.getResult().getModelContent()).isEqualTo(AiToolOutcome.TRUNCATED);
      assertThat(capped.getResult().getRowCount()).isEqualTo(1);
      assertThat(capped.getResult().getModelContent()).contains("\"hasMore\":true");

      PolicyService.ToolPolicy onlyCount = new PolicyService.ToolPolicy(Set.of(UiApiToolbox.COUNT_RECORDS), 50, true);
      UiApiToolbox.Outcome     refused   = tool(AnalysisTestFixture.REPORTER, onlyCount, input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")), "filter", filter("AND")));
      assertThat(refused.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(refused.getHttpStatus()).isNull();

      setAccess(AnalysisTestFixture.TABLE, DataAccessMode.NONE);
      UiApiToolbox.Outcome none = tool(AnalysisTestFixture.REPORTER, null, input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")), "filter", filter("AND")));
      assertThat(none.getResult().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(none.getHttpStatus()).as("no request is made").isNull();
   }



   /*******************************************************************************
    ** The tool is offered where the data-analysis extension is registered, and a
    ** whole turn uses it: the model's request lists it, the call is audited with
    ** its operation and status, and the faithful model answers from the groups.
    *******************************************************************************/
   @Test
   void aTurnAnswersByFormat() throws Exception
   {
      assertThat(config.getRuntime().getContextBuilder().toolNames()).contains(AnalysisTools.ANALYZE_RECORDS);
      for(String[] operation : UiApiToolbox.EXTENSION_OPERATIONS.values())
      {
         assertThat(RuntimeInternals.gateway(config.getRuntime()).isInvocable(operation[0], operation[1])).as(operation[0] + " " + operation[1]).isTrue();
      }

      provider.thenToolUse(AnalysisTools.ANALYZE_RECORDS, input("table", AnalysisTestFixture.TABLE, "groupBy", List.of(Map.of("field", "format")),
            "filter", filter("AND", "printedAt", "GREATER_THAN_OR_EQUALS", List.of("NOW-1 DAYS"))))
         .thenRespond(EvalSupport.answer(request ->
         {
            StringBuilder text = new StringBuilder("Printed in the last day: ");
            for(Map<String, Object> row : rows(EvalSupport.firstResult(request)))
            {
               text.append(((List<?>) row.get("labels")).get(0)).append(" ").append(row.get("value")).append("; ");
            }
            return (text.toString());
         }));

      TurnRunner.Outcome outcome = runner.run(AnalysisTestFixture.REPORTER, "How many documents were printed in the last day, by format?");
      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      assertThat(provider.getRequests().get(0).getTools()).extracting(tool -> tool.getName()).contains(AnalysisTools.ANALYZE_RECORDS);
      assertThat(outcome.text()).contains("PDF " + AnalysisTestFixture.PDF_LAST_DAY).contains("ZPL " + AnalysisTestFixture.ZPL_LAST_DAY);

      AssistantToolCall call = outcome.toolCalls().get(0);
      assertThat(call.getToolName()).isEqualTo(AnalysisTools.ANALYZE_RECORDS);
      assertThat(call.getOutcome()).isEqualTo("OK");
      assertThat(call.getUiApiOperation()).isEqualTo("POST /qbit/data-analysis/tables/{table}/pivot");
      assertThat(call.getHttpStatus()).isEqualTo(200);
      assertThat(call.getTableName()).isEqualTo(AnalysisTestFixture.TABLE);
      assertThat(outcome.events(TurnEvent.TOOL_RESULT).get(0)).containsEntry("name", AnalysisTools.ANALYZE_RECORDS).containsEntry("outcome", "OK");
   }



   /*******************************************************************************
    ** The Analyses screen's own request (the user's session cookie).
    *******************************************************************************/
   private HttpResponse<String> ui(String path, String user, String body) throws Exception
   {
      String base = UiApiTestServer.serve(qInstance, config);
      return (client.send(HttpRequest.newBuilder(URI.create(base + "/qqq/v1" + path)).header("Cookie", "sessionId=" + user).header("Content-Type", "application/json")
         .timeout(Duration.ofSeconds(30)).POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString()));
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
         return (Toolboxes.execute(config.getRuntime(), Toolboxes.context(user, null, RuntimeInternals.gateway(config.getRuntime()), policy == null ? PolicyService.ToolPolicy.defaults() : policy, null), "call-1", AnalysisTools.ANALYZE_RECORDS, in));
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private void setAccess(String tableName, DataAccessMode mode) throws QException
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(AssistantTestFixture.ADMIN));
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



   /*******************************************************************************
    **
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private static List<Map<String, Object>> rows(Map<String, Object> data)
   {
      return ((List<Map<String, Object>>) data.get("rows"));
   }



   /*******************************************************************************
    ** Group label to value, for one group-by field.
    *******************************************************************************/
   private static Map<String, Integer> counts(Map<String, Object> data)
   {
      Map<String, Integer> counts = new LinkedHashMap<>();
      for(Map<String, Object> row : rows(data))
      {
         counts.put(String.valueOf(((List<?>) row.get("labels")).get(0)), ((Number) row.get("value")).intValue());
      }
      return (counts);
   }

}
