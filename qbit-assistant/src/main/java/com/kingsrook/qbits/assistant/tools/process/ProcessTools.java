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


import java.io.IOException;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import com.fasterxml.jackson.core.type.TypeReference;
import com.kingsrook.qbits.assistant.access.DataAccessService;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.ActionKinds;
import com.kingsrook.qbits.assistant.uiapi.UiApiCall;
import com.kingsrook.qbits.assistant.uiapi.UiApiGateway;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.actions.ai.AiExposure;
import com.kingsrook.qqq.backend.core.actions.ai.AiRecordRef;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.actions.ai.exposure.AiExposurePolicy;
import com.kingsrook.qqq.backend.core.actions.ai.filter.AiFilterBuilder;
import com.kingsrook.qqq.backend.core.actions.ai.output.AiDataEnvelope;
import com.kingsrook.qqq.backend.core.actions.ai.output.AiLinkBuilder;
import com.kingsrook.qqq.backend.core.actions.ai.output.AiRedactor;
import com.kingsrook.qqq.backend.core.actions.ai.tools.AiJsonSchema;
import com.kingsrook.qqq.backend.core.actions.ai.tools.AiToolException;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.jobs.DurableJobsTables;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QFilterCriteria;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QComponentType;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QFrontendStepMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;
import com.kingsrook.qqq.backend.core.utils.StringUtils;
import com.kingsrook.qqq.backend.core.utils.ValueUtils;
import com.kingsrook.qqq.middleware.javalin.specs.invoke.UiApiCredentials;


/*******************************************************************************
 ** The process tools: the assistant runs a process the signed-in person may
 ** run themselves, after that person confirmed the run on a card.
 **
 ** - list_processes and describe_process read the person's own metadata
 **   (GET /metaData and GET /metaData/process/{processName}, asked as the
 **   person), so a process the person may not run is never listed or
 **   described, and is refused by name without saying whether it exists.
 ** - run_process only ever proposes: it checks the inputs against the fields
 **   the process's screens declare (an unknown input, a value of the wrong
 **   type and a missing required input are refused before a card exists; no
 **   value is ever made up), counts the records the run is over as the person,
 **   and stores ONE pending action of the kind process_run. Its card shows the
 **   process, every input, the records (how many, of which table, and which)
 **   and the steps that will stop for the person.
 ** - the confirmed run is the person's: it is started through the UI API with
 **   the confirming request's own session, so the application decides, with
 **   the person's permissions as they are then, and what it answers is what
 **   the person is told.
 ** - get_run_status reports where a run stands; it never moves one on.
 **
 ** Two ways a confirmed run starts, chosen by the process's own metadata:
 ** - a durable job, when the application says the process may run as one
 **   (durableJobEligible): POST /processes/{processName}/jobs. Core creates a
 **   job launched from the assistant channel waiting for the person, and
 **   refuses to start it from that channel (DurableJobs.launch and control),
 **   so the assistant creates the job and never starts it: the person starts
 **   it from their own session, on the job's record. This class sends no
 **   expected row count, so core's "small jobs start by themselves" setting
 **   for the assistant never applies to a job it launched.
 ** - otherwise the process's own init and step operations, as its screens
 **   call them. The run goes on until it ends or reaches a step that needs
 **   the person: a review (nothing is stored yet), or a form with a required
 **   field that has no value. It stops there. Going on is a new proposal, and
 **   a new card: run_process with the run's reference.
 **
 ** A confirmed run never holds its pending action open: the action ends as
 ** soon as the job is created, the run stopped, ended, failed, or was still
 ** working when the time this class waits ({@link #setWaitMillis}) was up.
 ** Where a run stands after that is asked with get_run_status.
 **
 ** What a result carries: the process's own summary lines (status, count,
 ** message), redacted like every tool result, and the application's own
 ** message for a refusal or a failure. Never the process's values, and never
 ** a record.
 **
 ** A run that stopped, or is still working, is kept in this server's memory
 ** under a reference only its person can use, as the run itself is kept in
 ** this server's memory by core. A restart loses both.
 *******************************************************************************/
public class ProcessTools
{
   public static final String LIST     = "list_processes";
   public static final String DESCRIBE = "describe_process";
   public static final String RUN      = "run_process";
   public static final String STATUS   = "get_run_status";

   public static final Set<String>  WRITE_TOOLS = Set.of(RUN);
   public static final List<String> NAMES       = List.of(DESCRIBE, STATUS, LIST, RUN);

   public static final String CHECK_STALE = "pending:stale";

   static final String META_PATH    = "/metaData";
   static final String PROCESS_PATH = "/metaData/process/{processName}";
   static final String INIT_PATH    = "/processes/{processName}/init";
   static final String STEP_PATH    = "/processes/{processName}/{processUUID}/step/{stepName}";
   static final String STATUS_PATH  = "/processes/{processName}/{processUUID}/status/{jobUUID}";
   static final String LAUNCH_PATH  = "/processes/{processName}/jobs";
   static final String JOB_PATH     = "/jobs/{jobId}";
   static final String COUNT_PATH   = "/table/{tableName}/count";

   ///////////////////////////////////////////////////////////////////////////
   // the UI API operation each tool calls first; a tool is refused when it  //
   // is not a spec'd operation                                              //
   ///////////////////////////////////////////////////////////////////////////
   public static final Map<String, String[]> OPERATIONS = Map.of(
      LIST, new String[] { "GET", META_PATH },
      DESCRIBE, new String[] { "GET", PROCESS_PATH },
      RUN, new String[] { "POST", INIT_PATH },
      STATUS, new String[] { "GET", STATUS_PATH });

   static final String PATH_JOB         = "job";
   static final String PATH_INTERACTIVE = "interactive";

   static final int      MAX_RECORD_IDS = 500;
   static final int      MAX_HOPS       = 25;
   static final int      MAX_RUNS       = 500;
   static final Duration RUN_KEPT       = Duration.ofHours(1);

   private static final String ENABLED_FIELDS = "bulkEditEnabledFields";

   private final QInstance         qInstance;
   private final DataAccessService dataAccess;
   private final UiApiGateway      gateway;
   private final AiExposurePolicy  exposurePolicy;
   private final AiRedactor        redactor;

   private final Map<String, Run> runs = new ConcurrentHashMap<>();

   private volatile long waitMillis = 15_000;
   private volatile long pollMillis = 250;



   /*******************************************************************************
    ** @param gateway the runtime's own gateway, for the one question asked when
    **                the tools are offered ("may this person run any process");
    **                a tool call uses the gateway of its context
    *******************************************************************************/
   public ProcessTools(QInstance qInstance, DataAccessService dataAccess, UiApiGateway gateway, AiExposurePolicy exposurePolicy, AiRedactor redactor)
   {
      this.qInstance = qInstance;
      this.dataAccess = dataAccess;
      this.gateway = gateway;
      this.exposurePolicy = exposurePolicy;
      this.redactor = redactor;
   }



   /*******************************************************************************
    ** Where a run this server knows stands.
    *******************************************************************************/
   enum State
   {
      RUNNING,
      REVIEW,
      NEEDS_INPUT,
      WAITING
   }



   /*******************************************************************************
    ** A confirmed run that has not ended: it is working, or it stopped for its
    ** person. Kept in memory, under a reference only that person can use.
    *******************************************************************************/
   private static final class Run
   {
      private final String  id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
      private final String  userId;
      private final String  processName;
      private final String  label;
      private final Instant since;

      private String       processUUID;
      private String       jobUUID;
      private State        state = State.RUNNING;
      private String       step;
      private String       review;
      private boolean      canValidateFully;
      private List<String> missing = List.of();



      /*******************************************************************************
       **
       *******************************************************************************/
      private Run(String userId, String processName, String label, Instant since)
      {
         this.userId = userId;
         this.processName = processName;
         this.label = label;
         this.since = since;
      }
   }



   /*******************************************************************************
    ** One tool call: its context, its result, and the operation it last called.
    *******************************************************************************/
   private final class Call
   {
      private final UiApiToolbox.Context context;
      private final AiToolResult         result;
      private final Set<String>          redactions = new LinkedHashSet<>();

      private String  operation;
      private Integer httpStatus;



      /*******************************************************************************
       **
       *******************************************************************************/
      private Call(UiApiToolbox.Context context, AiToolResult result)
      {
         this.context = context;
         this.result = result;
      }



      /*******************************************************************************
       ** Call the UI API as the person.
       *******************************************************************************/
      private UiApiResult invoke(UiApiCall call) throws QException
      {
         context.prepare(call).withInvokedBy("assistant");
         operation = call.operation();
         UiApiResult response = context.gateway().invoke(call);
         httpStatus = response.status();
         return (response);
      }



      /*******************************************************************************
       ** Whether the application refused the call: the result then carries the
       ** operation's own status and message, as the screen would have had them.
       *******************************************************************************/
      private boolean refused(UiApiResult response)
      {
         if(response.isSuccess())
         {
            return (false);
         }
         AiToolOutcome kind = switch(response.status())
         {
            case 401, 403 -> AiToolOutcome.DENIED;
            case 404 -> AiToolOutcome.NOT_FOUND;
            case 400, 409, 422, 429 -> AiToolOutcome.INVALID_INPUT;
            default -> AiToolOutcome.ERROR;
         };
         String message = response.errorMessage() == null ? "HTTP " + response.status() : clean(response.errorMessage());
         result.withOutcome(kind).withSummary(kind == AiToolOutcome.DENIED ? "Not allowed" : shortText(message))
            .withPermissionCheck("uiApi:" + operation + ":" + response.status())
            .withModelContent(operation + " answered HTTP " + response.status() + ": " + shortText(message));
         return (true);
      }



      /*******************************************************************************
       ** Text of the application for the model and the conversation: redacted
       ** like every tool result, when the policy says so.
       *******************************************************************************/
      private String clean(String text)
      {
         if(text == null)
         {
            return (null);
         }
         boolean redact = context.policy() == null || context.policy().redactPii();
         return (redact ? redactor.redact(text, redactions) : text);
      }
   }



   /*******************************************************************************
    ** The records a run is over.
    **
    ** @param recordIds  the records named; null for a filter
    ** @param filterJson the filter as QQQ writes it; null for named records
    ** @param count      how many records that is for the person now
    ** @param words      the selection in words, for the card
    *******************************************************************************/
   private record Selection(String tableName, List<String> recordIds, String filterJson, int count, String words)
   {
   }



   /*******************************************************************************
    ** How long a confirmed run is waited for before it is reported as still
    ** running (default 15 seconds). The confirmation is the person's own
    ** request, and its pending action ends when this is up at the latest.
    *******************************************************************************/
   public void setWaitMillis(long waitMillis)
   {
      this.waitMillis = Math.max(0, waitMillis);
      this.pollMillis = Math.max(10, Math.min(250, this.waitMillis / 4));
   }



   ////////////////////////////////////////////////////////////////////////////
   // what is offered                                                        //
   ////////////////////////////////////////////////////////////////////////////



   /*******************************************************************************
    ** The four definitions, sorted by name (a stable cache prefix).
    *******************************************************************************/
   public List<ModelToolDefinition> definitions()
   {
      Map<String, ModelToolDefinition> byName = new TreeMap<>();
      byName.put(LIST, tool(LIST, "List the processes (actions of the application) the current user may run through the assistant, with whether each one works on selected records.",
         AiJsonSchema.object(AiJsonSchema.properties(), List.of())));
      byName.put(DESCRIBE, tool(DESCRIBE, "Describe a process the user may run: its inputs (name, label, type, required), the records it needs and the steps where it stops for the user. "
         + "Call it before run_process.",
         AiJsonSchema.object(AiJsonSchema.properties("process", AiJsonSchema.string("Process name from list_processes")), List.of("process"))));

      Map<String, Object> values = new LinkedHashMap<>();
      values.put("type", "object");
      values.put("description", "Input name (from describe_process) to value. Use raw values (ids for inputs with possible values). Never invent a value for a required input: ask the user.");
      Map<String, Object> properties = new LinkedHashMap<>();
      properties.put("process", AiJsonSchema.string("Process name from list_processes. Leave out when run is given."));
      properties.put("values", values);
      properties.put("recordIds", AiJsonSchema.array(AiJsonSchema.string(null), "For a process that works on records: the primary keys of the records to run over. Use this or filter, not both."));
      properties.put("filter", AiJsonSchema.ref(AiFilterBuilder.DEF_QUERY_FILTER));
      properties.put("run", AiJsonSchema.string("To go on with a run that stopped for the user: the run reference from its result. The user confirms it on a new card."));
      properties.put("validateFully", AiJsonSchema.bool("With run, at a review: validate every record first; the run then stops for review again and nothing is stored."));
      Map<String, Object> run = new LinkedHashMap<>();
      run.put("type", "object");
      run.put("properties", properties);
      run.put("required", List.of());
      run.put("$defs", AiFilterBuilder.buildSchemaDefinitions());
      byName.put(RUN, tool(RUN, "Propose running a process for the user. Nothing runs until the user confirms it on a card in the panel, which shows the process, every input and the records "
         + "it runs over. A process that works on records needs recordIds or a filter (the filter is of the process's table, as in query_records).", run));

      byName.put(STATUS, tool(STATUS, "Report where a run stands: a run that was still working or stopped for the user (pass run), or a background job (pass jobId). It changes nothing.",
         AiJsonSchema.object(AiJsonSchema.properties("run", AiJsonSchema.string("The run reference from a run_process result."), "jobId", AiJsonSchema.integer("The id of a background job.")), List.of())));
      return (new ArrayList<>(byName.values()));
   }



   /*******************************************************************************
    ** The names of the processes a person may run through the assistant now:
    ** those the application lists for them with permission (GET /metaData,
    ** asked as the person) that can be run through the assistant at all. The
    ** tools are offered to a person only when this is not empty. The
    ** application is not asked at all when no process of the instance could be
    ** run by anybody.
    *******************************************************************************/
   public Set<String> runnableNames(String sessionUUID, UiApiCredentials credentials, String turnId) throws QException
   {
      if(sessionUUID == null || qInstance.getProcesses().keySet().stream().noneMatch(name -> verdict(name).runnable()))
      {
         return (Set.of());
      }
      UiApiResult response = gateway.invoke(new UiApiCall("GET", META_PATH).withSessionUUID(sessionUUID).withCredentials(credentials).withClientDetail(turnId).withInvokedBy("assistant"));
      if(!response.isSuccess())
      {
         return (Set.of());
      }
      Set<String> names = new TreeSet<>();
      for(Map<String, Object> row : runnableRows(map(response.json())))
      {
         names.add(String.valueOf(row.get("name")));
      }
      return (names);
   }



   /*******************************************************************************
    ** Whether a process can be run through the assistant at all, with the
    ** administrator's settings as they are now.
    *******************************************************************************/
   ProcessRunnability.Verdict verdict(String processName)
   {
      return (ProcessRunnability.of(qInstance, processName, dataAccess::forProcess, dataAccess::forTable));
   }



   ////////////////////////////////////////////////////////////////////////////
   // the tool calls                                                         //
   ////////////////////////////////////////////////////////////////////////////



   /*******************************************************************************
    ** Run one tool call. Never throws: failures become error outcomes. Only
    ** this package calls it (the tool family, for engine.ToolCallService).
    *******************************************************************************/
   UiApiToolbox.Outcome execute(UiApiToolbox.Context context, String userId, String toolCallId, String toolName, Map<String, Object> input)
   {
      AiToolResult result   = new AiToolResult().withToolCallId(toolCallId).withToolName(toolName);
      Call         call     = new Call(context, result);
      Integer      actionId = null;
      long         started  = System.nanoTime();
      try
      {
         String[] operation = OPERATIONS.get(toolName);
         if(operation == null)
         {
            throw (AiToolException.invalidInput("Unknown tool \"" + toolName + "\". Use only the tools provided."));
         }
         call.operation = operation[0] + " " + operation[1];
         if(context.policy() == null || !context.policy().allows(toolName))
         {
            deny(result, "policy:tool", "The administrator has not allowed the " + toolName + " tool.");
         }
         else if(!context.gateway().isInvocable(operation[0], operation[1]))
         {
            deny(result, "uiApi:notSpecd", "The operation " + call.operation + " is not a spec'd UI API operation.");
         }
         else
         {
            Map<String, Object> in = input == null ? Map.of() : input;
            switch(toolName)
            {
               case LIST -> list(call);
               case DESCRIBE -> describe(call, requiredString(in, "process"));
               case RUN -> actionId = propose(call, userId, in);
               default -> status(call, userId, in);
            }
         }
      }
      catch(AiToolException e)
      {
         result.withOutcome(e.getOutcome() == null ? AiToolOutcome.INVALID_INPUT : e.getOutcome()).withSummary(shortText(e.getMessage())).withModelContent(e.getMessage());
      }
      catch(QException | RuntimeException e)
      {
         result.withOutcome(AiToolOutcome.ERROR).withSummary("Failed").withModelContent("The tool failed: " + shortText(e.getMessage()));
      }
      finally
      {
         finish(call, started);
      }
      return (UiApiToolbox.Outcome.of(result, call.operation, call.httpStatus, actionId));
   }



   /*******************************************************************************
    ** Run a confirmed run_process (from a pending action) with the confirming
    ** person's session. Never throws. Only this package calls it (the tool
    ** family, for the service's confirm).
    **
    ** What is run is the stored proposal: the process, the values and the
    ** records the card showed. It is refused when the process may no longer be
    ** run through the assistant, and when the records it was proposed for are
    ** no longer the ones the card counted.
    *******************************************************************************/
   UiApiToolbox.Outcome executeConfirmed(UiApiToolbox.Context context, String userId, String toolCallId, String toolName, Map<String, Object> plan)
   {
      AiToolResult result  = new AiToolResult().withToolCallId(toolCallId).withToolName(toolName);
      Call         call    = new Call(context, result);
      long         started = System.nanoTime();
      try
      {
         if(!RUN.equals(toolName) || plan == null)
         {
            throw (AiToolException.invalidInput("Not a process run: " + toolName));
         }
         String name = string(plan.get("process"));
         result.withProcessName(name).withTableName(string(plan.get("table")) == null ? tableOf(name) : string(plan.get("table")));
         call.operation = "POST " + (PATH_JOB.equals(plan.get("path")) ? LAUNCH_PATH : (plan.get("resume") == null ? INIT_PATH : STEP_PATH));
         if(available(result, name, true))
         {
            if(plan.get("resume") == null)
            {
               start(call, userId, name, plan);
            }
            else
            {
               goOn(call, userId, name, plan);
            }
         }
      }
      catch(AiToolException e)
      {
         result.withOutcome(e.getOutcome() == null ? AiToolOutcome.INVALID_INPUT : e.getOutcome()).withSummary(shortText(e.getMessage())).withModelContent(e.getMessage());
      }
      catch(QException | RuntimeException e)
      {
         result.withOutcome(AiToolOutcome.ERROR).withSummary("Failed").withModelContent("The run failed: " + shortText(e.getMessage()) + " Check the records before asking for it again.");
      }
      finally
      {
         finish(call, started);
      }
      return (UiApiToolbox.Outcome.of(result, call.operation, call.httpStatus, null));
   }



   /*******************************************************************************
    ** The duration and the redactions of a call, on its result.
    *******************************************************************************/
   private static void finish(Call call, long started)
   {
      call.result.setDurationMs((System.nanoTime() - started) / 1_000_000);
      for(String redaction : call.redactions)
      {
         if(!call.result.getRedactions().contains(redaction))
         {
            call.result.getRedactions().add(redaction);
         }
      }
   }



   /*******************************************************************************
    ** GET /metaData: the processes the person may run through the assistant.
    *******************************************************************************/
   private void list(Call call) throws QException
   {
      UiApiResult response = call.invoke(new UiApiCall("GET", META_PATH));
      if(call.refused(response))
      {
         return;
      }
      List<Map<String, Object>> rows = runnableRows(map(response.json()));
      call.result.withOutcome(AiToolOutcome.OK).withRowCount(rows.size()).withSummary("Listed " + rows.size() + (rows.size() == 1 ? " process" : " processes"))
         .withPermissionCheck("uiApi:GET " + META_PATH + ":" + call.httpStatus)
         .withModelContent(AiDataEnvelope.wrap(LIST, null, JsonUtils.toJson(Map.of("processes", rows))));
   }



   /*******************************************************************************
    ** Of the processes the application lists for a person, those they hold the
    ** permission for and that can be run through the assistant: one row each.
    *******************************************************************************/
   private List<Map<String, Object>> runnableRows(Map<String, Object> metaData)
   {
      List<Map<String, Object>> rows = new ArrayList<>();
      for(Map.Entry<String, Object> entry : new TreeMap<>(map(metaData.get("processes"))).entrySet())
      {
         Map<String, Object> listed = map(entry.getValue());
         if(!Boolean.TRUE.equals(listed.get("hasPermission")) || !verdict(entry.getKey()).runnable())
         {
            continue;
         }
         QProcessMetaData    process = qInstance.getProcess(entry.getKey());
         Map<String, Object> row     = new LinkedHashMap<>();
         row.put("name", entry.getKey());
         row.put("label", listed.get("label") == null ? entry.getKey() : listed.get("label"));
         QTableMetaData table = process.getTableName() == null ? null : qInstance.getTable(process.getTableName());
         if(table != null)
         {
            row.put("table", table.getName());
            row.put("worksOnRecords", recordsNeeded(process, table));
         }
         row.put("runs", runsAs(path(listed)));
         rows.add(row);
      }
      return (rows);
   }



   /*******************************************************************************
    ** GET /metaData/process/{processName}: a process's inputs and stops, as the
    ** person's own screens declare them.
    *******************************************************************************/
   private void describe(Call call, String name) throws QException
   {
      call.result.withProcessName(name);
      if(!available(call.result, name, false))
      {
         return;
      }
      Map<String, Object> described = personsProcess(call, name);
      if(described == null || !drivable(call.result, name, label(described, name)))
      {
         return;
      }
      QProcessMetaData    process = qInstance.getProcess(name);
      QTableMetaData      table   = process.getTableName() == null ? null : qInstance.getTable(process.getTableName());
      Map<String, Object> data    = new LinkedHashMap<>();
      data.put("process", name);
      data.put("label", label(described, name));
      if(table != null)
      {
         data.put("table", table.getName());
         data.put("worksOnRecords", recordsNeeded(process, table));
      }
      data.put("runs", runsAs(path(described)));
      List<Map<String, Object>> steps  = new ArrayList<>();
      int                       inputs = 0;
      for(Map<String, Object> step : steps(described))
      {
         QFrontendStepMetaData     screen = process.getFrontendStep(string(step.get("name")));
         List<Map<String, Object>> fields = new ArrayList<>();
         for(Map<String, Object> field : usable(table, screen, list(step.get("formFields"))))
         {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", field.get("name"));
            row.put("label", field.get("label"));
            row.put("type", field.get("type"));
            row.put("required", Boolean.TRUE.equals(field.get("isRequired")));
            if(field.get("possibleValueSourceName") != null)
            {
               row.put("hasPossibleValues", true);
            }
            if(field.get("defaultValue") != null)
            {
               row.put("defaultValue", field.get("defaultValue"));
            }
            fields.add(row);
         }
         boolean review = ProcessRunnability.has(screen, QComponentType.VALIDATION_REVIEW_SCREEN);
         if(fields.isEmpty() && !review)
         {
            continue;
         }
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("step", step.get("name"));
         row.put("label", step.get("label"));
         if(review)
         {
            row.put("stopsForReview", true);
         }
         if(ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM))
         {
            row.put("note", "Give a value only for the fields to change; the rest are left as they are.");
         }
         row.put("inputs", fields);
         inputs += fields.size();
         steps.add(row);
      }
      data.put("steps", steps);
      call.result.withOutcome(AiToolOutcome.OK).withTableName(table == null ? null : table.getName()).withRowCount(inputs).withSummary("Described " + label(described, name))
         .withPermissionCheck("uiApi:GET " + PROCESS_PATH + ":" + call.httpStatus)
         .withModelContent(AiDataEnvelope.wrap(DESCRIBE, table == null ? null : table.getName(), JsonUtils.toJson(data)));
   }



   /*******************************************************************************
    ** run_process: check everything that can be checked now, and record ONE
    ** pending action. Nothing is started here.
    *******************************************************************************/
   private Integer propose(Call call, String userId, Map<String, Object> in) throws QException
   {
      if(in.get("run") != null && StringUtils.hasContent(String.valueOf(in.get("run"))))
      {
         return (proposeGoingOn(call, userId, String.valueOf(in.get("run")).strip(), in));
      }
      String name = requiredString(in, "process");
      call.result.withProcessName(name);
      if(!available(call.result, name, false))
      {
         return (null);
      }
      Map<String, Object> described = personsProcess(call, name);
      if(described == null || !drivable(call.result, name, label(described, name)))
      {
         return (null);
      }
      QProcessMetaData process = qInstance.getProcess(name);
      QTableMetaData   table   = process.getTableName() == null ? null : qInstance.getTable(process.getTableName());
      String           label   = label(described, name);

      ///////////////////////////////////////////////////////////////////////
      // the inputs, against the fields the process's screens declare for  //
      // this person: an unknown one, a wrong type and a missing required  //
      // one (on the screen the run starts at) are refused, all at once    //
      ///////////////////////////////////////////////////////////////////////
      Map<String, Map<String, Object>> fields   = new LinkedHashMap<>();
      List<String>                     problems = new ArrayList<>();
      boolean                          bulkEdit = false;
      for(Map<String, Object> step : steps(described))
      {
         QFrontendStepMetaData screen = process.getFrontendStep(string(step.get("name")));
         bulkEdit |= ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM);
         for(Map<String, Object> field : usable(table, screen, list(step.get("formFields"))))
         {
            fields.putIfAbsent(String.valueOf(field.get("name")), field);
         }
      }
      Map<String, Object> values = checked(map(in.get("values")), fields, problems);
      List<Map<String, Object>> screens = steps(described);
      if(!screens.isEmpty() && ProcessRunnability.isFirstStep(process, string(screens.get(0).get("name"))) && !bulkEdit)
      {
         for(Map<String, Object> field : usable(table, process.getFrontendStep(string(screens.get(0).get("name"))), list(screens.get(0).get("formFields"))))
         {
            if(Boolean.TRUE.equals(field.get("isRequired")) && !values.containsKey(String.valueOf(field.get("name"))) && field.get("defaultValue") == null)
            {
               problems.add("\"" + field.get("label") + "\" (" + field.get("name") + ") is required and has no value: ask the user for it, never invent one.");
            }
         }
      }
      if(bulkEdit && values.isEmpty() && problems.isEmpty())
      {
         problems.add("Name at least one field to change, with its new value.");
      }
      if(!problems.isEmpty())
      {
         throw (AiToolException.invalidInput("Nothing was proposed, because the inputs are not right. " + String.join(" ", problems)));
      }

      Selection selection = selection(call, process, table, label, in);
      if(call.result.getOutcome() != null)
      {
         return (null);
      }

      String path = path(described);
      if(PATH_JOB.equals(path) && !call.context.gateway().isInvocable("POST", LAUNCH_PATH))
      {
         path = PATH_INTERACTIVE;
      }

      List<Map<String, Object>> card = new ArrayList<>();
      card.add(line("process", "Process", label));
      values.forEach((field, value) -> card.add(line(field, String.valueOf(fields.get(field).get("label")), String.valueOf(value))));
      if(selection != null)
      {
         card.add(line("records", "Records", records(selection.count(), table) + ": " + selection.words()));
      }
      card.add(line("runs", "Runs", PATH_JOB.equals(path) ? "As a background job. It is created waiting, and starts when you start it on its job record."
         : "When you confirm."));
      if(PATH_INTERACTIVE.equals(path))
      {
         List<String> stops = new ArrayList<>();
         List<String> asks  = new ArrayList<>();
         for(Map<String, Object> step : screens)
         {
            QFrontendStepMetaData screen = process.getFrontendStep(string(step.get("name")));
            if(ProcessRunnability.has(screen, QComponentType.VALIDATION_REVIEW_SCREEN))
            {
               stops.add("\"" + step.get("label") + "\"");
            }
            if(!bulkEdit && !ProcessRunnability.isFirstStep(process, string(step.get("name"))))
            {
               for(Map<String, Object> field : usable(table, screen, list(step.get("formFields"))))
               {
                  if(Boolean.TRUE.equals(field.get("isRequired")) && !values.containsKey(String.valueOf(field.get("name"))) && field.get("defaultValue") == null)
                  {
                     asks.add(String.valueOf(field.get("label")));
                  }
               }
            }
         }
         if(!stops.isEmpty())
         {
            card.add(line("stops", "Stops for you", "At " + String.join(", ", stops) + ", before anything is stored. You confirm again to go on."));
         }
         if(!asks.isEmpty())
         {
            card.add(line("asks", "May stop to ask for", String.join(", ", asks)));
         }
      }

      Map<String, Object> plan = new LinkedHashMap<>();
      plan.put("process", name);
      plan.put("label", label);
      plan.put("values", values);
      if(selection != null)
      {
         plan.put("table", selection.tableName());
         plan.put("recordIds", selection.recordIds());
         plan.put("filter", selection.filterJson());
         plan.put("count", selection.count());
      }
      plan.put("path", path);
      plan.put("card", card);

      String summary = "Run " + label + (selection == null ? "" : " on " + records(selection.count(), table));
      return (store(call, name, table == null ? null : table.getName(), plan, summary, "POST " + (PATH_JOB.equals(path) ? LAUNCH_PATH : INIT_PATH), card,
         "Nothing has run. Tell the user in one or two sentences what will run and on what, and ask them to confirm it in the panel. Do not call the tool again for this."));
   }



   /*******************************************************************************
    ** run_process with a run reference: propose going on with a run that
    ** stopped for its person. What the card says of the run (the process, the
    ** step, the review) is what this server kept of it, never what the model
    ** passed.
    *******************************************************************************/
   private Integer proposeGoingOn(Call call, String userId, String runId, Map<String, Object> in) throws QException
   {
      Run run = ownRun(userId, runId);
      call.result.withProcessName(run.processName).withTableName(tableOf(run.processName));
      if(!available(call.result, run.processName, false))
      {
         return (null);
      }
      Map<String, Object> described = personsProcess(call, run.processName);
      if(described == null)
      {
         return (null);
      }
      QProcessMetaData process = qInstance.getProcess(run.processName);
      QTableMetaData   table   = process.getTableName() == null ? null : qInstance.getTable(process.getTableName());
      State            state;
      String           stepName;
      String           review;
      boolean          canValidateFully;
      synchronized(run)
      {
         state = run.state;
         stepName = run.step;
         review = run.review;
         canValidateFully = run.canValidateFully;
      }
      if(state == State.RUNNING)
      {
         throw (AiToolException.invalidInput("That run is still working. Use get_run_status to see where it stands."));
      }
      Map<String, Object> step = steps(described).stream().filter(one -> Objects.equals(one.get("name"), stepName)).findFirst().orElse(Map.of());
      String              stepLabel = step.get("label") == null ? stepName : String.valueOf(step.get("label"));

      Map<String, Map<String, Object>> fields = new LinkedHashMap<>();
      for(Map<String, Object> field : usable(table, process.getFrontendStep(stepName), list(step.get("formFields"))))
      {
         fields.put(String.valueOf(field.get("name")), field);
      }
      List<String>        problems = new ArrayList<>();
      Map<String, Object> values   = checked(map(in.get("values")), fields, problems);
      boolean             fully    = Boolean.TRUE.equals(in.get("validateFully"));
      if(state == State.REVIEW && !values.isEmpty())
      {
         problems.add("A review takes no values.");
      }
      if(fully && (state != State.REVIEW || !canValidateFully))
      {
         problems.add("This run cannot validate every record here; leave validateFully out.");
      }
      if(state == State.NEEDS_INPUT)
      {
         for(Map<String, Object> field : fields.values())
         {
            if(run.missing.contains(String.valueOf(field.get("name"))) && !values.containsKey(String.valueOf(field.get("name"))))
            {
               problems.add("\"" + field.get("label") + "\" (" + field.get("name") + ") is required and has no value: ask the user for it, never invent one.");
            }
         }
      }
      if(!problems.isEmpty())
      {
         throw (AiToolException.invalidInput("Nothing was proposed, because the inputs are not right. " + String.join(" ", problems)));
      }

      List<Map<String, Object>> card = new ArrayList<>();
      card.add(line("process", "Process", run.label));
      card.add(line("step", "Goes on from", stepLabel));
      if(state == State.REVIEW && StringUtils.hasContent(review))
      {
         card.add(line("review", "Review", review));
      }
      values.forEach((field, value) -> card.add(line(field, String.valueOf(fields.get(field).get("label")), String.valueOf(value))));
      card.add(line("then", "Then", fully ? "Every record is validated and the run stops for your review again. Nothing is stored."
         : (state == State.REVIEW ? "The run goes on and stores its changes." : "The run goes on.")));

      Map<String, Object> plan = new LinkedHashMap<>();
      plan.put("process", run.processName);
      plan.put("label", run.label);
      plan.put("resume", run.id);
      plan.put("step", stepName);
      plan.put("values", values);
      plan.put("validateFully", fully);
      plan.put("path", PATH_INTERACTIVE);
      plan.put("card", card);
      String summary = (fully ? "Validate every record of " : "Go on with ") + run.label;
      return (store(call, run.processName, table == null ? null : table.getName(), plan, summary, "POST " + STEP_PATH, card,
         "Nothing has gone on yet. Tell the user in one sentence what happens when they confirm, and ask them to confirm it in the panel. Do not call the tool again for this."));
   }



   /*******************************************************************************
    ** Keep a proposed run as a pending action and make its card.
    *******************************************************************************/
   @SuppressWarnings("checkstyle:ParameterNumber")
   private Integer store(Call call, String processName, String tableName, Map<String, Object> plan, String summary, String operation, List<Map<String, Object>> card, String next) throws QException
   {
      if(call.context.pendingActions() == null)
      {
         throw (new QException("The run could not be proposed."));
      }
      Integer actionId = call.context.pendingActions().propose(new UiApiToolbox.ProposedWrite(call.result.getToolCallId(), RUN, operation, tableName, null, plan, summary,
         ActionKinds.PROCESS_RUN, null, null));
      if(actionId == null)
      {
         throw (new QException("The run could not be proposed."));
      }

      /////////////////////////////////////////////////////////////////////////
      // the card is the panel's pending_action card. A released panel draws  //
      // one only for the three record tools, so toolName is one of them and  //
      // the real kind is in actionKind (as save_analysis does)               //
      /////////////////////////////////////////////////////////////////////////
      Map<String, Object> render = new LinkedHashMap<>();
      render.put("type", "pending_action");
      render.put("actionId", actionId);
      render.put("toolName", UiApiToolbox.UPDATE_RECORD);
      render.put("actionKind", ActionKinds.PROCESS_RUN);
      render.put("processName", processName);
      render.put("processLabel", plan.get("label"));
      if(tableName != null)
      {
         render.put("tableName", tableName);
         render.put("tableLabel", label(qInstance.getTable(tableName)));
      }
      render.put("summary", summary);
      render.put("changes", card);

      StringBuilder shown = new StringBuilder();
      for(Map<String, Object> line : card)
      {
         shown.append(shown.length() == 0 ? "" : "; ").append(line.get("label")).append(": ").append(line.get("value"));
      }
      call.result.withOutcome(AiToolOutcome.OK).withTableName(tableName).withRender(render)
         .withSummary("Waiting for confirmation: " + summary)
         .withPermissionCheck("pending:" + actionId)
         .withModelContent("Proposed, not done yet: " + summary + ". The user sees one confirmation card with: " + shown + ". " + next);
      return (actionId);
   }



   /*******************************************************************************
    ** get_run_status: where a run stands. It reads; it never moves a run on.
    *******************************************************************************/
   private void status(Call call, String userId, Map<String, Object> in) throws QException
   {
      if(in.get("jobId") != null)
      {
         jobStatus(call, String.valueOf(in.get("jobId")).strip());
         return;
      }
      Run run = ownRun(userId, requiredString(in, "run"));
      call.result.withProcessName(run.processName).withTableName(tableOf(run.processName));
      synchronized(run)
      {
         if(run.state != State.RUNNING)
         {
            stopped(call, run);
            return;
         }
         UiApiResult response = call.invoke(new UiApiCall("GET", STATUS_PATH).withPathParam("processName", run.processName).withPathParam("processUUID", run.processUUID)
            .withPathParam("jobUUID", run.jobUUID));
         if(call.refused(response))
         {
            return;
         }
         advance(call, run, Map.of(), map(response.json()), false, 0);
      }
   }



   /*******************************************************************************
    ** GET /jobs/{jobId}: a background job of the person's, as the application
    ** shows it to them.
    *******************************************************************************/
   private void jobStatus(Call call, String jobId) throws QException
   {
      if(!call.context.gateway().isInvocable("GET", JOB_PATH))
      {
         throw (AiToolException.invalidInput("This application has no background jobs."));
      }
      UiApiResult response = call.invoke(new UiApiCall("GET", JOB_PATH).withPathParam("jobId", jobId));
      if(call.refused(response))
      {
         return;
      }
      Map<String, Object> job = map(response.json());
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("jobId", jobId);
      for(String key : List.of("status", "statusReason", "label"))
      {
         if(job.get(key) != null)
         {
            out.put(key, call.clean(String.valueOf(job.get(key))));
         }
      }
      Map<String, Object> progress = new LinkedHashMap<>();
      map(job.get("progress")).forEach((key, value) ->
      {
         if(value instanceof Number || value instanceof Boolean)
         {
            progress.put(key, value);
         }
      });
      if(!progress.isEmpty())
      {
         out.put("progress", progress);
      }
      String status = out.get("status") == null ? "unknown" : String.valueOf(out.get("status")).toLowerCase(Locale.ROOT).replace('_', ' ');
      call.result.withOutcome(AiToolOutcome.OK).withSummary("Job " + jobId + " is " + status).withPermissionCheck("uiApi:GET " + JOB_PATH + ":" + call.httpStatus)
         .withModelContent(AiDataEnvelope.wrap(STATUS, null, JsonUtils.toJson(out)));
   }



   ////////////////////////////////////////////////////////////////////////////
   // the confirmed run                                                      //
   ////////////////////////////////////////////////////////////////////////////



   /*******************************************************************************
    ** Start a confirmed run: as a job the person starts, or through the
    ** process's own init, as far as it goes without the person.
    *******************************************************************************/
   private void start(Call call, String userId, String name, Map<String, Object> plan) throws QException
   {
      QProcessMetaData    process = qInstance.getProcess(name);
      String              label   = plan.get("label") == null ? name : String.valueOf(plan.get("label"));
      Map<String, Object> values  = processValues(process, map(plan.get("values")));
      String              table   = string(plan.get("table"));
      List<String>        ids     = list(plan.get("recordIds")).stream().map(String::valueOf).toList();
      String              filter  = string(plan.get("filter"));

      ///////////////////////////////////////////////////////////////////////
      // the records are found again, as the person, when the run starts.  //
      // A run is over the records its card counted, or it does not start  //
      ///////////////////////////////////////////////////////////////////////
      if(table != null)
      {
         QTableMetaData tableMetaData = qInstance.getTable(table);
         QQueryFilter   now           = ids.isEmpty() ? toFilter(filter) : idFilter(tableMetaData, ids);
         Integer        count         = count(call, table, now);
         if(count == null)
         {
            return;
         }
         if(!count.equals(ValueUtils.getValueAsInteger(plan.get("count"))))
         {
            call.result.withOutcome(AiToolOutcome.INVALID_INPUT).withPermissionCheck(CHECK_STALE).withSummary("The records changed after the run was proposed. Nothing ran.")
               .withModelContent("The records this run was proposed for changed after it was proposed (" + plan.get("count") + " then, " + count + " now). Nothing ran. "
                  + "Propose the run again from the records as they are now.");
            return;
         }
      }

      if(PATH_JOB.equals(plan.get("path")))
      {
         launch(call, name, label, values, ids, filter);
         return;
      }

      UiApiCall init = new UiApiCall("POST", INIT_PATH).withPathParam("processName", name).withFormParam("values", JsonUtils.toJson(values)).withFormParam("stepTimeoutMillis", stepTimeout());
      if(!ids.isEmpty())
      {
         init.withFormParam("recordsParam", "recordIds").withFormParam("recordIds", String.join(",", ids));
      }
      else if(filter != null)
      {
         init.withFormParam("recordsParam", "filterJSON").withFormParam("filterJSON", filter);
      }
      UiApiResult response = call.invoke(init);
      if(call.refused(response))
      {
         return;
      }
      Run run = new Run(userId, name, label, Instant.now());
      synchronized(run)
      {
         advance(call, run, values, map(response.json()), true, waitMillis);
      }
   }



   /*******************************************************************************
    ** Create the durable job of a confirmed run. Core creates a job launched
    ** from the assistant channel waiting for the person and refuses to start
    ** it from that channel; nothing here starts one.
    *******************************************************************************/
   private void launch(Call call, String name, String label, Map<String, Object> values, List<String> ids, String filter) throws QException
   {
      Map<String, Object> body = new LinkedHashMap<>();
      body.put("values", values);
      if(!ids.isEmpty())
      {
         body.put("recordIds", ids);
      }
      else if(filter != null)
      {
         body.put("filter", parse(filter));
      }
      body.put("label", label + " (assistant)");
      UiApiResult response = call.invoke(new UiApiCall("POST", LAUNCH_PATH).withPathParam("processName", name).withJsonBody(body));
      if(call.refused(response))
      {
         return;
      }
      Map<String, Object> json   = map(response.json());
      Long                jobId  = ValueUtils.getValueAsLong(json.get("jobId"));
      String              status = json.get("status") == null ? "QUEUED" : String.valueOf(json.get("status"));
      String              href   = jobId == null ? null : AiLinkBuilder.recordHref(DurableJobsTables.TABLE_JOB, jobId);
      String summary = "AWAITING_CONFIRMATION".equals(status)
         ? "Job " + jobId + " for " + label + " is created and waits for you: open it and start it. The assistant cannot start a job."
         : "Job " + jobId + " for " + label + " is " + status.toLowerCase(Locale.ROOT).replace('_', ' ') + ".";
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("status", status);
      out.put("jobId", jobId);
      if(href != null)
      {
         out.put("jobHref", href);
         call.result.getRecordRefs().add(new AiRecordRef().withTableName(DurableJobsTables.TABLE_JOB).withTableLabel("Job").withId(jobId).withLabel("Job " + jobId).withHref(href));
      }
      out.put("summary", summary);
      out.put("next", "Use get_run_status with jobId to see where the job stands.");
      call.result.withOutcome(AiToolOutcome.OK).withSummary(shortText(summary)).withPermissionCheck("uiApi:" + call.operation + ":" + call.httpStatus).withModelContent(JsonUtils.toJson(out));
   }



   /*******************************************************************************
    ** Go on with a run that stopped for its person, now that they confirmed:
    ** the step it stopped at, with the values of the card, and then as far as
    ** it goes without the person.
    *******************************************************************************/
   private void goOn(Call call, String userId, String name, Map<String, Object> plan) throws QException
   {
      Run    run  = ownRun(userId, String.valueOf(plan.get("resume")));
      String step = string(plan.get("step"));
      synchronized(run)
      {
         if(!run.processName.equals(name) || run.state == State.RUNNING || !Objects.equals(run.step, step))
         {
            throw (AiToolException.invalidInput("That run is no longer waiting at this step; nothing went on. Use get_run_status to see where it stands."));
         }
         Map<String, Object> values = new LinkedHashMap<>(map(plan.get("values")));
         if(run.state == State.REVIEW)
         {
            values.put("doFullValidation", Boolean.TRUE.equals(plan.get("validateFully")));
         }
         runs.remove(run.id);
         run.state = State.RUNNING;
         UiApiResult response = call.invoke(new UiApiCall("POST", STEP_PATH).withPathParam("processName", name).withPathParam("processUUID", run.processUUID).withPathParam("stepName", step)
            .withFormParam("values", JsonUtils.toJson(values)).withFormParam("stepTimeoutMillis", stepTimeout()));
         if(call.refused(response))
         {
            return;
         }
         advance(call, run, values, map(response.json()), true, waitMillis);
      }
   }



   /*******************************************************************************
    ** Follow a run from an init, step or status response: wait for a step that
    ** went to the background (for as long as waitFor allows), and at each
    ** screen either end, stop for the person, or go on.
    **
    ** @param values  the values the person confirmed, passed on to a screen
    **                whose fields they are
    ** @param mayStep false for a status check, which reads: it reports a run
    **                that could go on as waiting, and never steps
    ** @param waitFor how long a working step is waited for, in milliseconds
    *******************************************************************************/
   private void advance(Call call, Run run, Map<String, Object> values, Map<String, Object> first, boolean mayStep, long waitFor) throws QException
   {
      QProcessMetaData    process  = qInstance.getProcess(run.processName);
      long                deadline = System.currentTimeMillis() + waitFor;
      Map<String, Object> response = first;
      int                 stepped  = 0;
      while(stepped <= MAX_HOPS)
      {
         if(response.get("processUUID") != null)
         {
            run.processUUID = String.valueOf(response.get("processUUID"));
         }
         String type = String.valueOf(response.get("type"));
         if("ERROR".equals(type))
         {
            runs.remove(run.id);
            String message = call.clean(string(response.get("userFacingError")) != null ? string(response.get("userFacingError")) : string(response.get("error")));
            call.result.withOutcome(AiToolOutcome.ERROR).withSummary(shortText(run.label + " failed" + (message == null ? "" : ": " + message)))
               .withModelContent(run.label + " failed" + (message == null ? "." : ": " + shortText(message)) + " Check the records before asking for it again.");
            return;
         }
         if("JOB_STARTED".equals(type) || "RUNNING".equals(type))
         {
            if(response.get("jobUUID") != null)
            {
               run.jobUUID = String.valueOf(response.get("jobUUID"));
            }
            if(System.currentTimeMillis() >= deadline || !pause())
            {
               keep(run, State.RUNNING, null);
               stopped(call, run);
               return;
            }
            UiApiResult polled = call.invoke(new UiApiCall("GET", STATUS_PATH).withPathParam("processName", run.processName).withPathParam("processUUID", run.processUUID)
               .withPathParam("jobUUID", run.jobUUID));
            if(call.refused(polled))
            {
               runs.remove(run.id);
               return;
            }
            response = map(polled.json());
            continue;
         }
         if(!"COMPLETE".equals(type))
         {
            runs.remove(run.id);
            throw (new QException("The process answered in a way the assistant does not know."));
         }

         String                next   = string(response.get("nextStep"));
         Map<String, Object>   state  = map(response.get("values"));
         QFrontendStepMetaData screen = next == null ? null : process.getFrontendStep(next);
         if(next == null || (screen != null && (ProcessRunnability.isLastStep(process, next) || ProcessRunnability.has(screen, QComponentType.PROCESS_SUMMARY_RESULTS))))
         {
            ended(call, run, state);
            return;
         }
         if(screen == null || screen.getComponents() != null && screen.getComponents().stream().anyMatch(component -> !ProcessRunnability.DRIVABLE.contains(component.getType())))
         {
            runs.remove(run.id);
            call.result.withOutcome(AiToolOutcome.ERROR).withSummary(shortText(run.label + " reached a step the assistant cannot present"))
               .withModelContent(run.label + " reached a step the assistant cannot present, and was left there. Check the records before asking for it again.");
            return;
         }
         if(ProcessRunnability.has(screen, QComponentType.VALIDATION_REVIEW_SCREEN))
         {
            run.review = call.clean(review(state));
            run.canValidateFully = !Boolean.FALSE.equals(ValueUtils.getValueAsBoolean(state.get("supportsFullValidation"))) && !Boolean.TRUE.equals(ValueUtils.getValueAsBoolean(state.get("doFullValidation")));
            keep(run, State.REVIEW, next);
            stopped(call, run);
            return;
         }
         List<String> missing = new ArrayList<>();
         for(QFieldMetaData field : screen.getFormFields() == null ? List.<QFieldMetaData>of() : screen.getFormFields())
         {
            if(field.getIsRequired() && !ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM) && values.get(field.getName()) == null && state.get(field.getName()) == null
               && field.getDefaultValue() == null)
            {
               missing.add(field.getName());
            }
         }
         if(!missing.isEmpty() || !mayStep)
         {
            run.missing = missing;
            keep(run, missing.isEmpty() ? State.WAITING : State.NEEDS_INPUT, next);
            stopped(call, run);
            return;
         }

         ///////////////////////////////////////////////////////////////////////
         // a screen that needs nothing more of the person: the run they      //
         // confirmed goes on, with the values of the card that are its own   //
         ///////////////////////////////////////////////////////////////////////
         Map<String, Object> stepValues = new LinkedHashMap<>();
         for(QFieldMetaData field : screen.getFormFields() == null ? List.<QFieldMetaData>of() : screen.getFormFields())
         {
            if(values.containsKey(field.getName()))
            {
               stepValues.put(field.getName(), values.get(field.getName()));
            }
         }
         if(values.containsKey(ENABLED_FIELDS) && ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM))
         {
            stepValues.put(ENABLED_FIELDS, values.get(ENABLED_FIELDS));
         }
         UiApiResult answer = call.invoke(new UiApiCall("POST", STEP_PATH).withPathParam("processName", run.processName).withPathParam("processUUID", run.processUUID).withPathParam("stepName", next)
            .withFormParam("values", JsonUtils.toJson(stepValues)).withFormParam("stepTimeoutMillis", stepTimeout()));
         if(call.refused(answer))
         {
            runs.remove(run.id);
            return;
         }
         response = map(answer.json());
         stepped++;
      }
      runs.remove(run.id);
      throw (new QException("The process did not end or stop within " + MAX_HOPS + " steps."));
   }



   /*******************************************************************************
    ** A run that ended: the process's own summary lines, and links to the
    ** records it names in tables the assistant may read.
    *******************************************************************************/
   private void ended(Call call, Run run, Map<String, Object> state)
   {
      runs.remove(run.id);
      List<Map<String, Object>> lines = new ArrayList<>();
      List<String>              texts = new ArrayList<>();
      for(Object item : list(state.get("processResults")))
      {
         Map<String, Object> source  = map(item);
         String              message = string(source.get("message"));
         if(message == null && source.get("linkText") != null)
         {
            message = (Objects.toString(source.get("linkPreText"), "") + " " + source.get("linkText") + " " + Objects.toString(source.get("linkPostText"), "")).strip();
            String        table = string(source.get("tableName"));
            Serializable  id    = source.get("recordId") instanceof Serializable serializable ? serializable : null;
            if(table != null && id != null && qInstance.getTable(table) != null && dataAccess.forTable(table).mode().allowsRead())
            {
               call.result.getRecordRefs().add(new AiRecordRef().withTableName(table).withTableLabel(label(qInstance.getTable(table))).withId(id)
                  .withLabel(call.clean(String.valueOf(source.get("linkText")))).withHref(AiLinkBuilder.recordHref(table, id)));
            }
         }
         if(message == null)
         {
            continue;
         }
         Map<String, Object> line = new LinkedHashMap<>();
         line.put("status", source.get("status"));
         line.put("count", source.get("count"));
         line.put("message", shortText(call.clean(message)));
         lines.add(line);
         texts.add(String.valueOf(line.get("message")));
      }
      String summary = run.label + " finished" + (texts.isEmpty() ? "." : ": " + String.join(" ", texts));
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("status", "FINISHED");
      out.put("process", run.processName);
      out.put("summary", lines);
      call.result.withOutcome(AiToolOutcome.OK).withSummary(shortText(summary)).withPermissionCheck("uiApi:" + call.operation + ":" + call.httpStatus)
         .withModelContent(AiDataEnvelope.wrap(call.result.getToolName(), null, JsonUtils.toJson(out)));
   }



   /*******************************************************************************
    ** Keep a run that has not ended, where it stands now.
    *******************************************************************************/
   private void keep(Run run, State state, String step)
   {
      run.state = state;
      run.step = step;
      Instant oldest = Instant.now().minus(RUN_KEPT);
      runs.values().removeIf(kept -> kept.since.isBefore(oldest));
      while(runs.size() >= MAX_RUNS)
      {
         runs.values().stream().min(Comparator.comparing(kept -> kept.since)).ifPresent(kept -> runs.remove(kept.id));
      }
      runs.put(run.id, run);
   }



   /*******************************************************************************
    ** The result of a run that has not ended: still working, or stopped for
    ** its person, with the reference to go on or to ask again with. The
    ** reference leads the summary, which is what the conversation keeps.
    *******************************************************************************/
   private void stopped(Call call, Run run)
   {
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("run", run.id);
      out.put("process", run.processName);
      QProcessMetaData      process = qInstance.getProcess(run.processName);
      QFrontendStepMetaData screen  = run.step == null || process == null ? null : process.getFrontendStep(run.step);
      String                where   = screen == null || screen.getLabel() == null ? run.step : screen.getLabel();
      String                summary;
      switch(run.state)
      {
         case RUNNING ->
         {
            out.put("status", "RUNNING");
            out.put("next", "The run is still working on the server. Call get_run_status with this run to see where it stands; tell the user it is running.");
            summary = run.label + " is still running (run " + run.id + ").";
         }
         case REVIEW ->
         {
            out.put("status", "STOPPED_FOR_REVIEW");
            out.put("step", where);
            out.put("review", run.review);
            out.put("canValidateFully", run.canValidateFully);
            out.put("next", "Nothing is stored yet. Tell the user what the review says. When they want to go on, call run_process with this run (validateFully true to validate every "
               + "record first): they confirm it on a new card.");
            summary = run.label + " stopped for your review at \"" + where + "\" (run " + run.id + "); nothing is stored yet" + (StringUtils.hasContent(run.review) ? ": " + run.review : ".");
         }
         case NEEDS_INPUT ->
         {
            List<Map<String, Object>> fields = new ArrayList<>();
            for(QFieldMetaData field : screen == null || screen.getFormFields() == null ? List.<QFieldMetaData>of() : screen.getFormFields())
            {
               if(run.missing.contains(field.getName()))
               {
                  fields.add(Map.of("name", field.getName(), "label", field.getLabel() == null ? field.getName() : field.getLabel(), "type", String.valueOf(field.getType())));
               }
            }
            out.put("status", "NEEDS_INPUT");
            out.put("step", where);
            out.put("inputs", fields);
            out.put("next", "Ask the user for these values; never invent one. Then call run_process with this run and the values: they confirm it on a new card.");
            summary = run.label + " stopped at \"" + where + "\" (run " + run.id + "): it needs " + String.join(", ", fields.stream().map(field -> String.valueOf(field.get("label"))).toList()) + ".";
         }
         default ->
         {
            out.put("status", "WAITING");
            out.put("step", where);
            out.put("next", "The run finished a step and waits. To go on, call run_process with this run: the user confirms it on a new card.");
            summary = run.label + " waits at \"" + where + "\" (run " + run.id + ").";
         }
      }
      call.result.withOutcome(AiToolOutcome.OK).withSummary(shortText(summary)).withPermissionCheck("uiApi:" + call.operation + ":" + call.httpStatus)
         .withModelContent(AiDataEnvelope.wrap(call.result.getToolName(), null, JsonUtils.toJson(out)));
   }



   /*******************************************************************************
    ** What a review says, from the process's own values: how many records, its
    ** preview message and its validation lines. Never a record.
    *******************************************************************************/
   private static String review(Map<String, Object> state)
   {
      List<String> parts = new ArrayList<>();
      Integer      count = ValueUtils.getValueAsInteger(state.get("recordCount"));
      if(count != null)
      {
         parts.add(count + (count == 1 ? " record." : " records."));
      }
      if(state.get("previewMessage") != null)
      {
         parts.add(String.valueOf(state.get("previewMessage")));
      }
      for(Object item : list(state.get("validationSummary")))
      {
         if(map(item).get("message") != null)
         {
            parts.add(String.valueOf(map(item).get("message")));
         }
      }
      return (shortText(String.join(" ", parts)));
   }



   /*******************************************************************************
    ** Wait a moment for a working step. False when the thread was interrupted.
    *******************************************************************************/
   private boolean pause()
   {
      try
      {
         Thread.sleep(pollMillis);
         return (true);
      }
      catch(InterruptedException e)
      {
         Thread.currentThread().interrupt();
         return (false);
      }
   }



   /*******************************************************************************
    ** How long the application waits for one step before it lets it go to the
    ** background.
    *******************************************************************************/
   private long stepTimeout()
   {
      return (Math.max(50, Math.min(3_000, waitMillis)));
   }



   ////////////////////////////////////////////////////////////////////////////
   // checks                                                                 //
   ////////////////////////////////////////////////////////////////////////////



   /*******************************************************************************
    ** Whether a process can be run through the assistant at all; a DENIED
    ** result otherwise, which does not say whether the process exists. A
    ** process whose screens the assistant cannot present passes here unless
    ** strict: the person is first asked for (so nobody is told of a process
    ** they may not run), then told why ({@link #drivable}).
    *******************************************************************************/
   private boolean available(AiToolResult result, String name, boolean strict)
   {
      ProcessRunnability.Verdict verdict = verdict(name);
      if(verdict.runnable() || (verdict.reason() == ProcessRunnability.Reason.UNDRIVABLE && !strict))
      {
         return (true);
      }
      deny(result, verdict.check(), "The process \"" + name + "\" is not available to the assistant.");
      return (false);
   }



   /*******************************************************************************
    ** Whether the assistant can present every screen of a process the person
    ** may run; a DENIED result that says why otherwise, with where the person
    ** can run it themselves.
    *******************************************************************************/
   private boolean drivable(AiToolResult result, String name, String label)
   {
      String why = ProcessRunnability.undrivable(qInstance.getProcess(name));
      if(why == null)
      {
         return (true);
      }
      deny(result, "process:undrivable", label + " cannot be run through the assistant: " + why + ". The user can run it in the application: " + AiLinkBuilder.objectHref(name));
      return (false);
   }



   /*******************************************************************************
    ** The process as the application describes it to the person (GET
    ** /metaData/process/{processName}), or null with the refusal on the result:
    ** "not available", in the same words as for a process that does not exist,
    ** when the application does not show the process to this person.
    *******************************************************************************/
   private Map<String, Object> personsProcess(Call call, String name) throws QException
   {
      UiApiResult response = call.invoke(new UiApiCall("GET", PROCESS_PATH).withPathParam("processName", name));
      if(response.status() == 401 || response.status() == 403 || response.status() == 404)
      {
         ///////////////////////////////////////////////////////////////////////
         // the application does not show this person the process: they are  //
         // told what they are told of a process that does not exist. The    //
         // status is kept on the log row                                    //
         ///////////////////////////////////////////////////////////////////////
         deny(call.result, "uiApi:GET " + PROCESS_PATH + ":" + response.status(), "The process \"" + name + "\" is not available to the assistant.");
         return (null);
      }
      if(call.refused(response))
      {
         return (null);
      }
      Map<String, Object> json = map(response.json());
      Map<String, Object> described = json.containsKey("name") ? json : (map(json.get("process")).isEmpty() ? map(json.get("processMetaData")) : map(json.get("process")));
      if(!Boolean.TRUE.equals(described.get("hasPermission")))
      {
         deny(call.result, "uiApi:GET " + PROCESS_PATH + ":hasPermission", "The process \"" + name + "\" is not available to the assistant.");
         return (null);
      }
      return (described);
   }



   /*******************************************************************************
    ** The inputs given, checked against the fields declared: each value in the
    ** form the process takes it, and what is wrong with the rest in problems.
    *******************************************************************************/
   private static Map<String, Object> checked(Map<String, Object> given, Map<String, Map<String, Object>> fields, List<String> problems)
   {
      Map<String, Object> values = new LinkedHashMap<>();
      for(Map.Entry<String, Object> entry : given.entrySet())
      {
         Map<String, Object> field = fields.get(entry.getKey());
         if(field == null)
         {
            problems.add("\"" + shortText(entry.getKey()) + "\" is not an input of this process" + (fields.isEmpty() ? " (it takes none)." : " (its inputs: " + String.join(", ", fields.keySet()) + ")."));
            continue;
         }
         Object value = entry.getValue();
         if(value == null || (value instanceof String text && text.isBlank()))
         {
            problems.add("\"" + field.get("label") + "\" (" + entry.getKey() + ") has no value. (A field cannot be emptied through the assistant.)");
            continue;
         }
         String type = String.valueOf(field.get("type")).toUpperCase(Locale.ROOT);
         try
         {
            values.put(entry.getKey(), typed(type, value));
         }
         catch(IllegalArgumentException | DateTimeParseException | ArithmeticException e)
         {
            problems.add("\"" + field.get("label") + "\" (" + entry.getKey() + ") must be " + expected(type) + ".");
         }
      }
      return (values);
   }



   /*******************************************************************************
    ** A value in the type its field declares; IllegalArgumentException (or a
    ** parse exception) when it is not one.
    *******************************************************************************/
   private static Object typed(String type, Object value)
   {
      if(value instanceof Map || value instanceof List)
      {
         throw (new IllegalArgumentException("not a single value"));
      }
      String text = String.valueOf(value).strip();
      switch(type)
      {
         case "INTEGER", "LONG":
            return (value instanceof Integer || value instanceof Long ? ((Number) value).longValue() : new BigDecimal(text).longValueExact());
         case "DECIMAL":
            return (new BigDecimal(text));
         case "BOOLEAN":
            if(value instanceof Boolean)
            {
               return (value);
            }
            if("true".equalsIgnoreCase(text) || "false".equalsIgnoreCase(text))
            {
               return (Boolean.valueOf(text));
            }
            throw (new IllegalArgumentException("not a boolean"));
         case "DATE":
            return (LocalDate.parse(text).toString());
         case "TIME":
            return (LocalTime.parse(text).toString());
         case "DATE_TIME":
            try
            {
               return (Instant.parse(text).toString());
            }
            catch(DateTimeParseException e)
            {
               try
               {
                  return (OffsetDateTime.parse(text).toInstant().toString());
               }
               catch(DateTimeParseException e2)
               {
                  return (LocalDateTime.parse(text).toString());
               }
            }
         case "PASSWORD", "BLOB":
            throw (new IllegalArgumentException("not something the assistant handles"));
         default:
            if(value instanceof String || value instanceof Number || value instanceof Boolean)
            {
               return (value instanceof String ? value : text);
            }
            throw (new IllegalArgumentException("not a single value"));
      }
   }



   /*******************************************************************************
    ** What a field's type takes, in words.
    *******************************************************************************/
   private static String expected(String type)
   {
      return (switch(type)
      {
         case "INTEGER", "LONG" -> "a whole number";
         case "DECIMAL" -> "a number";
         case "BOOLEAN" -> "true or false";
         case "DATE" -> "a date (YYYY-MM-DD)";
         case "TIME" -> "a time (HH:MM)";
         case "DATE_TIME" -> "a date and time (ISO-8601)";
         case "PASSWORD" -> "left out: the assistant never handles a password";
         case "BLOB" -> "left out: the assistant cannot supply a file";
         default -> "a single text value";
      });
   }



   /*******************************************************************************
    ** The form fields of a screen the assistant may fill. A bulk edit form's
    ** fields are its table's: one the assistant may not see the values of
    ** cannot be written through it either, and is left out as unknown.
    *******************************************************************************/
   private List<Map<String, Object>> usable(QTableMetaData table, QFrontendStepMetaData screen, List<Object> formFields)
   {
      boolean                   tableFields = table != null && ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM);
      List<Map<String, Object>> rs          = new ArrayList<>();
      for(Object item : formFields)
      {
         Map<String, Object> field = map(item);
         String              name  = string(field.get("name"));
         if(name == null)
         {
            continue;
         }
         if(tableFields)
         {
            QFieldMetaData tableField = table.getFields().get(name);
            if(tableField == null || exposurePolicy.getFieldExposure(table, tableField) != AiExposure.VALUES)
            {
               continue;
            }
         }
         rs.add(field);
      }
      return (rs);
   }



   /*******************************************************************************
    ** The values a process is started with: the confirmed inputs and, for a
    ** bulk edit, the names of the fields they change (as its form sends them).
    *******************************************************************************/
   private static Map<String, Object> processValues(QProcessMetaData process, Map<String, Object> values)
   {
      Map<String, Object> rs = new LinkedHashMap<>(values);
      for(QFrontendStepMetaData screen : ProcessRunnability.frontendSteps(process))
      {
         if(ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM))
         {
            rs.put(ENABLED_FIELDS, String.join(",", values.keySet()));
         }
      }
      return (rs);
   }



   /*******************************************************************************
    ** The records a proposed run is over, counted as the person; null when the
    ** process takes none, or when the application refused the count (the
    ** refusal is then on the result).
    *******************************************************************************/
   private Selection selection(Call call, QProcessMetaData process, QTableMetaData table, String label, Map<String, Object> in) throws QException
   {
      List<Object> ids       = list(in.get("recordIds"));
      boolean      hasIds    = !ids.isEmpty();
      boolean      hasFilter = in.get("filter") != null;
      if(table == null)
      {
         if(hasIds || hasFilter)
         {
            throw (AiToolException.invalidInput(label + " does not work on records; leave recordIds and filter out."));
         }
         return (null);
      }
      Integer min = process.getMinInputRecords();
      Integer max = process.getMaxInputRecords();
      if(!hasIds && !hasFilter)
      {
         if((min != null && min > 0) || ProcessRunnability.isTableBulkAction(process))
         {
            throw (AiToolException.invalidInput(label + " works on " + label(table) + " records: pass recordIds, or a filter. Never choose the records yourself: ask the user which."));
         }
         return (null);
      }
      if(hasIds && hasFilter)
      {
         throw (AiToolException.invalidInput("Pass recordIds or a filter, not both."));
      }

      List<String> named = null;
      QQueryFilter filter;
      if(hasIds)
      {
         named = ids.stream().map(id -> String.valueOf(id).strip()).distinct().toList();
         if(named.size() > MAX_RECORD_IDS || named.stream().anyMatch(id -> id.isEmpty() || id.contains(",")))
         {
            throw (AiToolException.invalidInput("recordIds takes at most " + MAX_RECORD_IDS + " primary keys, one per item. For more records use a filter."));
         }
         filter = idFilter(table, named);
      }
      else
      {
         Map<String, QFieldMetaData> filterable = new LinkedHashMap<>();
         table.getFields().forEach((name, field) ->
         {
            if(exposurePolicy.getFieldExposure(table, field) == AiExposure.VALUES)
            {
               filterable.put(name, field);
            }
         });
         QQueryFilter built = AiFilterBuilder.build(in.get("filter"), filterable);
         filter = built == null ? new QQueryFilter() : built;
      }
      Integer count = count(call, table.getName(), filter);
      if(count == null)
      {
         return (null);
      }
      if(hasIds && count != named.size())
      {
         throw (AiToolException.invalidInput("Nothing was proposed: " + count + " of the " + named.size() + " records named exist for this user. Check the ids."));
      }
      if(count == 0)
      {
         throw (AiToolException.invalidInput("Nothing was proposed: no " + label(table) + " record matches."));
      }
      if((min != null && count < min) || (max != null && count > max))
      {
         throw (AiToolException.invalidInput("Nothing was proposed: " + label + " works on " + (min == null ? "at most " + max : (max == null ? "at least " + min : min + " to " + max))
            + " records, and " + count + " match."));
      }
      String words = hasIds ? (named.size() == 1 ? "id " : "ids ") + String.join(", ", named.subList(0, Math.min(5, named.size()))) + (named.size() > 5 ? " and " + (named.size() - 5) + " more" : "")
         : words(table, filter);
      return (new Selection(table.getName(), named, hasIds ? null : JsonUtils.toJson(filter), count, words));
   }



   /*******************************************************************************
    ** POST /table/{tableName}/count as the person: how many records a filter
    ** finds for them; null when the application refused (the refusal is then
    ** on the result).
    *******************************************************************************/
   private Integer count(Call call, String tableName, QQueryFilter filter) throws QException
   {
      UiApiResult response = call.invoke(new UiApiCall("POST", COUNT_PATH).withPathParam("tableName", tableName).withJsonBody("{\"filter\":" + JsonUtils.toJson(filter) + "}"));
      if(call.refused(response))
      {
         return (null);
      }
      Integer count = ValueUtils.getValueAsInteger(map(response.json()).get("count"));
      if(count == null)
      {
         throw (new QException("The records could not be counted."));
      }
      return (count);
   }



   /*******************************************************************************
    ** The filter that finds records by primary key.
    *******************************************************************************/
   private static QQueryFilter idFilter(QTableMetaData table, List<String> ids)
   {
      return (new QQueryFilter().withCriteria(new QFilterCriteria(table.getPrimaryKeyField(), QCriteriaOperator.IN, new ArrayList<Serializable>(ids))));
   }



   /*******************************************************************************
    ** A stored filter, as QQQ wrote it.
    *******************************************************************************/
   private static QQueryFilter toFilter(String json) throws QException
   {
      try
      {
         return (json == null ? new QQueryFilter() : JsonUtils.toObject(json, QQueryFilter.class));
      }
      catch(IOException e)
      {
         throw (new QException("The stored records filter could not be read."));
      }
   }



   /*******************************************************************************
    ** A stored filter as a JSON object.
    *******************************************************************************/
   private static Map<String, Object> parse(String json) throws QException
   {
      try
      {
         return (JsonUtils.toObject(json, new TypeReference<Map<String, Object>>() {}));
      }
      catch(IOException e)
      {
         throw (new QException("The stored records filter could not be read."));
      }
   }



   /*******************************************************************************
    ** A filter in words, for the card.
    *******************************************************************************/
   private static String words(QTableMetaData table, QQueryFilter filter)
   {
      List<String> parts = new ArrayList<>();
      for(QFilterCriteria criteria : filter.getCriteria() == null ? List.<QFilterCriteria>of() : filter.getCriteria())
      {
         QFieldMetaData field  = table.getFields().get(criteria.getFieldName());
         List<String>   values = criteria.getValues() == null ? List.of() : criteria.getValues().stream().map(String::valueOf).toList();
         parts.add((field == null || field.getLabel() == null ? criteria.getFieldName() : field.getLabel()) + " " + String.valueOf(criteria.getOperator()).toLowerCase(Locale.ROOT).replace('_', ' ')
            + (values.isEmpty() ? "" : " " + String.join(", ", values)));
      }
      for(QQueryFilter sub : filter.getSubFilters() == null ? List.<QQueryFilter>of() : filter.getSubFilters())
      {
         parts.add("(" + words(table, sub) + ")");
      }
      if(parts.isEmpty())
      {
         return ("every record");
      }
      return ("where " + String.join(filter.getBooleanOperator() == QQueryFilter.BooleanOperator.OR ? " or " : " and ", parts));
   }



   /*******************************************************************************
    ** The run a person may go on with or ask about: one this server kept, and
    ** theirs. Another person's reference is as unknown as one never given.
    *******************************************************************************/
   private Run ownRun(String userId, String runId) throws AiToolException
   {
      Run run = runId == null ? null : runs.get(runId.strip());
      if(run == null || userId == null || !userId.equals(run.userId) || run.since.isBefore(Instant.now().minus(RUN_KEPT)))
      {
         throw (AiToolException.invalidInput("That run is not known here: it ended, was more than an hour ago, or the server restarted. Check the records before asking for it again."));
      }
      return (run);
   }



   ////////////////////////////////////////////////////////////////////////////
   // helpers                                                                //
   ////////////////////////////////////////////////////////////////////////////



   /*******************************************************************************
    ** The table a process works on, if it has one. A result names it, so what
    ** a run says is classified as that table's data.
    *******************************************************************************/
   private String tableOf(String processName)
   {
      QProcessMetaData process = processName == null ? null : qInstance.getProcess(processName);
      return (process == null ? null : process.getTableName());
   }



   /*******************************************************************************
    ** How a process runs when confirmed: as a durable job when the application
    ** says it may run as one, else through its own steps.
    *******************************************************************************/
   private static String path(Map<String, Object> described)
   {
      return (Boolean.TRUE.equals(described.get("durableJobEligible")) ? PATH_JOB : PATH_INTERACTIVE);
   }



   /*******************************************************************************
    ** How a process runs, for the model.
    *******************************************************************************/
   private static String runsAs(String path)
   {
      return (PATH_JOB.equals(path) ? "as a background job the user starts on its job record" : "when the user confirms");
   }



   /*******************************************************************************
    ** How many records a process works on, in words.
    *******************************************************************************/
   private static String recordsNeeded(QProcessMetaData process, QTableMetaData table)
   {
      Integer min = process.getMinInputRecords();
      Integer max = process.getMaxInputRecords();
      String  of  = " " + label(table) + " records";
      if(min == null && max == null)
      {
         return ("any number of" + of + (ProcessRunnability.isTableBulkAction(process) ? "" : " (or none)"));
      }
      return ((min == null ? "up to " + max : (max == null ? "at least " + min : (min.equals(max) ? "exactly " + min : min + " to " + max))) + of);
   }



   /*******************************************************************************
    ** "3 Blog Post records".
    *******************************************************************************/
   private static String records(int count, QTableMetaData table)
   {
      return (count + " " + label(table) + (count == 1 ? " record" : " records"));
   }



   /*******************************************************************************
    ** The screens of a process as the application describes them to the person.
    *******************************************************************************/
   private static List<Map<String, Object>> steps(Map<String, Object> described)
   {
      return (list(described.get("frontendSteps")).stream().map(ProcessTools::map).toList());
   }



   /*******************************************************************************
    ** A process's label as the person sees it.
    *******************************************************************************/
   private static String label(Map<String, Object> described, String name)
   {
      return (described.get("label") == null ? name : String.valueOf(described.get("label")));
   }



   /*******************************************************************************
    ** A table's label.
    *******************************************************************************/
   private static String label(QTableMetaData table)
   {
      return (table == null ? null : (table.getLabel() == null ? table.getName() : table.getLabel()));
   }



   /*******************************************************************************
    ** One line of a card.
    *******************************************************************************/
   private static Map<String, Object> line(String field, String label, String value)
   {
      Map<String, Object> line = new LinkedHashMap<>();
      line.put("field", field);
      line.put("label", label);
      line.put("value", value);
      return (line);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void deny(AiToolResult result, String check, String message)
   {
      result.withOutcome(AiToolOutcome.DENIED).withSummary("Not allowed").withPermissionCheck(check).withModelContent(message);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static String requiredString(Map<String, Object> in, String name) throws AiToolException
   {
      Object value = in.get(name);
      if(value == null || !StringUtils.hasContent(String.valueOf(value)))
      {
         throw (AiToolException.invalidInput(name + " is required."));
      }
      return (String.valueOf(value).strip());
   }



   /*******************************************************************************
    ** A value as text, or null when there is none.
    *******************************************************************************/
   private static String string(Object value)
   {
      return (value == null || !StringUtils.hasContent(String.valueOf(value)) ? null : String.valueOf(value));
   }



   /*******************************************************************************
    ** One line of at most 300 characters.
    *******************************************************************************/
   private static String shortText(String text)
   {
      if(text == null)
      {
         return ("");
      }
      String line = text.replaceAll("\\s+", " ").strip();
      return (line.length() <= 300 ? line : line.substring(0, 299) + "…");
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private static Map<String, Object> map(Object value)
   {
      return (value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private static List<Object> list(Object value)
   {
      return (value instanceof List<?> list ? (List<Object>) list : List.of());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static ModelToolDefinition tool(String name, String description, Map<String, Object> schema)
   {
      return (new ModelToolDefinition().withName(name).withDescription(description).withInputSchema(schema).withStrict(false));
   }
}
