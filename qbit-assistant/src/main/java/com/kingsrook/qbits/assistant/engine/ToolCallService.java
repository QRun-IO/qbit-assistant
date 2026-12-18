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


import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import com.fasterxml.jackson.core.type.TypeReference;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.AssistantSecurity;
import com.kingsrook.qbits.assistant.SignedInPerson;
import com.kingsrook.qbits.assistant.classification.Classifications;
import com.kingsrook.qbits.assistant.model.AssistantConversation;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantScheduledTask;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.model.AssistantTurn;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.persistence.TranscriptRedactor;
import com.kingsrook.qbits.assistant.scheduled.ScheduledTurn;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ConfirmedToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallScope;
import com.kingsrook.qbits.assistant.tools.registry.ToolKind;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;
import com.kingsrook.qbits.assistant.tools.registry.ToolRegistry;
import com.kingsrook.qbits.assistant.uiapi.UiApiGateway;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.actions.ai.output.AiRedactor;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.logging.QLogger;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.security.DataClassification;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;
import com.kingsrook.qqq.backend.core.utils.StringUtils;
import com.kingsrook.qqq.middleware.javalin.specs.invoke.UiApiCredentials;
import static com.kingsrook.qqq.backend.core.logging.LogUtils.logPair;


/*******************************************************************************
 ** "Run one tool call for this person, and log it", for every caller: the
 ** chat's turn engine and the confirm route today, a caller with no chat turn
 ** around it (an MCP route) later. The service trusts no caller for anything
 ** it can find out itself, and a caller cannot hand it a policy, a gateway,
 ** loose credentials, a place to keep proposed writes, or the write to run.
 **
 ** The rule: every tool call runs as the signed-in person, with their own
 ** session, current permissions and budget, never as the assistant; a refusal
 ** happens before any data action; every call that ran has a log row with its
 ** input redacted.
 **
 ** The entry points, and there are no others (a tool cannot be run around
 ** the service: what a tool is run with can only be made with the service's
 ** {@link Permit}, which is never handed out):
 ** - {@link #executeAndLog(ToolCall, Integer, boolean)}: one call for a
 **   caller with no turn. The service makes the scope itself, from the person
 **   and a conversation it checks is theirs, runs the call and writes its row.
 ** - {@link #confirm(SignedInPerson, Integer)}: a change the person confirmed.
 **   The service loads the stored pending action of that person, checks it,
 **   claims it (exactly one request can), runs it, marks it and writes its
 **   row. Only the assistant API calls it (ArchUnit).
 ** - execute, log and withdraw: the halves of executeAndLog for the turn
 **   engine, which runs its calls in parallel under its own time limit, writes
 **   the rows in call order afterwards and withdraws what a call it cut short
 **   proposed. They are package-private: no class outside this package can
 **   run a call without its row.
 ** - {@link #review(SignedInPerson, Integer, String)}: review one pending action by
 **   owner and ID. Only the individual action API may request this read.
 ** - {@link #readContext(SignedInPerson, Duration)}: the context of a read
 **   the assistant makes for itself (the starter prompts, the knowledge
 **   index), for a person the service checked. It runs no tool of a model and
 **   can only read.
 **
 ** What the service does itself on every call, in this order, before the tool
 ** is reached (so a refusal happens before any data action):
 ** 1. the call is whole: it names a signed-in person. A person is a
 **    {@link SignedInPerson}: the session and the credentials forwarded to the
 **    UI API are bound when the request's session is set up, so a call cannot
 **    carry one person's session and another's credentials.
 ** 2. assistant access: the assistant is enabled and the person holds
 **    assistant.hasAccess.
 ** 3. the kill switch, read fresh; a policy that cannot be read counts as on.
 ** 4. the scope is the person's: a conversation or a turn it names belongs to
 **    that person (and the turn to that conversation). The client channel of
 **    the log row is worked out here, not taken from the caller.
 ** 5. the policy: the administrator's tool settings as they are now, read
 **    fresh by the service on every call, never from a cache (narrowed for a
 **    scheduled task's conversation, as the chat does). A policy that cannot
 **    be read refuses. A host with no policy row has the defaults declared in
 **    code: the row can only narrow them.
 ** 6. the hard budget, on every call: that a spending limit is in force for
 **    the person at all (BudgetService.limitInForce; with none the call is
 **    refused), then the policy's hard limits and a budget that has stopped
 **    the person. It only reads: no budget event, no alert, nothing charged,
 **    and the chat's warning notice is left for the model call that reports it.
 ** 7. the offer: the tool is one this person is offered now under that policy
 **    (not switched off and, for a write or a bulk-load tool, with a table the
 **    person may change themselves, or the profiles it needs). A name the
 **    registry does not have is refused the same way.
 ** Then the registry's tool runs with a context the service built (the
 ** runtime's gateway, the person's own session and credentials, the policy
 ** from step 5, the service's own pending-action store) and applies its own
 ** checks (the policy's tool switch again, data access, field exposure, what
 ** the person may do in the UI API). A tool that changes something only ever
 ** proposes it: the person confirms it on a card, and no policy or caller can
 ** switch that off.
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
 **   persist);
 ** - the HIPAA route ({@link ToolCallScope#hipaaRoute()}, or the hipaaRoute
 **   argument of executeAndLog): whether whoever receives the result is HIPAA
 **   eligible. The service cannot know which model or client the caller will
 **   send the result to, so it cannot check this; a caller that cannot vouch
 **   for its route passes false;
 ** - the person: a {@link SignedInPerson} from the route's session setup,
 **   never a session the caller made.
 **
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

   private static final String CHANNEL = "assistant";

   static final String WITHDRAWN_SUMMARY = "The step that proposed this was stopped before it was shown; nothing changed.";

   ///////////////////////////////////////////////////////////////////////////
   // a confirmed change is one UI API call (or the start of a job): one     //
   // still RUNNING this long after it was claimed was cut off by a server   //
   // that stopped, and nobody will ever record how it ended                 //
   ///////////////////////////////////////////////////////////////////////////
   public static final Duration ABANDONED_AFTER   = Duration.ofHours(1);
   public static final String   ABANDONED_SUMMARY = "Outcome unknown: this change was started and its end was never recorded. Check the record before asking for it again.";

   private static final int ABANDONED_BATCH = 200;

   private static final Permit PERMIT = new Permit();

   private final AssistantRuntime runtime;
   private final ToolRegistry     registry;
   private final AssistantStore   store;
   private final UiApiGateway     gateway;
   private final AiRedactor       inputRedactor;



   /*******************************************************************************
    ** The runtime is still being constructed here: its collaborators are asked
    ** for when a call arrives. The registry and the gateway are handed over by
    ** the runtime, which has no public getter for either.
    **
    ** What this class guarantees, it guarantees of the service a runtime built
    ** for itself (runtime.getToolCalls()). The constructor is public only
    ** because the runtime is in another package. A service somebody else
    ** constructs has the registry, the store and the gateway that somebody
    ** chose, and checks what those let it check: it is not the runtime's
    ** service, and nobody should be told it runs the same checks. It is no way
    ** around the runtime's service either: nothing of the runtime's (its
    ** registry, its gateway, its toolboxes) can be handed to it, and what it
    ** calls is still the UI API, as a signed-in person.
    *******************************************************************************/
   public ToolCallService(AssistantRuntime runtime, ToolRegistry registry, AssistantStore store, UiApiGateway gateway)
   {
      this.runtime = runtime;
      this.registry = registry;
      this.store = store;
      this.gateway = gateway;
      ///////////////////////////////////////////////////////////////////////
      // the log row's input is redacted with the same patterns as a tool  //
      // result: the kernel's own and the administrator's custom ones      //
      ///////////////////////////////////////////////////////////////////////
      this.inputRedactor = new AiRedactor(AssistantRuntime.kernelSettings(runtime.getConfig()).getCustomRedactionPatterns());
   }



   /*******************************************************************************
    ** What only this service has: the permit a tool call request, a confirmed
    ** tool call and the context of a tool call are made with. No other class
    ** can make one (the constructor is private) and the service never hands
    ** its own out, so nothing but the service can make what a tool runs with.
    *******************************************************************************/
   public static final class Permit
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      private Permit()
      {
      }
   }



   /*******************************************************************************
    ** Why a confirmation was not run. Nothing was changed, and the pending
    ** action is as it was (still pending, unless it had expired).
    *******************************************************************************/
   public static final class ConfirmationRefused extends Exception
   {
      /*******************************************************************************
       ** What stopped the confirmation.
       *******************************************************************************/
      public enum Reason
      {
         NO_ACCESS,
         NOT_FOUND,
         NOT_PENDING,
         TURN_RUNNING,
         KILL_SWITCH,
         NOT_ALLOWED,
         ALREADY_HANDLED
      }



      private final Reason reason;



      /*******************************************************************************
       **
       *******************************************************************************/
      private ConfirmationRefused(Reason reason, String message)
      {
         super(message);
         this.reason = reason;
      }



      /*******************************************************************************
       ** Getter for reason
       *******************************************************************************/
      public Reason getReason()
      {
         return (reason);
      }
   }



   /*******************************************************************************
    ** A confirmation that was run: the pending action as it is now (EXECUTED or
    ** FAILED) and what the write gave back.
    **
    ** @param action  the pending action, re-read after it was marked
    ** @param outcome the write's result, with its UI API operation detail
    *******************************************************************************/
   public record Confirmation(AssistantPendingAction action, UiApiToolbox.Outcome outcome)
   {
   }



   /*******************************************************************************
    ** What the service has worked out for one scope and one person: that the
    ** scope's conversation and turn are theirs, the channel its rows are logged
    ** under, and the offer its calls are checked against under the policy the
    ** service read. The hard budget is not remembered here: it is read on every
    ** call. An admission belongs to one person, one conversation, one turn and
    ** one policy; a call with another is checked afresh.
    *******************************************************************************/
   private static final class Admission
   {
      ///////////////////////////////////////////////////////////////////////
      // what guards an admission is a lock of java.util.concurrent, never  //
      // a monitor. A call is a virtual thread, and working out what a      //
      // person is offered waits for another one (the families ask the UI   //
      // API on the runtime's executor). A virtual thread that waits while  //
      // it holds a monitor, or waits to enter one, keeps its carrier       //
      // thread; with as few carriers as processors, the thread waited for  //
      // then never runs, and every call of a batch waits out its time      //
      // limit. Parked on this lock a virtual thread gives its carrier up   //
      ///////////////////////////////////////////////////////////////////////
      private final ReentrantLock lock = new ReentrantLock();

      private QSession                 session;
      private UiApiCredentials         credentials;
      private Integer                  conversationId;
      private Integer                  turnId;
      private boolean                  bound;
      private boolean                  owned;
      private String                   channel = CHANNEL;
      private AssistantScheduledTask   task;
      private PolicyService.ToolPolicy basePolicy;
      private PolicyService.ToolPolicy policy;
      private ToolOffer                offer;

      ///////////////////////////////////////////////////////////////////////
      // the pending action each call of the scope proposed, and the calls //
      // whose outcome the caller did not take (it cut them short)         //
      ///////////////////////////////////////////////////////////////////////
      private final Map<String, Integer> proposed = new HashMap<>();
      private final Set<String>          cutShort = new HashSet<>();
   }



   /*******************************************************************************
    ** The scope of a call that has no turn: made by the service from what it
    ** checked. The classification is the conversation's stored one once the
    ** conversation is known to be the person's.
    *******************************************************************************/
   private static final class OwnScope implements ToolCallScope
   {
      private final Integer               conversationId;
      private final boolean               hipaaRoute;
      private final Map<Class<?>, Object> state = new ConcurrentHashMap<>();

      private volatile DataClassification classification = DataClassification.PUBLIC;



      /*******************************************************************************
       **
       *******************************************************************************/
      private OwnScope(Integer conversationId, boolean hipaaRoute)
      {
         this.conversationId = conversationId;
         this.hipaaRoute = hipaaRoute;
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public DataClassification classification()
      {
         return (classification);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public Integer conversationId()
      {
         return (conversationId);
      }



      /*******************************************************************************
       ** A call with no turn.
       *******************************************************************************/
      @Override
      public Integer turnId()
      {
         return (null);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public boolean hipaaRoute()
      {
         return (hipaaRoute);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public <T> T state(Class<T> type, Supplier<T> create)
      {
         return (type.cast(state.computeIfAbsent(type, key -> create.get())));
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
    ** Run one call as its person, after every check of the service. A refusal
    ** is a result, and nothing ran. Only the turn engine calls this, and logs
    ** the outcome with {@link #log}; every other caller uses
    ** {@link #executeAndLog}. Package-private: a class outside this package
    ** cannot run a call without its row.
    *******************************************************************************/
   ToolCallOutcome execute(ToolCall call, ToolCallScope scope)
   {
      if(call == null || call.person() == null || call.person().userId() == null)
      {
         return (ToolCallOutcome.of(denied(result(call), CHECK_REQUEST, "The tool call has no signed-in person.")));
      }
      if(scope == null)
      {
         return (ToolCallOutcome.of(denied(result(call), CHECK_REQUEST, "The tool call has no scope.")));
      }

      QSession session = call.person().session();
      try(PersonsContext ignored = new PersonsContext(session))
      {
         AssistantSecurity.ownerKey(session, runtime.getConfig());
         AiToolResult noAccess = noAccess(session, result(call));
         if(noAccess != null)
         {
            return (ToolCallOutcome.of(noAccess));
         }

         ///////////////////////////////////////////////////////////////////////
         // the policy is read once per call, fresh: the kill switch and the  //
         // tool settings a call runs under are the administrator's row as it //
         // is now. A policy that cannot be read counts as switched off       //
         ///////////////////////////////////////////////////////////////////////
         PolicyService.EffectivePolicy effective;
         try
         {
            effective = runtime.getPolicyService().current(true);
         }
         catch(QException | RuntimeException e)
         {
            LOG.warn("Could not read the assistant policy; treating the kill switch as ON (fail closed)", logPair("errorClass", e.getClass().getSimpleName()));
            return (ToolCallOutcome.of(denied(result(call), CHECK_KILL_SWITCH, "The assistant has been turned off by an administrator.")));
         }
         if(effective.killSwitch())
         {
            return (ToolCallOutcome.of(denied(result(call), CHECK_KILL_SWITCH, "The assistant has been turned off by an administrator.")));
         }

         Admission       admission = admission(call.person(), scope);
         ToolCallRequest request;
         admission.lock.lock();
         try
         {
            AiToolResult refused = refusal(call, admission, effective);
            if(refused != null)
            {
               return (ToolCallOutcome.of(refused));
            }
            request = ToolCallRequest.of(PERMIT, session, context(call.person(), admission, call.toolCallId()), call.toolCallId(), call.toolName(), call.input(), scope);
         }
         finally
         {
            admission.lock.unlock();
         }
         return (registry.find(call.toolName()).execute(request));
      }
   }



   /*******************************************************************************
    ** Run one call and write its tool-call log row: the whole of a tool call
    ** for a caller with no turn. The scope is the service's own: the call
    ** belongs to the conversation named (which must be the person's; null for
    ** none) and to no turn. hipaaRoute is the caller's to say, because only the
    ** caller knows whether whoever receives the result is HIPAA eligible; pass
    ** false when that is not known.
    **
    ** A refused call is logged like one that ran, and a tool that throws gives
    ** a fixed ERROR result and its row. When the row cannot be written the
    ** caller gets the exception, not the result: a result is never handed out
    ** unlogged. Only a call that names no person at all (which was refused) has
    ** no row.
    *******************************************************************************/
   public ToolCallOutcome executeAndLog(ToolCall call, Integer conversationId, boolean hipaaRoute) throws QException
   {
      ToolCallScope   scope = new OwnScope(conversationId, hipaaRoute);
      ToolCallOutcome outcome;
      try
      {
         outcome = execute(call, scope);
      }
      catch(RuntimeException e)
      {
         LOG.warn("Assistant tool call threw", logPair("tool", call.toolName()), logPair("errorClass", e.getClass().getSimpleName()));
         outcome = ToolCallOutcome.of(result(call).withOutcome(AiToolOutcome.ERROR).withSummary("Failed")
            .withModelContent("The tool failed unexpectedly. Answer with what you have, or try another way."));
      }

      if(call == null || call.person() == null || call.person().userId() == null)
      {
         LOG.warn("An assistant tool call that names no signed-in person was refused; it has no log row", logPair("tool", call == null ? null : call.toolName()));
         return (outcome);
      }
      try
      {
         writeRow(call, scope, outcome);
      }
      catch(QException | RuntimeException e)
      {
         reportUnlogged(call, scope, outcome, e);
         throw (e instanceof QException q ? q : new QException("The tool call could not be logged.", e));
      }
      return (outcome);
   }



   /*******************************************************************************
    ** The refusal of a call by the scope, the policy, the hard budget or the
    ** offer, or null when its tool may run. The admission is the caller's lock.
    *******************************************************************************/
   private AiToolResult refusal(ToolCall call, Admission admission, PolicyService.EffectivePolicy effective)
   {
      AiToolResult result = result(call);
      if(!admission.owned)
      {
         return (denied(result, CHECK_REQUEST, "The tool call names a conversation or a turn that is not this person's."));
      }

      try
      {
         policy(admission, effective.tools());
      }
      catch(QException | RuntimeException e)
      {
         LOG.warn("Could not read the assistant policy; refusing the tool call (fail closed)", logPair("errorClass", e.getClass().getSimpleName()));
         return (denied(result, CHECK_REQUEST, "The assistant's policy could not be read. Try again in a moment."));
      }

      String reason = hardBudget(admission.session, effective);
      if(reason != null)
      {
         return (denied(result, CHECK_BUDGET, reason));
      }

      AssistantTool tool = registry.find(call.toolName());
      if(tool == null || tool.definition(admission.offer) == null)
      {
         return (notOffered(call.toolCallId(), call.toolName()));
      }
      return (null);
   }



   /*******************************************************************************
    ** The policy a scope's calls run under: the administrator's current tool
    ** settings, narrowed for a scheduled task's conversation. The offer is made
    ** again only when those settings changed since the scope's last call.
    *******************************************************************************/
   private void policy(Admission admission, PolicyService.ToolPolicy current) throws QException
   {
      if(admission.offer != null && current.equals(admission.basePolicy))
      {
         return;
      }
      admission.basePolicy = current;
      admission.policy = admission.task == null ? current : ScheduledTurn.tools(runtime, admission.task, current);
      admission.offer = new ToolOffer(admission.policy, admission.session, admission.turnId == null ? null : String.valueOf(admission.turnId), admission.credentials);
   }



   /*******************************************************************************
    ** The context a tool runs with, made here and nowhere else: the person's
    ** own session and credentials, the gateway the runtime handed the service,
    ** the policy the service read, and the service's own store of proposed
    ** changes.
    *******************************************************************************/
   private UiApiToolbox.Context context(SignedInPerson person, Admission admission, String toolCallId)
   {
      QSession session = person.session();
      String   userId  = person.userId();
      Integer  turnId  = admission.turnId;
      return (UiApiToolbox.Context.of(PERMIT, session.getUuid(), session.getValue(QSession.VALUE_KEY_USER_TIMEZONE), gateway, admission.policy,
         write -> propose(admission, userId, toolCallId, write), person.credentials(), turnId == null ? null : String.valueOf(turnId)));
   }



   /*******************************************************************************
    ** Record a change the person must confirm; nothing runs until they do
    ** ({@link #confirm}). A call whose outcome its caller did not take (it was
    ** cut short) proposes nothing: the person would never see its card.
    *******************************************************************************/
   private Integer propose(Admission admission, String userId, String toolCallId, UiApiToolbox.ProposedWrite write) throws QException
   {
      admission.lock.lock();
      try
      {
         if(admission.cutShort.contains(toolCallId))
         {
            throw (new QException("The step was stopped before it could propose its change; nothing was proposed."));
         }
         Instant now = runtime.getClock().instant();
         Integer ttl = runtime.getConfig().getPendingActionTtlSeconds();
         AssistantPendingAction action = store.insert(new AssistantPendingAction()
            .withConversationId(admission.conversationId)
            .withTurnId(admission.turnId)
            .withUserId(userId)
            .withToolCallId(write.toolCallId())
            .withToolName(write.toolName())
            .withActionKind(write.kind() == null ? write.toolName() : write.kind())
            .withUiApiOperation(write.operation())
            .withTableName(write.tableName())
            .withRecordId(write.recordId())
            .withParamsJson(JsonUtils.toJson(write.values()))
            .withBeforeJson(write.before() == null ? null : JsonUtils.toJson(write.before()))
            .withRecordVersion(write.recordVersion())
            .withSummary(write.summary())
            .withStatus(AssistantPendingAction.STATUS_PENDING)
            .withExpiresAt(now.plusSeconds(ttl == null ? 900 : ttl)));
         admission.proposed.put(toolCallId, action.getId());
         return (action.getId());
      }
      finally
      {
         admission.lock.unlock();
      }
   }



   /*******************************************************************************
    ** Withdraw what a call proposed, for the turn engine when it did not take
    ** the call's own outcome (the call ran past its time limit, was stopped, or
    ** failed): the person is shown no card for it, so a pending action it
    ** stored must not stay confirmable, and one it has not stored yet is never
    ** stored. Never throws. Package-private, like {@link #execute}.
    *******************************************************************************/
   void withdraw(ToolCall call, ToolCallScope scope)
   {
      if(call == null || call.person() == null || call.person().userId() == null || scope == null)
      {
         return;
      }
      QSession session = call.person().session();
      try(PersonsContext ignored = new PersonsContext(session))
      {
         AssistantSecurity.ownerKey(session, runtime.getConfig());
         Admission admission = admission(call.person(), scope);
         admission.lock.lock();
         try
         {
            admission.cutShort.add(call.toolCallId());
            Integer actionId = admission.proposed.get(call.toolCallId());
            if(actionId != null)
            {
               store.withdrawPendingAction(call.person().userId(), actionId, WITHDRAWN_SUMMARY, runtime.getClock().instant());
            }
         }
         finally
         {
            admission.lock.unlock();
         }
      }
      catch(QException | RuntimeException e)
      {
         LOG.error("A pending action of an assistant tool call that was cut short could not be withdrawn", logPair("tool", call.toolName()), logPair("toolCallId", call.toolCallId()),
            logPair("turnId", scope.turnId()), logPair("errorClass", e.getClass().getSimpleName()));
      }
   }



   /*******************************************************************************
    ** Whether a tool is one this person is offered now, under the policy as it
    ** is now: the question a caller may ask without running anything. False
    ** when the policy cannot be read.
    *******************************************************************************/
   public boolean offers(SignedInPerson person, String toolName)
   {
      return (toolName != null && offersAny(person, Set.of(toolName)));
   }



   /*******************************************************************************
    ** Whether this person is offered at least one of the tools named now,
    ** under the policy as it is now, asked as one question (one offer). The
    ** panel's "writes" feature is this, for the record write tools: it is true
    ** for a person who may change some table themselves and false for one who
    ** may not. False when the policy cannot be read.
    *******************************************************************************/
   public boolean offersAny(SignedInPerson person, Collection<String> toolNames)
   {
      if(person == null || toolNames == null || toolNames.isEmpty())
      {
         return (false);
      }
      QSession session = person.session();
      try(PersonsContext ignored = new PersonsContext(session))
      {
         AssistantSecurity.ownerKey(session, runtime.getConfig());
         ToolOffer offer = new ToolOffer(runtime.getPolicyService().current(true).tools(), session, null, person.credentials());
         for(String toolName : toolNames)
         {
            AssistantTool tool = toolName == null ? null : registry.find(toolName);
            if(tool != null && tool.definition(offer) != null)
            {
               return (true);
            }
         }
         return (false);
      }
      catch(QException | RuntimeException e)
      {
         LOG.warn("Could not read the assistant policy; no tool is offered (fail closed)", logPair("errorClass", e.getClass().getSimpleName()));
         return (false);
      }
   }



   /*******************************************************************************
    ** The context of a read the assistant makes for itself, for this person:
    ** what UiApiToolbox.read is called with outside a tool call (the tables a
    ** person may read for their starter prompts, a record read for the
    ** knowledge index). It is the only way to get one, and it is refused
    ** (QException, with what the person is told) unless the person is signed
    ** in, holds assistant access, and the kill switch is off; a policy that
    ** cannot be read refuses. The service reads the policy itself and uses the
    ** gateway the runtime handed it: the caller chooses neither, and the
    ** context has nowhere to keep a proposed change.
    **
    ** These reads have no tool-call log row. A row records what a model asked
    ** for and was given; nothing of a starter-prompt read reaches a model (it
    ** decides which example questions are shown), and a knowledge index run
    ** reads every record of its source, as the administrator who started it,
    ** and has its own process record. The hard budget is not asked either:
    ** these reads call no model. The UI API still decides every one of them
    ** with the person's own permissions, and its access log names the
    ** assistant as the client.
    **
    ** @param timeout the time limit of each UI API call made with the context;
    **        null for the gateway's own
    *******************************************************************************/
   public UiApiToolbox.Context readContext(SignedInPerson person, Duration timeout) throws QException
   {
      return (checkedRead(person, timeout));
   }


   /*******************************************************************************
    ** Apply the same access and policy checks to all internal reads.
    *******************************************************************************/
   private UiApiToolbox.Context checkedRead(SignedInPerson person, Duration timeout) throws QException
   {
      if(person == null || person.userId() == null)
      {
         throw (new QException("The read has no signed-in person."));
      }
      QSession session = person.session();
      try(PersonsContext ignored = new PersonsContext(session))
      {
         AssistantSecurity.ownerKey(session, runtime.getConfig());
         AiToolResult noAccess = noAccess(session, new AiToolResult());
         if(noAccess != null)
         {
            throw (new QException(noAccess.getModelContent()));
         }
         PolicyService.EffectivePolicy effective;
         try
         {
            effective = runtime.getPolicyService().current(true);
         }
         catch(QException | RuntimeException e)
         {
            LOG.warn("Could not read the assistant policy; refusing the assistant's own read (fail closed)", logPair("errorClass", e.getClass().getSimpleName()));
            throw (new QException("The assistant's policy could not be read. Try again in a moment."));
         }
         if(effective.killSwitch())
         {
            throw (new QException("The assistant has been turned off by an administrator."));
         }
         return (UiApiToolbox.Context.of(PERMIT, session.getUuid(), session.getValue(QSession.VALUE_KEY_USER_TIMEZONE), gateway, effective.tools(), null, person.credentials(), null).forRead(timeout));
      }
   }



   /*******************************************************************************
    ** Look up the recorded tool without running it. A compatibility verb on the
    ** card is not the identity of the tool that proposed the change.
    *******************************************************************************/
   boolean hasProposalTool(String name)
   {
      AssistantTool tool = registry.find(name);
      return (tool != null && tool.kind() == ToolKind.PROPOSE);
   }



   /*******************************************************************************
    ** Only the individual action resource may ask for a fresh tool review.
    ** No details are returned for stale or inaccessible proposals. The owner
    ** can still reject them. Never write an error containing proposal values.
    *******************************************************************************/
   public List<Map<String, Object>> review(SignedInPerson person, Integer id, String toolName)
   {
      if(person == null || person.userId() == null || id == null || toolName == null
         || !(registry.find(toolName) instanceof AssistantTool.Reviewable tool))
      {
         return (null);
      }
      try(PersonsContext ignored = new PersonsContext(person.session()))
      {
         var context = checkedRead(person, null);
         var action = store.getPendingAction(person.userId(), id);
         if(action == null || !person.userId().equals(action.getUserId()) || !toolName.equals(action.getToolName()))
         {
            return (null);
         }
         if(action.getToolName().equals(action.getActionKind()) && context.policy().allows(action.getToolName())
            && AssistantPendingAction.STATUS_PENDING.equals(action.getStatus())
            && (action.getExpiresAt() == null || action.getExpiresAt().isAfter(runtime.getClock().instant())))
         {
            var values = JsonUtils.toObject(action.getParamsJson(), new TypeReference<Map<String, Object>>() {});
            return (tool.review(context, person.session(), values));
         }
      }
      catch(Exception unavailable)
      {
         return (List.of());
      }
      return (List.of());
   }



   /*******************************************************************************
    ** The refusal of a person without assistant access, or null.
    *******************************************************************************/
   private AiToolResult noAccess(QSession session, AiToolResult result)
   {
      if(!runtime.getConfig().isEffectivelyEnabled())
      {
         return (denied(result, CHECK_ACCESS, "The assistant is not enabled."));
      }
      if(AssistantSecurity.userId(session) == null || !session.hasPermission(AssistantQBitConfig.ACCESS_PERMISSION))
      {
         return (denied(result, CHECK_ACCESS, "You do not have access to the assistant."));
      }
      return (null);
   }



   /*******************************************************************************
    ** What the person is told when a hard budget stops them, or when no
    ** spending limit is in force for them at all, or null. It only reads, on
    ** every call. A budget that cannot be read stops the call.
    *******************************************************************************/
   private String hardBudget(QSession session, PolicyService.EffectivePolicy policy)
   {
      try
      {
         String                 userId = AssistantSecurity.userId(session);
         ProviderService.Active active = runtime.getProviderService().resolve(policy.mainModel());
         if(!runtime.getBudgetService().limitInForce(userId, active, policy.budgets()))
         {
            return (BudgetService.NO_LIMIT_MESSAGE);
         }
         PolicyService.BudgetStatus configured = runtime.getPolicyService().checkConfiguredBudget(policy, userId, 0, 0);
         if(configured.hardExceeded())
         {
            return (configured.message());
         }
         return (runtime.getBudgetService().stoppedReason(userId, active));
      }
      catch(QException | RuntimeException e)
      {
         LOG.warn("Could not read the assistant budgets; refusing the tool call (fail closed)", logPair("errorClass", e.getClass().getSimpleName()));
         return ("The assistant's budgets could not be read. Try again in a moment.");
      }
   }



   /*******************************************************************************
    ** The scope's admission when it was made for this person, conversation and
    ** turn; one of the call's own otherwise, so one person's offer or checked
    ** conversation never answers for another. Called with the person's session
    ** as the thread's context (the ownership check reads the store).
    *******************************************************************************/
   private Admission admission(SignedInPerson person, ToolCallScope scope)
   {
      Admission admission = scope.state(Admission.class, Admission::new);
      if(admission == null)
      {
         admission = new Admission();
      }
      admission.lock.lock();
      try
      {
         if(!admission.bound)
         {
            return (bind(admission, person, scope));
         }
         boolean same = admission.session == person.session() && Objects.equals(admission.conversationId, scope.conversationId()) && Objects.equals(admission.turnId, scope.turnId());
         return (same ? admission : bind(new Admission(), person, scope));
      }
      finally
      {
         admission.lock.unlock();
      }
   }



   /*******************************************************************************
    ** Bind a new admission to the person and to what the scope names, and find
    ** out whether that is theirs: a conversation the person owns, a turn the
    ** person owns in that conversation. A scheduled login session's calls
    ** belong to its task's conversation and to nothing else. When the store
    ** cannot be read the scope is not the person's (fail closed).
    *******************************************************************************/
   private Admission bind(Admission admission, SignedInPerson person, ToolCallScope scope)
   {
      admission.bound = true;
      admission.session = person.session();
      admission.credentials = person.credentials();
      admission.conversationId = scope.conversationId();
      admission.turnId = scope.turnId();
      try
      {
         String                userId       = person.userId();
         AssistantConversation conversation = admission.conversationId == null ? null : store.getConversation(userId, admission.conversationId);
         AssistantTurn         turn         = admission.turnId == null ? null : store.getTurn(userId, admission.turnId);
         boolean conversationOwned = admission.conversationId == null || conversation != null;
         boolean turnOwned         = admission.turnId == null || (turn != null && admission.conversationId != null && Objects.equals(turn.getConversationId(), admission.conversationId));

         admission.task = admission.conversationId == null ? null : runtime.getScheduledTurn().task(admission.conversationId);
         boolean scheduledSession = runtime.getScheduledTurn().channel(person.session().getUuid()) != null;
         admission.owned = conversationOwned && turnOwned && (!scheduledSession || admission.task != null);
         if(admission.owned)
         {
            admission.channel = admission.task != null ? CHANNEL + "/scheduled/" + admission.task.getId() : (admission.turnId == null ? CHANNEL : CHANNEL + "/" + admission.turnId);
            if(scope instanceof OwnScope own && conversation != null)
            {
               own.classification = Classifications.stored(conversation.getMaxClassification());
            }
         }
      }
      catch(QException | RuntimeException e)
      {
         LOG.warn("Could not check whose conversation a tool call names; refusing it (fail closed)", logPair("errorClass", e.getClass().getSimpleName()));
         admission.owned = false;
      }
      return (admission);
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
    ** An empty result for the call.
    *******************************************************************************/
   private static AiToolResult result(ToolCall call)
   {
      return (new AiToolResult().withToolCallId(call == null ? null : call.toolCallId()).withToolName(call == null ? null : call.toolName()));
   }



   /*******************************************************************************
    ** A refusal by one of the service's own checks.
    *******************************************************************************/
   private static AiToolResult denied(AiToolResult result, String check, String message)
   {
      return (result.withOutcome(AiToolOutcome.DENIED).withPermissionCheck(check).withSummary("Not allowed").withModelContent(message));
   }



   /*******************************************************************************
    ** Run a write the person confirmed: the whole of a confirmation. The caller
    ** names the person and the pending action's id and nothing else; the table,
    ** the record and the values are the stored proposal's.
    **
    ** Refused (nothing changed, the action stays as it was) when: the person has
    ** no assistant access; the action is not that person's (not found); it has
    ** expired or is no longer pending; the turn that proposed it is still
    ** running; the kill switch is on; the administrator's policy no longer
    ** allows the tool; or another request claimed it first.
    **
    ** Otherwise the action is claimed (RUNNING): the claim is one insert under
    ** a unique key, so of any number of requests for one action exactly one
    ** runs it. The registry's tool then runs its confirmed change with this
    ** person's session (the UI API decides, with the person's permissions as
    ** they are now; an update or a delete is refused when the record is gone
    ** or is no longer as it was when the change was proposed), the action is
    ** marked EXECUTED or FAILED and the service writes the tool-call log row.
    ** Whatever goes wrong after the claim (stored values that cannot be read, a
    ** tool that throws, a status that cannot be written or read back) ends in
    ** FAILED with a row, never in an action left RUNNING. A confirmed change
    ** spends no model budget, so the hard budget does not stop it.
    *******************************************************************************/
   public Confirmation confirm(SignedInPerson person, Integer pendingActionId) throws QException, ConfirmationRefused
   {
      if(person == null || person.userId() == null)
      {
         throw (new ConfirmationRefused(ConfirmationRefused.Reason.NO_ACCESS, "The confirmation has no signed-in person."));
      }
      QSession session = person.session();
      String   userId  = person.userId();
      try(PersonsContext ignored = new PersonsContext(session))
      {
         AssistantSecurity.ownerKey(session, runtime.getConfig());
         AiToolResult noAccess = noAccess(session, new AiToolResult());
         if(noAccess != null)
         {
            throw (new ConfirmationRefused(ConfirmationRefused.Reason.NO_ACCESS, noAccess.getModelContent()));
         }

         AssistantPendingAction action = pendingActionId == null ? null : store.getPendingAction(userId, pendingActionId);
         if(action == null)
         {
            throw (new ConfirmationRefused(ConfirmationRefused.Reason.NOT_FOUND, "Action not found."));
         }
         Instant now = runtime.getClock().instant();
         action = expiredIfDue(userId, action);
         if(action == null)
         {
            throw (new ConfirmationRefused(ConfirmationRefused.Reason.NOT_FOUND, "Action not found."));
         }
         if(!AssistantPendingAction.STATUS_PENDING.equals(action.getStatus()))
         {
            throw (new ConfirmationRefused(ConfirmationRefused.Reason.NOT_PENDING, "This action is already " + String.valueOf(action.getStatus()).toLowerCase() + "."));
         }
         AssistantTurn proposingTurn = action.getTurnId() == null ? null : store.getTurn(userId, action.getTurnId());
         if(proposingTurn != null && ("RUNNING".equals(proposingTurn.getStatus()) || "CANCELLING".equals(proposingTurn.getStatus())))
         {
            throw (new ConfirmationRefused(ConfirmationRefused.Reason.TURN_RUNNING, "Wait for the assistant to finish before confirming this action."));
         }

         ///////////////////////////////////////////////////////////////////////
         // the kill switch and the policy's switch for this tool refuse a    //
         // confirmation as they refuse a call: asked before the claim, so a  //
         // refused action stays pending                                      //
         ///////////////////////////////////////////////////////////////////////
         PolicyService.ToolPolicy policy;
         try
         {
            PolicyService.EffectivePolicy effective = runtime.getPolicyService().current(true);
            if(effective.killSwitch())
            {
               throw (new ConfirmationRefused(ConfirmationRefused.Reason.KILL_SWITCH, "The assistant has been turned off by an administrator."));
            }
            policy = effective.tools();
         }
         catch(QException | RuntimeException e)
         {
            LOG.warn("Could not read the assistant policy; refusing the confirmation (fail closed)", logPair("errorClass", e.getClass().getSimpleName()));
            throw (new ConfirmationRefused(ConfirmationRefused.Reason.KILL_SWITCH, "The assistant's policy could not be read. Try again in a moment."));
         }
         if(!policy.allows(action.getToolName()))
         {
            throw (new ConfirmationRefused(ConfirmationRefused.Reason.NOT_ALLOWED, "The administrator has not allowed the " + action.getToolName() + " tool."));
         }

         ///////////////////////////////////////////////////////////////////////
         // claim it: of all the requests that confirm or cancel this action, //
         // at the same moment or later, on this server or another, exactly   //
         // one is answered true. Every other is told it is already handled   //
         ///////////////////////////////////////////////////////////////////////
         boolean marked = true;
         try
         {
            if(!store.decidePendingAction(userId, action.getId(), AssistantPendingAction.STATUS_RUNNING, null, now))
            {
               throw (new ConfirmationRefused(ConfirmationRefused.Reason.ALREADY_HANDLED, "This action is already being handled."));
            }
         }
         catch(AssistantStore.DecidedButNotMarked e)
         {
            ///////////////////////////////////////////////////////////////////
            // the claim is this request's, and nobody else can decide the   //
            // action any more; its change is not run, and it ends FAILED    //
            ///////////////////////////////////////////////////////////////////
            LOG.error("A pending assistant action was claimed but could not be marked RUNNING; it is not run", logPair("pendingActionId", action.getId()), logPair("tool", action.getToolName()));
            marked = false;
         }

         ///////////////////////////////////////////////////////////////////////
         // from here on the action is this request's: whatever goes wrong    //
         // ends in FAILED with a row, never in an action left RUNNING        //
         ///////////////////////////////////////////////////////////////////////
         String               ephemeralParams = marked ? runtime.getPendingActionPayloads().take(action.getId(), userId, now) : null;
         UiApiToolbox.Outcome outcome;
         boolean              ok;
         if(!marked)
         {
            runtime.getPendingActionPayloads().remove(action.getId());
            outcome = failedOutcome(action, "The change could not be started; nothing changed. Ask for it again.");
            ok = finishClaimed(action, userId, outcome);
         }
         else if(ephemeralParams == null && TranscriptRedactor.containsRedactionToken(action.getParamsJson()))
         {
            outcome = failedOutcome(action, "Classified values were removed. Make this change in the application.");
            ok = finishClaimed(action, userId, outcome);
         }
         else
         {
            String             effectiveParams  = ephemeralParams != null ? ephemeralParams : action.getParamsJson();
            TranscriptRedactor previousRedactor = TranscriptRedactor.current();
            try(TranscriptRedactor redactor = new TranscriptRedactor(runtime.getQInstance(), runtime.getConfig().getClassificationSource()))
            {
               redactor.attach();
               outcome = runClaimed(person, action, policy, effectiveParams, redactor);
               ok = finishClaimed(action, userId, outcome);
               redactor.flush(store);
            }
            finally
            {
               if(previousRedactor != null)
               {
                  previousRedactor.attach();
               }
            }
         }
         try
         {
            AssistantPendingAction decided = store.getPendingAction(userId, action.getId());
            if(decided != null)
            {
               return (new Confirmation(decided, outcome));
            }
         }
         catch(QException | RuntimeException e)
         {
            LOG.warn("A confirmed assistant action could not be read again; answering from what was written", logPair("pendingActionId", action.getId()), logPair("errorClass", e.getClass().getSimpleName()));
         }
         action.setStatus(ok ? AssistantPendingAction.STATUS_EXECUTED : AssistantPendingAction.STATUS_FAILED);
         action.setDecidedAt(now);
         action.setHttpStatus(outcome.getHttpStatus());
         action.setResultSummary(truncate(outcome.getResult().getSummary(), 500));
         return (new Confirmation(action, outcome));
      }
   }



   /*******************************************************************************
    ** Cancel a pending action for its person: nothing runs. It goes through
    ** the same single decision as a confirmation, so an action is either
    ** confirmed or cancelled, never both. Answers the action as it is now.
    *******************************************************************************/
   public AssistantPendingAction cancel(SignedInPerson person, Integer pendingActionId) throws QException, ConfirmationRefused
   {
      if(person == null || person.userId() == null)
      {
         throw (new ConfirmationRefused(ConfirmationRefused.Reason.NO_ACCESS, "The cancellation has no signed-in person."));
      }
      QSession session = person.session();
      String   userId  = person.userId();
      try(PersonsContext ignored = new PersonsContext(session))
      {
         AssistantSecurity.ownerKey(session, runtime.getConfig());
         AiToolResult noAccess = noAccess(session, new AiToolResult());
         if(noAccess != null)
         {
            throw (new ConfirmationRefused(ConfirmationRefused.Reason.NO_ACCESS, noAccess.getModelContent()));
         }
         AssistantPendingAction action = pendingActionId == null ? null : store.getPendingAction(userId, pendingActionId);
         if(action == null)
         {
            throw (new ConfirmationRefused(ConfirmationRefused.Reason.NOT_FOUND, "Action not found."));
         }
         Instant now = runtime.getClock().instant();
         action = expiredIfDue(userId, action);
         if(action == null)
         {
            throw (new ConfirmationRefused(ConfirmationRefused.Reason.NOT_FOUND, "Action not found."));
         }
         if(!AssistantPendingAction.STATUS_PENDING.equals(action.getStatus()))
         {
            throw (new ConfirmationRefused(ConfirmationRefused.Reason.NOT_PENDING, "This action is already " + String.valueOf(action.getStatus()).toLowerCase() + "."));
         }
         try
         {
            if(!store.decidePendingAction(userId, action.getId(), AssistantPendingAction.STATUS_REJECTED, "Cancelled by the user; nothing changed.", now))
            {
               throw (new ConfirmationRefused(ConfirmationRefused.Reason.ALREADY_HANDLED, "This action is already being handled."));
            }
            runtime.getPendingActionPayloads().remove(action.getId());
         }
         catch(AssistantStore.DecidedButNotMarked e)
         {
            LOG.error("A pending assistant action was cancelled but could not be marked REJECTED; it can no longer be confirmed", logPair("pendingActionId", action.getId()));
            throw (e);
         }
         return (store.getPendingAction(userId, action.getId()));
      }
   }



   /*******************************************************************************
    ** One of the person's pending actions as it is now, expired first when its
    ** time has passed: for every reader that shows or decides it (the confirm
    ** and cancel of this service, the assistant API's list and get).
    **
    ** Expiry is a decision, made through the store's single decision like a
    ** confirmation and a cancellation: only an action that is still PENDING and
    ** unclaimed is expired. An action another request has just confirmed is
    ** never marked EXPIRED over its outcome; the caller gets it as it really
    ** is (running, executed, failed, cancelled), read again.
    **
    ** The action passed in only says which action is meant, and spares a read
    ** when it is plainly not due. Whether it has lapsed is decided from the
    ** stored action and the runtime's clock, never from the caller's copy or a
    ** time the caller names: an action cannot be expired before its time.
    ** Null when the action is not (or no longer) the person's.
    *******************************************************************************/
   public AssistantPendingAction expiredIfDue(String userId, AssistantPendingAction action) throws QException
   {
      Instant now = runtime.getClock().instant();
      if(action == null || !AssistantPendingAction.STATUS_PENDING.equals(action.getStatus()))
      {
         return (action);
      }
      boolean expired = action.getExpiresAt() != null && action.getExpiresAt().isBefore(now);
      boolean missingPayload = !expired
         && TranscriptRedactor.containsRedactionToken(action.getParamsJson())
         && !runtime.getPendingActionPayloads().has(action.getId(), userId, now);
      if(!expired && !missingPayload)
      {
         return (action);
      }
      AssistantPendingAction stored = store.getPendingAction(userId, action.getId());
      if(stored == null || !AssistantPendingAction.STATUS_PENDING.equals(stored.getStatus()))
      {
         return (stored);
      }
      if(stored.getExpiresAt() != null && stored.getExpiresAt().isBefore(now))
      {
         runtime.getPendingActionPayloads().remove(action.getId());
         try
         {
            store.expirePendingAction(userId, action.getId(), now);
         }
         catch(AssistantStore.DecidedButNotMarked e)
         {
            ///////////////////////////////////////////////////////////////////
            // the claim is in, so it can never be confirmed; only its status //
            // could not be written. It is reported as what it is: expired    //
            ///////////////////////////////////////////////////////////////////
            LOG.warn("A lapsed pending assistant action was claimed as expired but could not be marked EXPIRED; it can no longer be confirmed", logPair("pendingActionId", action.getId()));
            action.setStatus(AssistantPendingAction.STATUS_EXPIRED);
            action.setResultSummary(AssistantStore.EXPIRED_SUMMARY);
            return (action);
         }
         AssistantPendingAction current = store.getPendingAction(userId, action.getId());
         return (current == null ? action : current);
      }
      if(TranscriptRedactor.containsRedactionToken(stored.getParamsJson())
         && !runtime.getPendingActionPayloads().has(action.getId(), userId, now))
      {
         String reason = "Classified values were removed. Make this change in the application.";
         try
         {
            store.decidePendingAction(userId, action.getId(), AssistantPendingAction.STATUS_REJECTED, reason, now);
         }
         catch(AssistantStore.DecidedButNotMarked e)
         {
            LOG.warn("A redacted pending assistant action without an in-memory payload could not be marked REJECTED; it can no longer be confirmed", logPair("pendingActionId", action.getId()));
            action.setStatus(AssistantPendingAction.STATUS_REJECTED);
            action.setResultSummary(reason);
            return (action);
         }
         AssistantPendingAction current = store.getPendingAction(userId, action.getId());
         return (current == null ? action : current);
      }
      return (stored);
   }



   /*******************************************************************************
    ** End the confirmed changes that were left RUNNING: claimed more than
    ** {@link #ABANDONED_AFTER} ago with no end recorded (the server stopped
    ** while one ran). Each becomes FAILED with "outcome unknown, check the
    ** record" and gets its tool-call log row, so the person and the operator
    ** see that a change may or may not have been made; its claim stays, so it
    ** can never run again. For the retention process, which then removes the
    ** action (and what it stored of the record before the change) with every
    ** other decided action once it is older than approvalRetentionDays. Runs
    ** with the session in context, which must see every person's rows (the
    ** scheduler's, or an administrator's). Returns how many were ended.
    *******************************************************************************/
   public int failAbandonedActions(Instant now) throws QException
   {
      Instant claimedBefore = now.minus(ABANDONED_AFTER);
      int     failed        = 0;
      Integer afterId       = 0;
      while(true)
      {
         List<AssistantPendingAction> batch = store.listPendingActionsRunningSince(claimedBefore, afterId, ABANDONED_BATCH);
         for(AssistantPendingAction action : batch)
         {
            afterId = action.getId();
            if(!store.failAbandonedPendingAction(action.getId(), claimedBefore, ABANDONED_SUMMARY))
            {
               continue;
            }
            failed++;
            LOG.warn("A confirmed assistant action was left RUNNING and is now FAILED: its outcome is unknown", logPair("pendingActionId", action.getId()), logPair("tool", action.getToolName()),
               logPair("table", action.getTableName()));
            try
            {
               store.insert(new AssistantToolCall()
                  .withTurnId(action.getTurnId())
                  .withClientChannel(CHANNEL + (action.getTurnId() == null ? "" : "/" + action.getTurnId()))
                  .withConversationId(action.getConversationId())
                  .withUserId(action.getUserId())
                  .withToolCallId(action.getToolCallId())
                  .withToolName(action.getToolName())
                  .withInputJson(pendingInputForLog(action))
                  .withOutcome(AiToolOutcome.ERROR.name())
                  .withTableName(action.getTableName())
                  .withDurationMs(0L)
                  .withResultSummary(truncate("Confirmed: " + ABANDONED_SUMMARY, 500))
                  .withUiApiOperation(action.getUiApiOperation())
                  .withPendingActionId(action.getId()));
            }
            catch(QException | RuntimeException e)
            {
               LOG.error("A confirmed assistant action that was left RUNNING was ended as FAILED but its tool-call log row could not be written", logPair("pendingActionId", action.getId()),
                  logPair("tool", action.getToolName()), logPair("errorClass", e.getClass().getSimpleName()));
            }
         }
         if(batch.size() < ABANDONED_BATCH)
         {
            return (failed);
         }
      }
   }



   /*******************************************************************************
    ** Run a claimed action's write as the confirming person. Never throws: a
    ** tool that throws, or stored values that cannot be read, is a fixed ERROR
    ** outcome (what went wrong is only in the log).
    *******************************************************************************/
   private UiApiToolbox.Outcome runClaimed(SignedInPerson person, AssistantPendingAction action, PolicyService.ToolPolicy policy, String effectiveParams, TranscriptRedactor redactor)
   {
      try
      {
         Map<String, Object> values = effectiveParams == null ? Map.of() : JsonUtils.toObject(effectiveParams, new TypeReference<Map<String, Object>>() {});
         if(redactor != null && action.getTableName() != null)
         {
            redactor.input(Map.of("table", action.getTableName(), "values", values));
         }
         QSession             session = person.session();
         UiApiToolbox.Context context = UiApiToolbox.Context.of(PERMIT, session.getUuid(), session.getValue(QSession.VALUE_KEY_USER_TIMEZONE), gateway, policy, null,
            person.credentials(), action.getTurnId() == null ? null : String.valueOf(action.getTurnId()));
         AssistantTool        tool    = registry.find(action.getToolName());
         UiApiToolbox.Outcome outcome = tool == null ? UiApiToolbox.notAWriteTool(action.getToolCallId(), action.getToolName(), action.getTableName())
            : tool.executeConfirmed(ConfirmedToolCall.of(PERMIT, session, context, action.getToolCallId(), action.getToolName(), action.getTableName(), action.getRecordId(), values, person.userId(),
               action.getRecordVersion()));
         if(outcome != null && outcome.getResult() != null)
         {
            return (outcome);
         }
         LOG.warn("A confirmed assistant action's tool gave no result", logPair("pendingActionId", action.getId()), logPair("tool", action.getToolName()));
      }
      catch(Exception e)
      {
         LOG.warn("A confirmed assistant action threw", logPair("pendingActionId", action.getId()), logPair("tool", action.getToolName()), logPair("errorClass", e.getClass().getSimpleName()));
      }
      return (failedOutcome(action, "The change failed unexpectedly. Check the record before trying again."));
   }



   /*******************************************************************************
    ** The fixed ERROR outcome of a claimed action that did not give one itself.
    *******************************************************************************/
   private static UiApiToolbox.Outcome failedOutcome(AssistantPendingAction action, String message)
   {
      AiToolResult failed = new AiToolResult().withToolCallId(action.getToolCallId()).withToolName(action.getToolName()).withTableName(action.getTableName())
         .withOutcome(AiToolOutcome.ERROR).withSummary("Failed").withModelContent(message);
      failed.setDurationMs(0L);
      return (UiApiToolbox.Outcome.of(failed, null, null, null));
   }



   /*******************************************************************************
    ** The tool's audit restrictions also apply to confirmed and abandoned
    ** actions. A retired tool can no longer tell us what is safe to retain.
    *******************************************************************************/
   private String pendingInputForLog(AssistantPendingAction action)
   {
      AssistantTool tool = registry.find(action.getToolName());
      if(tool == null)
      {
         return ("{}");
      }
      try
      {
         String input = action.getParamsJson() == null ? "{}" : action.getParamsJson();
         return (truncate(tool.forLog(inputRedactor.redact(input, new HashSet<>())), 4000));
      }
      catch(RuntimeException unavailable)
      {
         return ("{}");
      }
   }



   /*******************************************************************************
    ** Mark a claimed action EXECUTED or FAILED and write its tool-call log row.
    ** The row is written even when the mark fails. A confirmed write may have
    ** changed data, so a mark or a row that cannot be written is an ERROR in
    ** the log for the operator, never only a warning; the person still gets the
    ** outcome of their change. Never throws; answers whether the change was
    ** made.
    *******************************************************************************/
   private boolean finishClaimed(AssistantPendingAction action, String userId, UiApiToolbox.Outcome outcome)
   {
      AiToolResult result = outcome.getResult();
      boolean      ok     = result.getOutcome() == AiToolOutcome.OK;
      try
      {
         store.finishPendingAction(action.getId(), ok ? AssistantPendingAction.STATUS_EXECUTED : AssistantPendingAction.STATUS_FAILED, outcome.getHttpStatus(), truncate(result.getSummary(), 500));
      }
      catch(QException | RuntimeException e)
      {
         LOG.error("A confirmed assistant action ran but its status could not be recorded; it is left RUNNING", logPair("pendingActionId", action.getId()),
            logPair("tool", action.getToolName()), logPair("outcome", outcomeName(result)), logPair("errorClass", e.getClass().getSimpleName()));
      }
      finally
      {
         try
         {
            store.insert(new AssistantToolCall()
               .withTurnId(action.getTurnId())
               .withClientChannel(CHANNEL + (action.getTurnId() == null ? "" : "/" + action.getTurnId()))
               .withConversationId(action.getConversationId())
               .withUserId(userId)
               .withToolCallId(action.getToolCallId())
               .withToolName(action.getToolName())
               .withInputJson(pendingInputForLog(action))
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
         catch(QException | RuntimeException e)
         {
            LOG.error("A confirmed assistant action ran but its tool-call log row could not be written", logPair("pendingActionId", action.getId()),
               logPair("tool", action.getToolName()), logPair("outcome", outcomeName(result)), logPair("errorClass", e.getClass().getSimpleName()));
         }
      }
      return (ok);
   }



   /*******************************************************************************
    ** The tool-call log row of a call, for the turn engine: of
    ** {@link #execute}'s outcome, or of the result the engine gave instead of
    ** running or finishing the call (its own time limit, a stop). The service
    ** takes the person from the call, checks the scope's conversation and turn
    ** are theirs (a row never names another person's), works out the channel
    ** and redacts the input itself; the caller passes nothing it has prepared.
    **
    ** It never throws, so one row that cannot be written does not cost the
    ** rows after it: the answer says whether the row was written. A row that
    ** could not be written is reported here, as an ERROR when the call left
    ** something behind (a proposed write, an audited change). Package-private,
    ** like {@link #execute}: no class outside this package can write a row for
    ** a call that did not run.
    *******************************************************************************/
   boolean log(ToolCall call, ToolCallScope scope, ToolCallOutcome outcome)
   {
      try
      {
         writeRow(call, scope, outcome);
         return (true);
      }
      catch(QException | RuntimeException e)
      {
         reportUnlogged(call, scope, outcome, e);
         return (false);
      }
   }



   /*******************************************************************************
    ** Write the tool-call log row of a call, as its person.
    *******************************************************************************/
   private void writeRow(ToolCall call, ToolCallScope scope, ToolCallOutcome outcome) throws QException
   {
      AssistantTool        tool   = registry.find(call.toolName());
      AiToolResult         result = outcome.result();
      UiApiToolbox.Outcome extras = outcome.extras();
      QSession             session = call.person().session();
      try(PersonsContext ignored = new PersonsContext(session))
      {
         AssistantSecurity.ownerKey(session, runtime.getConfig());
         Admission admission = admission(call.person(), scope);
         boolean   owned;
         String    channel;
         admission.lock.lock();
         try
         {
            owned = admission.owned;
            channel = admission.channel;
         }
         finally
         {
            admission.lock.unlock();
         }
         String inputJson = inputRedactor.redact(JsonUtils.toJson(inputForLog(tool, call, result)), new HashSet<>());
         store.insert(new AssistantToolCall()
            .withTurnId(owned ? scope.turnId() : null)
            .withConversationId(owned ? scope.conversationId() : null)
            .withUserId(call.person().userId())
            .withToolCallId(call.toolCallId())
            .withToolName(call.toolName())
            .withClientChannel(channel)
            .withInputJson(tool == null ? inputJson : tool.forLog(inputJson))
            .withOutcome(outcomeName(result))
            .withPermissionCheck(result.getPermissionCheck())
            .withTableName(result.getTableName())
            .withProcessName(result.getProcessName())
            .withWidgetName(result.getWidgetName())
            .withRowCount(result.getRowCount())
            .withDurationMs(result.getDurationMs())
            .withResultSummary(summary(call.toolName(), result))
            .withResultJson(tool == null ? result.getModelContent() : tool.forLog(result.getModelContent()))
            .withRedactionsJson(result.getRedactions() == null || result.getRedactions().isEmpty() ? null : JsonUtils.toJson(result.getRedactions()))
            .withUiApiOperation(extras == null ? (tool == null ? null : tool.operationWithoutDetail()) : extras.getOperation())
            .withHttpStatus(extras == null ? null : extras.getHttpStatus())
            .withAuditHref(extras == null ? null : extras.getAuditHref())
            .withPendingActionId(extras == null ? null : extras.getPendingActionId()));
      }
   }



   /*******************************************************************************
    ** What the row keeps as the call's input, before it is redacted. A tool
    ** that throws while saying what to keep costs the input, not the row.
    *******************************************************************************/
   private static Map<String, Object> inputForLog(AssistantTool tool, ToolCall call, AiToolResult result)
   {
      if(tool == null)
      {
         return (call.input() == null ? Map.of() : call.input());
      }
      try
      {
         Map<String, Object> input = tool.inputForLog(call.input(), result);
         return (input == null ? Map.of() : input);
      }
      catch(RuntimeException e)
      {
         LOG.warn("A tool could not say what its log row keeps as input; the row keeps none", logPair("tool", call.toolName()), logPair("errorClass", e.getClass().getSimpleName()));
         return (Map.of());
      }
   }



   /*******************************************************************************
    ** Say that a call has no log row. A call that left something behind (a
    ** proposed write, an audited change) is an ERROR for the operator; a call
    ** that changed nothing is a warning.
    *******************************************************************************/
   private static void reportUnlogged(ToolCall call, ToolCallScope scope, ToolCallOutcome outcome, Exception e)
   {
      UiApiToolbox.Outcome extras  = outcome == null ? null : outcome.extras();
      boolean              changed = extras != null && (extras.getPendingActionId() != null || extras.getAuditHref() != null);
      String               message = changed ? "An assistant tool call that changed data has no tool-call log row: the row could not be written" : "Could not record assistant tool call";
      if(changed)
      {
         LOG.error(message, logPair("tool", call.toolName()), logPair("toolCallId", call.toolCallId()), logPair("turnId", scope == null ? null : scope.turnId()),
            logPair("pendingActionId", extras.getPendingActionId()), logPair("audited", extras.getAuditHref() != null), logPair("errorClass", e.getClass().getSimpleName()));
      }
      else
      {
         LOG.warn(message, logPair("tool", call.toolName()), logPair("toolCallId", call.toolCallId()), logPair("turnId", scope == null ? null : scope.turnId()),
            logPair("errorClass", e.getClass().getSimpleName()));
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
    **
    *******************************************************************************/
   private static String truncate(String value, int max)
   {
      return (value == null || value.length() <= max ? value : value.substring(0, max));
   }
}
