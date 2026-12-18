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


import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.SignedInPerson;
import com.kingsrook.qbits.assistant.attachments.AttachmentService;
import com.kingsrook.qbits.assistant.model.AssistantConversation;
import com.kingsrook.qbits.assistant.model.AssistantMessage;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantScheduledTask;
import com.kingsrook.qbits.assistant.model.AssistantTurn;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.persistence.TranscriptRedactor;
import com.kingsrook.qbits.assistant.provider.RegistryModelProvider;
import com.kingsrook.qbits.assistant.scheduled.ScheduledTurn;
import com.kingsrook.qbits.assistant.spi.AssistantModelProvider;
import com.kingsrook.qbits.assistant.spi.CacheHint;
import com.kingsrook.qbits.assistant.spi.ModelCapabilities;
import com.kingsrook.qbits.assistant.spi.ModelEventListener;
import com.kingsrook.qbits.assistant.spi.ModelMessage;
import com.kingsrook.qbits.assistant.spi.ModelPart;
import com.kingsrook.qbits.assistant.spi.ModelPricing;
import com.kingsrook.qbits.assistant.spi.ModelProviderException;
import com.kingsrook.qbits.assistant.spi.ModelRequest;
import com.kingsrook.qbits.assistant.spi.ModelResponse;
import com.kingsrook.qbits.assistant.spi.ModelUsage;
import com.kingsrook.qbits.assistant.spi.StreamHandle;
import com.kingsrook.qbits.assistant.tools.PresentResultsTool;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.ToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallScope;
import com.kingsrook.qqq.backend.core.actions.ai.AiRecordRef;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolCall;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.context.CapturedContext;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.logging.QLogger;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.security.DataClassification;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;
import com.kingsrook.qqq.backend.core.utils.StringUtils;
import static com.kingsrook.qqq.backend.core.logging.LogUtils.logPair;


/*******************************************************************************
 ** The agent loop of one turn (spec 2.5). Runs on its own thread with the
 ** requesting user's session in QContext:
 **
 ** 1. Build the request (ContextBuilder) and stream the model's answer;
 **    text deltas become text.delta events (thinking is never forwarded).
 ** 2. For tool_use blocks: run them through the AiToolKernel under the
 **    user's session - independent calls in parallel, at most
 **    maxParallelToolCalls at once - and return ALL results in ONE user
 **    message (errors as is_error tool_results). Each call is audited.
 ** 3. Repeat until the model answers without tools, or a limit stops it:
 **    maxToolCallsPerTurn, maxTurnSeconds, the hard budget, a user cancel
 **    or the kill switch (checked before every model call and every tool
 **    step, so a flipped switch stops the turn within one step).
 ** 4. Persist the assistant message parts, turn accounting, tool calls and
 **    usage; emit usage and message.end.
 **
 ** Events go to the in-memory log at once (live SSE readers) and to the
 ** assistantTurnEvent table from this thread (replay). Logs never contain
 ** message content.
 *******************************************************************************/
public class TurnEngine implements Runnable
{
   private static final QLogger LOG = QLogger.getLogger(TurnEngine.class);

   public static final String SUPERSEDED_TEXT = "Stopped because you asked something else.";
   public static final String TIMEOUT_TEXT = "The assistant took too long to answer, so it was stopped. Ask again.";
   public static final String RESTART_TEXT = "The server restarted while answering. Ask again.";

   private static final int TEXT_FLUSH_CHARS      = 48;
   private static final long TEXT_FLUSH_MILLIS    = 120;

   ///////////////////////////////////////////////////////////////////////////
   // how long a batch waits, in all, for tool calls it stopped waiting for  //
   // (a time limit, a stop) to say what they did, so their log rows are of  //
   // the real outcome                                                       //
   ///////////////////////////////////////////////////////////////////////////
   private static final long CUT_SHORT_GRACE_MILLIS = 1000;

   private static final Set<AiToolOutcome> ERROR_OUTCOMES = Set.of(AiToolOutcome.DENIED, AiToolOutcome.NOT_FOUND, AiToolOutcome.INVALID_INPUT, AiToolOutcome.ERROR);

   private final ToolCallScope              toolScope = new TurnToolScope();
   private ExtensionReplies                 extensionReplies;

   public static final String STATUS_INCOMPLETE = "INCOMPLETE";

   static final String CUT_OFF_RESULT = "Not run: this tool call was cut off at the output limit of one reply before it was complete, so nothing was done for it. "
      + "Issue it again by itself, with only the input it needs. Do not repeat the calls that did run.";
   static final String CONTINUE_TEXT  = "[Your reply stopped at the output limit of one reply. Go on from exactly where it stopped; do not repeat what you already wrote, and finish briefly.]";
   static final String UNFINISHED_NOTE = "[This answer stopped at the output limit before it was finished. The steps listed for it did run; anything else it was about to do did not.]";
   static final String ANSWER_FULL_NOTE = "[This answer already shows the user as many records as one answer shows; more are not shown. Do not open records one by one: "
      + "say how many there are, name a few, and offer the full list.]";

   private final Set<String> chipsShown = new LinkedHashSet<>();
   private final Set<String> cardsShown = new LinkedHashSet<>();

   ///////////////////////////////////////////////////////////////////////////
   // the addresses the application gave in this turn: an answer keeps only //
   // those (see AnswerLinks)                                               //
   ///////////////////////////////////////////////////////////////////////////
   private final AnswerLinks links = new AnswerLinks();
   private boolean           answerIsFull;
   private boolean           toldAnswerIsFull;
   private int               ceilingHits;
   private int               cutOffCalls;
   private final AssistantRuntime           runtime;
   private final AssistantQBitConfig        config;
   private final AssistantStore             store;
   private final QSession                   session;
   private final String                     userId;
   private final AssistantConversation      conversation;
   private final AssistantMessage           userMessage;
   private final AssistantMessage           assistantMessage;
   private final AssistantTurn              turn;
   private final String                     userText;
   private final Map<String, Object>        pageContext;
   private final PolicyService.EffectivePolicy policy;
   private final RunningTurn                running;
   private final String                     softBudgetNotice;

   private final MessageParts               parts         = new MessageParts();
   private final ModelUsage                 usage         = new ModelUsage();
   private final List<String>               requestIds    = new ArrayList<>();
   private final ConcurrentLinkedQueue<TurnEvent> toPersist = new ConcurrentLinkedQueue<>();
   private final StringBuilder              textBuffer    = new StringBuilder();
   private long                             lastTextFlush = System.currentTimeMillis();

   private AssistantScheduledTask scheduledTask;
   private PolicyService.ToolPolicy toolPolicy;

   private Instant startedAt;
   private Instant deadline;
   private int     toolCallCount  = 0;
   private int     modelCallCount = 0;
   private long    costMicros     = 0;

   private TurnClassification classification;
   private FallbackChain fallback;
   private ProviderService.Active active;
   private String                 model;
   private ProviderService.Active budgetOrigin;

   private volatile boolean finished = false;

   ///////////////////////////////////////////////////////////////////////////
   // Terminal-event bookkeeping, shared with the finalize guard. The guard  //
   // ends the live stream when the database will not let finish() reach     //
   // message.end, so these must be usable without the engine's monitor.     //
   ///////////////////////////////////////////////////////////////////////////
   private final CountDownLatch      finishedLatch = new CountDownLatch(1);
   private final AtomicBoolean       streamEnded   = new AtomicBoolean();
   private final AtomicBoolean       errorEmitted  = new AtomicBoolean();

   ///////////////////////////////////////////////////////////////////////////
   // The watchdog's database duties (heartbeat, cancel poll, kill switch)  //
   // run on one bounded worker at a time, never on the watchdog thread      //
   ///////////////////////////////////////////////////////////////////////////
   private final AtomicReference<Thread> housekeeper = new AtomicReference<>();
   private volatile long                 housekeeperStartedNanos;
   private SignedInPerson person;
   private volatile TranscriptRedactor transcript;
   private boolean engineRunning;



   /*******************************************************************************
    ** Everything a turn needs; the rows are already persisted by the API.
    *******************************************************************************/
   public TurnEngine(AssistantRuntime runtime, QSession session, String userId, AssistantConversation conversation, AssistantMessage userMessage, AssistantMessage assistantMessage,
      AssistantTurn turn, String userText, Map<String, Object> pageContext, PolicyService.EffectivePolicy policy, RunningTurn running, String softBudgetNotice)
   {
      this.runtime = runtime;
      this.config = runtime.getConfig();
      this.store = runtime.getStore();
      this.session = session;
      this.userId = userId;
      this.conversation = conversation;
      this.userMessage = userMessage;
      this.assistantMessage = assistantMessage;
      this.turn = turn;
      this.userText = userText;
      this.pageContext = pageContext;
      this.policy = policy;
      this.running = running;
      this.softBudgetNotice = softBudgetNotice;
      this.startedAt = turn.getStartedAt() == null ? runtime.getClock().instant() : turn.getStartedAt();
      this.deadline = startedAt.plusSeconds(config.getMaxTurnSeconds());
      running.setStartedAt(startedAt);
      running.setForceFinalizer(this::forceFinish);
   }



   /*******************************************************************************
    ** The signed-in person the turn runs for, as the route's session setup
    ** bound them: this turn's session with the credential of the request that
    ** started it, which the tools forward to the UI API. The engine never makes
    ** a person from a session itself: a turn without one runs no tool (the
    ** tool-call service refuses a call that names nobody). A person of another
    ** session is refused.
    *******************************************************************************/
   public TurnEngine withPerson(SignedInPerson person)
   {
      if(person == null || person.session() != session)
      {
         throw (new IllegalArgumentException("The turn's person must be the person of the turn's session."));
      }
      this.person = person;
      return (this);
   }



   /*******************************************************************************
    ** Continue the API's provisional transcript scope on the engine thread.
    *******************************************************************************/
   public TurnEngine withTranscript(TranscriptRedactor transcript)
   {
      this.transcript = transcript;
      return (this);
   }



   /*******************************************************************************
    ** Finalization may run before submission or on a watchdog/shutdown thread.
    ** Bind the same turn scope before any of those paths writes transcript content.
    *******************************************************************************/
   private synchronized void attachTranscript()
   {
      if(transcript == null)
      {
         transcript = new TranscriptRedactor(runtime.getQInstance(), config.getClassificationSource());
      }
      transcript.attach();
   }



   /*******************************************************************************
    ** Run the turn to completion. Never throws.
    *******************************************************************************/
   @Override
   public void run()
   {
      if(running.isFinalized())
      {
         return;
      }
      running.setEngineThread(Thread.currentThread());

      String status     = "COMPLETE";
      String stopReason = null;
      String errorCode  = null;
      String errorText  = null;

      try
      {
         QContext.init(runtime.getQInstance(), session);
         synchronized(this)
         {
            if(running.isFinalized())
            {
               return;
            }
            engineRunning = true;
            attachTranscript();
         }
         LOG.info("Assistant turn started", logPair("turnId", turn.getId()), logPair("conversationId", conversation.getId()), logPair("userId", userId),
            logPair("maxTurnSeconds", config.getMaxTurnSeconds()));
         startWatchdog();
         scheduledTask = runtime.getScheduledTurn().task(conversation.getId());
         if(conversation.getScheduledTaskId() != null && scheduledTask == null)
         {
            throw (new QException("Scheduled execution context is no longer available; start a new conversation."));
         }
         toolPolicy = scheduledTask == null ? policy.tools() : ScheduledTurn.tools(runtime, scheduledTask, policy.tools());
         ScheduledTurn.checkCost(runtime, conversation.getId(), turn.getId());
         classification = new TurnClassification(config.getClassificationSource(), conversation, pageContext);
         if(AttachmentService.hasAttachments(pageContext))
         {
            classification.attachedFiles(isHipaaMode());
         }
         store.saveClassification(userId, conversation.getId(), turn.getId(), classification);


         emit(TurnEvent.MESSAGE_START, map("turnId", turn.getId(), "conversationId", conversation.getId(), "userMessageId", userMessage.getId(), "messageId", assistantMessage.getId(), "startedAt", startedAt.toString()));
         if(softBudgetNotice != null)
         {
            notice("warning", softBudgetNotice);
         }
         persistPendingEvents();

         model = policy.mainModel();
         ModelRouter router = new ModelRouter(runtime);
         ModelRouter.Route route;
         try
         {
            phase("thinking", null);
            route = router.route(session, conversation, turn, userText, pageContext, policy, classification, running, deadline, text -> notice("warning", text));
         }
         finally
         {
            usage.add(router.accounting().usage());
            costMicros += router.accounting().costMicros();
            modelCallCount += router.accounting().calls();
         }
         active = route.active();
         fallback = new FallbackChain(runtime, classification, turn, text -> notice("warning", text));
         if(active == null)
         {
            throw (new ModelProviderException(ModelProviderException.Kind.AUTHENTICATION, null, "No usable assistant provider is configured."));
         }
         model = active.model();
         budgetOrigin = active;
         AssistantModelProvider provider = active.provider();
         ModelCapabilities      caps     = provider.getCapabilities(model);

         List<AssistantMessage> history = new ArrayList<>();
         for(AssistantMessage message : store.listMessages(userId, conversation.getId(), userMessage.getId(), config.getHistoryMessageLimit()))
         {
            if("COMPLETE".equals(message.getStatus()))
            {
               history.add(message);
            }
            else if(STATUS_INCOMPLETE.equals(message.getStatus()))
            {
               ////////////////////////////////////////////////////////////////
               // an answer that stopped at the output ceiling: what it said //
               // and did is part of the conversation, so "continue" goes on //
               // from it. Only this request's copy is marked                //
               ////////////////////////////////////////////////////////////////
               message.setPartsJson(MessageParts.fromJson(message.getPartsJson()).addText("\n" + UNFINISHED_NOTE).toJson());
               history.add(message);
            }
         }
         List<ModelPart> contextParts = new ArrayList<>();
         annotateDecidedActions(history, contextParts);

         String                  appName = runtime.appNameFor(pageContext);
         ProfileService.Persona  persona = runtime.getProfileService().persona(session, appName, scheduledTask == null ? null : scheduledTask.getProfileId());
         String                  profileText = ProfileService.instructions(persona, runtime.getProfileService().relevantSkills(persona.profileId(), userText, appName));
         ///////////////////////////////////////////////////////////////////////
         // files attached to this question: read as the user, sniffed and    //
         // bounded; a file that cannot be read becomes a notice, never an    //
         // error of the turn                                                 //
         ///////////////////////////////////////////////////////////////////////
         AttachmentService.Prepared attachments = AttachmentService.Prepared.none();
         if(AttachmentService.hasAttachments(pageContext))
         {
            attachments = runtime.getAttachmentService().prepare(pageContext, caps);
            attachments.notices().forEach(text -> notice("warning", text));
         }
         contextParts.addAll(attachments.parts());
         ModelRequest request = runtime.getContextBuilder().build(session, model, route.effort(), history, userText, pageContext, toolPolicy, profileText,
            turn.getId() == null ? null : String.valueOf(turn.getId()), contextParts, person == null ? null : person.credentials());
         request.setMaxTokens(outputCeiling(config, active.row() == null ? null : active.row().getMaxOutputTokensPerRequest()));

         ///////////////////////////////////////////////////////////////////////
         // what the model is given before it writes anything: the addresses  //
         // in the conversation so far and on the page the person is on       //
         ///////////////////////////////////////////////////////////////////////
         request.getSystem().forEach(block -> links.given(block.getText()));
         request.getMessages().forEach(message -> message.getParts().forEach(part -> links.given(part.getText())));
         if(caps != null && Boolean.FALSE.equals(caps.getParallelToolCalls()))
         {
            request.setParallelToolCalls(false);
         }

         extensionReplies = new ExtensionReplies(config, request, userText);
         boolean toolLimitReached = false;
         while(true)
         {
            Stop stop = checkStop();
            if(stop != null)
            {
               status = stop.status;
               errorCode = stop.errorCode;
               errorText = stop.message;
               stopReason = stop.stopReason;
               break;
            }

            ModelResponse response = fallback.call(request, () -> active, selected -> callModelWithStrictFallback(selected, request));
            stopReason = response.getStopReason();
            ScheduledTurn.checkCost(runtime, conversation.getId(), turn.getId());

            if(ModelResponse.STOP_CANCELLED.equals(stopReason))
            {
               Stop cancelStop = cancelledStop();
               status = cancelStop.status;
               errorCode = cancelStop.errorCode;
               errorText = cancelStop.message;
               break;
            }

            PolicyService.BudgetStatus budget = runtime.getPolicyService().checkConfiguredBudget(policy, userId, usage.billableTokens(), costMicros);
            if(budget.hardExceeded())
            {
               status = "ERROR";
               errorCode = "BUDGET";
               errorText = budget.message();
               break;
            }

            if(ModelResponse.STOP_REFUSAL.equals(stopReason))
            {
               notice("warning", "The assistant declined to answer this request.");
               break;
            }
            if(ModelResponse.STOP_CONTEXT.equals(stopReason))
            {
               notice("warning", "This conversation is too long for the assistant. Start a new conversation.");
               break;
            }

            ///////////////////////////////////////////////////////////////////////
            // a reply that stopped at the output ceiling: the tool calls it     //
            // had completely formed are run like any other, the one it was      //
            // still writing never is, and the turn goes on from there for a     //
            // bounded number of times. It never ends COMPLETE with work cut off //
            ///////////////////////////////////////////////////////////////////////
            boolean         cutOff      = ModelResponse.STOP_MAX_TOKENS.equals(stopReason);
            List<ModelPart> toolUses    = response.getToolUses();
            Set<String>     unfinished  = cutOff ? unfinishedToolUses(response) : Set.of();
            boolean         mayContinue = true;
            if(cutOff)
            {
               ceilingHits++;
               cutOffCalls += unfinished.size();
               mayContinue = ceilingHits <= (config.getMaxOutputContinuations() == null ? 0 : config.getMaxOutputContinuations());
            }
            if(toolUses.isEmpty())
            {
               if(!cutOff)
               {
                  if(scheduledTask == null && !toolLimitReached && toolCallCount < config.getMaxToolCallsPerTurn() && extensionReplies.retry(request))
                  {
                     continue;
                  }
                  if(extensionReplies.incomplete())
                  {
                     status = "ERROR";
                     errorCode = "TOOL_RESPONSE";
                     errorText = extensionReplies.notice();
                  }
                  else if(extensionReplies.notice() != null)
                  {
                     notice("info", extensionReplies.notice());
                  }
                  break;
               }
               if(!mayContinue || response.getParts() == null || response.getParts().isEmpty())
               {
                  status = STATUS_INCOMPLETE;
                  notice("warning", cutOffText());
                  break;
               }
               for(ModelMessage message : request.getMessages())
               {
                  message.setCacheHint(CacheHint.NONE);
               }
               request.getMessages().add(new ModelMessage().withRole(ModelMessage.Role.ASSISTANT).withParts(new ArrayList<>(response.getParts())).withProviderState(response.getProviderState()));
               request.getMessages().add(new ModelMessage().withRole(ModelMessage.Role.USER).withParts(new ArrayList<>(List.of(ModelPart.text(CONTINUE_TEXT)))).withCacheHint(CacheHint.SHORT));
               continue;
            }
            if(toolLimitReached)
            {
               notice("warning", "The assistant stopped after " + toolCallCount + " steps (the limit per question). Ask a narrower question to continue.");
               stopReason = "tool_limit";
               break;
            }

            ModelMessage assistantTurnMessage = new ModelMessage().withRole(ModelMessage.Role.ASSISTANT).withParts(new ArrayList<>(response.getParts())).withProviderState(response.getProviderState());
            request.getMessages().add(assistantTurnMessage);

            stop = checkStop();
            if(stop != null)
            {
               status = stop.status;
               errorCode = stop.errorCode;
               errorText = stop.message;
               stopReason = stop.stopReason;
               break;
            }

            ToolBatch batch = executeTools(toolUses, unfinished);
            toolLimitReached = batch.limitReached;

            for(ModelMessage message : request.getMessages())
            {
               message.setCacheHint(CacheHint.NONE);
            }
            ModelMessage results = new ModelMessage().withRole(ModelMessage.Role.USER).withParts(batch.results).withCacheHint(CacheHint.SHORT);
            request.getMessages().add(results);

            if(batch.cancelled)
            {
               Stop cancelStop = cancelledStop();
               status = cancelStop.status;
               errorCode = cancelStop.errorCode;
               errorText = cancelStop.message;
               stopReason = ModelResponse.STOP_CANCELLED;
               break;
            }
            if(cutOff && !mayContinue)
            {
               status = STATUS_INCOMPLETE;
               notice("warning", cutOffText());
               break;
            }
         }
      }
      catch(BudgetService.Blocked e)
      {
         status = "ERROR";
         errorCode = "BUDGET";
         errorText = e.getMessage();
      }
      catch(TurnDataRouting.Blocked e)
      {
         status = "ERROR";
         errorCode = e.getBlock().errorCode();
         errorText = e.getBlock().reason();
      }
      catch(ModelProviderException e)
      {
         status = "ERROR";
         errorCode = e.getKind() == ModelProviderException.Kind.TIMEOUT ? "TIMEOUT" : "PROVIDER";
         errorText = e.getKind() == ModelProviderException.Kind.TIMEOUT
            ? "The assistant took too long to answer."
            : (e.isRetryable() ? "The AI service is busy or unavailable right now. Try again in a moment." : "The AI service could not answer this request.");
         if(!isHipaaMode() && !e.isRetryable() && e.getProviderMessage() != null && session.hasPermission(AssistantQBitConfig.ADMIN_PERMISSION))
         {
            //////////////////////////////////////////////////////////////
            // administrators see the provider's own (sanitized) reason //
            //////////////////////////////////////////////////////////////
            errorText += " The provider said: " + UsageRecorder.errorText(e);
         }
         LOG.warn("Assistant model call failed", logPair("turnId", turn.getId()), logPair("kind", e.getKind()), logPair("httpStatus", e.getHttpStatus()),
            logPair("errorType", hipaaSafe(e.getProviderErrorType())), logPair("errorMessage", hipaaSafe(e.getProviderMessage())), logPair("requestId", hipaaSafe(e.getRequestId())));
      }
      catch(InterruptedException e)
      {
         Thread.currentThread().interrupt();
         status = "CANCELLED";
         stopReason = ModelResponse.STOP_CANCELLED;
      }
      catch(Exception | Error e)
      {
         ////////////////////////////////////////////////////////////////////
         // Errors too (a missing class, a linkage problem): otherwise the //
         // executor swallows them and the turn ends "COMPLETE" and empty  //
         ////////////////////////////////////////////////////////////////////
         status = "ERROR";
         errorCode = "INTERNAL";
         errorText = "Something went wrong while answering. Try again.";
         LOG.warn("Assistant turn failed", hipaaSafe(e), logPair("turnId", turn.getId()));
      }
      finally
      {
         // Clear interruption while persisting the terminal state.
         boolean interrupted = Thread.interrupted();
         if(running.isCancelled())
         {
            Stop stop = cancelledStop();
            status = stop.status();
            stopReason = stop.stopReason();
            errorCode = stop.errorCode();
            errorText = stop.message();
         }
         try
         {
            finish(status, stopReason, errorCode, errorText);
         }
         finally
         {
            if(transcript != null)
            {
               transcript.close();
            }
            if(interrupted)
            {
               Thread.currentThread().interrupt();
            }
            QContext.clear();
         }
      }
   }



   /*******************************************************************************
    ** Enforce a hard deadline even if a provider or the database is wedged, and
    ** renew the lease, poll cancellation and the kill switch with the user's own
    ** session.
    **
    ** The deadline is checked first on every tick and touches no database: a
    ** connection pool with every connection checked out blocks callers forever,
    ** so anything that reads or writes the database runs on a separate, bounded
    ** worker (see tickHousekeeping) and can never stop this thread from
    ** cancelling and finalizing the turn.
    *******************************************************************************/
   private void startWatchdog()
   {
      long heartbeatMillis = config.getTurnHeartbeatSeconds() * 1000L;
      long pollMillis = Math.min(heartbeatMillis, config.getKillSwitchPollMillis() == null ? 2000 : config.getKillSwitchPollMillis());
      Thread.ofVirtual().name("assistant-watchdog-" + turn.getId()).start(() ->
      {
         long lastHeartbeat = System.nanoTime();
         try
         {
            QContext.init(runtime.getQInstance(), session);
            while(!running.isFinalized())
            {
               Thread.sleep(pollMillis);
               if(running.isFinalized())
               {
                  break;
               }
               enforceDeadline();
               if(running.isFinalized())
               {
                  break;
               }
               boolean heartbeatDue = System.nanoTime() - lastHeartbeat >= heartbeatMillis * 1_000_000L;
               if(tickHousekeeping(heartbeatDue, heartbeatMillis) && heartbeatDue)
               {
                  lastHeartbeat = System.nanoTime();
               }
            }
         }
         catch(InterruptedException e)
         {
            Thread.currentThread().interrupt();
         }
         catch(Exception | Error e)
         {
            LOG.warn("Assistant watchdog stopped unexpectedly", hipaaSafe(e), logPair("turnId", turn.getId()));
         }
         finally
         {
            QContext.clear();
         }
      });
   }



   /*******************************************************************************
    ** The deadline and the force-finalize grace period. No database access.
    *******************************************************************************/
   private void enforceDeadline()
   {
      Instant now = runtime.getClock().instant();
      if(!now.isBefore(deadline) && !running.isCancelled())
      {
         LOG.warn("Assistant turn passed its deadline; cancelling", logPair("turnId", turn.getId()), logPair("phase", running.getPhase()),
            logPair("tool", running.getToolName()), logPair("maxTurnSeconds", config.getMaxTurnSeconds()));
         cancelWithoutBlocking("TIMEOUT");
      }
      if(!now.isBefore(deadline.plusSeconds(config.getTurnForceFinalizeGraceSeconds()))
         || running.cancelGraceElapsed(config.getTurnForceFinalizeGraceSeconds()))
      {
         LOG.warn("Assistant watchdog is finalizing the turn", logPair("turnId", turn.getId()), logPair("phase", running.getPhase()),
            logPair("tool", running.getToolName()), logPair("cancelReason", running.getCancelReason()), logPair("modelCalls", modelCallCount),
            logPair("toolCalls", toolCallCount), logPair("graceSeconds", config.getTurnForceFinalizeGraceSeconds()));
         Stop stop = running.isCancelled() ? cancelledStop() : new Stop("ERROR", "TIMEOUT", TIMEOUT_TEXT, "timeout");
         finish(stop.status(), stop.stopReason(), stop.errorCode(), stop.message());
      }
   }



   /*******************************************************************************
    ** Cancel on a throwaway thread: cancelling aborts the provider's stream,
    ** which is a call into code that may itself be wedged.
    *******************************************************************************/
   private void cancelWithoutBlocking(String reason)
   {
      Thread.ofVirtual().name("assistant-cancel-" + turn.getId()).start(() -> safely(() -> running.cancel(reason)));
   }



   /*******************************************************************************
    ** Start the database duties of one watchdog tick (the heartbeat when due,
    ** then the kill-switch poll) on a worker thread, unless the previous one is
    ** still running. A worker that has not returned after two heartbeat
    ** intervals is reported, interrupted and abandoned, so a database that
    ** stopped answering is visible and later ticks can try again.
    ** Returns whether a worker was started.
    *******************************************************************************/
   private boolean tickHousekeeping(boolean heartbeatDue, long heartbeatMillis)
   {
      Thread current = housekeeper.get();
      if(current != null)
      {
         long runningMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - housekeeperStartedNanos);
         if(runningMillis < 2 * heartbeatMillis)
         {
            return (false);
         }
         LOG.warn("Assistant heartbeat did not finish in time; the database may not be answering", logPair("turnId", turn.getId()),
            logPair("phase", running.getPhase()), logPair("blockedMillis", runningMillis));
         current.interrupt();
         housekeeper.compareAndSet(current, null);
      }

      housekeeperStartedNanos = System.nanoTime();
      Thread worker = Thread.ofVirtual().name("assistant-housekeeping-" + turn.getId()).unstarted(() ->
      {
         try
         {
            QContext.init(runtime.getQInstance(), session);
            if(heartbeatDue)
            {
               heartbeat();
            }
            if(runtime.getPolicyService().isKillSwitchOn())
            {
               runtime.cancelAll("KILL_SWITCH");
            }
         }
         catch(Exception | Error e)
         {
            LOG.warn("Assistant watchdog tick failed", hipaaSafe(e), logPair("turnId", turn.getId()));
         }
         finally
         {
            QContext.clear();
            housekeeper.compareAndSet(Thread.currentThread(), null);
         }
      });
      housekeeper.set(worker);
      worker.start();
      return (true);
   }



   /*******************************************************************************
    ** Renew only an active row, then observe persisted cancellation requests.
    ** Not synchronized on the engine: it does database I/O, and the engine's
    ** monitor must never be held across it.
    *******************************************************************************/
   private void heartbeat() throws QException
   {
      if(running.isFinalized())
      {
         return;
      }
      AssistantTurn row = store.getTurn(userId, turn.getId());
      if(row == null || !("RUNNING".equals(row.getStatus()) || "CANCELLING".equals(row.getStatus())))
      {
         safely(() -> running.cancel("USER"));
         finish(row == null ? "ERROR" : row.getStatus(), row == null ? "interrupted" : row.getStopReason(),
            row == null ? "INTERNAL" : row.getErrorCode(), null);
         return;
      }
      store.updateFields(AssistantTurn.TABLE_NAME, new QRecord().withValue("id", turn.getId())
         .withValue("heartbeatAt", runtime.getClock().instant()).withValue("phase", running.getPhase()));
      row = store.getTurn(userId, turn.getId());
      if(row != null && (row.getCancelRequestedAt() != null || "CANCELLING".equals(row.getStatus())))
      {
         running.cancel(row.getCancelReason() == null ? "USER" : row.getCancelReason());
      }
   }



   /*******************************************************************************
    ** Finalize from shutdown using the original authenticated user's context.
    *******************************************************************************/
   private void forceFinish(String reason)
   {
      try
      {
         QContext.init(runtime.getQInstance(), session);
         safely(() -> running.cancel(reason));
         Stop stop = "SHUTDOWN".equals(reason) ? new Stop("ERROR", "INTERRUPTED", RESTART_TEXT, "interrupted") : cancelledStop();
         finish(stop.status(), stop.stopReason(), stop.errorCode(), stop.message());
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** Why a turn stops.
    *******************************************************************************/
   private record Stop(String status, String errorCode, String message, String stopReason)
   {
   }



   /*******************************************************************************
    ** The results of one batch of tool calls.
    *******************************************************************************/
   private record ToolBatch(List<ModelPart> results, boolean limitReached, boolean cancelled)
   {
   }



   /*******************************************************************************
    ** Cancel, kill switch, time limit, or a cancel recorded by another replica.
    *******************************************************************************/
   private Stop checkStop()
   {
      if(running.isCancelled())
      {
         return (cancelledStop());
      }
      if(runtime.getPolicyService().isKillSwitchOn())
      {
         runtime.cancelAll("KILL_SWITCH");
         return (cancelledStop());
      }
      if(!runtime.getClock().instant().isBefore(deadline))
      {
         running.cancel("TIMEOUT");
         return (cancelledStop());
      }
      try
      {
         AssistantTurn row = store.getTurn(userId, turn.getId());
         if(row != null && "CANCELLING".equals(row.getStatus()))
         {
            running.cancel(row.getCancelReason() == null ? "USER" : row.getCancelReason());
            return (cancelledStop());
         }
      }
      catch(QException e)
      {
         LOG.debug("Could not re-read turn status", hipaaSafe(e));
      }
      return (null);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private Stop cancelledStop()
   {
      if("TIMEOUT".equals(running.getCancelReason()))
      {
         return (new Stop("ERROR", "TIMEOUT", TIMEOUT_TEXT, "timeout"));
      }
      if("SHUTDOWN".equals(running.getCancelReason()))
      {
         return (new Stop("ERROR", "INTERRUPTED", RESTART_TEXT, "interrupted"));
      }
      if("SUPERSEDED".equals(running.getCancelReason()))
      {
         return (new Stop("CANCELLED", null, SUPERSEDED_TEXT, ModelResponse.STOP_CANCELLED));
      }
      if("KILL_SWITCH".equals(running.getCancelReason()))
      {
         String reason = StringUtils.hasContent(policy.killSwitchReason()) ? " " + policy.killSwitchReason() : "";
         return (new Stop("CANCELLED", "KILL_SWITCH", "The assistant has been turned off by an administrator." + reason, ModelResponse.STOP_CANCELLED));
      }
      return (new Stop("CANCELLED", null, null, ModelResponse.STOP_CANCELLED));
   }



   /*******************************************************************************
    ** A model call; when the provider refuses the request because of its strict
    ** tool schemas, retry once (and for the rest of the turn) with no strict
    ** tools. The kernel validates every tool input either way.
    *******************************************************************************/
   private ModelResponse callModelWithStrictFallback(ProviderService.Active candidate, ModelRequest request) throws QException, ModelProviderException, InterruptedException
   {
      try
      {
         return (callModel(candidate, request));
      }
      catch(ModelProviderException e)
      {
         boolean anyStrict = request.getTools().stream().anyMatch(tool -> Boolean.TRUE.equals(tool.getStrict()));
         if(!e.isStrictSchemaRejected() || !anyStrict || fallback.hasOutput())
         {
            throw (e);
         }
         LOG.warn("Assistant provider refused the strict tool schemas; retrying without strict tools", logPair("turnId", turn.getId()), logPair("model", model),
            logPair("errorMessage", hipaaSafe(e.getProviderMessage())), logPair("requestId", hipaaSafe(e.getRequestId())));
         request.getTools().forEach(tool -> tool.setStrict(false));
         return (callModel(candidate, request));
      }
   }



   /*******************************************************************************
    ** One streamed model call.
    *******************************************************************************/
   private ModelResponse callModel(ProviderService.Active candidate, ModelRequest request) throws QException, ModelProviderException, InterruptedException
   {
      if(checkStop() != null)
      {
         return (new ModelResponse().withStopReason(ModelResponse.STOP_CANCELLED));
      }
      ScheduledTurn.checkCost(runtime, conversation.getId(), turn.getId());
      ///////////////////////////////////////////////////////////////////////
      // no model is called for a person with no spending limit in force:  //
      // asked before every call, with the budgets as they are now, so a   //
      // limit switched off during an answer stops it at its next step     //
      ///////////////////////////////////////////////////////////////////////
      if(!runtime.getBudgetService().limitInForce(userId, candidate, runtime.getPolicyService().current(true).budgets()))
      {
         throw (new BudgetService.Blocked(BudgetService.NO_LIMIT_MESSAGE));
      }
      PolicyService.BudgetStatus configuredBudget = runtime.getPolicyService().checkConfiguredBudget(policy, userId, usage.billableTokens(), costMicros);
      if(configuredBudget.hardExceeded())
      {
         throw (new BudgetService.Blocked(configuredBudget.message()));
      }
      classification.inherit(store.getConversation(userId, conversation.getId()));
      BudgetService.Decision budgetDecision = fallback.budget(budgetOrigin, candidate);
      budgetDecision.notices().forEach(text -> notice("warning", text));
      if(budgetDecision.stopped())
      {
         throw (new BudgetService.Blocked(budgetDecision.reason()));
      }
      ProviderService.Active selected = budgetDecision.active();
      if(!Objects.equals(active.providerId(), selected.providerId()) || !Objects.equals(active.model(), selected.model()))
      {
         active = selected;
         model = active.model();
         request.setModel(model);
         FallbackChain.neutralHistory(request);
         request.getTools().forEach(tool -> tool.setStrict(false));
         ModelCapabilities capabilities = active.provider().getCapabilities(model);
         if(capabilities != null && Boolean.FALSE.equals(capabilities.getParallelToolCalls()))
         {
            request.setParallelToolCalls(false);
         }
         request.setMaxTokens(outputCeiling(config, active.row() == null ? null : active.row().getMaxOutputTokensPerRequest()));
      }
      AssistantModelProvider provider = active.provider();
      Long selectedCap = ProviderService.capMicros(active.row());
      if(selectedCap != null && runtime.getProviderService().monthToDateCostMicros(active.providerId()) >= selectedCap)
      {
         throw (new BudgetService.Blocked("The assistant has reached this provider's monthly cost cap. Ask an administrator."));
      }
      ///////////////////////////////////////////////////////////////////////
      // providers stream on their own (virtual) threads, which have no     //
      // QContext: run the delta handler in the turn's context, so phase    //
      // and text events are recorded with the turn's instance and session //
      ///////////////////////////////////////////////////////////////////////
      CapturedContext turnContext = QContext.capture();
      ModelEventListener listener = new ModelEventListener()
      {
         @Override
         public void onTextDelta(String text)
         {
            if(QContext.getQInstance() != null)
            {
               phase("writing", null);
               bufferText(text);
               return;
            }
            QContext.withTemporaryContext(turnContext, () ->
            {
               phase("writing", null);
               bufferText(text);
            });
         }
      };

      Semaphore gate = runtime.getProviderService().gate(active.row());
      if(gate != null)
      {
         Duration wait = Duration.between(runtime.getClock().instant(), deadline);
         if(!gate.tryAcquire(Math.max(1, wait.toMillis()), TimeUnit.MILLISECONDS))
         {
            throw (new ModelProviderException(ModelProviderException.Kind.RATE_LIMITED, null, "The provider's concurrency limit was reached."));
         }
      }

      long          started  = System.nanoTime();
      ModelResponse response = null;
      try
      {
         TurnDataRouting.beforeModelCall(runtime, classification, turn, active);
         fallback.beforeCall(active);
         ModelCapabilities selectedCapabilities = provider.getCapabilities(model);
         if(selectedCapabilities == null || !Boolean.TRUE.equals(selectedCapabilities.getVision()))
         {
            AttachmentService.withoutImages(request);
         }
         modelCallCount++;
         phase("thinking", null);
         LOG.info("Assistant model call started", logPair("turnId", turn.getId()), logPair("call", modelCallCount), logPair("model", model),
            logPair("messages", request.getMessages().size()));
         var output = extensionReplies.output(listener);
         StreamHandle handle = provider.stream(request.copy(), fallback.listener(output));
         running.setCurrentHandle(handle);
         try
         {
            Duration remaining = Duration.between(runtime.getClock().instant(), deadline);
            response = handle.await(remaining.isNegative() ? Duration.ofMillis(1) : remaining);
            LOG.info("Assistant model call finished", logPair("turnId", turn.getId()), logPair("call", modelCallCount), logPair("model", model),
               logPair("stopReason", response.getStopReason()), logPair("toolUses", response.getToolUses().size()),
               logPair("durationMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)));
         }
         finally
         {
            running.setCurrentHandle(null);
            output.finish(response);
            flushText(true);
         }
      }
      catch(ModelProviderException e)
      {
         recordUsage(null, e, started);
         if(e.getPartialUsage() != null)
         {
            usage.add(e.getPartialUsage());
            costMicros += pricing().costMicros(e.getPartialUsage());
         }
         throw (e);
      }
      finally
      {
         if(gate != null)
         {
            gate.release();
         }
      }
      recordUsage(response, null, started);

      if(response.getUsage() != null)
      {
         usage.add(response.getUsage());
         costMicros += pricing().costMicros(response.getUsage());
      }
      if(response.getRequestId() != null)
      {
         requestIds.add(response.getRequestId());
      }
      persistPendingEvents();
      return (response);
   }



   /*******************************************************************************
    ** Tell the model what became of the actions earlier turns proposed. A
    ** proposal's own step only says "waiting for confirmation"; the user decides
    ** later, outside any turn. So each earlier answer that proposed something
    ** gets one line per action that is no longer waiting: done (with its
    ** result), failed, cancelled by the user, or expired. Only the copies of
    ** the messages used for this request change. Extension decisions go before
    ** the user's question, as data. Replaying them inside an Assistant message
    ** teaches some models to imitate approval instead of proposing the tool.
    ** Do not move a removed tool's result back into Assistant text when its
    ** extension can no longer identify the decision.
    *******************************************************************************/
   private void annotateDecidedActions(List<AssistantMessage> history, List<ModelPart> contextParts)
   {
      try
      {
         Map<Integer, StringBuilder> notes = new HashMap<>();
         Map<Integer, StringBuilder> decisions = new HashMap<>();
         Instant                      now   = runtime.getClock().instant();
         for(AssistantPendingAction action : store.listPendingActions(userId, conversation.getId()))
         {
            if(action.getTurnId() == null || action.getStatus() == null || !runtime.getToolCalls().hasProposalTool(action.getToolName()))
            {
               continue;
            }
            boolean overdue = AssistantPendingAction.STATUS_PENDING.equals(action.getStatus()) && action.getExpiresAt() != null && action.getExpiresAt().isBefore(now);
            String  what    = action.getSummary() == null ? "the proposed action" : action.getSummary();
            String  result  = ToolLabels.forModel(action.getToolName(), action.getResultSummary());
            String  line    = switch(overdue ? AssistantPendingAction.STATUS_EXPIRED : action.getStatus())
            {
               case AssistantPendingAction.STATUS_EXECUTED -> "The user confirmed it and it was done: " + what + (result == null ? "" : " (" + result + ")");
               case AssistantPendingAction.STATUS_FAILED -> "The user confirmed it but it failed: " + what + (result == null ? "" : " (" + result + ")");
               case AssistantPendingAction.STATUS_REJECTED -> "The user cancelled it; nothing changed: " + what;
               case AssistantPendingAction.STATUS_EXPIRED -> "It expired before the user confirmed it; nothing changed: " + what;
               default -> null;
            };
            if(line != null)
            {
               if(ExtensionHistory.owns(config, action.getToolName()))
               {
                  String status = overdue ? AssistantPendingAction.STATUS_EXPIRED : action.getStatus();
                  decisions.computeIfAbsent(action.getTurnId(), k -> new StringBuilder())
                     .append(ExtensionHistory.decision(action, status)).append("\n");
               }
               else
               {
                  notes.computeIfAbsent(action.getTurnId(), k -> new StringBuilder())
                     .append("\n[proposed action ").append(action.getId()).append(": ").append(line).append("]");
               }
            }
         }
         for(AssistantMessage message : history)
         {
            if(!"ASSISTANT".equals(message.getRole()) || message.getTurnId() == null)
            {
               continue;
            }
            var decision = decisions.remove(message.getTurnId());
            if(decision != null)
            {
               contextParts.add(ModelPart.text("Previous tool decisions (history only). Only a new tool call can open a new confirmation.\n" + decision));
            }
            if(notes.containsKey(message.getTurnId()))
            {
               message.setPartsJson(MessageParts.fromJson(message.getPartsJson()).addText(notes.remove(message.getTurnId()).toString()).toJson());
            }
         }
      }
      catch(QException | RuntimeException e)
      {
         LOG.warn("Could not read the conversation's decided actions", hipaaSafe(e), logPair("turnId", turn.getId()));
      }
   }



   /*******************************************************************************
    ** Run a batch of tool calls through the tool-call service, which checks
    ** each one (a tool that is not offered is refused there) and runs it as the
    ** user. The limits of a turn are this engine's: how many calls, how many at
    ** once, how long each may take. A call the reply was cut off in (unfinished)
    ** is never handed to the service: it gets an error result that says so.
    **
    ** Every call that was started has its tool-call log row when this method
    ** is left, however it is left: a call that ran past its time limit, one
    ** whose result could not be shown, and a batch the engine was interrupted
    ** in (the rows are written, then the interruption is passed on). The row
    ** is of what the call in fact did when its worker has finished.
    *******************************************************************************/
   private ToolBatch executeTools(List<ModelPart> toolUses, Set<String> unfinished) throws QException, InterruptedException
   {
      int                    allowed       = Math.max(0, config.getMaxToolCallsPerTurn() - toolCallCount);
      int                    admitted      = 0;
      boolean[]              notRun        = new boolean[toolUses.size()];
      boolean[]              overLimit     = new boolean[toolUses.size()];
      boolean                limitReached  = false;
      AiToolResult[]         results       = new AiToolResult[toolUses.size()];
      UiApiToolbox.Outcome[] outcomes      = new UiApiToolbox.Outcome[toolUses.size()];
      ToolCall[]             calls         = new ToolCall[toolUses.size()];
      List<Future<?>>        futures       = new ArrayList<>();
      List<Integer>          futureIndexes = new ArrayList<>();
      AtomicLongArray        startedNanos  = new AtomicLongArray(toolUses.size());
      AtomicIntegerArray     begun         = new AtomicIntegerArray(toolUses.size());
      CountDownLatch[]       finished      = new CountDownLatch[toolUses.size()];
      boolean[]              failed        = new boolean[toolUses.size()];
      boolean[]              timedOut      = new boolean[toolUses.size()];
      Semaphore              permits       = new Semaphore(Math.max(1, config.getMaxParallelToolCalls()));

      for(int i = 0; i < toolUses.size(); i++)
      {
         ModelPart use = toolUses.get(i);
         transcript.input(use.getInput());
         if(unfinished.contains(use.getToolUseId()))
         {
            ////////////////////////////////////////////////////////////////
            // a call the reply was cut off in: it is never run, and does //
            // not count as a step                                        //
            ////////////////////////////////////////////////////////////////
            notRun[i] = true;
            continue;
         }
         if(admitted >= allowed)
         {
            limitReached = true;
            overLimit[i] = true;
            continue;
         }
         admitted++;
         toolCallCount++;
         phase("tool", use.getToolName());
         emit(TurnEvent.TOOL_START, map("messageId", assistantMessage.getId(), "toolCallId", use.getToolUseId(), "name", use.getToolName(), "summary", ToolLabels.running(use.getToolName())));

         calls[i] = new ToolCall(person, use.getToolUseId(), use.getToolName(), use.getInput());
         finished[i] = new CountDownLatch(1);
         final int    index = i;
         AiToolCall   call  = new AiToolCall().withId(use.getToolUseId()).withName(use.getToolName()).withInput(use.getInput());
         futureIndexes.add(index);
         futures.add(runtime.getExecutor().submit(() ->
         {
            begun.set(index, 1);
            try
            {
               Runnable release = transcript.reserveWorker();
               if(release == null)
               {
                  return;
               }
               try
               {
                  transcript.attach();
                  QContext.init(runtime.getQInstance(), session);
                  permits.acquire();
                  startedNanos.set(index, System.nanoTime());
                  LOG.info("Assistant tool call started", logPair("turnId", turn.getId()), logPair("tool", call.getName()));
                  try
                  {
                     if(!running.isCancelled())
                     {
                        ///////////////////////////////////////////////////////////////
                        // the service checks the call, then the registry's tool     //
                        // runs it, as the user: with the user's own session, the    //
                        // policy the service read and its pending-action store      //
                        ///////////////////////////////////////////////////////////////
                        ToolCallOutcome done = runtime.getToolCalls().execute(calls[index], toolScope);
                        outcomes[index] = done.extras();
                        results[index] = done.result();
                     }
                  }
                  finally
                  {
                     permits.release();
                     LOG.info("Assistant tool call finished", logPair("turnId", turn.getId()), logPair("tool", call.getName()),
                        logPair("outcome", results[index] == null || results[index].getOutcome() == null ? null : results[index].getOutcome().name()),
                        logPair("durationMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos.get(index))));
                  }
               }
               catch(InterruptedException e)
               {
                  Thread.currentThread().interrupt();
               }
               catch(RuntimeException | Error e)
               {
                  ///////////////////////////////////////////////////////////////////
                  // internal details go to the log only; the model and the user  //
                  // get a fixed, safe text                                       //
                  ///////////////////////////////////////////////////////////////////
                  LOG.warn("Tool kernel threw", hipaaSafe(e), logPair("turnId", turn.getId()), logPair("tool", call.getName()), logPair("errorClass", e.getClass().getSimpleName()));
                  failed[index] = true;
                  results[index] = failedResult(call.getId(), call.getName());
               }
               finally
               {
                  release.run();
                  TranscriptRedactor.detach();
                  QContext.clear();
               }
            }
            finally
            {
               ///////////////////////////////////////////////////////////////
               // whatever the worker did is now readable by the engine     //
               ///////////////////////////////////////////////////////////////
               finished[index].countDown();
            }
         }));
      }
      persistPendingEvents();

      InterruptedException interrupted = null;
      long toolTimeoutNanos = TimeUnit.SECONDS.toNanos(config.getToolCallTimeoutSeconds() == null ? 60 : config.getToolCallTimeoutSeconds());
      for(int f = 0; f < futures.size(); f++)
      {
         Future<?> future = futures.get(f);
         int       index  = futureIndexes.get(f);
         if(interrupted != null)
         {
            ////////////////////////////////////////////////////////////////
            // the engine was told to stop: the calls it has not waited   //
            // for yet are stopped too                                    //
            ////////////////////////////////////////////////////////////////
            future.cancel(true);
            continue;
         }
         ///////////////////////////////////////////////////////////////////////
         // each call has its own limit (from when it got a permit), and no  //
         // call outlives the turn's deadline                                 //
         ///////////////////////////////////////////////////////////////////////
         long now        = System.nanoTime();
         long started    = startedNanos.get(index);
         long toolMillis = TimeUnit.NANOSECONDS.toMillis((started == 0 ? now : started) + toolTimeoutNanos - now);
         long turnMillis = Duration.between(runtime.getClock().instant(), deadline).toMillis();
         long waitMillis = Math.max(1, Math.min(toolMillis, turnMillis));
         try
         {
            future.get(waitMillis, TimeUnit.MILLISECONDS);
         }
         catch(TimeoutException e)
         {
            timedOut[index] = !future.isDone();
            future.cancel(true);
            LOG.warn("Assistant tool call timed out", logPair("turnId", turn.getId()), logPair("tool", toolUses.get(index).getToolName()),
               logPair("limitSeconds", config.getToolCallTimeoutSeconds()), logPair("turnDeadline", toolMillis > turnMillis));
         }
         catch(ExecutionException e)
         {
            failed[index] = true;
            LOG.warn("Assistant tool call failed", hipaaSafe(e), logPair("turnId", turn.getId()), logPair("tool", toolUses.get(index).getToolName()));
         }
         catch(CancellationException e)
         {
            LOG.debug("tool future cancelled", logPair("turnId", turn.getId()));
         }
         catch(InterruptedException e)
         {
            ////////////////////////////////////////////////////////////////
            // not passed on yet: the calls that ran still get their rows //
            ////////////////////////////////////////////////////////////////
            interrupted = e;
            future.cancel(true);
            LOG.info("Assistant turn interrupted while its tool calls ran", logPair("turnId", turn.getId()));
         }
      }

      ///////////////////////////////////////////////////////////////////////
      // a call that was cut short (its time limit, a stop) has been       //
      // interrupted; give it a bounded moment to hand back what it did,   //
      // so its row can say so                                             //
      ///////////////////////////////////////////////////////////////////////
      long graceUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CUT_SHORT_GRACE_MILLIS);
      for(int index : futureIndexes)
      {
         if(begun.get(index) == 0)
         {
            continue;
         }
         try
         {
            if(!finished[index].await(Math.max(0, graceUntil - System.nanoTime()), TimeUnit.NANOSECONDS))
            {
               LOG.warn("Assistant tool call did not stop when it was cut short; its log row cannot say what it did", logPair("turnId", turn.getId()), logPair("tool", toolUses.get(index).getToolName()));
            }
         }
         catch(InterruptedException e)
         {
            interrupted = interrupted == null ? e : interrupted;
            break;
         }
      }

      List<ModelPart> modelResults = new ArrayList<>();
      for(int i = 0; i < toolUses.size(); i++)
      {
         ModelPart use = toolUses.get(i);
         if(notRun[i])
         {
            modelResults.add(ModelPart.toolResult(use.getToolUseId(), CUT_OFF_RESULT, true));
            continue;
         }
         if(overLimit[i])
         {
            modelResults.add(ModelPart.toolResult(use.getToolUseId(), "Not run: the limit of tool calls for this question was reached. Answer with what you have.", true));
            continue;
         }

         ///////////////////////////////////////////////////////////////////////
         // what the worker in fact gave back, if it has finished             //
         ///////////////////////////////////////////////////////////////////////
         boolean              workerFinished = finished[i].getCount() == 0;
         AiToolResult         real           = workerFinished ? results[i] : null;
         UiApiToolbox.Outcome realExtras     = workerFinished ? outcomes[i] : null;
         boolean              cutShort       = timedOut[i] || (interrupted != null && real == null);

         AiToolResult         result = timedOut[i] ? null : real;
         UiApiToolbox.Outcome extras = timedOut[i] ? null : realExtras;
         if(result == null && failed[i])
         {
            result = failedResult(use.getToolUseId(), use.getToolName());
         }
         else if(result == null)
         {
            boolean stopped = (running.isCancelled() || interrupted != null) && !timedOut[i];
            result = new AiToolResult().withToolCallId(use.getToolUseId()).withToolName(use.getToolName()).withOutcome(AiToolOutcome.ERROR)
               .withSummary(stopped ? "Not run (stopped)" : "Timed out")
               .withModelContent(stopped ? "Not run: the user stopped the answer." : "The tool did not finish in time. Answer with what you have, or try a narrower request.");
            timedOut[i] = !stopped;
         }

         ///////////////////////////////////////////////////////////////////////
         // the row: the call's real outcome when it finished after all (a    //
         // call that ran and then ran out of time), and in any case what it  //
         // left behind (the operation, a proposed write, an audited change); //
         // the model and the panel were told it took too long                //
         ///////////////////////////////////////////////////////////////////////
         AiToolResult         rowResult = cutShort && real != null && AiToolOutcome.OK.equals(real.getOutcome()) ? real : result;
         UiApiToolbox.Outcome rowExtras = cutShort ? realExtras : extras;

         ///////////////////////////////////////////////////////////////////////
         // whether the call's own outcome is what the person is shown: not   //
         // when it ran out of time, was stopped, failed, or could not be     //
         // processed. A change it proposed has no card then                  //
         ///////////////////////////////////////////////////////////////////////
         boolean   taken = result == real && !failed[i] && interrupted == null;
         ModelPart part  = null;
         try
         {
            if(interrupted == null)
            {
               part = showToolResult(use, result, timedOut[i], failed[i] || (extras != null && extras.isFailed()));
            }
         }
         catch(RuntimeException e)
         {
            taken = false;
            ////////////////////////////////////////////////////////////////////
            // a result that could not be classified or shown is not sent to  //
            // the model; the call still has its row, and so have the next    //
            ////////////////////////////////////////////////////////////////////
            LOG.warn("Assistant tool result could not be processed", hipaaSafe(e), logPair("turnId", turn.getId()), logPair("tool", use.getToolName()), logPair("errorClass", e.getClass().getSimpleName()));
            part = ModelPart.toolResult(use.getToolUseId(), failedResult(use.getToolUseId(), use.getToolName()).getModelContent(), true);
         }
         finally
         {
            //////////////////////////////////////////////////////////////////////
            // the service writes the row: it redacts the input itself, takes  //
            // the person from the call and checks the turn is theirs. It does //
            // not throw, and reports a row it could not write                 //
            //////////////////////////////////////////////////////////////////////
            if(!taken)
            {
               ////////////////////////////////////////////////////////////////
               // no card is shown for this call: what it proposed is        //
               // withdrawn, and what it has not yet proposed never will be  //
               ////////////////////////////////////////////////////////////////
               runtime.getToolCalls().withdraw(calls[i], toolScope);
            }
            runtime.getToolCalls().log(calls[i], toolScope, new ToolCallOutcome(rowResult, rowExtras));
         }
         if(part != null)
         {
            modelResults.add(part);
         }
      }
      if(interrupted != null)
      {
         throw (interrupted);
      }
      persistClassification();
      persistPendingEvents();
      return (new ToolBatch(modelResults, limitReached, running.isCancelled()));
   }



   /*******************************************************************************
    ** Take a tool result into the turn: its classification, its events and
    ** message parts, a notice when the step failed or took too long; the answer
    ** is what goes back to the model.
    *******************************************************************************/
   private ModelPart showToolResult(ModelPart use, AiToolResult result, boolean tookTooLong, boolean stepFailed)
   {
      classification.observe(use, result);
      links.given(result.getModelContent());
      links.givenLink(result.getNavigateHref());
      links.givenLinks(result.getRender() == null ? null : JsonUtils.toJson(result.getRender()));
      recordToolResult(use, result);
      if(tookTooLong)
      {
         notice("error", "A step took too long and was stopped (" + ToolLabels.running(use.getToolName()) + ").");
      }
      else if(stepFailed)
      {
         notice("error", "A step failed (" + ToolLabels.running(use.getToolName()) + ").");
      }

      String content = result.getModelContent() == null ? "" : result.getModelContent();
      if(answerIsFull && !toldAnswerIsFull)
      {
         toldAnswerIsFull = true;
         content += "\n" + ANSWER_FULL_NOTE;
      }
      return (ModelPart.toolResult(use.getToolUseId(), content, result.getOutcome() != null && ERROR_OUTCOMES.contains(result.getOutcome())));
   }



   /*******************************************************************************
    ** The result of a tool call that threw: an ERROR (is_error) result with a
    ** fixed text; what went wrong is only in the log.
    *******************************************************************************/
   private static AiToolResult failedResult(String toolCallId, String toolName)
   {
      return (new AiToolResult().withToolCallId(toolCallId).withToolName(toolName).withOutcome(AiToolOutcome.ERROR)
         .withSummary("Failed").withModelContent("The tool failed unexpectedly. Answer with what you have, or try another way."));
   }



   /*******************************************************************************
    ** The most output tokens one reply may have: what the host configured in
    ** code, lowered by the provider's row when an administrator set one, but
    ** never below the floor the host's code sets (minOutputTokensPerRequest):
    ** a row of data cannot make replies so short that every answer with a
    ** tool call in it is cut off. A row never raises the configured ceiling.
    ** The model's row ("Max output tokens") is applied after this one, by the
    ** same rule (RegistryModelProvider.outputCeiling).
    *******************************************************************************/
   static Integer outputCeiling(AssistantQBitConfig config, Integer rowLimit)
   {
      Integer configured = config.getModels().getMainMaxOutputTokens();
      return (configured == null ? null : RegistryModelProvider.outputCeiling(configured, rowLimit, config.getMinOutputTokensPerRequest()));
   }



   /*******************************************************************************
    ** The tool calls of a reply that stopped at the output ceiling which cannot
    ** be known to be complete, by their ids: the one the reply ends with (the
    ** model was still writing it when it was stopped; a provider hands it over
    ** with whatever input it had, which can look complete), and any whose
    ** input a provider could not read. Every call before the last part was
    ** closed by the model before it went on, so it is complete.
    *******************************************************************************/
   static Set<String> unfinishedToolUses(ModelResponse response)
   {
      Set<String>     unfinished = new LinkedHashSet<>();
      List<ModelPart> all        = response.getParts() == null ? List.of() : response.getParts();
      ModelPart       last       = all.isEmpty() ? null : all.get(all.size() - 1);
      for(ModelPart use : response.getToolUses())
      {
         if(use == last || (use.getInput() != null && use.getInput().containsKey("_invalid_arguments")))
         {
            unfinished.add(use.getToolUseId());
         }
      }
      return (unfinished);
   }



   /*******************************************************************************
    ** What a person is told when an answer stopped at the output ceiling and
    ** the turn does not go on by itself: what was done, what was not, and how
    ** to go on.
    *******************************************************************************/
   private String cutOffText()
   {
      String done    = toolCallCount == 0 ? "" : " Done so far: " + toolCallCount + (toolCallCount == 1 ? " step" : " steps") + ", listed above.";
      String notDone = cutOffCalls == 0 ? " The text above is not finished." : " Not done: " + cutOffCalls + (cutOffCalls == 1 ? " step that was" : " steps that were") + " cut off before "
         + (cutOffCalls == 1 ? "it was" : "they were") + " complete; nothing was changed by " + (cutOffCalls == 1 ? "it" : "them") + ".";
      return ("This answer reached the length limit of one answer and stopped before it was finished." + done + notDone + " Say \"continue\" to go on from here.");
   }



   /*******************************************************************************
    ** Events and message parts of one tool result (its audit row is written by
    ** executeTools, whatever happens here). The render is checked first
    ** (RenderShapes): one that cannot be shown is left out and an error notice
    ** says so.
    *******************************************************************************/
   private void recordToolResult(ModelPart use, AiToolResult result)
   {
      String outcome = ToolCallService.outcomeName(result);
      String summary = ToolCallService.summary(use.getToolName(), result);

      ///////////////////////////////////////////////////////////////////////
      // an answer shows a record once, and only so many of them: a chip    //
      // for a record the answer already has is left out, and so is every   //
      // chip past the cap of one answer (the step itself is still listed)  //
      ///////////////////////////////////////////////////////////////////////
      int                       maxChips = config.getMaxRecordChipsPerTurn() == null ? Integer.MAX_VALUE : config.getMaxRecordChipsPerTurn();
      List<Map<String, Object>> refs     = new ArrayList<>();
      for(AiRecordRef ref : result.getRecordRefs() == null ? List.<AiRecordRef>of() : result.getRecordRefs())
      {
         if(ref.getHref() == null || isAppHref(ref.getHref()))
         {
            if(!chipsShown.add(ref.getTableName() + "\n" + ref.getId()))
            {
               continue;
            }
            if(chipsShown.size() > maxChips)
            {
               answerIsFull = true;
               continue;
            }
            links.givenLink(ref.getHref());
            refs.add(map("tableName", ref.getTableName(), "tableLabel", ref.getTableLabel(), "id", ref.getId(), "label", ref.getLabel(), "href", ref.getHref()));
         }
      }

      Map<String, Object> data = map("messageId", assistantMessage.getId(), "toolCallId", use.getToolUseId(), "name", use.getToolName(), "outcome", outcome, "summary", summary);
      Boolean presentation = PresentResultsTool.NAME.equals(use.getToolName()) && AiToolOutcome.OK.equals(result.getOutcome()) && result.getRender() != null;
      Map<String, Object> render           = null;
      Map<String, Object> presentationPart = null;
      if(result.getRender() != null)
      {
         if(presentation)
         {
            presentationPart = RenderShapes.presentation(result.getRender());
         }
         else
         {
            render = RenderShapes.render(result.getRender());
         }
      }
      boolean undisplayable = result.getRender() != null && render == null && presentationPart == null;
      if(render != null && "record".equals(render.get("type")))
      {
         ///////////////////////////////////////////////////////////////////////
         // the card of one record: once per record, and only so many in one  //
         // answer. A card that asks for a confirmation is never left out     //
         ///////////////////////////////////////////////////////////////////////
         int maxCards = config.getMaxRecordCardsPerTurn() == null ? Integer.MAX_VALUE : config.getMaxRecordCardsPerTurn();
         if(!cardsShown.add(render.get("tableName") + "\n" + render.get("id")))
         {
            render = null;
         }
         else if(cardsShown.size() > maxCards)
         {
            answerIsFull = true;
            render = null;
         }
      }
      if(render != null)
      {
         data.put("render", render);
      }
      if(!refs.isEmpty())
      {
         data.put("recordRefs", refs);
      }
      emit(TurnEvent.TOOL_RESULT, data);

      parts.addTool(use.getToolUseId(), use.getToolName(), summary, outcome, render);
      extensionReplies.completed(use.getToolName(), result.getOutcome(), render != null && "pending_action".equals(render.get("type")));
      if(presentationPart != null)
      {
         parts.addPresentation(presentationPart);
         emit(TurnEvent.PRESENTATION, map("messageId", assistantMessage.getId(), "part", presentationPart));
      }
      if(undisplayable)
      {
         LOG.warn("Assistant tool result could not be displayed", logPair("turnId", turn.getId()), logPair("tool", use.getToolName()));
         notice("error", RenderShapes.UNDISPLAYABLE_TEXT);
      }
      parts.addRecordRefs(refs);

      String href = result.getNavigateHref();
      if(AiToolOutcome.OK.equals(result.getOutcome()) && href != null && isAppHref(href))
      {
         emit(TurnEvent.UI_NAVIGATE, map("messageId", assistantMessage.getId(), "href", href));
         parts.addNavigate(href);
      }
   }



   /*******************************************************************************
    ** What a tool call may know about this turn. Every value is the server's:
    ** the classification reached so far, the turn's rows, and the turn's
    ** provider's HIPAA eligibility (never anything the model says).
    *******************************************************************************/
   private final class TurnToolScope implements ToolCallScope
   {
      private final Map<Class<?>, Object> state = new ConcurrentHashMap<>();



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public DataClassification classification()
      {
         return (classification.getClassification());
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public Integer conversationId()
      {
         return (conversation.getId());
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public Integer turnId()
      {
         return (turn.getId());
      }



      /*******************************************************************************
       ** The X-QQQ-AI-Route the bulk-load tools send.
       *******************************************************************************/
      @Override
      public boolean hipaaRoute()
      {
         return (active != null && active.row() != null && Boolean.TRUE.equals(active.row().getHipaaEligible()));
      }



      /*******************************************************************************
       ** State a tool keeps for this turn (the presenter).
       *******************************************************************************/
      @Override
      public <T> T state(Class<T> type, Supplier<T> create)
      {
         return (type.cast(state.computeIfAbsent(type, key -> create.get())));
      }
   }



   /*******************************************************************************
    ** Only same-origin application links are passed on.
    *******************************************************************************/
   public static boolean isAppHref(String href)
   {
      return (href != null && (href.equals("/app") || href.startsWith("/app/")) && !href.contains("//") && !href.contains("\\"));
   }



   /*******************************************************************************
    ** Persist the message, turn, conversation and usage; emit the end events.
    *******************************************************************************/
   private void finish(String status, String stopReason, String errorCode, String errorText)
   {
      if(!running.tryFinalize())
      {
         return;
      }
      LOG.info("Assistant turn finalizing", logPair("turnId", turn.getId()), logPair("status", status), logPair("errorCode", errorCode),
         logPair("phase", running.getPhase()), logPair("cancelReason", running.getCancelReason()));
      startFinalizeGuard(status, stopReason, errorCode, errorText);
      synchronized(this)
      {
         finishLocked(status, stopReason, errorCode, errorText);
      }
   }



   /*******************************************************************************
    ** The user must never wait on the database to be told the turn is over.
    ** finish() persists the transcript, the message and the terminal row before
    ** it sends message.end (the panel reloads the conversation at once), and a
    ** database that stopped answering would hold it there forever with the
    ** panel on "Thinking". If finish() has not completed within the
    ** force-finalize grace period, end the live stream from here, without
    ** touching the database or the engine's monitor: an error event with the
    ** reason, then message.end. The terminal row is left for lease recovery.
    *******************************************************************************/
   private void startFinalizeGuard(String status, String stopReason, String errorCode, String errorText)
   {
      long graceMillis = config.getTurnForceFinalizeGraceSeconds() * 1000L;
      Thread.ofVirtual().name("assistant-finalize-guard-" + turn.getId()).start(() ->
      {
         try
         {
            if(finishedLatch.await(graceMillis, TimeUnit.MILLISECONDS) || !streamEnded.compareAndSet(false, true))
            {
               return;
            }
            LOG.warn("Assistant turn could not be saved in time; ending the stream without it (database not answering?)", logPair("turnId", turn.getId()),
               logPair("status", status), logPair("errorCode", errorCode), logPair("graceSeconds", config.getTurnForceFinalizeGraceSeconds()));
            TurnEventLog log = running.getLog();
            if(errorCode != null && !errorEmitted.get())
            {
               String message = StringUtils.hasContent(errorText) ? errorText : "Something went wrong while answering. Try again.";
               log.append(TurnEvent.ERROR, map("code", errorCode, "message", message));
            }
            log.append(TurnEvent.MESSAGE_END, map("messageId", assistantMessage.getId(), "status", status, "stopReason", stopReason));
            log.close();
         }
         catch(InterruptedException e)
         {
            Thread.currentThread().interrupt();
         }
         catch(Exception | Error e)
         {
            LOG.warn("Assistant finalize guard failed", hipaaSafe(e), logPair("turnId", turn.getId()));
            running.getLog().close();
         }
      });
   }



   /*******************************************************************************
    ** The body of finish(), under the engine's monitor.
    *******************************************************************************/
   private void finishLocked(String status, String stopReason, String errorCode, String errorText)
   {
      TranscriptRedactor previousTranscript = TranscriptRedactor.current();
      try
      {
         attachTranscript();
         AssistantTurn persistedTurn = null;
         try
         {
            persistedTurn = store.getTurn(userId, turn.getId());
         }
         catch(Exception e)
         {
            LOG.warn("Could not read final assistant status", hipaaSafe(e), logPair("turnId", turn.getId()));
         }
         boolean alreadyTerminal = persistedTurn != null && !("RUNNING".equals(persistedTurn.getStatus()) || "CANCELLING".equals(persistedTurn.getStatus()));
         if(alreadyTerminal)
         {
            status = persistedTurn.getStatus();
            stopReason = persistedTurn.getStopReason();
            errorCode = persistedTurn.getErrorCode();
         }
         String finalStatus = status;
         String finalStopReason = stopReason;
         String finalErrorCode = errorCode;
         String model = this.model != null ? this.model : (policy == null ? null : policy.mainModel());
         Instant now = runtime.getClock().instant();
         safely(() -> flushText(true));
         if(links.removed() > 0 && !alreadyTerminal)
         {
            safely(() -> notice("info", AnswerLinks.NOTICE));
         }
         if(errorText != null && !alreadyTerminal)
         {
            parts.addNotice("CANCELLED".equals(status) ? "info" : "error", errorText);
         }
         running.setPhase("done", null);
         if(!alreadyTerminal)
         {
            safely(() -> persistClassification());
            safely(() -> store.updateFields(AssistantMessage.TABLE_NAME, new QRecord()
               .withValue("id", assistantMessage.getId()).withValue("status", finalStatus)
               .withValue("model", model).withValue("partsJson", storedParts())));
         }

         //////////////////////////////////////////////////////////////////////
         // each terminal event is independent: a failing emit never skips  //
         // message.end or the terminal turn row below                      //
         //////////////////////////////////////////////////////////////////////
         safely(() -> emit(TurnEvent.USAGE, map("turnId", turn.getId(), "inputTokens", usage.getInputTokens(), "outputTokens", usage.getOutputTokens(),
            "cacheReadTokens", usage.getCacheReadTokens(), "cacheWriteTokens", usage.getCacheWriteTokens(), "costMicros", costMicros)));
         if(errorCode != null)
         {
            String finalErrorText = errorText;
            safely(() -> emit(TurnEvent.ERROR, map("code", finalErrorCode, "message", finalErrorText)));
         }

         ///////////////////////////////////////////////////////////////////////
         // the stream ends at message.end and the panel reloads the          //
         // conversation at once, so the redacted transcript (message parts,  //
         // pending actions, events) must be stored before that event is sent //
         ///////////////////////////////////////////////////////////////////////
         if(!alreadyTerminal)
         {
            safely(this::persistPendingEvents);
            safely(() -> transcript.flush(store, runtime.getPendingActionPayloads(), now));
         }
         safely(() -> emit(TurnEvent.MESSAGE_END, map("messageId", assistantMessage.getId(), "status", finalStatus, "stopReason", finalStopReason)));
         if(!alreadyTerminal)
         {
            safely(this::persistPendingEvents);
            safely(() -> transcript.flush(store, runtime.getPendingActionPayloads(), now));
            // Accounting failures cannot skip the terminal row or local cleanup.
            safely(() ->
            {
               store.updateRunningTurn(userId, new QRecord()
                  .withValue("id", turn.getId())
                  .withValue("status", finalStatus)
                  .withValue("phase", "done")
                  .withValue("stopReason", finalStopReason)
                  .withValue("errorCode", finalErrorCode)
                  .withValue("cancelReason", running.getCancelReason())
                  .withValue("model", model)
                  .withValue("providerId", active == null ? null : active.providerId())
                  .withValue("routeDecision", turn.getRouteDecision())
                  .withValue("routeSource", turn.getRouteSource())
                  .withValue("fallbackCount", turn.getFallbackCount())
                  .withValue("endedAt", now)
                  .withValue("toolCallCount", toolCallCount)
                  .withValue("modelCallCount", modelCallCount)
                  .withValue("inputTokens", usage.getInputTokens())
                  .withValue("outputTokens", usage.getOutputTokens())
                  .withValue("cacheReadTokens", usage.getCacheReadTokens())
                  .withValue("cacheWriteTokens", usage.getCacheWriteTokens())
                  .withValue("costMicros", costMicros)
                  .withValue("providerRequestIds", requestIds.isEmpty() ? null : String.join(",", requestIds)));
            });
            safely(() ->
            {
               AssistantConversation current = store.getConversation(userId, conversation.getId());
               if(current != null)
               {
                  store.updateFields(AssistantConversation.TABLE_NAME, new QRecord()
                     .withValue("id", current.getId())
                     .withValue("lastMessageAt", now)
                     .withValue("unreadCount", (current.getUnreadCount() == null ? 0 : current.getUnreadCount()) + 1)
                     .withValue("totalTokensIn", nz(current.getTotalTokensIn()) + nz(usage.getInputTokens()) + nz(usage.getCacheReadTokens()) + nz(usage.getCacheWriteTokens()))
                     .withValue("totalTokensOut", nz(current.getTotalTokensOut()) + nz(usage.getOutputTokens()))
                     .withValue("totalCostMicros", nz(current.getTotalCostMicros()) + costMicros));
               }
            });
            safely(() -> store.addUsage(userId, LocalDate.now(runtime.getClock().withZone(ZoneOffset.UTC)), usage, costMicros, true));
         }
         LOG.info("Assistant turn finished",
            logPair("turnId", turn.getId()),
            logPair("conversationId", conversation.getId()),
            logPair("userId", userId),
            logPair("model", model),
            logPair("status", status),
            logPair("stopReason", stopReason),
            logPair("errorCode", errorCode),
            logPair("cancelReason", running.getCancelReason()),
            logPair("modelCalls", modelCallCount),
            logPair("toolCalls", toolCallCount),
            logPair("inputTokens", usage.getInputTokens()),
            logPair("outputTokens", usage.getOutputTokens()),
            logPair("cacheReadTokens", usage.getCacheReadTokens()),
            logPair("cacheWriteTokens", usage.getCacheWriteTokens()),
            logPair("costMicros", costMicros),
            logPair("durationMs", Duration.between(startedAt, now).toMillis()));
      }
      finally
      {
         finished = true;
         finishedLatch.countDown();
         running.getLog().close();
         safely(() ->
         {
            if(scheduledTask != null)
            {
               runtime.getScheduledTurn().detach(conversation.getId(), session.getUuid());
            }
         });
         runtime.unregister(turn.getId());
         runtime.getRateLimiter().release(userId);
         if(transcript != null && !engineRunning)
         {
            transcript.close();
         }
         else
         {
            // A wedged provider can still log after forced finalization. The
            // engine's finally releases its log protection when it returns.
            TranscriptRedactor.detach();
         }
         if(previousTranscript != null && previousTranscript != transcript)
         {
            previousTranscript.attach();
         }
      }
   }



   /*******************************************************************************
    ** One independently fallible finalization operation.
    *******************************************************************************/
   @FunctionalInterface
   private interface FinishStep
   {
      /*******************************************************************************
       ** Execute the step.
       *******************************************************************************/
      void run() throws Exception;
   }



   /*******************************************************************************
    ** A failure in a collaborator must not strand the run.
    *******************************************************************************/
   private void safely(FinishStep step)
   {
      try
      {
         step.run();
      }
      catch(Exception e)
      {
         LOG.warn("Assistant lifecycle step failed", hipaaSafe(e), logPair("turnId", turn.getId()));
      }
   }



   /*******************************************************************************
    ** Emit and track only phase changes, including the current tool label.
    *******************************************************************************/
   private synchronized void phase(String phase, String toolName)
   {
      if(running.isFinalized() || (phase.equals(running.getPhase()) && Objects.equals(toolName, running.getToolName())))
      {
         return;
      }
      running.setPhase(phase, toolName);
      String label = toolName == null ? phase : ToolLabels.running(toolName);
      emit(TurnEvent.TURN_PHASE, map("phase", phase, "toolName", toolName, "label", label));
   }



   /*******************************************************************************
    ** Buffer streamed text; emit it in small chunks (provider thread).
    *******************************************************************************/
   private synchronized void bufferText(String text)
   {
      if(running.isFinalized())
      {
         return;
      }
      synchronized(textBuffer)
      {
         textBuffer.append(text);
      }
      flushText(false);
   }



   /*******************************************************************************
    ** Emit buffered text as one text.delta (when big or old enough, or forced).
    *******************************************************************************/
   private synchronized void flushText(boolean force)
   {
      String chunk;
      synchronized(textBuffer)
      {
         long now = System.currentTimeMillis();
         if(textBuffer.isEmpty() || (!force && textBuffer.length() < TEXT_FLUSH_CHARS && now - lastTextFlush < TEXT_FLUSH_MILLIS))
         {
            return;
         }
         ///////////////////////////////////////////////////////////////////////
         // text that may be the start of a link waits for the rest of it, and //
         // what is shown and stored has no address the application did not    //
         // give (see AnswerLinks)                                             //
         ///////////////////////////////////////////////////////////////////////
         String written = textBuffer.toString();
         int    judged  = force ? written.length() : AnswerLinks.safeLength(written);
         if(judged == 0)
         {
            return;
         }
         chunk = links.clean(written.substring(0, judged));
         textBuffer.delete(0, judged);
         lastTextFlush = now;
         parts.addText(chunk);
         emit(TurnEvent.TEXT_DELTA, map("messageId", assistantMessage.getId(), "text", chunk));
      }
   }



   /*******************************************************************************
    ** A notice event + part.
    *******************************************************************************/
   private void notice(String level, String text)
   {
      parts.addNotice(level, text);
      emit(TurnEvent.NOTICE, map("messageId", assistantMessage.getId(), "level", level, "text", text));
   }



   /*******************************************************************************
    ** Append to the live log; queue for persistence (done on the engine
    ** thread, which has the QContext).
    *******************************************************************************/
   private synchronized void emit(String type, Map<String, Object> data)
   {
      if(finished)
      {
         return;
      }
      ///////////////////////////////////////////////////////////////////////
      // the finalize guard may already have ended the stream; nothing may //
      // follow its message.end, and message.end is sent exactly once      //
      ///////////////////////////////////////////////////////////////////////
      if(TurnEvent.MESSAGE_END.equals(type))
      {
         if(!streamEnded.compareAndSet(false, true))
         {
            return;
         }
      }
      else if(streamEnded.get())
      {
         return;
      }
      if(TurnEvent.ERROR.equals(type))
      {
         errorEmitted.set(true);
      }
      toPersist.add(running.getLog().append(type, data));
   }



   /*******************************************************************************
    ** Protect values spanning tool boundaries on the stored copy only. The live
    ** message and in-memory event log keep their original text for the owner.
    *******************************************************************************/
   private String storedParts()
   {
      List<Map<String, Object>> copy = parts.forDisplay(config);
      var text = copy.stream().filter(part -> "text".equals(part.get("type")) && part.get("text") instanceof String).toList();
      var safe = transcript.redactFragments(text.stream().map(part -> (String) part.get("text")).toList());
      for(int i = 0; i < text.size(); i++)
      {
         text.get(i).put("text", safe.get(i));
      }
      return (RenderShapes.toJson(RenderShapes.parts(copy)));
   }



   /*******************************************************************************
    ** Persist queued events.
    *******************************************************************************/
   private synchronized void persistPendingEvents()
   {
      if(!running.isFinalized() || finished)
      {
         return;
      }
      List<TurnEvent> events = new ArrayList<>();
      TurnEvent event;
      while((event = toPersist.poll()) != null)
      {
         events.add(event);
      }
      var deltas = transcript.redactFragments(events.stream()
         .filter(queued -> TurnEvent.TEXT_DELTA.equals(queued.getType()))
         .map(queued -> (String) queued.getData().get("text")).toList()).iterator();
      for(TurnEvent queued : events)
      {
         try
         {
            String json;
            if(TurnEvent.TEXT_DELTA.equals(queued.getType()))
            {
               Map<String, Object> data = new LinkedHashMap<>(queued.getData());
               data.put("text", deltas.next());
               json = JsonUtils.toJson(data);
            }
            else
            {
               json = queued.forReplay(config).toJson();
            }
            store.insertEvent(turn.getId(), userId, queued.getSeq(), queued.getType(), json);
         }
         catch(Exception e)
         {
            LOG.warn("Could not persist assistant turn event", hipaaSafe(e), logPair("turnId", turn.getId()), logPair("seq", queued.getSeq()));
         }
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private ModelPricing pricing()
   {
      return (runtime.getProviderService().pricing(active, model));
   }



   /*******************************************************************************
    ** One assistant_usage row for a model call of this turn.
    *******************************************************************************/
   private void recordUsage(ModelResponse response, ModelProviderException error, long startedNanos)
   {
      long latencyMs = (System.nanoTime() - startedNanos) / 1_000_000;
      UsageRecorder.save(store, UsageRecorder.row(new UsageRecorder.Call(userId, conversation.getId(), turn.getId(), active, UsageRecorder.PURPOSE_TURN),
         response, error, latencyMs, pricing()));
   }



   /*******************************************************************************
    ** An insertion-ordered map from key / value pairs (nulls skipped).
    *******************************************************************************/
   static Map<String, Object> map(Object... keyValues)
   {
      Map<String, Object> map = new LinkedHashMap<>();
      for(int i = 0; i + 1 < keyValues.length; i += 2)
      {
         if(keyValues[i + 1] != null)
         {
            map.put((String) keyValues[i], keyValues[i + 1] instanceof Serializable || keyValues[i + 1] instanceof Map || keyValues[i + 1] instanceof List ? keyValues[i + 1] : String.valueOf(keyValues[i + 1]));
         }
      }
      return (map);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static long nz(Long value)
   {
      return (value == null ? 0 : value);
   }



   /*******************************************************************************
    ** Persist the monotonically increasing level independently of message/accounting writes.
    *******************************************************************************/
   private void persistClassification() throws QException
   {
      if(classification != null)
      {
         store.saveClassification(userId, conversation.getId(), turn.getId(), classification);
      }
   }



   /*******************************************************************************
    ** In HIPAA mode, exceptions and provider details are never logged (they may
    ** echo prompt text or record values); otherwise the value itself.
    *******************************************************************************/
   private <T> T hipaaSafe(T value)
   {
      return (isHipaaMode() ? null : value);
   }



   /*******************************************************************************
    ** Whether this instance runs in HIPAA mode.
    *******************************************************************************/
   private boolean isHipaaMode()
   {
      return (Boolean.TRUE.equals(config.getHipaaMode()));
   }
}
