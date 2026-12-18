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
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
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
import com.kingsrook.qbits.assistant.access.DataAccessService;
import com.kingsrook.qbits.assistant.api.extension.ProcessApprovalVersion;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.tools.TablePermissions;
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
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.processes.ProcessStepFlow;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QBackendStepMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QComponentType;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QFrontendComponentMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QFrontendStepMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.StreamedETLExecuteStep;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.StreamedETLValidateStep;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.StreamedETLWithFrontendProcess;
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
 **   value is ever made up), finds the records the run is over as the person,
 **   and stores ONE pending action of the kind process_run. Its card shows the
 **   process, what every screen says, every input with the value it will have
 **   (given, or the field's default) and the records: how many, of which
 **   table, and which, by name. An input is only ever a field one of the
 **   process's screens asks a person for: a field whose name the process keeps
 **   for its own working ({@link ProcessControlNames}) is not one, and the
 **   person is told so.
 ** - no card for what cannot happen: a table's own bulk edit or bulk delete is
 **   proposed only to a person the application lets change or delete records
 **   of that table ({@link TablePermissions}); a person who may not is told so,
 **   and there is no card.
 ** - the records are frozen when the run is proposed, by primary key and by
 **   version: the ones named, or the ones a filter finds for the person then
 **   (at most MAX_RECORD_IDS; a filter that finds more is refused), each read
 **   as the person, with one digest over all of them as they were read. The
 **   confirmed run is over exactly those records as they were: it does not
 **   start when one is gone, changed or can no longer be read.
 ** - the confirmed run is the person's: it goes through the process's own init
 **   and step operations of the UI API, as the person's screens call them,
 **   with the confirming request's own session. So whatever the application
 **   does to a person's own request for a process, it does to this one, and
 **   what it answers is what the person is told. The assistant calls no
 **   operation that creates or starts a background job.
 ** - one confirmation runs the process to its end. A screen of the process is
 **   passed for the person when, and only when, it shows nothing that their
 **   card did not ({@link #screenDiffers}, {@link #reviewDiffers}): its text
 **   and its inputs were on the card with the values the process has for them
 **   now; a review counts exactly the records of the card and, with every
 **   record validated first where the process can, warns of nothing and has
 **   no error. Anything else (other values, values to read, a list of
 **   records, a different count, a warning, an error, a line of a reviewed
 **   process's own) stops the run where it is: going on is a new proposal and
 **   a new card that shows what that screen shows (run_process with the run's
 **   reference). A card is for the run as it stood when the card was made (the
 **   run's version): once the run moved, an older card no longer goes on.
 ** - when the application itself hands the work to a background job (core
 **   diverts the storing step of a large or always-durable process), the job
 **   is the confirming person's, created by the application from their own
 **   request. Whether it starts by itself is the application's decision
 **   (core's assistantAutoStartMaxRows); the assistant starts no job. The job
 **   is waited for like any step, and its outcome (rows done, rows failed and
 **   why) is the run's outcome. A job the application created waiting is
 **   cancelled and the run reported as not done, so that no card says "done"
 **   for work that waits and no waiting job is left behind.
 ** - get_run_status reports where a run or a job stands; it never moves one.
 **
 ** A confirmed run never holds its pending action open: the action ends as
 ** soon as the run ended, stopped, failed, or was still working when the
 ** time this class waits ({@link #setWaitMillis}) was up. Where a run stands
 ** after that is asked with get_run_status.
 **
 ** What a result carries: the process's own summary lines (status, count,
 ** message), what a screen the run stopped at shows (its text, its fields
 ** with their values, the first records of its list, less every field the
 ** assistant may not see the values of), and the application's own message
 ** for a refusal or a failure. All of it is text of the application: it is
 ** redacted like every tool result, and it reaches a model only inside the
 ** data envelope every tool result uses, in a result, on a card and in what
 ** the conversation keeps of a step (engine.ToolLabels.forModel).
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
   static final String JOB_PATH     = "/jobs/{jobId}";
   static final String JOB_CANCEL_PATH = "/jobs/{jobId}/cancel";
   static final String COUNT_PATH   = "/table/{tableName}/count";
   static final String QUERY_PATH   = "/table/{tableName}/query";
   static final String RECORDS_PATH = "/processes/{processName}/{processUUID}/records";

   ///////////////////////////////////////////////////////////////////////////
   // the UI API operation each tool calls first; a tool is refused when it  //
   // is not a spec'd operation                                              //
   ///////////////////////////////////////////////////////////////////////////
   public static final Map<String, String[]> OPERATIONS = Map.of(
      LIST, new String[] { "GET", META_PATH },
      DESCRIBE, new String[] { "GET", PROCESS_PATH },
      RUN, new String[] { "POST", INIT_PATH },
      STATUS, new String[] { "GET", STATUS_PATH });

   static final String PATH_INTERACTIVE = "interactive";

   ///////////////////////////////////////////////////////////////////////////
   // what a card of this version shows, and keeps a record of: for each    //
   // screen it displayed, its texts and its inputs with the value shown.   //
   // A stored proposal without that record was made before, and is         //
   // proposed again, never run                                             //
   ///////////////////////////////////////////////////////////////////////////
   static final int COVERS = 3;

   public static final int MAX_RECORD_IDS    = 500;
   public static final int MAX_BEFORE_SAMPLE = 20;
   public static final int MAX_NAMED         = 5;
   public static final int MAX_CARD_TEXT     = 2000;

   static final int      MAX_SHOWN_ROWS = 10;
   static final int      MAX_HOPS       = 25;
   static final int      MAX_RUNS       = 500;
   static final Duration RUN_KEPT       = Duration.ofHours(1);

   static final String CHECK_RESERVED = "process:reservedInput";

   private static final String      VALIDATE_FIRST = "validate";
   private static final Set<String> JOB_ENDED      = Set.of("COMPLETED", "COMPLETED_WITH_ERRORS", "FAILED", "CANCELLED");
   private static final Set<String> JOB_WORKING    = Set.of("QUEUED", "PLANNING", "RUNNING", "PAUSING", "CANCELLING");

   private static final String ENABLED_FIELDS = "bulkEditEnabledFields";

   private final QInstance         qInstance;
   private final DataAccessService dataAccess;
   private final UiApiGateway      gateway;
   private final AiExposurePolicy  exposurePolicy;
   private final AiRedactor        redactor;
   private final UiApiToolbox      records;

   private final Map<String, Run> runs = new ConcurrentHashMap<>();

   private volatile long waitMillis = 15_000;
   private volatile long pollMillis = 250;



   /*******************************************************************************
    ** @param gateway the runtime's own gateway, for the one question asked when
    **                the tools are offered ("may this person run any process");
    **                a tool call uses the gateway of its context
    ** @param records the record tools, for what a card may show of a record
    **                the person read (its name, its values after the exposure
    **                rules of get_record); it reads nothing here
    *******************************************************************************/
   public ProcessTools(QInstance qInstance, DataAccessService dataAccess, UiApiGateway gateway, AiExposurePolicy exposurePolicy, AiRedactor redactor, UiApiToolbox records)
   {
      this.qInstance = qInstance;
      this.dataAccess = dataAccess;
      this.gateway = gateway;
      this.exposurePolicy = exposurePolicy;
      this.redactor = redactor;
      this.records = records;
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
      private final String  revision;
      private final String  label;
      private final Instant since;

      private String       processUUID;
      private String       jobUUID;
      private State        state = State.RUNNING;
      private String       step;
      private String       review;
      private boolean      canValidateFully;
      private List<String> missing = List.of();

      ///////////////////////////////////////////////////////////////////////
      // version: counts every time the run moved or stopped. A card to go //
      //    on carries the version it was made at, and goes on only with   //
      //    the run as it stood then.                                      //
      // values: what the person confirmed so far, by input name.          //
      // shown: what the screen the run stopped at shows, as card lines.   //
      // cannotShow: what of that screen cannot be put on a card, in       //
      //    words; such a run does not go on through the assistant.        //
      // count: how many records the card counted; null when it named none. //
      // validated: every record was validated for the review already.      //
      // reviewAgain: the card the person confirmed last said the run stops //
      //    for their review again (it validates every record): it does.   //
      // differs: why the run came back to its person, in words.            //
      ///////////////////////////////////////////////////////////////////////
      private int                       version;
      private Map<String, Object>       values = new LinkedHashMap<>();
      private List<Map<String, Object>> shown  = List.of();
      private String                    cannotShow;
      private Integer                   count;
      private boolean                   validated;
      private boolean                   reviewAgain;
      private String                    differs;

      ///////////////////////////////////////////////////////////////////////
      // card: what the card the person confirmed displayed, by screen: its //
      //    texts, and its inputs with the value shown for each (the plan's //
      //    "screens"). A screen is passed only against this record.        //
      // changedScreens, changedFields: what the process said, while it ran, //
      //    its screens and fields now are (processMetaDataAdjustment), as   //
      //    it said it last.                                                 //
      ///////////////////////////////////////////////////////////////////////
      private Map<String, Object>              card           = Map.of();
      private Map<String, Map<String, Object>> changedScreens = Map.of();
      private Set<String>                      changedFields  = Set.of();



      /*******************************************************************************
       **
       *******************************************************************************/
      private Run(String userId, String processName, String label, String revision, Instant since)
      {
         this.userId = userId;
         this.processName = processName;
         this.revision = revision;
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
         String message = response.errorMessage() == null ? null : clean(response.errorMessage());
         result.withOutcome(kind).withSummary(kind == AiToolOutcome.DENIED ? "Not allowed" : shortText(message == null ? "HTTP " + response.status() : message))
            .withPermissionCheck("uiApi:" + operation + ":" + response.status())
            .withModelContent(operation + " answered HTTP " + response.status() + "." + (message == null ? "" : " What the application said, as data: " + asData("message", message)));
         return (true);
      }



      /*******************************************************************************
       ** Text of the application for the model, inside the data envelope every
       ** tool result uses: a message of a process or of a refusal can repeat
       ** what a record says, so it is data to read, never part of what the
       ** tool itself says.
       *******************************************************************************/
      private String asData(String key, String text)
      {
         return (AiDataEnvelope.wrap(result.getToolName(), result.getTableName(), JsonUtils.toJson(Map.of(key, shortText(text)))));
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
    ** @param recordIds the records: the ones named, or the ones the filter found
    **                  for the person when the run was proposed
    ** @param labels    their names, as the person may see them, in the same order
    ** @param count     how many records that is
    ** @param words     the selection in words, for the card
    ** @param version   one digest over all of them as the person read them
    ** @param before    what the card keeps of them as they were: how many, and
    **                  a capped sample with their values
    *******************************************************************************/
   private record Selection(String tableName, List<String> recordIds, List<String> labels, int count, String words, String version, Map<String, Object> before)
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
      byName.put(RUN, tool(RUN, "Propose running a process for the user. Nothing runs until the user confirms it on ONE card in the panel, which shows the process, every input and the records "
         + "it runs over; the confirmed run then goes to its end on that one confirmation, and comes back to the user only if the process would do something the card did not show. "
         + "A process that works on records needs recordIds or a filter (the filter is of the process's table, as in query_records). "
         + "For the same change to several records of one table (delete them, or set the same values on them), use the table's own bulk action from list_processes "
         + "(named <table>.bulkDelete or <table>.bulkEdit) with all of the records in ONE call: one card for the whole set, never one card per record.", run));

      byName.put(STATUS, tool(STATUS, "Report where a run stands: a run that was still working or stopped for the user (pass run), or a background job (pass jobId). It reads only: it starts, steps and cancels nothing.",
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
      return (ProcessRunnability.of(qInstance, processName, dataAccess::forProcess, dataAccess::forTable, dataAccess.reviewedProcesses()));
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
         result.withOutcome(AiToolOutcome.ERROR).withSummary("Failed").withModelContent("The tool failed." + (e.getMessage() == null ? "" : " " + call.asData("message", call.clean(e.getMessage()))));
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
    ** run through the assistant, when one of the records it was proposed for
    ** is gone, changed or no longer readable for the person, and, for a card
    ** to go on, when the run moved since the card was made.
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
         call.operation = "POST " + (plan.get("resume") == null ? INIT_PATH : STEP_PATH);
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
         result.withOutcome(AiToolOutcome.ERROR).withSummary("Failed")
            .withModelContent("The run failed." + (e.getMessage() == null ? "" : " " + call.asData("message", call.clean(e.getMessage()))) + " Check the records before asking for it again.");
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
         row.put("runs", runsAs(listed));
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
      data.put("runs", runsAs(described));
      List<Map<String, Object>> steps  = new ArrayList<>();
      int                       inputs = 0;
      for(Map<String, Object> step : steps(described))
      {
         QFrontendStepMetaData     screen = process.getFrontendStep(string(step.get("name")));
         List<Map<String, Object>> fields = new ArrayList<>();
         for(Map<String, Object> field : usable(process, table, screen, list(step.get("formFields"))))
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
         List<Map<String, Object>> kept = new ArrayList<>();
         for(Map<String, Object> field : withheld(process, table, screen, list(step.get("formFields"))))
         {
            kept.add(Map.of("name", String.valueOf(field.get("name")), "label", String.valueOf(field.get("label") == null ? field.get("name") : field.get("label"))));
         }
         boolean review = ProcessRunnability.has(screen, QComponentType.VALIDATION_REVIEW_SCREEN);
         boolean stops  = !review && stopsToShow(process, screen);
         if(fields.isEmpty() && kept.isEmpty() && !review && !stops)
         {
            continue;
         }
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("step", step.get("name"));
         row.put("label", step.get("label"));
         if(review && table == null)
         {
            row.put("stopsForReview", true);
         }
         else if(review)
         {
            row.put("review", "Passed for the user on their one confirmation when it counts exactly the records of their card and has no warning and no error; otherwise the run comes back to them.");
         }
         if(stops)
         {
            row.put("stopsForTheUser", true);
         }
         if(!kept.isEmpty())
         {
            row.put("cannotBeSetThroughTheAssistant", kept);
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
      String              revision  = revisionOf(qInstance.getProcess(name));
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
      // this person: an unknown one, one the process keeps for itself, a  //
      // wrong type and a missing required one (on the screen the run      //
      // starts at) are refused, all at once                               //
      ///////////////////////////////////////////////////////////////////////
      Map<String, Map<String, Object>> fields   = new LinkedHashMap<>();
      Map<String, String>              kept     = new LinkedHashMap<>();
      List<String>                     blocked  = new ArrayList<>();
      List<String>                     problems = new ArrayList<>();
      boolean                          bulkEdit = false;
      for(Map<String, Object> step : steps(described))
      {
         QFrontendStepMetaData screen = process.getFrontendStep(string(step.get("name")));
         boolean               bulk   = ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM);
         bulkEdit |= bulk;
         for(Map<String, Object> field : usable(process, table, screen, list(step.get("formFields"))))
         {
            fields.putIfAbsent(String.valueOf(field.get("name")), field);
         }
         for(Map<String, Object> field : withheld(process, table, screen, list(step.get("formFields"))))
         {
            String fieldLabel = String.valueOf(field.get("label") == null ? field.get("name") : field.get("label"));
            kept.putIfAbsent(String.valueOf(field.get("name")), fieldLabel);
            if(!bulk && Boolean.TRUE.equals(field.get("isRequired")) && field.get("defaultValue") == null)
            {
               blocked.add("\"" + fieldLabel + "\"");
            }
         }
      }
      if(!blocked.isEmpty())
      {
         deny(call.result, CHECK_RESERVED, label + " cannot be run through the assistant: it needs " + String.join(", ", blocked) + ", which cannot be set through the assistant. "
            + "The user can run it in the application: " + AiLinkBuilder.objectHref(name));
         return (null);
      }
      Map<String, Object>       values  = checked(map(in.get("values")), fields, kept, problems);
      List<Map<String, Object>> screens = steps(described);

      QFrontendStepMetaData first = screens.isEmpty() ? null : process.getFrontendStep(string(screens.get(0).get("name")));
      if(first != null && ProcessRunnability.isFirstStep(process, first.getName()) && !bulkEdit)
      {
         for(Map<String, Object> field : usable(process, table, first, list(screens.get(0).get("formFields"))))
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

      ///////////////////////////////////////////////////////////////////////
      // no card for what cannot happen: a table's own bulk action changes //
      // or deletes records of its table, so it is proposed only to a      //
      // person the application lets do that                               //
      ///////////////////////////////////////////////////////////////////////
      if(table != null && ProcessRunnability.isTableBulkAction(process)
         && !mayChange(call, table, name.endsWith(ProcessRunnability.BULK_DELETE_SUFFIX) ? TablePermissions.Change.DELETE : TablePermissions.Change.EDIT))
      {
         return (null);
      }

      Selection selection = selection(call, process, table, label, in, bulkEdit ? values.keySet() : null);
      if(call.result.getOutcome() != null)
      {
         return (null);
      }

      ///////////////////////////////////////////////////////////////////////
      // the card: the process, what every screen says, every input with   //
      // the value it will have, and the records. A screen that shows      //
      // nothing but that is passed for the person when they confirm       //
      ///////////////////////////////////////////////////////////////////////
      List<Map<String, Object>> card = new ArrayList<>();
      card.add(line("process", "Process", label));
      List<Map<String, Object>> defaults = new ArrayList<>();
      List<String>              shows    = new ArrayList<>();
      List<String>              asks     = new ArrayList<>();
      Map<String, Object>       shown    = new LinkedHashMap<>();
      boolean                   reviews  = false;
      for(Map<String, Object> step : screens)
      {
         QFrontendStepMetaData screen = process.getFrontendStep(string(step.get("name")));
         List<String>          texts  = new ArrayList<>();
         for(String text : helpTexts(screen))
         {
            texts.add(cardText(text));
            card.add(line("says", "Says", cardText(text)));
         }
         reviews |= ProcessRunnability.has(screen, QComponentType.VALIDATION_REVIEW_SCREEN);
         if(stopsToShow(process, screen))
         {
            shows.add("\"" + step.get("label") + "\"");
         }

         ////////////////////////////////////////////////////////////////////
         // the record of what the card displays of this screen: a screen   //
         // is passed for the person only against it, never on an          //
         // assumption of what a card shows                                 //
         ////////////////////////////////////////////////////////////////////
         Map<String, Object> shownFields = new LinkedHashMap<>();
         List<String>        shownEmpty  = new ArrayList<>();
         Map<String, Object> shownScreen = new LinkedHashMap<>();
         shownScreen.put("shown", true);
         shownScreen.put("texts", texts);
         shownScreen.put("fields", shownFields);
         shownScreen.put("empty", shownEmpty);
         shown.put(string(step.get("name")), shownScreen);
         if(ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM))
         {
            shownScreen.put("fieldsToChange", true);
            continue;
         }
         for(Map<String, Object> field : usable(process, table, screen, list(step.get("formFields"))))
         {
            String fieldName = String.valueOf(field.get("name"));
            if(values.containsKey(fieldName))
            {
               shownFields.put(fieldName, String.valueOf(values.get(fieldName)));
            }
            else if(field.get("defaultValue") != null)
            {
               shownFields.put(fieldName, String.valueOf(field.get("defaultValue")));
               defaults.add(line(fieldName, String.valueOf(field.get("label")), field.get("defaultValue") + " (its default)"));
            }
            else if(Boolean.TRUE.equals(field.get("isRequired")))
            {
               if(!ProcessRunnability.isFirstStep(process, string(step.get("name"))))
               {
                  asks.add(String.valueOf(field.get("label")));
               }
            }
            else
            {
               shownEmpty.add(fieldName);
               defaults.add(line(fieldName, String.valueOf(field.get("label")), "(left empty)"));
            }
         }
      }
      values.forEach((field, value) -> card.add(line(field, String.valueOf(fields.get(field).get("label")), String.valueOf(value))));
      card.addAll(defaults);
      if(selection != null)
      {
         card.add(line("records", "Records", records(selection.count(), table) + ": " + selection.words()));
      }
      card.add(line("runs", "Runs", "When you confirm, to its end."));
      if(!shows.isEmpty())
      {
         card.add(line("shows", "Stops to show you", String.join(", ", shows) + ". You confirm again to go on."));
      }
      if(!asks.isEmpty())
      {
         card.add(line("asks", "May stop to ask for", String.join(", ", asks)));
      }
      if(reviews && selection == null)
      {
         card.add(line("stops", "Stops for you", "At its review, before anything is stored. You confirm again to go on."));
      }
      else if(reviews || selection != null)
      {
         card.add(line("returns", "Comes back to you", "Only if the process would do something this card does not show: other records, a warning or an error for a record, a value this card does not name."));
      }

      Map<String, Object> plan = new LinkedHashMap<>();
      plan.put("process", name);
      plan.put("label", label);
      bindRevision(call, plan, card, name, revision);
      plan.put("values", values);
      if(selection != null)
      {
         List<Map<String, Object>> named = new ArrayList<>();
         for(int i = 0; i < selection.recordIds().size(); i++)
         {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("id", selection.recordIds().get(i));
            one.put("label", selection.labels().get(i));
            named.add(one);
         }
         plan.put("table", selection.tableName());
         plan.put("recordIds", selection.recordIds());
         plan.put("count", selection.count());
         plan.put("setVersion", selection.version());
         plan.put("records", named);
      }
      plan.put("covers", COVERS);
      plan.put("screens", shown);
      plan.put("path", PATH_INTERACTIVE);
      plan.put("card", card);

      String summary = "Run " + label + (selection == null ? "" : " on " + records(selection.count(), table));
      return (store(call, name, table == null ? null : table.getName(), plan, summary, "POST " + INIT_PATH, card, selection,
         "Nothing has run. Tell the user in one or two sentences what will run and on what (how many records, and a few by name: never list them all, never list ids), "
            + "and ask them to confirm the one card in the panel. Do not call the tool again for this."));
   }



   /*******************************************************************************
    ** run_process with a run reference: propose going on with a run that
    ** stopped for its person. What the card says of the run (the process, the
    ** step, the review, what the step's screen shows) is what this server kept
    ** of it, never what the model passed. The card is for the run as it stands
    ** now: it carries the run's version, and goes on only with that.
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
      QProcessMetaData          process = qInstance.getProcess(run.processName);
      QTableMetaData            table   = process.getTableName() == null ? null : qInstance.getTable(process.getTableName());
      State                     state;
      String                    stepName;
      String                    review;
      boolean                   canValidateFully;
      int                       version;
      String                    cannotShow;
      List<String>              missing;
      List<Map<String, Object>> shown;
      String                    differs;
      synchronized(run)
      {
         differs = run.differs;
         state = run.state;
         stepName = run.step;
         review = run.review;
         canValidateFully = run.canValidateFully;
         version = run.version;
         cannotShow = run.cannotShow;
         missing = run.missing;
         shown = run.shown;
      }
      if(state == State.RUNNING)
      {
         throw (AiToolException.invalidInput("That run is still working. Use get_run_status to see where it stands."));
      }
      if(cannotShow != null)
      {
         throw (AiToolException.invalidInput("That run stopped at a step that shows " + cannotShow + ", which the assistant cannot show on a card, so it does not go on through the assistant. "
            + "Nothing more ran. Check the records before asking for it again."));
      }
      Map<String, Object>   step      = steps(described).stream().filter(one -> Objects.equals(one.get("name"), stepName)).findFirst().orElse(Map.of());
      String                stepLabel = step.get("label") == null ? stepName : String.valueOf(step.get("label"));
      QFrontendStepMetaData screen    = process.getFrontendStep(stepName);

      Map<String, Map<String, Object>> fields = new LinkedHashMap<>();
      Map<String, String>              kept   = new LinkedHashMap<>();
      for(Map<String, Object> field : usable(process, table, screen, list(step.get("formFields"))))
      {
         fields.put(String.valueOf(field.get("name")), field);
      }
      for(Map<String, Object> field : withheld(process, table, screen, list(step.get("formFields"))))
      {
         kept.put(String.valueOf(field.get("name")), String.valueOf(field.get("label") == null ? field.get("name") : field.get("label")));
      }
      List<String>        problems = new ArrayList<>();
      Map<String, Object> values   = checked(map(in.get("values")), fields, kept, problems);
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
            if(missing.contains(String.valueOf(field.get("name"))) && !values.containsKey(String.valueOf(field.get("name"))))
            {
               problems.add("\"" + field.get("label") + "\" (" + field.get("name") + ") is required and has no value: ask the user for it, never invent one.");
            }
         }
      }
      if(!problems.isEmpty())
      {
         throw (AiToolException.invalidInput("Nothing was proposed, because the inputs are not right. " + String.join(" ", problems)));
      }

      ///////////////////////////////////////////////////////////////////////
      // the card shows what the screen shows, as this server read it when //
      // the run stopped, with the values given now in place of the ones   //
      // the screen had                                                    //
      ///////////////////////////////////////////////////////////////////////
      List<Map<String, Object>> card = new ArrayList<>();
      card.add(line("process", "Process", run.label));
      card.add(line("step", "Goes on from", stepLabel));
      if(state == State.REVIEW && StringUtils.hasContent(review))
      {
         card.add(line("review", "Review", review));
      }
      if(StringUtils.hasContent(differs))
      {
         card.add(line("why", "Why it came back", differs));
      }
      Set<String> given = new HashSet<>();
      for(Map<String, Object> shownLine : shown)
      {
         String field = String.valueOf(shownLine.get("field"));
         if(values.containsKey(field) && given.add(field))
         {
            card.add(line(field, String.valueOf(fields.get(field).get("label")), String.valueOf(values.get(field))));
         }
         else
         {
            card.add(new LinkedHashMap<>(shownLine));
         }
      }
      values.forEach((field, value) ->
      {
         if(!given.contains(field))
         {
            card.add(line(field, String.valueOf(fields.get(field).get("label")), String.valueOf(value)));
         }
      });
      card.add(line("then", "Then", fully ? "Every record is validated and the run stops for your review again. Nothing is stored."
         : (state == State.REVIEW ? "The run goes on and stores its changes." : "The run goes on.")));

      Map<String, Object> plan = new LinkedHashMap<>();
      plan.put("process", run.processName);
      plan.put("label", run.label);
      bindRevision(call, plan, card, run.processName, run.revision);
      plan.put("resume", run.id);
      plan.put("step", stepName);
      plan.put("version", version);
      plan.put("values", values);
      plan.put("validateFully", fully);
      plan.put("path", PATH_INTERACTIVE);
      plan.put("card", card);
      String summary = (fully ? "Validate every record of " : "Go on with ") + run.label;
      return (store(call, run.processName, table == null ? null : table.getName(), plan, summary, "POST " + STEP_PATH, card, null,
         "Nothing has gone on yet. Tell the user in one sentence what happens when they confirm, and ask them to confirm it in the panel. Do not call the tool again for this."));
   }



   /*******************************************************************************
    ** Keep a proposed run as a pending action and make its card. A run over a
    ** set keeps what its records were with it, the way a change to one record
    ** does: the digest of the set, and a capped sample of the records' values.
    **
    ** @param selection the records the run is over; null for a run over none,
    **                  and for a card to go on
    *******************************************************************************/
   @SuppressWarnings("checkstyle:ParameterNumber")
   private Integer store(Call call, String processName, String tableName, Map<String, Object> plan, String summary, String operation, List<Map<String, Object>> card, Selection selection, String next)
      throws QException
   {
      if(call.context.pendingActions() == null)
      {
         throw (new QException("The run could not be proposed."));
      }
      Integer actionId = call.context.pendingActions().propose(new UiApiToolbox.ProposedWrite(call.result.getToolCallId(), RUN, operation, tableName, null, plan, summary,
         ActionKinds.PROCESS_RUN, selection == null ? null : selection.before(), selection == null ? null : selection.version()));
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
      if(selection != null)
      {
         ////////////////////////////////////////////////////////////////////
         // the whole set, by name, for the card to list (it scrolls); the //
         // card's own lines name a few                                    //
         ////////////////////////////////////////////////////////////////////
         render.put("recordCount", selection.count());
         render.put("records", ActionKinds.recordLinks(tableName, plan.get("records")));
         render.put("recordsBefore", selection.before());
      }

      /////////////////////////////////////////////////////////////////////////
      // a card can say what a process or a record said (a review, a screen's //
      // values): the model reads its lines as data, like every tool result   //
      /////////////////////////////////////////////////////////////////////////
      List<Map<String, Object>> shown = new ArrayList<>();
      for(Map<String, Object> line : card)
      {
         Map<String, Object> one = new LinkedHashMap<>();
         one.put("label", line.get("label"));
         one.put("value", line.get("value"));
         shown.add(one);
      }
      call.result.withOutcome(AiToolOutcome.OK).withTableName(tableName).withRender(render)
         .withSummary("Waiting for confirmation: " + summary)
         .withPermissionCheck("pending:" + actionId)
         .withModelContent("Proposed, not done yet: " + summary + ". The user sees one confirmation card. Its lines, as data: "
            + AiDataEnvelope.wrap(RUN, tableName, JsonUtils.toJson(Map.of("card", shown))) + " " + next);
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
         advance(call, run, map(response.json()), false, 0);
      }
   }



   /*******************************************************************************
    ** GET /jobs/{jobId}: a background job of the person's, as the application
    ** shows it to them: where it stands, how many rows it did and how many
    ** failed, and the lines of its summary (why rows failed), never its rows.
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
      Map<String, Object> out    = jobData(call, jobId, map(response.json()));
      String              status = out.get("status") == null ? "unknown" : String.valueOf(out.get("status")).toLowerCase(Locale.ROOT).replace('_', ' ');
      call.result.withOutcome(AiToolOutcome.OK).withSummary("Job " + jobId + " is " + status).withPermissionCheck("uiApi:GET " + JOB_PATH + ":" + call.httpStatus)
         .withModelContent(AiDataEnvelope.wrap(STATUS, null, JsonUtils.toJson(out)));
   }



   /*******************************************************************************
    ** What is told of a background job: its state, its counts and the lines of
    ** its summary (status, count, message), all text of the application
    ** redacted. Never anything else of it: a job's summary can hold rows.
    *******************************************************************************/
   private Map<String, Object> jobData(Call call, Object jobId, Map<String, Object> job)
   {
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("jobId", jobId);
      for(String key : List.of("status", "statusReason", "label", "message"))
      {
         if(job.get(key) != null)
         {
            out.put(key, shortText(call.clean(String.valueOf(job.get(key)))));
         }
      }
      for(String key : List.of("rowsTotal", "rowsDone", "rowsFailed"))
      {
         if(job.get(key) instanceof Number)
         {
            out.put(key, job.get(key));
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
      List<Map<String, Object>> lines = summaryLines(call, job.get("summary"), new ArrayList<>());
      if(!lines.isEmpty())
      {
         out.put("summary", lines);
      }
      return (out);
   }



   /*******************************************************************************
    ** The summary lines of a process (or of a job that ran one): for each line
    ** its status, its count and its message, redacted. Anything that is not
    ** such a line is left out.
    **
    ** @param texts gets the message of every line
    *******************************************************************************/
   private List<Map<String, Object>> summaryLines(Call call, Object summary, List<String> texts)
   {
      List<Map<String, Object>> lines = new ArrayList<>();
      for(Object item : list(summary))
      {
         Map<String, Object> source  = map(item);
         String              message = string(source.get("message"));
         if(message == null)
         {
            continue;
         }
         Map<String, Object> line = new LinkedHashMap<>();
         line.put("status", source.get("status") == null ? null : String.valueOf(source.get("status")));
         line.put("count", source.get("count") instanceof Number ? source.get("count") : null);
         line.put("message", shortText(call.clean(message)));
         lines.add(line);
         texts.add(counted(source, String.valueOf(line.get("message"))));
      }
      return (lines);
   }



   /*******************************************************************************
    ** A dynamic host can replace a process without changing its name or inputs.
    *******************************************************************************/
   private static String revisionOf(QProcessMetaData process)
   {
      ProcessApprovalVersion binding = ProcessApprovalVersion.from(process);
      return (binding == null ? null : binding.revision());
   }



   /*******************************************************************************
    ** Check again after assembling the card. A publication during metadata or
    ** record lookup must not attach a new revision to an older description.
    *******************************************************************************/
   private void bindRevision(Call call, Map<String, Object> plan, List<Map<String, Object>> card, String name, String revision) throws AiToolException
   {
      requireRevision(call, qInstance.getProcess(name), revision);
      if(revision != null)
      {
         plan.put("processRevision", revision);
         card.add(1, line("processRevision", "Published revision", revision));
      }
   }



   /*******************************************************************************
    ** Old cards without a revision are valid only for unversioned processes.
    *******************************************************************************/
   private static void requireRevision(Call call, QProcessMetaData process, Object expected) throws AiToolException
   {
      if(process == null || !Objects.equals(expected, revisionOf(process)))
      {
         call.result.withPermissionCheck(CHECK_STALE);
         throw (AiToolException.invalidInput("The published process changed. This card cannot run. Review the current process and propose a new run."));
      }
   }



   /*******************************************************************************
    ** Start a confirmed run through the process's own init, as the person, and
    ** take it as far as their card covers. The run is over the records the
    ** card counted, as they were: each of them is read again, as the person,
    ** and the run does not start when one is gone, changed or unreadable.
    *******************************************************************************/
   private void start(Call call, String userId, String name, Map<String, Object> plan) throws QException
   {
      QProcessMetaData process = qInstance.getProcess(name);
      String           label   = plan.get("label") == null ? name : String.valueOf(plan.get("label"));
      if(!Integer.valueOf(COVERS).equals(ValueUtils.getValueAsInteger(plan.get("covers"))) || !PATH_INTERACTIVE.equals(plan.get("path")))
      {
         throw (AiToolException.invalidInput("This run was proposed by an earlier version of the assistant, whose card showed less; nothing ran. Propose it again."));
      }
      requireRevision(call, process, plan.get("processRevision"));
      guard(process, map(plan.get("values")));
      Map<String, Object> values = processValues(process, map(plan.get("values")));
      String              table  = string(plan.get("table"));
      List<String>        ids    = list(plan.get("recordIds")).stream().map(String::valueOf).toList();
      Integer             count  = null;

      if(table != null)
      {
         String proposed = string(plan.get("setVersion"));
         if(ids.isEmpty() || proposed == null || qInstance.getTable(table) == null)
         {
            throw (AiToolException.invalidInput("This run was proposed without the records it is over; nothing ran. Propose it again."));
         }
         QTableMetaData            tableMetaData = qInstance.getTable(table);
         List<Map<String, Object>> found         = read(call, tableMetaData, idFilter(tableMetaData, ids));
         if(found == null)
         {
            return;
         }
         count = found.size();
         boolean same = count.equals(ValueUtils.getValueAsInteger(plan.get("count"))) && count == ids.size() && proposed.equals(setVersion(table, versions(tableMetaData, found)));
         if(!same)
         {
            String what = count == ids.size() ? "one or more of the " + ids.size() + " records were changed" : plan.get("count") + " then, " + count + " of them now";
            call.result.withOutcome(AiToolOutcome.INVALID_INPUT).withPermissionCheck(CHECK_STALE).withSummary("The records changed after the run was proposed. Nothing ran.")
               .withModelContent("The records this run was proposed for changed after it was proposed (" + what + "). Nothing ran. "
                  + "Propose the run again from the records as they are now: the user confirms a new card.");
            return;
         }
      }

      /////////////////////////////////////////////////////////////////////////
      // The dispatch may reach a newer graph. Send the approved revision in //
      // a reserved init value only, separate from the person's form values. //
      /////////////////////////////////////////////////////////////////////////
      Map<String, Object>    initial = new LinkedHashMap<>(values);
      ProcessApprovalVersion binding = ProcessApprovalVersion.from(process);
      requireRevision(call, qInstance.getProcess(name), plan.get("processRevision"));
      if(binding != null)
      {
         if(initial.containsKey(binding.initValue()))
         {
            throw (AiToolException.invalidInput("The process uses a reserved input. Ask the application owner to review its configuration."));
         }
         initial.put(binding.initValue(), binding.revision());
      }
      UiApiCall init = new UiApiCall("POST", INIT_PATH).withPathParam("processName", name).withFormParam("values", JsonUtils.toJson(initial)).withFormParam("stepTimeoutMillis", stepTimeout());
      if(!ids.isEmpty())
      {
         init.withFormParam("recordsParam", "recordIds").withFormParam("recordIds", String.join(",", ids));
      }
      UiApiResult response = call.invoke(init);
      if(call.refused(response))
      {
         return;
      }
      Run run = new Run(userId, name, label, revisionOf(process), Instant.now());
      synchronized(run)
      {
         run.values = new LinkedHashMap<>(values);
         run.count = count;
         run.card = map(plan.get("screens"));
         advance(call, run, map(response.json()), true, waitMillis);
      }
   }



   /*******************************************************************************
    ** Go on with a run that stopped for its person, now that they confirmed:
    ** the step it stopped at, with the values of the card, and then as far as
    ** it goes without the person. The card is for the run as it stood when the
    ** card was made: a run that moved since (another card went on with it, or
    ** validated it again) does not go on under this one.
    *******************************************************************************/
   private void goOn(Call call, String userId, String name, Map<String, Object> plan) throws QException
   {
      Run              run     = ownRun(userId, String.valueOf(plan.get("resume")));
      String           step    = string(plan.get("step"));
      QProcessMetaData process = qInstance.getProcess(name);
      synchronized(run)
      {
         requireRevision(call, process, plan.get("processRevision"));
         requireRevision(call, process, run.revision);
         if(!run.processName.equals(name) || run.state == State.RUNNING || !Objects.equals(run.step, step) || run.cannotShow != null
            || !Objects.equals(ValueUtils.getValueAsInteger(plan.get("version")), run.version))
         {
            call.result.withPermissionCheck(CHECK_STALE);
            throw (AiToolException.invalidInput("That run is no longer waiting where this card showed it; nothing went on. Use get_run_status to see where it stands, then propose going on again."));
         }
         Map<String, Object> given = map(plan.get("values"));
         guard(process, given);
         run.values.putAll(given);
         QFrontendStepMetaData screen = process.getFrontendStep(step);
         Map<String, Object>   values = screen == null ? new LinkedHashMap<>(given) : valuesFor(screen, run.values);
         if(run.state == State.REVIEW)
         {
            values.put("doFullValidation", Boolean.TRUE.equals(plan.get("validateFully")));
            run.reviewAgain = Boolean.TRUE.equals(plan.get("validateFully"));
            run.validated |= run.reviewAgain;
         }
         runs.remove(run.id);
         run.state = State.RUNNING;
         run.version++;
         UiApiResult response = call.invoke(new UiApiCall("POST", STEP_PATH).withPathParam("processName", name).withPathParam("processUUID", run.processUUID).withPathParam("stepName", step)
            .withFormParam("values", JsonUtils.toJson(values)).withFormParam("stepTimeoutMillis", stepTimeout()));
         if(call.refused(response))
         {
            return;
         }
         advance(call, run, map(response.json()), true, waitMillis);
      }
   }



   /*******************************************************************************
    ** Follow a run from an init, step or status response: wait for a step that
    ** went to the background (for as long as waitFor allows), and at each
    ** screen either end, stop for the person, or go on.
    **
    ** A screen is passed for the person only when it shows nothing that the
    ** card they confirmed did not ({@link #screenDiffers}); a review, only
    ** when it counts exactly the records of the card and warns of nothing
    ** ({@link #reviewDiffers}), after every record was validated where the
    ** process can. At every other screen the run stops where it is, and what
    ** the screen shows is kept for the card that proposes going on.
    **
    ** @param mayStep false for a status check, which reads: it reports a run
    **                that could go on as waiting, and never steps
    ** @param waitFor how long a working step is waited for, in milliseconds
    *******************************************************************************/
   private void advance(Call call, Run run, Map<String, Object> first, boolean mayStep, long waitFor) throws QException
   {
      QProcessMetaData    process  = qInstance.getProcess(run.processName);
      QTableMetaData      table    = process.getTableName() == null ? null : qInstance.getTable(process.getTableName());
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
               .withModelContent(run.label + " failed." + (message == null ? "" : " What the application said, as data: " + call.asData("message", message)) + " Check the records before asking for it again.");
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
         QFrontendStepMetaData screen = next == null || !(process.getStep(next) instanceof QFrontendStepMetaData) ? null : process.getFrontendStep(next);
         noteChanges(run, map(response.get("processMetaDataAdjustment")));
         if(next == null || (screen != null && (ProcessRunnability.isLastStep(process, next) || ProcessRunnability.has(screen, QComponentType.PROCESS_SUMMARY_RESULTS))))
         {
            ended(call, run, state, deadline, mayStep);
            return;
         }
         if(screen == null || screen.getComponents() != null && screen.getComponents().stream().anyMatch(component -> !ProcessRunnability.DRIVABLE.contains(component.getType())))
         {
            runs.remove(run.id);
            call.result.withOutcome(AiToolOutcome.ERROR).withSummary(shortText(run.label + " reached a step the assistant cannot present"))
               .withModelContent(run.label + " reached a step the assistant cannot present, and was left there. Check the records before asking for it again.");
            return;
         }
         run.shown = List.of();
         run.cannotShow = null;
         run.differs = null;

         ////////////////////////////////////////////////////////////////////
         // a screen the process changed while it ran is not the screen the //
         // application's metadata describes: what it shows now cannot be   //
         // known here, so it is neither passed nor put on a card           //
         ////////////////////////////////////////////////////////////////////
         String changed = changedWhileRunning(screen, run);
         if(changed != null)
         {
            run.cannotShow = "a screen the process changed while it ran";
            run.differs = changed;
            keep(run, State.WAITING, next);
            stopped(call, run);
            return;
         }
         Map<String, Object> answerValues;
         if(ProcessRunnability.has(screen, QComponentType.VALIDATION_REVIEW_SCREEN))
         {
            ////////////////////////////////////////////////////////////////////
            // a review: nothing is stored yet. It is passed for the person   //
            // only when it says what their card said; every record is        //
            // validated first where the process can, so that is known        //
            ////////////////////////////////////////////////////////////////////
            String differs = mayStep ? reviewDiffers(process, run, state) : "";
            if(mayStep && (differs == null || VALIDATE_FIRST.equals(differs)))
            {
               /////////////////////////////////////////////////////////////////
               // a review is a screen too. What it has of its own (a text,   //
               // an input with its value, a value to read, records it lists) //
               // is passed only against the record of what the card          //
               // displayed, like any other screen, and before any step is    //
               // answered: a count and lines that agree say nothing of an    //
               // option the process changed, or of a value the card never had //
               /////////////////////////////////////////////////////////////////
               String own = screenDiffers(process, table, screen, state, run, true);
               differs = own == null ? differs : own;
            }
            if(differs != null && !VALIDATE_FIRST.equals(differs))
            {
               if(shows(screen))
               {
                  ///////////////////////////////////////////////////////////////
                  // the card the run comes back with shows what the review    //
                  // shows now: its inputs with the values the process has,    //
                  // and its values to read                                    //
                  ///////////////////////////////////////////////////////////////
                  show(call, run, process, screen, state);
               }
               run.review = call.clean(review(state));
               run.canValidateFully = !Boolean.FALSE.equals(ValueUtils.getValueAsBoolean(state.get("supportsFullValidation"))) && !Boolean.TRUE.equals(ValueUtils.getValueAsBoolean(state.get("doFullValidation")));
               run.differs = differs.isEmpty() ? null : differs;
               run.reviewAgain = false;
               keep(run, State.REVIEW, next);
               stopped(call, run);
               return;
            }
            ////////////////////////////////////////////////////////////////////
            // "validate first" is only ever answered for core's own streamed  //
            // process, whose validate step stores nothing and comes back to   //
            // this review (reviewDiffers). The lines it then has are judged   //
            // before anything goes on                                         //
            ////////////////////////////////////////////////////////////////////
            run.validated |= differs != null;
            answerValues = valuesFor(screen, run.values);
            answerValues.put("doFullValidation", differs != null);
         }
         else
         {
            List<String> missing = new ArrayList<>();
            for(QFieldMetaData field : fieldsOf(screen.getFormFields()))
            {
               if(field.getIsRequired() && !ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM) && run.values.get(field.getName()) == null && state.get(field.getName()) == null
                  && field.getDefaultValue() == null)
               {
                  missing.add(field.getName());
               }
            }
            String differs = missing.isEmpty() && mayStep ? screenDiffers(process, table, screen, state, run, false) : null;
            if(!missing.isEmpty() || !mayStep || differs != null)
            {
               run.missing = missing;
               run.differs = differs;
               show(call, run, process, screen, state);
               keep(run, missing.isEmpty() ? State.WAITING : State.NEEDS_INPUT, next);
               stopped(call, run);
               return;
            }
            answerValues = valuesFor(screen, run.values);
         }

         ///////////////////////////////////////////////////////////////////////
         // a screen with nothing for the person that their card did not      //
         // show: the run they confirmed goes on, with the values of the card //
         // that are this screen's own                                        //
         ///////////////////////////////////////////////////////////////////////
         UiApiResult answer = call.invoke(new UiApiCall("POST", STEP_PATH).withPathParam("processName", run.processName).withPathParam("processUUID", run.processUUID).withPathParam("stepName", next)
            .withFormParam("values", JsonUtils.toJson(answerValues)).withFormParam("stepTimeoutMillis", stepTimeout()));
         if(call.refused(answer))
         {
            runs.remove(run.id);
            return;
         }
         run.version++;
         response = map(answer.json());
         stepped++;
      }
      runs.remove(run.id);
      throw (new QException("The process did not end or stop within " + MAX_HOPS + " steps."));
   }



   /*******************************************************************************
    ** Whether a screen (not a review) shows something the person's card did
    ** not: null when it shows nothing more, so it may be passed for them; else
    ** what it shows, in words.
    **
    ** It is decided against the record of what the card displayed (the plan's
    ** "screens": for each screen on the card, its texts, its inputs with the
    ** value shown for each, and the inputs shown as left empty), never against
    ** an assumption of what a card shows. A screen with something to show is passed only when:
    ** - it is on that record. A screen the process reaches that the card did
    **   not display (a step outside the process's list, such as an optional
    **   step) is not;
    ** - it says exactly the texts the card displayed for it;
    ** - it has no values to read and lists no records (they did not exist
    **   when the card was made);
    ** - every one of its inputs is on the record, and the value the process
    **   has for it now (or its default) is the value the card showed for it
    **   (an input shown as left empty must be empty);
    ** - a form of fields to change is the card's own only where nothing else
    **   can have filled it: the step a run starts at, or the first screen of
    **   a table's own bulk edit (of whose fields only the ones the card names
    **   are applied).
    ** In a process whose steps are a state machine the order of the screens
    ** is the process's to choose as it runs: no screen with something to show
    ** is passed there.
    **
    ** A review is held to the same record for what it has of its own, before
    ** its count and lines can pass it ({@link #reviewDiffers}): a review with
    ** an input whose value is not the card's, an input the card did not show,
    ** or a value to read, comes back to the person. The records a review lists
    ** are the card's own only for a table's bulk edit or bulk delete (the card
    ** names its records and the values that change); for any other process
    ** they are records as the process made them, which the card never showed.
    **
    ** @param review whether the screen is a review
    *******************************************************************************/
   private String screenDiffers(QProcessMetaData process, QTableMetaData table, QFrontendStepMetaData screen, Map<String, Object> state, Run run, boolean review)
   {
      if(!shows(screen))
      {
         return (null);
      }
      if(process.getStepFlow() == ProcessStepFlow.STATE_MACHINE)
      {
         return ("The process chooses its screens as it runs.");
      }
      if(!(run.card.get(screen.getName()) instanceof Map<?, ?> onCard))
      {
         return ("This screen was not on the card.");
      }
      List<String> texts = helpTexts(screen).stream().map(ProcessTools::cardText).toList();
      if(helpTexts(screen).stream().anyMatch(text -> !cardText(text).equals(text.replaceAll("\\s+", " ").strip())))
      {
         return ("It says more than a card shows.");
      }
      if(!texts.equals(list(onCard.get("texts")).stream().map(String::valueOf).toList()))
      {
         return ("It says something the card did not.");
      }
      if(!fieldsOf(screen.getViewFields()).isEmpty())
      {
         return ("It shows values to read that were not known when the card was made.");
      }
      if(listsRecords(screen) && !(review && ProcessRunnability.isTableBulkAction(process)))
      {
         return ("It lists records that were not known when the card was made.");
      }
      if(ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM))
      {
         List<QFrontendStepMetaData> screens = ProcessRunnability.frontendSteps(process);
         boolean own = Boolean.TRUE.equals(onCard.get("fieldsToChange")) && (ProcessRunnability.isFirstStep(process, screen.getName())
            || (ProcessRunnability.isTableBulkAction(process) && screens.get(0).getName().equals(screen.getName())));
         return (own ? null : "It is a form of fields to change, after a step that may have filled it.");
      }
      Map<String, Object> shownFields = map(onCard.get("fields"));
      List<Object>        shownEmpty  = list(onCard.get("empty"));
      for(QFieldMetaData field : fieldsOf(screen.getFormFields()))
      {
         if(!shownFields.containsKey(field.getName()) && !shownEmpty.contains(field.getName()))
         {
            return ("\"" + label(field) + "\" was not on the card.");
         }
         Object now     = state.get(field.getName()) != null && StringUtils.hasContent(String.valueOf(state.get(field.getName()))) ? state.get(field.getName()) : field.getDefaultValue();
         Object shown   = shownFields.get(field.getName());
         boolean empty  = now == null || !StringUtils.hasContent(String.valueOf(now));
         boolean nothing = shown == null || !StringUtils.hasContent(String.valueOf(shown));
         if(empty != nothing || (!empty && !sameValue(now, shown)))
         {
            return ("\"" + label(field) + "\" has a value the card did not show.");
         }
      }
      return (null);
   }



   /*******************************************************************************
    ** Keep what a response says the process's screens and fields now are (its
    ** processMetaDataAdjustment): a process can replace its list of screens,
    ** with screens of its own making, and the definition of a field, while it
    ** runs. What it said last stands.
    *******************************************************************************/
   private static void noteChanges(Run run, Map<String, Object> adjustment)
   {
      if(adjustment.get("updatedFrontendStepList") instanceof List<?> steps)
      {
         Map<String, Map<String, Object>> changed = new LinkedHashMap<>();
         for(Object step : steps)
         {
            changed.put(String.valueOf(map(step).get("name")), map(step));
         }
         run.changedScreens = changed;
      }
      if(adjustment.get("updatedFields") instanceof Map<?, ?> fields && !fields.isEmpty())
      {
         Set<String> names = new LinkedHashSet<>(run.changedFields);
         fields.keySet().forEach(name -> names.add(String.valueOf(name)));
         run.changedFields = names;
      }
   }



   /*******************************************************************************
    ** Whether the process changed a screen while it ran so that it is no
    ** longer the screen the application's metadata describes: null when it is
    ** that screen still (or shows less of it), else why not, in words.
    **
    ** Everything this class says of a screen (on a card, and when it decides
    ** whether to pass it) is read from the application's metadata. A screen
    ** the process replaced by one with other components, another text, a
    ** field the metadata does not have or another default or requirement for
    ** one, and a screen one of whose fields the process redefined, is not that
    ** screen: it is not passed, and it is not put on a card either.
    *******************************************************************************/
   private static String changedWhileRunning(QFrontendStepMetaData screen, Run run)
   {
      for(List<QFieldMetaData> fields : List.of(fieldsOf(screen.getFormFields()), fieldsOf(screen.getViewFields()), fieldsOf(screen.getRecordListFields())))
      {
         for(QFieldMetaData field : fields)
         {
            if(run.changedFields.contains(field.getName()))
            {
               return ("The process changed \"" + label(field) + "\" on this screen while it ran.");
            }
         }
      }
      Map<String, Object> now = run.changedScreens.get(screen.getName());
      if(now == null)
      {
         return (null);
      }
      List<String> components = screen.getComponents() == null ? List.of() : screen.getComponents().stream().map(component -> String.valueOf(component.getType())).toList();
      List<String> texts      = new ArrayList<>();
      List<String> nowTypes   = new ArrayList<>();
      for(Object item : list(now.get("components")))
      {
         nowTypes.add(String.valueOf(map(item).get("type")));
         Object text = map(map(item).get("values")).get("text");
         if(String.valueOf(QComponentType.HELP_TEXT).equals(String.valueOf(map(item).get("type"))) && text != null && StringUtils.hasContent(String.valueOf(text)))
         {
            texts.add(String.valueOf(text));
         }
      }
      boolean same = components.equals(nowTypes) && helpTexts(screen).equals(texts)
         && subset(list(now.get("formFields")), fieldsOf(screen.getFormFields()), true)
         && subset(list(now.get("viewFields")), fieldsOf(screen.getViewFields()), false)
         && subset(list(now.get("recordListFields")), fieldsOf(screen.getRecordListFields()), false);
      return (same ? null : "The process changed this screen while it ran.");
   }



   /*******************************************************************************
    ** Whether the fields a process says a screen now has are fields the
    ** application's metadata has for that screen (and, for inputs, with the
    ** same default and the same requirement).
    *******************************************************************************/
   private static boolean subset(List<Object> now, List<QFieldMetaData> declared, boolean inputs)
   {
      Map<String, QFieldMetaData> byName = new LinkedHashMap<>();
      declared.forEach(field -> byName.put(field.getName(), field));
      for(Object item : now)
      {
         QFieldMetaData field = byName.get(String.valueOf(map(item).get("name")));
         if(field == null)
         {
            return (false);
         }
         if(inputs && (!Objects.equals(Objects.toString(map(item).get("defaultValue"), null), Objects.toString(field.getDefaultValue(), null))
            || Boolean.TRUE.equals(map(item).get("isRequired")) != field.getIsRequired()))
         {
            return (false);
         }
      }
      return (true);
   }



   /*******************************************************************************
    ** Whether a review says something the person's card did not: null when it
    ** says the same, so it may be passed for them; {@link #VALIDATE_FIRST}
    ** when every record is to be validated before that can be known; else what
    ** differs, in words (empty when the card simply named no records to
    ** compare with, which is a review the person reads).
    **
    ** The order matters, and holds for every shape of process:
    ** 1. the process counts exactly as many records as the card;
    ** 2. the lines the review has NOW are judged: a warning or an error stops
    **    the run here, before any step is answered. A line that only informs
    **    is the card's own for a table's bulk edit or bulk delete (it repeats
    **    the values of the card); for any other process it is something the
    **    card did not say;
    ** 3. only then, and only for core's own streamed process (whose validate
    **    step stores nothing and comes back to this review:
    **    {@link #validatesWithoutStoring}), every record is validated first.
    **    For no other process is the review answered with "validate": what
    **    its next step does is not known, and it can be the one that stores;
    ** 4. the review is passed only on evidence: lines that are fine and count
    **    all of the card's records. A review with no lines says nothing of
    **    what will happen to the records, and is the person's to read.
    ** This judges the count and the lines only. What else a review screen has
    ** (inputs, values to read, records) is judged by {@link #screenDiffers},
    ** which the caller asks before it passes a review or answers it.
    *******************************************************************************/
   private static String reviewDiffers(QProcessMetaData process, Run run, Map<String, Object> state)
   {
      if(run.count == null || run.reviewAgain)
      {
         return ("");
      }
      if(process.getStepFlow() == ProcessStepFlow.STATE_MACHINE)
      {
         return ("The process chooses its steps as it runs.");
      }
      Integer counted = ValueUtils.getValueAsInteger(state.get("recordCount"));
      if(counted == null)
      {
         return ("The process does not say how many records it will work on; the card counted " + run.count + ".");
      }
      if(!counted.equals(run.count))
      {
         return ("The process counts " + counted + " records; the card counted " + run.count + ".");
      }
      List<Object> lines = list(state.get("validationSummary"));
      int          fine  = 0;
      for(Object item : lines)
      {
         Map<String, Object> line   = map(item);
         String              status = String.valueOf(line.get("status")).toUpperCase(Locale.ROOT);
         Integer             count  = line.get("count") == null ? null : ValueUtils.getValueAsInteger(line.get("count"));
         if("OK".equals(status))
         {
            fine += count == null ? 0 : count;
         }
         else if("INFO".equals(status))
         {
            if(!ProcessRunnability.isTableBulkAction(process))
            {
               return ("The review says something the card did not.");
            }
         }
         else
         {
            return ("The review has " + ("WARNING".equals(status) ? "a warning" : "an error") + (count == null ? "" : " for " + count + (count == 1 ? " record" : " records")) + ".");
         }
      }
      boolean validated = run.validated || Boolean.TRUE.equals(ValueUtils.getValueAsBoolean(state.get("doFullValidation")));
      if(!validated && validatesWithoutStoring(process) && !Boolean.FALSE.equals(ValueUtils.getValueAsBoolean(state.get("supportsFullValidation"))))
      {
         return (VALIDATE_FIRST);
      }
      if(lines.isEmpty())
      {
         return ("The review does not say what will happen to the records.");
      }
      if(fine != run.count)
      {
         return ("The review finds " + fine + " of the " + run.count + " records fine to go on with.");
      }
      return (null);
   }



   /*******************************************************************************
    ** Whether answering a process's review with "validate every record first"
    ** is known to store nothing and to come back to the review: only core's
    ** own streamed process, by the steps it is made of (its review, then its
    ** validate step, then its execute step, each core's own code). In any
    ** other process the step after the review is the process's own, and may
    ** be the one that stores.
    *******************************************************************************/
   static boolean validatesWithoutStoring(QProcessMetaData process)
   {
      List<String> names = process.getStepList() == null ? List.of() : process.getStepList().stream().map(step -> step.getName()).toList();
      int          at    = names.indexOf(StreamedETLWithFrontendProcess.STEP_NAME_REVIEW);
      return (at >= 0 && names.size() > at + 2
         && names.get(at + 1).equals(StreamedETLWithFrontendProcess.STEP_NAME_VALIDATE) && names.get(at + 2).equals(StreamedETLWithFrontendProcess.STEP_NAME_EXECUTE)
         && runs(process, StreamedETLWithFrontendProcess.STEP_NAME_VALIDATE, StreamedETLValidateStep.class) && runs(process, StreamedETLWithFrontendProcess.STEP_NAME_EXECUTE, StreamedETLExecuteStep.class)
         && process.getStep(StreamedETLWithFrontendProcess.STEP_NAME_REVIEW) instanceof QFrontendStepMetaData review && ProcessRunnability.has(review, QComponentType.VALIDATION_REVIEW_SCREEN));
   }



   /*******************************************************************************
    ** Whether a step of a process is a backend step that runs a given class.
    *******************************************************************************/
   private static boolean runs(QProcessMetaData process, String stepName, Class<?> code)
   {
      return (process.getStep(stepName) instanceof QBackendStepMetaData step && step.getCode() != null && code.getName().equals(step.getCode().getName()));
   }



   /*******************************************************************************
    ** Whether a value the process has is the value a card showed: the same
    ** text, or the same number.
    *******************************************************************************/
   static boolean sameValue(Object now, Object onCard)
   {
      if(onCard == null)
      {
         return (false);
      }
      String a = String.valueOf(now).strip();
      String b = String.valueOf(onCard).strip();
      if(a.equalsIgnoreCase(b))
      {
         return (true);
      }
      try
      {
         return (new BigDecimal(a).compareTo(new BigDecimal(b)) == 0);
      }
      catch(NumberFormatException e)
      {
         return (false);
      }
   }



   /*******************************************************************************
    ** The values of a run that are a screen's own: its form fields and, for a
    ** bulk edit form, the names of the fields to change.
    *******************************************************************************/
   private static Map<String, Object> valuesFor(QFrontendStepMetaData screen, Map<String, Object> values)
   {
      Map<String, Object> rs = new LinkedHashMap<>();
      for(QFieldMetaData field : fieldsOf(screen.getFormFields()))
      {
         if(values.containsKey(field.getName()))
         {
            rs.put(field.getName(), values.get(field.getName()));
         }
      }
      if(values.containsKey(ENABLED_FIELDS) && ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM))
      {
         rs.put(ENABLED_FIELDS, values.get(ENABLED_FIELDS));
      }
      return (rs);
   }



   /*******************************************************************************
    ** Whether a screen has anything for a person to read or fill: a text, a
    ** form field, a value to read, or a list of records.
    *******************************************************************************/
   static boolean shows(QFrontendStepMetaData screen)
   {
      return (screen != null && (!helpTexts(screen).isEmpty() || !fieldsOf(screen.getFormFields()).isEmpty() || !fieldsOf(screen.getViewFields()).isEmpty() || listsRecords(screen)));
   }



   /*******************************************************************************
    ** Whether a screen lists records.
    *******************************************************************************/
   private static boolean listsRecords(QFrontendStepMetaData screen)
   {
      return (ProcessRunnability.has(screen, QComponentType.RECORD_LIST) || !fieldsOf(screen.getRecordListFields()).isEmpty());
   }



   /*******************************************************************************
    ** Whether a run certainly stops at a screen to show the person what it
    ** shows: values to read, or a list of records, which are not known when
    ** the card is made (a review is a stop of its own, and a result ends the
    ** run).
    *******************************************************************************/
   private static boolean stopsToShow(QProcessMetaData process, QFrontendStepMetaData screen)
   {
      return (screen != null && (!fieldsOf(screen.getViewFields()).isEmpty() || listsRecords(screen)) && !ProcessRunnability.isLastStep(process, screen.getName())
         && !ProcessRunnability.has(screen, QComponentType.PROCESS_SUMMARY_RESULTS) && !ProcessRunnability.has(screen, QComponentType.VALIDATION_REVIEW_SCREEN));
   }



   /*******************************************************************************
    ** The texts a screen says (its help text components).
    *******************************************************************************/
   private static List<String> helpTexts(QFrontendStepMetaData screen)
   {
      List<String> texts = new ArrayList<>();
      for(QFrontendComponentMetaData component : screen == null || screen.getComponents() == null ? List.<QFrontendComponentMetaData>of() : screen.getComponents())
      {
         Object text = component.getType() == QComponentType.HELP_TEXT && component.getValues() != null ? component.getValues().get("text") : null;
         if(text != null && StringUtils.hasContent(String.valueOf(text)))
         {
            texts.add(String.valueOf(text));
         }
      }
      return (texts);
   }



   /*******************************************************************************
    ** Keep what the screen a run stopped at shows, as the lines of the card
    ** that will propose going on: its texts, its form fields with the values
    ** they have now, the values it lets the person read, and the first records
    ** of its list. A field the assistant may not see the values of is left
    ** out. What cannot be put on a card is noted, and such a run does not go
    ** on through the assistant.
    *******************************************************************************/
   private void show(Call call, Run run, QProcessMetaData process, QFrontendStepMetaData screen, Map<String, Object> state) throws QException
   {
      QTableMetaData            table    = process.getTableName() == null ? null : qInstance.getTable(process.getTableName());
      boolean                   bulkForm = ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM);
      List<Map<String, Object>> lines    = new ArrayList<>();
      for(String text : helpTexts(screen))
      {
         lines.add(line("says", "Says", shortText(text)));
      }
      for(QFieldMetaData field : fieldsOf(screen.getFormFields()))
      {
         if(hidden(table, screen, field.getName()) || (bulkForm && !run.values.containsKey(field.getName())))
         {
            continue;
         }
         Object value = run.values.containsKey(field.getName()) ? run.values.get(field.getName()) : (state.get(field.getName()) != null ? state.get(field.getName()) : field.getDefaultValue());
         lines.add(line(field.getName(), label(field), shownValue(call, field, value)));
      }
      for(QFieldMetaData field : fieldsOf(screen.getViewFields()))
      {
         lines.add(line(field.getName(), label(field), shownValue(call, field, state.get(field.getName()))));
      }
      run.cannotShow = null;
      if(listsRecords(screen))
      {
         String    operation = call.operation;
         Integer   status    = call.httpStatus;
         List<Map<String, Object>> rows = rows(call, run, table, screen);
         call.operation = operation;
         call.httpStatus = status;
         if(rows == null)
         {
            run.cannotShow = "a list of records";
         }
         else
         {
            lines.addAll(rows);
         }
      }
      run.shown = lines;
   }



   /*******************************************************************************
    ** The records a screen lists, as card lines: how many, and the first of
    ** them with the columns the screen shows, read as the person (GET
    ** /processes/{processName}/{processUUID}/records). A column that is a
    ** field the assistant may not see the values of is left out. Null when
    ** they cannot be shown: the operation is not offered or refused, or they
    ** are records of a table the assistant may not read.
    *******************************************************************************/
   private List<Map<String, Object>> rows(Call call, Run run, QTableMetaData processTable, QFrontendStepMetaData screen) throws QException
   {
      if(!call.context.gateway().isInvocable("GET", RECORDS_PATH))
      {
         return (null);
      }
      UiApiResult response = call.invoke(new UiApiCall("GET", RECORDS_PATH).withPathParam("processName", run.processName).withPathParam("processUUID", run.processUUID)
         .withQueryParam("skip", 0).withQueryParam("limit", MAX_SHOWN_ROWS));
      if(!response.isSuccess())
      {
         return (null);
      }
      Map<String, Object>       json    = map(response.json());
      List<Object>              records = list(json.get("records"));
      Integer                   total   = ValueUtils.getValueAsInteger(json.get("totalRecords"));
      int                       count   = total == null ? records.size() : total;
      List<Map<String, Object>> lines   = new ArrayList<>();
      lines.add(line("records", "Lists", count + (count == 1 ? " record" : " records")));
      int number = 0;
      for(Object item : records.subList(0, Math.min(records.size(), MAX_SHOWN_ROWS)))
      {
         Map<String, Object> record = map(item);
         QTableMetaData      table  = string(record.get("tableName")) == null || qInstance.getTable(string(record.get("tableName"))) == null ? processTable : qInstance.getTable(string(record.get("tableName")));
         if(table != null && !dataAccess.forTable(table.getName()).mode().allowsRead())
         {
            return (null);
         }
         List<String> cells = new ArrayList<>();
         for(QFieldMetaData column : fieldsOf(screen.getRecordListFields()))
         {
            QFieldMetaData tableField = table == null ? null : table.getFields().get(column.getName());
            if((tableField != null && exposurePolicy.getFieldExposure(table, tableField) != AiExposure.VALUES) || column.getType() == QFieldType.PASSWORD || column.getType() == QFieldType.BLOB)
            {
               continue;
            }
            Object value = map(record.get("displayValues")).get(column.getName()) != null ? map(record.get("displayValues")).get(column.getName()) : map(record.get("values")).get(column.getName());
            if(value != null && StringUtils.hasContent(String.valueOf(value)))
            {
               cells.add(label(column) + ": " + call.clean(String.valueOf(value)));
            }
         }
         number++;
         lines.add(line("record" + number, "Record " + number, cells.isEmpty() ? "(nothing the assistant may show)" : shortText(String.join("; ", cells))));
      }
      if(count > number)
      {
         lines.add(line("recordsMore", "And", (count - number) + " more, not shown here"));
      }
      return (lines);
   }



   /*******************************************************************************
    ** A value a screen shows, for a card line.
    *******************************************************************************/
   private static String shownValue(Call call, QFieldMetaData field, Object value)
   {
      if(value == null || !StringUtils.hasContent(String.valueOf(value)))
      {
         return ("(no value)");
      }
      if(field.getType() == QFieldType.PASSWORD || field.getType() == QFieldType.BLOB)
      {
         return ("(not shown)");
      }
      return (shortText(call.clean(String.valueOf(value))));
   }



   /*******************************************************************************
    ** A run that ended: the process's own summary lines (how many records it
    ** changed, how many it could not and why), and links to the records it
    ** names in tables the assistant may read. A run whose work the application
    ** handed to a background job has that job's outcome ({@link #job}).
    *******************************************************************************/
   private void ended(Call call, Run run, Map<String, Object> state, long deadline, boolean mayAct) throws QException
   {
      runs.remove(run.id);
      Long jobId = state.get("durableJobId") == null ? null : ValueUtils.getValueAsLong(state.get("durableJobId"));
      if(jobId != null)
      {
         job(call, run, jobId, deadline, mayAct);
         return;
      }
      List<Object> results = new ArrayList<>();
      for(Object item : list(state.get("processResults")))
      {
         Map<String, Object> source = map(item);
         if(source.get("message") == null && source.get("linkText") != null)
         {
            String       table = string(source.get("tableName"));
            Serializable id    = source.get("recordId") instanceof Serializable serializable ? serializable : null;
            if(table != null && id != null && qInstance.getTable(table) != null && dataAccess.forTable(table).mode().allowsRead())
            {
               call.result.getRecordRefs().add(new AiRecordRef().withTableName(table).withTableLabel(label(qInstance.getTable(table))).withId(id)
                  .withLabel(call.clean(String.valueOf(source.get("linkText")))).withHref(AiLinkBuilder.recordHref(table, id)));
            }
            source = new LinkedHashMap<>(source);
            source.put("message", (Objects.toString(source.get("linkPreText"), "") + " " + source.get("linkText") + " " + Objects.toString(source.get("linkPostText"), "")).strip());
         }
         results.add(source);
      }
      List<String>              texts = new ArrayList<>();
      List<Map<String, Object>> lines = summaryLines(call, results, texts);
      String                    summary = run.label + " finished" + (texts.isEmpty() ? "." : ": " + String.join(" ", texts));
      Map<String, Object>       out     = new LinkedHashMap<>();
      out.put("status", "FINISHED");
      out.put("process", run.processName);
      out.put("summary", lines);
      out.put("counts", counts(lines));
      call.result.withOutcome(AiToolOutcome.OK).withSummary(shortText(summary)).withPermissionCheck("uiApi:" + call.operation + ":" + call.httpStatus)
         .withModelContent(AiDataEnvelope.wrap(call.result.getToolName(), null, JsonUtils.toJson(out)));
   }



   /*******************************************************************************
    ** A summary line's message as a person reads it: with its count in front
    ** ("29 records were deleted.") when the line is one of those that count
    ** records (it has a wording for one and for many), as the application's
    ** own screen shows it.
    *******************************************************************************/
   private static String counted(Map<String, Object> line, String message)
   {
      boolean counts = line.get("count") instanceof Number
         && (line.get("pluralFutureMessage") != null || line.get("pluralPastMessage") != null || line.get("singularFutureMessage") != null || line.get("singularPastMessage") != null);
      return (counts ? line.get("count") + " " + message : message);
   }



   /*******************************************************************************
    ** How many records a run's summary lines say went well, failed and went
    ** with a warning.
    *******************************************************************************/
   private static Map<String, Object> counts(List<Map<String, Object>> lines)
   {
      int ok       = 0;
      int failed   = 0;
      int warnings = 0;
      for(Map<String, Object> line : lines)
      {
         int    count  = line.get("count") instanceof Number number ? number.intValue() : 0;
         String status = String.valueOf(line.get("status")).toUpperCase(Locale.ROOT);
         if("OK".equals(status))
         {
            ok += count;
         }
         else if("ERROR".equals(status))
         {
            failed += count;
         }
         else if("WARNING".equals(status))
         {
            warnings += count;
         }
      }
      Map<String, Object> counts = new LinkedHashMap<>();
      counts.put("ok", ok);
      counts.put("failed", failed);
      counts.put("warnings", warnings);
      return (counts);
   }



   /*******************************************************************************
    ** The outcome of a run whose work the application handed to a background
    ** job (core diverts the storing step of a large process to a durable job,
    ** created from the person's own request, so the job is theirs). The job is
    ** waited for like a working step, for as long as the confirmation waits,
    ** and what is told is what the application shows its owner: where it
    ** stands, the rows done and failed, and why rows failed.
    **
    ** Nothing is ever said of a job that was not read. A job the application
    ** will not let the person read (core asks for the jobs table's read
    ** permission), one it does not answer for, and one in a state this class
    ** does not know, is reported as exactly that: its outcome could not be
    ** read, it may be waiting to be started, and who can look. Never as
    ** running, and never as done.
    **
    ** The assistant starts no job. One the application created waiting (it
    ** does not let a job that came through the assistant start by itself:
    ** core's assistantAutoStartMaxRows) is not what the person confirmed, and
    ** left waiting it would count against the jobs the application lets the
    ** assistant have for them. It is cancelled, as the person, and the run is
    ** reported as not done: the card never says "done" for work that waits.
    **
    ** @param mayAct false for a status check, which reads: it reports a job
    **               that waits as waiting, and cancels nothing
    *******************************************************************************/
   private void job(Call call, Run run, Long jobId, long deadline, boolean mayAct) throws QException
   {
      String href = AiLinkBuilder.recordHref(DurableJobsTables.TABLE_JOB, jobId);
      call.result.getRecordRefs().add(new AiRecordRef().withTableName(DurableJobsTables.TABLE_JOB).withTableLabel("Job").withId(jobId).withLabel("Job " + jobId).withHref(href));
      Map<String, Object> job     = Map.of();
      Integer             refused = null;
      while(call.context.gateway().isInvocable("GET", JOB_PATH))
      {
         UiApiResult response = call.invoke(new UiApiCall("GET", JOB_PATH).withPathParam("jobId", String.valueOf(jobId)));
         if(!response.isSuccess())
         {
            job = Map.of();
            refused = response.status();
            break;
         }
         job = map(response.json());
         if(!JOB_WORKING.contains(String.valueOf(job.get("status"))) || System.currentTimeMillis() >= deadline || !pause())
         {
            break;
         }
      }

      Map<String, Object> out    = jobData(call, jobId, job);
      String              status = string(job.get("status")) == null ? "" : String.valueOf(job.get("status"));
      Number              done   = job.get("rowsDone") instanceof Number number ? number : null;
      Number              failed = job.get("rowsFailed") instanceof Number number ? number : null;
      String              rows   = done == null ? "" : ": " + done + (done.intValue() == 1 ? " row" : " rows") + " done" + (failed == null || failed.intValue() == 0 ? "" : ", " + failed + " failed");
      List<String>        why    = new ArrayList<>();
      summaryLines(call, job.get("summary"), new ArrayList<>()).forEach(line ->
      {
         if("ERROR".equals(String.valueOf(line.get("status")).toUpperCase(Locale.ROOT)))
         {
            why.add(String.valueOf(line.get("message")));
         }
      });
      String        reasons = why.isEmpty() ? "" : " " + String.join(" ", why);
      AiToolOutcome outcome = AiToolOutcome.OK;
      String        summary;
      switch(status)
      {
         case "COMPLETED" -> summary = run.label + " finished as background job " + jobId + rows + ".";
         case "COMPLETED_WITH_ERRORS" -> summary = run.label + " finished as background job " + jobId + " with errors" + rows + "." + reasons;
         case "FAILED", "CANCELLED" ->
         {
            outcome = AiToolOutcome.ERROR;
            summary = run.label + ("FAILED".equals(status) ? " failed" : " was cancelled") + " as background job " + jobId + rows + "." + reasons;
         }
         case "AWAITING_CONFIRMATION" ->
         {
            /////////////////////////////////////////////////////////////////
            // a job that waits for a second action is not what the person //
            // confirmed, and one left waiting counts against the jobs the //
            // application lets the assistant have for them: it is         //
            // cancelled (the one job control core allows this channel,    //
            // and only its owner), and the run is reported as not done.   //
            // A status check cancels nothing: it says the job waits       //
            /////////////////////////////////////////////////////////////////
            boolean cancelled = false;
            if(mayAct && call.context.gateway().isInvocable("POST", JOB_CANCEL_PATH))
            {
               cancelled = call.invoke(new UiApiCall("POST", JOB_CANCEL_PATH).withPathParam("jobId", String.valueOf(jobId))).isSuccess();
            }
            outcome = AiToolOutcome.ERROR;
            out.put("status", cancelled ? "CANCELLED" : "AWAITING_CONFIRMATION");
            out.put("next", "Nothing changed. Tell the user plainly that it did not run and why; do not propose it again, it would end the same way.");
            summary = run.label + " did not run: this application hands a run of this size to a background job and does not let a job that came through the assistant start by itself. "
               + (cancelled ? "The job (" + jobId + ") was cancelled and nothing changed."
               : "The job (" + jobId + ") waits on its job record, where its owner can start or cancel it; nothing has changed.")
               + " An administrator can allow such jobs to start, or you can run " + run.label + " in the application.";
         }
         case "QUEUED", "PLANNING", "RUNNING", "PAUSING", "PAUSED", "CANCELLING", "NEEDS_REVIEW" ->
         {
            out.put("next", "The job has not ended. Call get_run_status with jobId to see how it ends; tell the user it was started as a background job of theirs and has not finished, "
               + "and never say it finished.");
            summary = run.label + " was started as background job " + jobId + " and has not finished (" + status.toLowerCase(Locale.ROOT).replace('_', ' ') + rows.replace(": ", ", ") + ").";
         }
         default ->
         {
            /////////////////////////////////////////////////////////////////
            // the job was not read, or is in a state this class does not  //
            // know: nothing is said of it but that                        //
            /////////////////////////////////////////////////////////////////
            outcome = AiToolOutcome.ERROR;
            out.put("status", "UNKNOWN");
            out.put("next", "The outcome is not known. Tell the user plainly that the work was handed to a background job whose state the assistant could not read, that it may be waiting to be "
               + "started, and that nothing can be said of whether anything changed. Never say it is running, and never say it finished.");
            summary = run.label + " was handed to background job " + jobId + ", and its outcome could not be read"
               + (refused == null ? "" : " (HTTP " + refused + (refused == 401 || refused == 403 ? ": you may not read jobs here" : "") + ")")
               + ". It may be waiting to be started, running or ended; the assistant did not start or cancel it. Ask an administrator to look at job " + jobId
               + ", or check the records it was to change.";
         }
      }
      out.put("process", run.processName);
      out.put("jobHref", href);
      out.put("ended", JOB_ENDED.contains(status));
      call.result.withOutcome(outcome).withSummary(shortText(summary)).withPermissionCheck("uiApi:" + call.operation + ":" + call.httpStatus)
         .withModelContent(AiDataEnvelope.wrap(call.result.getToolName(), null, JsonUtils.toJson(out)));
   }



   /*******************************************************************************
    ** Keep a run that has not ended, where it stands now.
    *******************************************************************************/
   private void keep(Run run, State state, String step)
   {
      run.state = state;
      run.step = step;
      run.version++;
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
            out.put("next", "The run was started and has not finished: it is still working on the server. Call get_run_status with this run to see how it ends; "
               + "tell the user it was started and is not finished, and never say it is done.");
            summary = run.label + " was started and has not finished (run " + run.id + "). How it ends is not on this card: ask for its status.";
         }
         case REVIEW ->
         {
            out.put("status", "STOPPED_FOR_REVIEW");
            out.put("step", where);
            out.put("review", run.review);
            out.put("canValidateFully", run.canValidateFully);
            if(StringUtils.hasContent(run.differs))
            {
               out.put("whyItCameBack", run.differs);
            }
            out.put("next", "Nothing is stored yet. Tell the user what the review says" + (StringUtils.hasContent(run.differs) ? " and why it came back to them" : "")
               + ". When they want to go on, call run_process with this run" + (run.canValidateFully ? " (validateFully true to validate every record first)" : "") + ": they confirm it on a new card.");
            summary = run.label + " stopped for your review at \"" + where + "\" (run " + run.id + "); nothing is stored yet" + (StringUtils.hasContent(run.differs) ? ". " + run.differs : "")
               + (StringUtils.hasContent(run.review) ? (StringUtils.hasContent(run.differs) ? " " : ": ") + run.review : ".");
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
            out.put("shows", shownLines(run));
            out.put("next", "Ask the user for these values; never invent one. Then call run_process with this run and the values: they confirm it on a new card.");
            summary = run.label + " stopped at \"" + where + "\" (run " + run.id + "): it needs " + String.join(", ", fields.stream().map(field -> String.valueOf(field.get("label"))).toList()) + ".";
         }
         default ->
         {
            out.put("status", "WAITING");
            out.put("step", where);
            if(run.cannotShow != null)
            {
               out.put("next", "This step shows " + run.cannotShow + ", which the assistant cannot show on a card, so the run does not go on through the assistant. It was left at this step: "
                  + "tell the user, and never say it finished.");
               summary = run.label + " stopped at \"" + where + "\" (run " + run.id + "): the step shows " + run.cannotShow + ", which the assistant cannot present.";
            }
            else
            {
               QTableMetaData            table  = process == null || process.getTableName() == null ? null : qInstance.getTable(process.getTableName());
               List<Map<String, Object>> fields = new ArrayList<>();
               for(QFieldMetaData field : screen == null ? List.<QFieldMetaData>of() : fieldsOf(screen.getFormFields()))
               {
                  if(!hidden(table, screen, field.getName()) && !ProcessControlNames.isReserved(process, field.getName()))
                  {
                     fields.add(Map.of("name", field.getName(), "label", label(field), "type", String.valueOf(field.getType())));
                  }
               }
               out.put("shows", shownLines(run));
               out.put("inputs", fields);
               if(StringUtils.hasContent(run.differs))
               {
                  out.put("whyItCameBack", run.differs);
               }
               out.put("next", "The run waits at a step. Tell the user what the step shows. To go on, call run_process with this run (and values for its inputs, when the user wants to change one): "
                  + "the user confirms it on a new card that shows the step.");
               summary = run.label + " waits at \"" + where + "\" (run " + run.id + ").";
            }
         }
      }
      call.result.withOutcome(AiToolOutcome.OK).withSummary(shortText(summary)).withPermissionCheck("uiApi:" + call.operation + ":" + call.httpStatus)
         .withModelContent(AiDataEnvelope.wrap(call.result.getToolName(), null, JsonUtils.toJson(out)));
   }



   /*******************************************************************************
    ** What the screen a run stopped at shows, for a result: label and value.
    *******************************************************************************/
   private static List<Map<String, Object>> shownLines(Run run)
   {
      List<Map<String, Object>> lines = new ArrayList<>();
      for(Map<String, Object> shown : run.shown)
      {
         Map<String, Object> line = new LinkedHashMap<>();
         line.put("label", shown.get("label"));
         line.put("value", shown.get("value"));
         lines.add(line);
      }
      return (lines);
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
            parts.add(counted(map(item), String.valueOf(map(item).get("message"))));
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
    **
    ** @param kept the fields a screen declares that cannot be set through the
    **             assistant, name to label
    *******************************************************************************/
   private static Map<String, Object> checked(Map<String, Object> given, Map<String, Map<String, Object>> fields, Map<String, String> kept, List<String> problems)
   {
      Map<String, Object> values = new LinkedHashMap<>();
      for(Map.Entry<String, Object> entry : given.entrySet())
      {
         Map<String, Object> field = fields.get(entry.getKey());
         if(field == null && kept.containsKey(entry.getKey()))
         {
            problems.add("\"" + kept.get(entry.getKey()) + "\" (" + entry.getKey() + ") cannot be set through the assistant; the user can set it in the application.");
            continue;
         }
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
    ** cannot be written through it either, and is left out as unknown. A field
    ** whose name the process keeps for its own working
    ** ({@link ProcessControlNames}) is not an input: see {@link #withheld}.
    *******************************************************************************/
   private List<Map<String, Object>> usable(QProcessMetaData process, QTableMetaData table, QFrontendStepMetaData screen, List<Object> formFields)
   {
      return (formFields(process, table, screen, formFields, false));
   }



   /*******************************************************************************
    ** The form fields of a screen that cannot be set through the assistant
    ** because of their name. The person is told of them, by label; the process
    ** stays runnable for its other fields.
    *******************************************************************************/
   private List<Map<String, Object>> withheld(QProcessMetaData process, QTableMetaData table, QFrontendStepMetaData screen, List<Object> formFields)
   {
      return (formFields(process, table, screen, formFields, true));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private List<Map<String, Object>> formFields(QProcessMetaData process, QTableMetaData table, QFrontendStepMetaData screen, List<Object> formFields, boolean reserved)
   {
      Set<String>               names = ProcessControlNames.of(process);
      List<Map<String, Object>> rs    = new ArrayList<>();
      for(Object item : formFields)
      {
         Map<String, Object> field = map(item);
         String              name  = string(field.get("name"));
         if(name == null || hidden(table, screen, name))
         {
            continue;
         }
         if(names.contains(name) == reserved)
         {
            rs.add(field);
         }
      }
      return (rs);
   }



   /*******************************************************************************
    ** Whether a field of a screen is one the assistant may not see the values
    ** of: a bulk edit form's fields are its table's.
    *******************************************************************************/
   private boolean hidden(QTableMetaData table, QFrontendStepMetaData screen, String name)
   {
      if(table == null || !ProcessRunnability.has(screen, QComponentType.BULK_EDIT_FORM))
      {
         return (false);
      }
      QFieldMetaData tableField = table.getFields().get(name);
      return (tableField == null || exposurePolicy.getFieldExposure(table, tableField) != AiExposure.VALUES);
   }



   /*******************************************************************************
    ** A confirmed run sets only what a card could propose: a stored value
    ** whose name the process keeps for itself stops the run before it starts.
    *******************************************************************************/
   private static void guard(QProcessMetaData process, Map<String, Object> values) throws AiToolException
   {
      Set<String> names = ProcessControlNames.of(process);
      for(String name : values.keySet())
      {
         if(names.contains(name))
         {
            throw (AiToolException.invalidInput("Nothing ran: \"" + shortText(name) + "\" cannot be set through the assistant."));
         }
      }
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
    ** The records a proposed run is over, read as the person; null when the
    ** process takes none, or when the application refused (the refusal is then
    ** on the result). They are frozen here, once: the run is over the records
    ** found now, by primary key and as they are now (one digest over all of
    ** them), and a filter that finds more than MAX_RECORD_IDS is refused, for
    ** the person to narrow.
    **
    ** @param changed for a bulk edit, the fields the run changes: the sample
    **                kept of the records as they were holds these; null keeps
    **                every value the assistant may show
    *******************************************************************************/
   private Selection selection(Call call, QProcessMetaData process, QTableMetaData table, String label, Map<String, Object> in, Set<String> changed) throws QException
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
      if(!hasIds && count > MAX_RECORD_IDS)
      {
         throw (AiToolException.invalidInput("Nothing was proposed: the filter finds " + count + " " + label(table) + " records, and a run through the assistant is over at most " + MAX_RECORD_IDS
            + " records chosen by a filter. Ask the user to narrow the filter, or to run " + label + " in the application."));
      }

      ///////////////////////////////////////////////////////////////////////
      // the records themselves, read as the person: which they are, what  //
      // they are called, and what they are now                            //
      ///////////////////////////////////////////////////////////////////////
      List<Map<String, Object>> found = read(call, table, filter);
      if(found == null)
      {
         return (null);
      }
      Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
      for(Map<String, Object> record : found)
      {
         byId.put(String.valueOf(map(record.get("values")).get(table.getPrimaryKeyField())).strip(), record);
      }
      if(byId.size() != count || (hasIds && !byId.keySet().equals(new HashSet<>(named))))
      {
         throw (AiToolException.invalidInput("Nothing was proposed: the records changed while they were read (" + count + " counted, " + byId.size() + " found). Propose the run again."));
      }
      ///////////////////////////////////////////////////////////////////////
      // in the order the application returned them, also when they were   //
      // named: which few of a set a card names first is not the model's   //
      // to choose                                                         //
      ///////////////////////////////////////////////////////////////////////
      List<String> order = new ArrayList<>(byId.keySet());

      List<String>              labels  = new ArrayList<>();
      List<Map<String, Object>> sample  = new ArrayList<>();
      boolean                   unnamed = true;
      for(String id : order)
      {
         Map<String, Object> record = byId.get(id);
         String              name   = records == null ? id : records.shownLabel(call.context, record, id, call.redactions);
         unnamed &= id.equals(name);
         labels.add(name);
         if(sample.size() < MAX_BEFORE_SAMPLE && records != null)
         {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("id", id);
            one.put("label", name);
            one.put("values", records.shownValues(call.context, table, record, changed, call.redactions));
            sample.add(one);
         }
      }
      Map<String, Object> before = new LinkedHashMap<>();
      before.put("count", count);
      before.put("sampleCap", MAX_BEFORE_SAMPLE);
      before.put("sample", sample);

      ///////////////////////////////////////////////////////////////////////
      // in words: a few of them by name (by primary key only when that is //
      // all a record is called), and how they were chosen                  //
      ///////////////////////////////////////////////////////////////////////
      String few   = String.join(", ", labels.subList(0, Math.min(MAX_NAMED, labels.size()))) + (labels.size() > MAX_NAMED ? " and " + (labels.size() - MAX_NAMED) + " more" : "");
      String words = (unnamed ? (labels.size() == 1 ? "id " : "ids ") : "") + few + (hasIds ? "" : " (" + words(table, filter) + ")");
      return (new Selection(table.getName(), order, labels, count, words, setVersion(table.getName(), versions(table, found)), before));
   }



   /*******************************************************************************
    ** Whether the person may make a kind of change to records of a table, as
    ** the application tells their own screens (GET /metaData/table/{tableName},
    ** asked as them). When they may not, the result is the refusal: nothing is
    ** proposed, and there is no card. An application that cannot be asked
    ** refuses nothing here; it decides when the run is confirmed.
    *******************************************************************************/
   private boolean mayChange(Call call, QTableMetaData table, TablePermissions.Change change) throws QException
   {
      if(!call.context.gateway().isInvocable("GET", TablePermissions.PATH))
      {
         return (true);
      }
      UiApiResult response = call.invoke(new UiApiCall("GET", TablePermissions.PATH).withPathParam("tableName", table.getName()));
      if(call.refused(response))
      {
         return (false);
      }
      if(TablePermissions.certainlyRefused(map(response.json()), change))
      {
         deny(call.result, TablePermissions.CHECK + change.flag(), TablePermissions.refusal(label(table), change));
         return (false);
      }
      return (true);
   }



   /*******************************************************************************
    ** POST /table/{tableName}/query as the person: the records a filter finds
    ** for them now (at most MAX_RECORD_IDS + 1); null when the application
    ** refused (the refusal is then on the result).
    *******************************************************************************/
   private List<Map<String, Object>> read(Call call, QTableMetaData table, QQueryFilter filter) throws QException
   {
      if(!call.context.gateway().isInvocable("POST", QUERY_PATH))
      {
         throw (AiToolException.invalidInput("Nothing ran and nothing was proposed: this application does not let the assistant read the records a run is over (POST " + QUERY_PATH + ")."));
      }
      UiApiResult response = call.invoke(new UiApiCall("POST", QUERY_PATH).withPathParam("tableName", table.getName())
         .withJsonBody("{\"filter\":" + JsonUtils.toJson(filter.clone().withLimit(MAX_RECORD_IDS + 1)) + "}"));
      if(call.refused(response))
      {
         return (null);
      }
      List<Map<String, Object>> found = new ArrayList<>();
      for(Object item : list(map(response.json()).get("records")))
      {
         String id = string(map(map(item).get("values")).get(table.getPrimaryKeyField()));
         if(id == null || id.contains(","))
         {
            throw (new QException("The records could not be read."));
         }
         found.add(map(item));
      }
      return (found);
   }



   /*******************************************************************************
    ** The version of each record read, by primary key (sorted): a digest of
    ** the record as the person can read it, as a change to one record keeps.
    *******************************************************************************/
   private static Map<String, String> versions(QTableMetaData table, List<Map<String, Object>> found) throws QException
   {
      Map<String, String> versions = new TreeMap<>();
      for(Map<String, Object> record : found)
      {
         String id = String.valueOf(map(record.get("values")).get(table.getPrimaryKeyField())).strip();
         versions.put(id, UiApiToolbox.recordVersion(table.getName(), id, record));
      }
      return (versions);
   }



   /*******************************************************************************
    ** One digest over a set of records as they were read: which records they
    ** are and what each of them is. It says whether a set is still what it
    ** was, and nothing else.
    *******************************************************************************/
   static String setVersion(String tableName, Map<String, String> versions) throws QException
   {
      try
      {
         StringBuilder canonical = new StringBuilder(tableName).append('\n');
         versions.forEach((id, version) -> canonical.append(id).append('=').append(version).append('\n'));
         return (HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8))));
      }
      catch(NoSuchAlgorithmException e)
      {
         throw (new QException("The version of the records could not be worked out.", e));
      }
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
    ** How a confirmed process runs, for the model.
    *******************************************************************************/
   private static String runsAs(Map<String, Object> described)
   {
      return ("when the user confirms, to its end on that one confirmation" + (Boolean.TRUE.equals(described.get("durableJobEligible"))
         ? " (the application may hand a large run to a background job of the user's)" : ""));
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
    ** A field's label.
    *******************************************************************************/
   private static String label(QFieldMetaData field)
   {
      return (field.getLabel() == null ? field.getName() : field.getLabel());
   }



   /*******************************************************************************
    ** A list of fields, never null.
    *******************************************************************************/
   private static List<QFieldMetaData> fieldsOf(List<QFieldMetaData> fields)
   {
      return (fields == null ? List.of() : fields);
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
    ** What a screen says, as the first card shows it: all of it, on one line,
    ** up to MAX_CARD_TEXT characters. A screen that says more than that is not
    ** passed for the person ({@link #screenDiffers}): its card showed only the
    ** start of it.
    *******************************************************************************/
   private static String cardText(String text)
   {
      String line = text == null ? "" : text.replaceAll("\\s+", " ").strip();
      return (line.length() <= MAX_CARD_TEXT ? line : line.substring(0, MAX_CARD_TEXT - 3) + "...");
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
