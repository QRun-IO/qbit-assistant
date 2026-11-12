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

package com.kingsrook.qbits.assistant.engine;


import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.AssistantSecurity;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ConfirmedToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallScope;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;
import com.kingsrook.qbits.assistant.tools.registry.ToolRegistry;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.actions.ai.output.AiRedactor;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.logging.QLogger;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;
import com.kingsrook.qqq.backend.core.utils.StringUtils;
import static com.kingsrook.qqq.backend.core.logging.LogUtils.logPair;


/*******************************************************************************
 ** "Run one tool call for this person, and log it", for every caller: the
 ** chat's turn engine and the confirm route today, a caller with no chat turn
 ** around it later. The service trusts no caller for a check it can make
 ** itself.
 **
 ** What the service enforces on every call, in this order, before the tool is
 ** reached (so a refusal happens before any data action):
 ** 1. the request is whole: a session, a context made for that same session,
 **    and a policy. A request without a policy is refused, never run
 **    unnarrowed.
 ** 2. assistant access: the assistant is enabled and the session's person
 **    holds assistant.hasAccess.
 ** 3. the kill switch, read fresh; a policy that cannot be read counts as on.
 ** 4. the hard budget (the policy's hard limits, and a budget that has stopped
 **    the person), when the first call of a scope arrives. It only reads: no
 **    budget event, no alert, nothing charged.
 ** 5. the offer: the tool is one this person is offered now under the
 **    request's policy (not switched off by the policy and, for a write or a
 **    bulk-load tool, with the writable table or the profiles it needs). A
 **    name the registry does not have is refused the same way.
 ** Then the registry's tool runs with the person's own session and applies its
 ** own checks (the policy's tool switch again, data access, field exposure,
 ** confirmation, what the person may do in the UI API).
 **
 ** A confirmed write ({@link #executeConfirmed}) goes through 1 to 3 and the
 ** policy's switch for its tool. It spends no model budget, so the hard budget
 ** does not stop it.
 **
 ** {@link #executeAndLog} is the one call a caller without a turn makes: it
 ** runs the call and writes its assistant_tool_call row, redacting the input
 ** itself, for a refused call as for one that ran. The turn engine runs its
 ** calls in parallel under its own time limit and writes the rows in call
 ** order afterwards, so it uses the two halves of that same path,
 ** {@link #execute} and {@link #log}; no other class may
 ** (ToolCallArchitectureTest).
 **
 ** What a caller still has to supply, because only it knows its own requests:
 ** - rate limiting (the chat: RateLimiter, turns per minute and concurrent
 **   turns per person);
 ** - how many calls one request may make, how many at once and how long one
 **   may take (the chat: maxToolCallsPerTurn, maxParallelToolCalls,
 **   toolCallTimeoutSeconds and the turn's deadline), and the row of a call it
 **   stopped itself ({@link #log} with the result it gave instead);
 ** - classification: keeping the scope's data classification up to date from
 **   every result and persisting it (the chat: TurnClassification.observe and
 **   persist), and a truthful {@link ToolCallScope#hipaaRoute()};
 ** - the scope itself: one per request, never shared by two people, with the
 **   client channel its calls are logged under;
 ** - the session: the signed-in person's own, from the route's session setup,
 **   never one the caller made. Request credentials the context forwards to
 **   the UI API must be that same person's: the service compares the context's
 **   session id with the session, but it cannot check forwarded credentials;
 ** - the policy's tool settings in force for the request (the service refuses
 **   a missing policy, but does not compare the one it is given with the
 **   administrator's row).
 **
 ** A call never runs as the assistant: the session is always the request's.
 ** The log row is written through the store, as the same person.
 *******************************************************************************/
public class ToolCallService
{
   private static final QLogger LOG = QLogger.getLogger(ToolCallService.class);

   ///////////////////////////////////////////////////////////////////////////
   // the permission-check labels of the service's own refusals               //
   ///////////////////////////////////////////////////////////////////////////
   public static final String CHECK_REQUEST     = "assistant:request";
   public static final String CHECK_ACCESS      = "assistant:access";
   public static final String CHECK_KILL_SWITCH = "assistant:killSwitch";
   public static final String CHECK_BUDGET      = "assistant:budget";
   public static final String CHECK_TOOL_SWITCH = "policy:tool";

   private static final AiRedactor INPUT_REDACTOR = new AiRedactor(List.of());

   private final AssistantRuntime runtime;
   private final ToolRegistry     registry;
   private final AssistantStore   store;



   /*******************************************************************************
    ** The runtime is still being constructed here: its collaborators are asked
    ** for when a call arrives.
    *******************************************************************************/
   public ToolCallService(AssistantRuntime runtime, ToolRegistry registry, AssistantStore store)
   {
      this.runtime = runtime;
      this.registry = registry;
      this.store = store;
   }



   /*******************************************************************************
    ** What the service remembers for one scope: the offer its calls are checked
    ** against, and that the hard budget let the scope's first call through. It
    ** belongs to one session and one policy; a request with another is checked
    ** afresh.
    *******************************************************************************/
   private static final class Admission
   {
      private QSession                 session;
      private PolicyService.ToolPolicy policy;
      private ToolOffer                offer;
      private boolean                  withinBudget;



      /*******************************************************************************
       ** Bind a new admission to the request's person and policy.
       *******************************************************************************/
      private Admission bind(ToolCallRequest request)
      {
         session = request.session();
         policy = request.context().policy();
         offer = new ToolOffer(policy, session, request.context().turnId());
         return (this);
      }
   }



   /*******************************************************************************
    ** The person's session as the thread's QQQ context for as long as the
    ** service works; what was there before is put back.
    *******************************************************************************/
   private final class PersonsContext implements AutoCloseable
   {
      private final boolean   entered;
      private final QInstance priorInstance;
      private final QSession  priorSession;



      /*******************************************************************************
       **
       *******************************************************************************/
      private PersonsContext(QSession session)
      {
         priorInstance = QContext.getQInstance();
         priorSession = QContext.getQSession();
         entered = priorInstance == null || priorSession != session;
         if(entered)
         {
            QContext.init(runtime.getQInstance(), session);
         }
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void close()
      {
         if(!entered)
         {
            return;
         }
         if(priorInstance != null && priorSession != null)
         {
            QContext.init(priorInstance, priorSession);
         }
         else
         {
            QContext.clear();
         }
      }
   }



   /*******************************************************************************
    ** Run one call as the request's person, after every check of the service.
    ** A refusal is a result, and nothing ran. The turn engine logs the outcome
    ** with {@link #log}; every other caller uses {@link #executeAndLog}.
    *******************************************************************************/
   public ToolCallOutcome execute(ToolCallRequest request)
   {
      AiToolResult incomplete = incomplete(request);
      if(incomplete != null)
      {
         return (ToolCallOutcome.of(incomplete));
      }
      try(PersonsContext ignored = new PersonsContext(request.session()))
      {
         AiToolResult refused = refusal(request);
         return (refused != null ? ToolCallOutcome.of(refused) : registry.find(request.toolName()).execute(request));
      }
   }



   /*******************************************************************************
    ** Run one call and write its tool-call log row: the whole of a tool call
    ** for a caller with no turn. A refused call is logged like one that ran,
    ** and a tool that throws gives a fixed ERROR result and its row. When the
    ** row cannot be written the caller gets the exception, not the result: a
    ** result is never handed out unlogged. Only a call that names no person at
    ** all (which was refused) has no row.
    *******************************************************************************/
   public ToolCallOutcome executeAndLog(ToolCallRequest request) throws QException
   {
      ToolCallOutcome outcome;
      try
      {
         outcome = execute(request);
      }
      catch(RuntimeException e)
      {
         LOG.warn("Assistant tool call threw", logPair("tool", request.toolName()), logPair("errorClass", e.getClass().getSimpleName()));
         outcome = ToolCallOutcome.of(result(request).withOutcome(AiToolOutcome.ERROR).withSummary("Failed")
            .withModelContent("The tool failed unexpectedly. Answer with what you have, or try another way."));
      }

      if(request == null || AssistantSecurity.userId(request.session()) == null)
      {
         LOG.warn("An assistant tool call that names no signed-in person was refused; it has no log row", logPair("tool", request == null ? null : request.toolName()));
         return (outcome);
      }
      log(request, outcome);
      return (outcome);
   }



   /*******************************************************************************
    ** Why a request cannot be checked at all, or null when it is whole: it
    ** names a person (a session), carries a context made for that same session,
    ** and a policy.
    *******************************************************************************/
   private static AiToolResult incomplete(ToolCallRequest request)
   {
      if(request == null || request.session() == null || request.context() == null)
      {
         return (denied(result(request), CHECK_REQUEST, "The tool call has no signed-in person."));
      }
      if(!Objects.equals(request.session().getUuid(), request.context().sessionUUID()))
      {
         return (denied(result(request), CHECK_REQUEST, "The tool call's session and its context are not the same person's."));
      }
      if(request.context().policy() == null)
      {
         return (denied(result(request), CHECK_REQUEST, "The tool call has no policy."));
      }
      return (null);
   }



   /*******************************************************************************
    ** The refusal of a whole request, or null when its tool may run: assistant
    ** access, the kill switch, the hard budget, then the offer.
    *******************************************************************************/
   private AiToolResult refusal(ToolCallRequest request)
   {
      AiToolResult result = result(request);
      AiToolResult closed = accessOrKillSwitch(request.session(), result);
      if(closed != null)
      {
         return (closed);
      }

      Admission admission = admission(request);
      synchronized(admission)
      {
         if(!admission.withinBudget)
         {
            String reason = hardBudget(request.session());
            if(reason != null)
            {
               return (denied(result, CHECK_BUDGET, reason));
            }
            admission.withinBudget = true;
         }

         AssistantTool tool = registry.find(request.toolName());
         if(tool == null || tool.definition(admission.offer) == null)
         {
            return (notOffered(request.toolCallId(), request.toolName()));
         }
      }
      return (null);
   }



   /*******************************************************************************
    ** Assistant access first (a person without it is told so even while the
    ** kill switch is on), then the kill switch, read fresh (a policy that
    ** cannot be read counts as on); null when both let the call through.
    *******************************************************************************/
   private AiToolResult accessOrKillSwitch(QSession session, AiToolResult result)
   {
      if(!runtime.getConfig().isEffectivelyEnabled())
      {
         return (denied(result, CHECK_ACCESS, "The assistant is not enabled."));
      }
      if(AssistantSecurity.userId(session) == null || !session.hasPermission(AssistantQBitConfig.ACCESS_PERMISSION))
      {
         return (denied(result, CHECK_ACCESS, "You do not have access to the assistant."));
      }
      if(runtime.getPolicyService().isKillSwitchOn())
      {
         return (denied(result, CHECK_KILL_SWITCH, "The assistant has been turned off by an administrator."));
      }
      return (null);
   }



   /*******************************************************************************
    ** What the person is told when a hard budget stops them, or null. It only
    ** reads. A budget that cannot be read stops the call.
    *******************************************************************************/
   private String hardBudget(QSession session)
   {
      try
      {
         String                        userId     = AssistantSecurity.userId(session);
         PolicyService.EffectivePolicy policy     = runtime.getPolicyService().current(false);
         PolicyService.BudgetStatus    configured = runtime.getPolicyService().checkConfiguredBudget(policy, userId, 0, 0);
         if(configured.hardExceeded())
         {
            return (configured.message());
         }
         return (runtime.getBudgetService().stoppedReason(userId, runtime.getProviderService().resolve(policy.mainModel())));
      }
      catch(QException | RuntimeException e)
      {
         LOG.warn("Could not read the assistant budgets; refusing the tool call (fail closed)", logPair("errorClass", e.getClass().getSimpleName()));
         return ("The assistant's budgets could not be read. Try again in a moment.");
      }
   }



   /*******************************************************************************
    ** The scope's admission when it was made for this request's session and
    ** policy; one of the request's own otherwise (also for a call without a
    ** scope), so one person's offer never answers for another.
    *******************************************************************************/
   private static Admission admission(ToolCallRequest request)
   {
      if(request.scope() == null)
      {
         return (new Admission().bind(request));
      }
      Admission admission = request.scope().state(Admission.class, Admission::new);
      synchronized(admission)
      {
         if(admission.offer == null)
         {
            return (admission.bind(request));
         }
         boolean same = admission.session == request.session() && admission.policy.equals(request.context().policy());
         return (same ? admission : new Admission().bind(request));
      }
   }



   /*******************************************************************************
    ** The refusal of a call to a tool the person is not offered (a name the
    ** model made up, or a tool the policy or the host switched off).
    *******************************************************************************/
   private static AiToolResult notOffered(String toolCallId, String toolName)
   {
      return (new AiToolResult().withToolCallId(toolCallId).withToolName(toolName).withOutcome(AiToolOutcome.INVALID_INPUT)
         .withSummary("Unknown tool").withModelContent("Unknown tool \"" + toolName + "\". Use only the tools provided."));
   }



   /*******************************************************************************
    ** An empty result for the request's call.
    *******************************************************************************/
   private static AiToolResult result(ToolCallRequest request)
   {
      return (new AiToolResult().withToolCallId(request == null ? null : request.toolCallId()).withToolName(request == null ? null : request.toolName()));
   }



   /*******************************************************************************
    ** A refusal by one of the service's own checks.
    *******************************************************************************/
   private static AiToolResult denied(AiToolResult result, String check, String message)
   {
      return (result.withOutcome(AiToolOutcome.DENIED).withPermissionCheck(check).withSummary("Not allowed").withModelContent(message));
   }



   /*******************************************************************************
    ** Why a write the person confirmed may not run now, or null when it may:
    ** the confirming session and its context are the same person's and carry a
    ** policy, that person has assistant access, the kill switch is off, and the
    ** policy (the confirming request's and the administrator's current one)
    ** allows the tool. The confirm route asks before it claims the pending
    ** action, so a refused confirmation leaves the action pending;
    ** {@link #executeConfirmed} asks again itself.
    *******************************************************************************/
   public AiToolResult confirmationRefusal(QSession session, UiApiToolbox.Context context, String toolCallId, String toolName)
   {
      AiToolResult result = new AiToolResult().withToolCallId(toolCallId).withToolName(toolName);
      if(session == null || context == null)
      {
         return (denied(result, CHECK_REQUEST, "The confirmation has no signed-in person."));
      }
      if(!Objects.equals(session.getUuid(), context.sessionUUID()))
      {
         return (denied(result, CHECK_REQUEST, "The confirmation's session and its context are not the same person's."));
      }
      if(context.policy() == null)
      {
         return (denied(result, CHECK_REQUEST, "The confirmation has no policy."));
      }
      try(PersonsContext ignored = new PersonsContext(session))
      {
         AiToolResult closed = accessOrKillSwitch(session, result);
         if(closed != null)
         {
            return (closed);
         }
         if(!context.policy().allows(toolName) || !runtime.getPolicyService().current(false).tools().allows(toolName))
         {
            return (denied(result, CHECK_TOOL_SWITCH, "The administrator has not allowed the " + toolName + " tool."));
         }
      }
      catch(QException e)
      {
         LOG.warn("Could not read the assistant policy; refusing the confirmation (fail closed)", logPair("errorClass", e.getClass().getSimpleName()));
         return (denied(result, CHECK_KILL_SWITCH, "The assistant's policy could not be read. Try again in a moment."));
      }
      return (null);
   }



   /*******************************************************************************
    ** Run a write the person confirmed, with the confirming request's session,
    ** after {@link #confirmationRefusal}'s checks. A confirmation named for
    ** another person than its session's is refused; so is a name that proposes
    ** no write.
    *******************************************************************************/
   public UiApiToolbox.Outcome executeConfirmed(ConfirmedToolCall call)
   {
      AiToolResult refused = confirmationRefusal(call.session(), call.context(), call.toolCallId(), call.toolName());
      if(refused == null && !Objects.equals(call.userId(), AssistantSecurity.userId(call.session())))
      {
         refused = denied(new AiToolResult().withToolCallId(call.toolCallId()).withToolName(call.toolName()), CHECK_REQUEST, "The confirmation's session and its user are not the same person.");
      }
      if(refused != null)
      {
         return (UiApiToolbox.Outcome.of(refused.withTableName(call.tableName()), null, null, null));
      }

      AssistantTool tool = registry.find(call.toolName());
      if(tool == null)
      {
         return (UiApiToolbox.notAWriteTool(call.toolCallId(), call.toolName(), call.tableName()));
      }
      return (tool.executeConfirmed(call));
   }



   /*******************************************************************************
    ** The tool-call log row of a call: of {@link #execute}'s outcome, or of the
    ** result a caller gave instead of running or finishing the call (its own
    ** time limit, a stop). The service takes the person, the turn, the
    ** conversation and the channel from the request and its scope, and redacts
    ** the input itself; the caller passes nothing it has prepared.
    *******************************************************************************/
   public void log(ToolCallRequest request, ToolCallOutcome outcome) throws QException
   {
      AssistantTool        tool      = registry.find(request.toolName());
      AiToolResult         result    = outcome.result();
      UiApiToolbox.Outcome extras    = outcome.extras();
      ToolCallScope        scope     = request.scope();
      Map<String, Object>  input     = tool == null ? request.input() : tool.inputForLog(request.input(), result);
      String               inputJson = INPUT_REDACTOR.redact(JsonUtils.toJson(input), new HashSet<>());
      try(PersonsContext ignored = new PersonsContext(request.session()))
      {
         store.insert(new AssistantToolCall()
            .withTurnId(scope == null ? null : scope.turnId())
            .withConversationId(scope == null ? null : scope.conversationId())
            .withUserId(AssistantSecurity.userId(request.session()))
            .withToolCallId(request.toolCallId())
            .withToolName(request.toolName())
            .withClientChannel(scope == null ? "assistant" : scope.clientChannel())
            .withInputJson(tool == null ? inputJson : tool.forLog(inputJson))
            .withOutcome(outcomeName(result))
            .withPermissionCheck(result.getPermissionCheck())
            .withTableName(result.getTableName())
            .withProcessName(result.getProcessName())
            .withWidgetName(result.getWidgetName())
            .withRowCount(result.getRowCount())
            .withDurationMs(result.getDurationMs())
            .withResultSummary(summary(request.toolName(), result))
            .withResultJson(tool == null ? result.getModelContent() : tool.forLog(result.getModelContent()))
            .withRedactionsJson(result.getRedactions() == null || result.getRedactions().isEmpty() ? null : JsonUtils.toJson(result.getRedactions()))
            .withUiApiOperation(extras == null ? (tool == null ? null : tool.operationWithoutDetail()) : extras.getOperation())
            .withHttpStatus(extras == null ? null : extras.getHttpStatus())
            .withAuditHref(extras == null ? null : extras.getAuditHref())
            .withPendingActionId(extras == null ? null : extras.getPendingActionId()));
      }
   }



   /*******************************************************************************
    ** The outcome's name as the log and the panel show it (none is an ERROR).
    *******************************************************************************/
   public static String outcomeName(AiToolResult result)
   {
      return (result.getOutcome() == null ? AiToolOutcome.ERROR.name() : result.getOutcome().name());
   }



   /*******************************************************************************
    ** The one-line summary of a result as the log and the panel show it.
    *******************************************************************************/
   public static String summary(String toolName, AiToolResult result)
   {
      return (StringUtils.hasContent(result.getSummary()) ? result.getSummary() : ToolLabels.done(toolName));
   }



   /*******************************************************************************
    ** The tool-call log row of a confirmed write: the pending action's call,
    ** run by the person who confirmed it.
    *******************************************************************************/
   public void logConfirmed(AssistantPendingAction action, String userId, UiApiToolbox.Outcome outcome) throws QException
   {
      AiToolResult result = outcome.getResult();
      store.insert(new AssistantToolCall()
         .withTurnId(action.getTurnId())
         .withClientChannel("assistant" + (action.getTurnId() == null ? "" : "/" + action.getTurnId()))
         .withConversationId(action.getConversationId())
         .withUserId(userId)
         .withToolCallId(action.getToolCallId())
         .withToolName(action.getToolName())
         .withInputJson(truncate(INPUT_REDACTOR.redact(action.getParamsJson() == null ? "{}" : action.getParamsJson(), new HashSet<>()), 4000))
         .withOutcome(outcomeName(result))
         .withPermissionCheck(result.getPermissionCheck())
         .withTableName(action.getTableName())
         .withRowCount(result.getRowCount())
         .withDurationMs(result.getDurationMs())
         .withResultSummary(truncate("Confirmed: " + result.getSummary(), 500))
         .withResultJson(result.getModelContent())
         .withUiApiOperation(outcome.getOperation())
         .withHttpStatus(outcome.getHttpStatus())
         .withAuditHref(outcome.getAuditHref())
         .withPendingActionId(action.getId()));
   }



   /*******************************************************************************
    ** Getter for registry
    *******************************************************************************/
   public ToolRegistry getRegistry()
   {
      return (registry);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static String truncate(String value, int max)
   {
      return (value == null || value.length() <= max ? value : value.substring(0, max));
   }
}
