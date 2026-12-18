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

package com.kingsrook.qbits.assistant.api;


import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import com.fasterxml.jackson.core.type.TypeReference;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.AssistantSecurity;
import com.kingsrook.qbits.assistant.SignedInPerson;
import com.kingsrook.qbits.assistant.access.AccessExplainer;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.attachments.AttachmentService;
import com.kingsrook.qbits.assistant.attachments.UploadRefSource;
import com.kingsrook.qbits.assistant.engine.AbandonedTurns;
import com.kingsrook.qbits.assistant.engine.BudgetService;
import com.kingsrook.qbits.assistant.engine.ClientErrors;
import com.kingsrook.qbits.assistant.engine.ContextBuilder;
import com.kingsrook.qbits.assistant.engine.MessageParts;
import com.kingsrook.qbits.assistant.engine.PolicyService;
import com.kingsrook.qbits.assistant.engine.ProfileService;
import com.kingsrook.qbits.assistant.engine.ProviderService;
import com.kingsrook.qbits.assistant.engine.RunningTurn;
import com.kingsrook.qbits.assistant.engine.ToolCallService;
import com.kingsrook.qbits.assistant.engine.TurnEngine;
import com.kingsrook.qbits.assistant.engine.TurnEvent;
import com.kingsrook.qbits.assistant.model.AssistantClientError;
import com.kingsrook.qbits.assistant.model.AssistantConversation;
import com.kingsrook.qbits.assistant.model.AssistantFeedback;
import com.kingsrook.qbits.assistant.model.AssistantMessage;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantTurn;
import com.kingsrook.qbits.assistant.model.AssistantTurnEvent;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.persistence.TranscriptRedactor;
import com.kingsrook.qbits.assistant.spi.ModelCapabilities;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.ActionKinds;
import com.kingsrook.qbits.assistant.tools.registry.ExtensionToolFamily;
import com.kingsrook.qqq.backend.core.actions.ai.AiRecordRef;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.actions.permissions.PermissionsHelper;
import com.kingsrook.qqq.backend.core.actions.permissions.TablePermissionSubType;
import com.kingsrook.qqq.backend.core.actions.ai.output.AiLinkBuilder;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.logging.QLogger;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QueryInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;
import com.kingsrook.qqq.backend.core.utils.StringUtils;
import static com.kingsrook.qqq.backend.core.logging.LogUtils.logPair;


/*******************************************************************************
 ** The assistant HTTP API (contract section 3), independent of the web
 ** framework. Every method runs with the requesting user's session already
 ** in QContext (ExecutorSessionUtils), and only touches that user's rows.
 *******************************************************************************/
public class AssistantApi
{
   private static final QLogger LOG = QLogger.getLogger(AssistantApi.class);

   public static final int TITLE_MAX_CHARS = 60;

   /////////////////////////////////////////////////////////////////////////////
   // GET /config reason (and error code) when no model provider is usable:   //
   // no enabled provider row that can be built (a missing key, a disallowed  //
   // variable or URL, an uninstalled type) and no provider registered in code //
   /////////////////////////////////////////////////////////////////////////////
   public static final String NOT_CONFIGURED = "NOT_CONFIGURED";

   public static final int          MAX_LISTED_ACTIONS = 200;
   public static final List<String> ACTION_STATUSES    = List.of(AssistantPendingAction.STATUS_PENDING, AssistantPendingAction.STATUS_RUNNING, AssistantPendingAction.STATUS_EXECUTED,
      AssistantPendingAction.STATUS_FAILED, AssistantPendingAction.STATUS_REJECTED, AssistantPendingAction.STATUS_EXPIRED);

   public static final String NO_MODEL_PROVIDER_MESSAGE = "No model provider is configured on this server. An administrator adds an enabled provider on "
      + "Assistant > Providers (for example type Anthropic, whose API key variable ANTHROPIC_API_KEY must be set in the server environment, or a local "
      + "OpenAI-compatible server such as Ollama).";
   public static final String NO_PERMISSION_MESSAGE     = "You do not have access to the assistant.";
   public static final String DISABLED_MESSAGE          = "The assistant is turned off for this application.";
   public static final String KILL_SWITCH_MESSAGE       = "The assistant has been turned off by an administrator.";

   private final AssistantRuntime    runtime;
   private final AssistantQBitConfig config;
   private final AssistantStore      store;
   private final QSession            session;
   private final String              userId;
   private SignedInPerson            person;



   /*******************************************************************************
    ** Binds the API to a session with no HTTP request behind it (a process, a
    ** table customizer, a test) and gives the session its own owner key (so the
    ** record locks admit the user's own rows): enough for the user's own
    ** conversations.
    **
    ** Such an API has no signed-in person until it needs one. What acts as the
    ** person through the UI API (a turn, a confirmation or cancellation, the
    ** starter prompts, the access explanation) first has the authentication
    ** module resolve the session's own id (SignedInPerson.ofSession), and is
    ** refused when that is not the user the session names.
    *******************************************************************************/
   public AssistantApi(AssistantRuntime runtime, QSession session)
   {
      this(runtime, session, null);
   }



   /*******************************************************************************
    ** Binds the API to the signed-in person of a request: their session and the
    ** request's credentials, bound together by the route's session setup. The
    ** tools forward those credentials to the UI API. There is no way to give
    ** the API a session and credentials separately.
    *******************************************************************************/
   public AssistantApi(AssistantRuntime runtime, SignedInPerson person)
   {
      this(runtime, person.session(), person);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantApi(AssistantRuntime runtime, QSession session, SignedInPerson person)
   {
      this.runtime = runtime;
      this.config = runtime.getConfig();
      this.store = runtime.getStore();
      this.session = session;
      this.person = person;
      this.userId = AssistantSecurity.userId(session);
      if(session != null)
      {
         AssistantSecurity.ownerKey(session, config);
      }
   }



   /*******************************************************************************
    ** GET /config - the feature probe. Never throws for a signed-in user.
    *******************************************************************************/
   public Map<String, Object> config() throws QException
   {
      Map<String, Object> result = new LinkedHashMap<>();
      String              reason = null;

      String              message = null;

      /////////////////////////////////////////////////////////////////////////
      // server-wide causes come before the user's own permission, so a      //
      // server without a usable model provider says so (QRun-IO/qbit-       //
      // assistant#82) instead of sending the user to ask for access         //
      /////////////////////////////////////////////////////////////////////////
      if(!config.isEffectivelyEnabled())
      {
         reason = "DISABLED";
         message = DISABLED_MESSAGE;
      }
      else if(activeProvider() == null)
      {
         reason = NOT_CONFIGURED;
         message = NO_MODEL_PROVIDER_MESSAGE;
      }
      else if(!hasAccess())
      {
         reason = "NO_PERMISSION";
         message = NO_PERMISSION_MESSAGE;
      }
      else if(runtime.getPolicyService().current(false).killSwitch())
      {
         reason = "KILL_SWITCH";
         message = KILL_SWITCH_MESSAGE;
      }

      result.put("enabled", reason == null);
      if(reason != null)
      {
         result.put("reason", reason);
         result.put("message", message);
      }
      result.put("shortcut", config.getShortcut());
      result.put("model", reason == null ? activeProvider().model() : config.getModels().getMainModel());
      boolean             attachments = attachmentsSupported();
      Map<String, Object> limits      = new LinkedHashMap<>(Map.of("maxTurnSeconds", config.getMaxTurnSeconds(), "maxToolCallsPerTurn", config.getMaxToolCallsPerTurn()));
      if(attachments)
      {
         limits.put("maxAttachmentBytes", config.getAttachments().getMaxFileBytes());
         limits.put("maxAttachments", ContextBuilder.MAX_ATTACHMENTS);
         limits.put("attachmentTypes", AttachmentService.typeLabels(reason == null && visionModel()));
      }
      result.put("limits", limits);
      result.put("features", Map.of("writes", reason == null && offeredWrites(), "pendingActions", true, "attachments", attachments));
      ProfileService.Persona persona = runtime.getProfileService().persona(session, null);
      Map<String, Object>    profile = new LinkedHashMap<>();
      profile.put("displayName", persona.displayName());
      profile.put("icon", persona.icon());
      profile.put("greeting", persona.greeting());
      profile.put("starterPrompts", reason == null ? starterPrompts(persona) : List.of());
      result.put("profile", profile);
      if(mayQueryConversationsTable())
      {
         result.put("conversationsTable", AssistantConversation.TABLE_NAME);
      }
      if(hasAccess())
      {
         result.put("budgets", ownBudgets());
      }
      return (result);
   }



   /*******************************************************************************
    ** Whether this person is offered a record write tool now: true only for a
    ** person who may create, edit or delete records of some table themselves
    ** (and whom the policy and the data access let the assistant propose it
    ** for). It is the same question the tool-call service answers when the
    ** model's tool list is made, so the panel is told what is true for this
    ** person. Never throws: a person who cannot be confirmed is offered none.
    *******************************************************************************/
   private boolean offeredWrites()
   {
      try
      {
         return (runtime.getToolCalls().offersAny(person(), UiApiToolbox.WRITE_TOOLS));
      }
      catch(AssistantApiException | RuntimeException e)
      {
         return (false);
      }
   }



   /*******************************************************************************
    ** This person's own budgets with what they have used (BudgetService.own):
    ** their own spending against their own limits, never a shared budget's count
    ** and never another person's. Never throws.
    *******************************************************************************/
   private List<Map<String, Object>> ownBudgets()
   {
      List<Map<String, Object>> rs = new ArrayList<>();
      try
      {
         for(BudgetService.Snapshot snapshot : runtime.getBudgetService().own(userId))
         {
            Map<String, Object> budget = new LinkedHashMap<>();
            budget.put("name", snapshot.budget().getName());
            budget.put("period", snapshot.budget().getPeriod());
            budget.put("metric", snapshot.budget().getMetric());
            budget.put("used", snapshot.used());
            budget.put("limit", snapshot.limit());
            budget.put("percent", snapshot.percent());
            budget.put("state", snapshot.state());
            budget.put("startsAgainAt", String.valueOf(BudgetService.periodEnd(snapshot.budget().getPeriod(), snapshot.periodStart())));
            budget.put("text", BudgetService.ownLine(snapshot));
            rs.add(budget);
         }
      }
      catch(QException | RuntimeException e)
      {
         LOG.warn("Could not read the user's own assistant budgets", e);
      }
      return (rs);
   }



   /*******************************************************************************
    ** The signed-in person this API acts as through the UI API. An API bound to
    ** a session alone resolves the session's own id first, once.
    *******************************************************************************/
   private SignedInPerson person() throws AssistantApiException
   {
      if(person == null)
      {
         if(session == null)
         {
            throw (new AssistantApiException(403, "NOT_ALLOWED", NO_PERMISSION_MESSAGE));
         }
         try
         {
            person = SignedInPerson.ofSession(runtime.getQInstance(), session);
            ///////////////////////////////////////////////////////////////////
            // the person is the session the authentication module resolved, //
            // not the object this API was given: it gets its owner key here //
            ///////////////////////////////////////////////////////////////////
            AssistantSecurity.ownerKey(person.session(), config);
         }
         catch(IllegalArgumentException e)
         {
            LOG.warn("An assistant request's session could not be confirmed as its user; refusing to act as that user", logPair("reason", e.getMessage()));
            throw (new AssistantApiException(403, "NOT_ALLOWED", "This session could not be confirmed as a signed-in user."));
         }
      }
      return (person);
   }



   /*******************************************************************************
    ** The example prompts for this user (see StarterPrompts): built from the
    ** tables the user may read, plus the configured ones they may see. Never
    ** throws.
    *******************************************************************************/
   private List<String> starterPrompts(ProfileService.Persona persona)
   {
      try
      {
         ///////////////////////////////////////////////////////////////////////
         // the reads behind the prompts are the assistant's own: the service //
         // makes their context for this person, after its own checks         //
         ///////////////////////////////////////////////////////////////////////
         return (runtime.getStarterPrompts().forUser(runtime.getToolCalls().readContext(person(), null), userId, persona.starterPrompts(),
            runtime.getToolCalls().offers(person(), UiApiToolbox.RECORD_HISTORY)));
      }
      catch(QException | AssistantApiException | RuntimeException e)
      {
         return (List.of());
      }
   }



   /*******************************************************************************
    ** GET /conversations
    *******************************************************************************/
   public Map<String, Object> listConversations(String status) throws QException, AssistantApiException
   {
      requireAccess();
      String effective = "ARCHIVED".equalsIgnoreCase(status) ? "ARCHIVED" : "ACTIVE";
      Set<Integer> running = runningConversationIds();
      List<Map<String, Object>> list = new ArrayList<>();
      for(AssistantConversation conversation : store.listConversations(userId, effective))
      {
         Map<String, Object> item = toJson(conversation);
         item.put("running", running.contains(conversation.getId()));
         list.add(item);
      }
      return (Map.of("conversations", list));
   }



   /*******************************************************************************
    ** POST /conversations
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   public Map<String, Object> createConversation(Map<String, Object> body) throws QException, AssistantApiException
   {
      requireAccess();
      String title = body.get("title") instanceof String s && StringUtils.hasContent(s) ? truncate(s.trim(), 255) : null;
      Map<String, Object> context = body.get("context") instanceof Map<?, ?> m ? ContextBuilder.sanitizePageContext((Map<String, Object>) m) : null;
      AssistantConversation conversation = store.createConversation(userId, title, context == null || context.isEmpty() ? null : JsonUtils.toJson(context));
      return (toJson(conversation));
   }



   /*******************************************************************************
    ** GET /conversations/{id} - the conversation and a page of messages;
    ** marks it read.
    *******************************************************************************/
   public Map<String, Object> getConversation(Integer id, Integer beforeMessageId, Integer limit) throws QException, AssistantApiException
   {
      requireAccess();
      AssistantConversation conversation = requireConversation(id);
      int pageSize = limit == null ? 50 : Math.max(1, Math.min(200, limit));

      List<Map<String, Object>> messages = new ArrayList<>();
      for(AssistantMessage message : store.listMessages(userId, id, beforeMessageId, pageSize))
      {
         messages.add(toJson(repairIfAbandoned(message)));
      }

      if(conversation.getUnreadCount() != null && conversation.getUnreadCount() > 0)
      {
         store.updateFields(AssistantConversation.TABLE_NAME, new QRecord().withValue("id", id).withValue("unreadCount", 0));
         conversation.setUnreadCount(0);
      }

      Map<String, Object> result = new LinkedHashMap<>();
      result.put("conversation", toJson(conversation));
      result.put("messages", messages);
      return (result);
   }



   /*******************************************************************************
    ** A message still STREAMING whose run is not live here: an orphaned run is
    ** recovered; a run that already ended (or is gone) gives the message its
    ** terminal status. A run still alive on another replica is left alone.
    ** Never throws: the conversation is shown either way.
    *******************************************************************************/
   private AssistantMessage repairIfAbandoned(AssistantMessage message)
   {
      if(!"STREAMING".equals(message.getStatus()) || (message.getTurnId() != null && runtime.getRunningTurn(message.getTurnId()) != null))
      {
         return (message);
      }
      try
      {
         AssistantTurn turn = message.getTurnId() == null ? null : store.getTurn(userId, message.getTurnId());
         if(isRunning(turn))
         {
            turn = reapIfOrphaned(turn);
            if(isRunning(turn))
            {
               return (message);
            }
            AssistantMessage reread = store.getMessage(userId, message.getId());
            if(reread != null && !"STREAMING".equals(reread.getStatus()))
            {
               return (reread);
            }
         }
         return (AbandonedTurns.repairMessage(store, userId, message, turn));
      }
      catch(Exception e)
      {
         LOG.warn("Could not check an unfinished assistant message", logPair("messageId", message.getId()));
         return (message);
      }
   }



   /*******************************************************************************
    ** PATCH /conversations/{id}
    *******************************************************************************/
   public Map<String, Object> patchConversation(Integer id, Map<String, Object> body) throws QException, AssistantApiException
   {
      requireAccess();
      AssistantConversation conversation = requireConversation(id);
      QRecord               update       = new QRecord().withValue("id", id);

      if(body.containsKey("title"))
      {
         Object title = body.get("title");
         if(title != null && !(title instanceof String))
         {
            throw (new AssistantApiException(400, "title must be a string."));
         }
         String value = title == null || !StringUtils.hasContent((String) title) ? null : truncate(((String) title).trim(), 255);
         update.setValue("title", value);
         conversation.setTitle(value);
      }
      if(body.containsKey("pinned"))
      {
         if(!(body.get("pinned") instanceof Boolean pinned))
         {
            throw (new AssistantApiException(400, "pinned must be true or false."));
         }
         update.setValue("pinned", pinned);
         conversation.setPinned(pinned);
      }
      if(body.containsKey("status"))
      {
         Object status = body.get("status");
         if(!"ACTIVE".equals(status) && !"ARCHIVED".equals(status))
         {
            throw (new AssistantApiException(400, "status must be ACTIVE or ARCHIVED."));
         }
         update.setValue("status", status);
         conversation.setStatus((String) status);
      }
      if(body.containsKey("read"))
      {
         ////////////////////////////////////////////////////////////////////
         // the panel watched the reply stream in: clear the unread count //
         ////////////////////////////////////////////////////////////////////
         if(!Boolean.TRUE.equals(body.get("read")))
         {
            throw (new AssistantApiException(400, "read can only be true."));
         }
         update.setValue("unreadCount", 0);
         conversation.setUnreadCount(0);
      }

      store.updateFields(AssistantConversation.TABLE_NAME, update);
      return (toJson(conversation));
   }



   /*******************************************************************************
    ** DELETE /conversations/{id}
    *******************************************************************************/
   public void deleteConversation(Integer id) throws QException, AssistantApiException
   {
      requireAccess();
      requireConversation(id);
      for(AssistantTurn turn : store.listRunningTurns(userId))
      {
         if(id.equals(turn.getConversationId()) && isRunning(reapIfOrphaned(turn)))
         {
            throw (new AssistantApiException(409, "This conversation has an answer in progress. Stop it first."));
         }
      }
      store.deleteConversation(userId, id);
   }



   /*******************************************************************************
    ** POST /conversations/{id}/turns - checks, persists the user message, the
    ** (streaming) assistant message and the turn, then starts the engine.
    ** Returns the running turn, whose event log the caller streams.
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   public RunningTurn startTurn(Integer conversationId, Map<String, Object> body) throws QException, AssistantApiException
   {
      requireAccess();
      ///////////////////////////////////////////////////////////////////////
      // a turn runs tools as the signed-in person: without one (a session //
      // that is not its user's) nothing is stored and no turn starts      //
      ///////////////////////////////////////////////////////////////////////
      SignedInPerson turnPerson = person();
      if(runtime.isShuttingDown())
      {
         throw (new AssistantApiException(503, "SHUTTING_DOWN", "The server is restarting. Try again in a moment."));
      }
      String concurrency = config.getDefaultConcurrencyMode();
      if(body.containsKey("concurrency"))
      {
         if(!(body.get("concurrency") instanceof String mode) || !("supersede".equalsIgnoreCase(mode) || "concurrent".equalsIgnoreCase(mode)))
         {
            throw (new AssistantApiException(400, "concurrency must be supersede or concurrent."));
         }
         concurrency = mode.toUpperCase(Locale.ROOT);
      }
      AssistantConversation conversation = requireConversation(conversationId);

      if(!(body.get("text") instanceof String text) || !StringUtils.hasContent(text))
      {
         throw (new AssistantApiException(400, "text is required."));
      }
      if(text.length() > config.getMaxUserMessageChars())
      {
         throw (new AssistantApiException(400, "The message is too long (at most " + config.getMaxUserMessageChars() + " characters)."));
      }
      Map<String, Object> pageContext = body.get("pageContext") instanceof Map<?, ?> m ? ContextBuilder.sanitizePageContext((Map<String, Object>) m) : Map.of();

      PolicyService.EffectivePolicy policy = runtime.getPolicyService().current(true);
      ProviderService.Active        active = runtime.getProviderService().resolve(policy.mainModel());
      if(active == null)
      {
         throw (new AssistantApiException(503, NOT_CONFIGURED, NO_MODEL_PROVIDER_MESSAGE));
      }
      if(policy.killSwitch())
      {
         throw (new AssistantApiException(503, "KILL_SWITCH", KILL_SWITCH_MESSAGE));
      }

      Long capMicros = ProviderService.capMicros(active.row());
      if(capMicros != null && runtime.getProviderService().monthToDateCostMicros(active.providerId()) >= capMicros)
      {
         throw (new AssistantApiException(429, "BUDGET", "The assistant has reached this provider's monthly cost cap. Ask an administrator."));
      }

      ///////////////////////////////////////////////////////////////////////
      // nobody is answered while no spending limit is in force for them:  //
      // refused here, before anything is stored and before any model call, //
      // until an administrator restores a limit (read fresh every time)    //
      ///////////////////////////////////////////////////////////////////////
      if(!runtime.getBudgetService().limitInForce(userId, active, policy.budgets()))
      {
         throw (new AssistantApiException(429, "BUDGET", BudgetService.NO_LIMIT_MESSAGE));
      }

      PolicyService.BudgetStatus budget = runtime.getPolicyService().checkBudget(policy, userId, 0, 0);
      if(budget.hardExceeded())
      {
         throw (new AssistantApiException(429, "BUDGET", budget.message()));
      }

      String limited = runtime.getRateLimiter().tryAcquire(userId, config.getMaxTurnsPerUserPerMinute(), config.getMaxConcurrentTurnsPerUser());
      if(limited != null)
      {
         throw (new AssistantApiException(429, "RATE_LIMIT", limited));
      }

      List<AssistantTurn> remaining = new ArrayList<>();
      for(AssistantTurn other : store.listRunningTurns(userId))
      {
         other = reapIfOrphaned(other);
         if(!isRunning(other) || "SUPERSEDED".equals(other.getCancelReason()))
         {
            continue;
         }
         if("SUPERSEDE".equals(concurrency) && conversationId.equals(other.getConversationId()))
         {
            requestStop(other, "SUPERSEDED");
         }
         else
         {
            remaining.add(other);
         }
      }
      remaining.sort(Comparator.comparing(AssistantTurn::getStartedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
         .thenComparing(AssistantTurn::getId));
      while(remaining.size() >= config.getMaxConcurrentTurnsPerUser())
      {
         requestStop(remaining.removeFirst(), "SUPERSEDED");
      }

      TranscriptRedactor transcript = new TranscriptRedactor(runtime.getQInstance(), config.getClassificationSource());
      transcript.attach();
      try
      {
         if(!StringUtils.hasContent(conversation.getTitle()))
         {
            String title = text;
            store.updateFields(AssistantConversation.TABLE_NAME, new QRecord().withValue("id", conversationId).withValue("title", title));
            conversation.setTitle(title);
         }

         int seq = store.nextMessageSeq(userId, conversationId);
         AssistantMessage userMessage = store.insert(new AssistantMessage()
            .withConversationId(conversationId)
            .withUserId(userId)
            .withRole("USER")
            .withStatus("COMPLETE")
            .withSeq(seq)
            .withPartsJson(new MessageParts().addText(text).toJson()));

         Instant startedAt = runtime.getClock().instant();
         AssistantTurn turn = store.insert(new AssistantTurn()
            .withConversationId(conversationId)
            .withUserId(userId)
            .withUserMessageId(userMessage.getId())
            .withStatus("RUNNING")
            .withModel(active.model())
            .withStartedAt(startedAt)
            .withHeartbeatAt(startedAt)
            .withLeaseOwner(runtime.getInstanceId())
            .withPhase("starting")
            .withConcurrencyMode(concurrency)
            .withToolCallCount(0)
            .withModelCallCount(0));

         AssistantMessage assistantMessage = store.insert(new AssistantMessage()
            .withConversationId(conversationId)
            .withUserId(userId)
            .withRole("ASSISTANT")
            .withStatus("STREAMING")
            .withTurnId(turn.getId())
            .withSeq(seq + 1)
            .withModel(active.model())
            .withPartsJson("[]"));

         store.updateFields(AssistantMessage.TABLE_NAME, new QRecord().withValue("id", userMessage.getId()).withValue("turnId", turn.getId()));
         store.updateFields(AssistantTurn.TABLE_NAME, new QRecord().withValue("id", turn.getId()).withValue("assistantMessageId", assistantMessage.getId()));
         turn.setAssistantMessageId(assistantMessage.getId());

         RunningTurn runningTurn = new RunningTurn(turn.getId(), userId);
         TurnEngine  engine      = new TurnEngine(runtime, turnPerson.session(), userId, conversation, userMessage, assistantMessage, turn, text, pageContext, policy, runningTurn,
            budget.softExceeded() ? budget.message() : null).withPerson(turnPerson).withTranscript(transcript);
         runtime.register(runningTurn);
         if(!runningTurn.isFinalized())
         {
            try
            {
               runtime.getExecutor().submit(engine);
            }
            catch(RuntimeException e)
            {
               runningTurn.forceFinalize("SHUTDOWN");
               throw (e);
            }
         }
         return (runningTurn);
      }
      catch(QException | RuntimeException e)
      {
         transcript.close();
         runtime.getRateLimiter().release(userId);
         throw (e);
      }
      finally
      {
         TranscriptRedactor.detach();
      }
   }



   /*******************************************************************************
    ** Where to read a turn's events from: the live log (this replica) or, for
    ** finished / remote turns, the persisted events.
    *******************************************************************************/
   public record TurnEvents(RunningTurn live, List<TurnEvent> persisted, boolean finished, boolean more)
   {
   }



   /*******************************************************************************
    ** GET /turns/{turnId}/events?after=
    *******************************************************************************/
   public TurnEvents turnEvents(Integer turnId, int after) throws QException, AssistantApiException
   {
      requireAccess();
      AssistantTurn turn = requireTurn(turnId);

      RunningTurn live = runtime.getRunningTurn(turnId);
      if(live != null && userId.equals(live.getUserId()))
      {
         return (new TurnEvents(live, null, false, false));
      }
      turn = reapIfOrphaned(turn);

      List<TurnEvent> events = new ArrayList<>();
      List<AssistantTurnEvent> page = store.listEvents(userId, turnId, after, AssistantStore.EVENT_PAGE_SIZE);
      for(AssistantTurnEvent event : page)
      {
         events.add(forReplay(TurnEvent.fromJson(event.getSeq(), event.getEventType(), event.getDataJson())));
      }
      return (new TurnEvents(null, events, !isRunning(turn), page.size() >= AssistantStore.EVENT_PAGE_SIZE));
   }



   /*******************************************************************************
    ** Read a stored or running turn under the same policy as conversation history.
    *******************************************************************************/
   TurnEvent forReplay(TurnEvent event)
   {
      return (event.forReplay(config));
   }



   /*******************************************************************************
    ** POST /turns/{turnId}/cancel
    *******************************************************************************/
   public Map<String, Object> cancelTurn(Integer turnId) throws QException, AssistantApiException
   {
      requireAccess();
      AssistantTurn turn = requireTurn(turnId);
      if(isRunning(turn))
      {
         turn = requestStop(turn, "USER");
      }
      return (Map.of("status", turn.getStatus()));
   }



   /*******************************************************************************
    ** Durable Stop, shared by the API and superseding another question.
    *******************************************************************************/
   private AssistantTurn requestStop(AssistantTurn turn, String reason) throws QException
   {
      synchronized(store)
      {
         turn = store.getTurn(userId, turn.getId());
         if(!isRunning(turn))
         {
            return (turn);
         }
         RunningTurn live = runtime.getRunningTurn(turn.getId());
         if(live == null && orphaned(turn))
         {
            return (reap(turn, reason));
         }
         Instant now = runtime.getClock().instant();
         if(!store.updateRunningTurn(userId, new QRecord().withValue("id", turn.getId())
            .withValue("status", "CANCELLING").withValue("cancelReason", reason).withValue("cancelRequestedAt", now)))
         {
            return (store.getTurn(userId, turn.getId()));
         }
         turn.setStatus("CANCELLING");
         turn.setCancelReason(reason);
         turn.setCancelRequestedAt(now);
         if(live != null)
         {
            try
            {
               live.cancel(reason);
            }
            catch(Exception e)
            {
               LOG.warn("Assistant stream cancellation failed; watchdog will finalize");
            }
         }
         return (turn);
      }
   }



   /*******************************************************************************
    ** GET /turns/active: the caller's runs, newest first, after orphan recovery.
    *******************************************************************************/
   public Map<String, Object> activeTurns() throws QException, AssistantApiException
   {
      requireAccess();
      List<AssistantTurn> turns = new ArrayList<>();
      for(AssistantTurn turn : store.listRunningTurns(userId))
      {
         turn = reapIfOrphaned(turn);
         if(isRunning(turn))
         {
            turns.add(turn);
         }
      }
      turns.sort(Comparator.comparing(AssistantTurn::getStartedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
         .thenComparing(AssistantTurn::getId).reversed());
      List<Map<String, Object>> rows = new ArrayList<>();
      for(AssistantTurn turn : turns)
      {
         RunningTurn live = runtime.getRunningTurn(turn.getId());
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("turnId", turn.getId());
         row.put("conversationId", turn.getConversationId());
         row.put("assistantMessageId", turn.getAssistantMessageId());
         row.put("userMessageId", turn.getUserMessageId());
         row.put("status", turn.getStatus());
         row.put("phase", live == null ? turn.getPhase() : live.getPhase());
         row.put("startedAt", turn.getStartedAt() == null ? null : turn.getStartedAt().toString());
         row.put("heartbeatAt", turn.getHeartbeatAt() == null ? null : turn.getHeartbeatAt().toString());
         row.put("elapsedMs", turn.getStartedAt() == null ? 0 : Math.max(0, Duration.between(turn.getStartedAt(), runtime.getClock().instant()).toMillis()));
         row.put("live", live != null);
         row.put("concurrencyMode", turn.getConcurrencyMode());
         rows.add(row);
      }
      return (Map.of("turns", rows));
   }



   /*******************************************************************************
    ** Whether a turn row still says it runs.
    *******************************************************************************/
   static boolean isRunning(AssistantTurn turn)
   {
      return (turn != null && ("RUNNING".equals(turn.getStatus()) || "CANCELLING".equals(turn.getStatus())));
   }



   /*******************************************************************************
    ** Ids of the user's conversations with an answer in progress: a RUNNING or
    ** CANCELLING turn that is not orphaned (orphans are recovered on the way,
    ** as in GET /turns/active).
    *******************************************************************************/
   Set<Integer> runningConversationIds() throws QException
   {
      Set<Integer> ids = new HashSet<>();
      for(AssistantTurn turn : store.listRunningTurns(userId))
      {
         turn = reapIfOrphaned(turn);
         if(isRunning(turn) && turn.getConversationId() != null)
         {
            ids.add(turn.getConversationId());
         }
      }
      return (ids);
   }



   /*******************************************************************************
    ** Whether a turn row (of any owner) is an answer still in progress: running
    ** here, or running elsewhere and not orphaned. Read-only (no recovery).
    *******************************************************************************/
   boolean inProgress(AssistantTurn turn)
   {
      return (isRunning(turn) && (runtime.getRunningTurn(turn.getId()) != null || !orphaned(turn)));
   }



   /*******************************************************************************
    ** Whether this session may query the conversation table in the standard
    ** table UI (assistant access or admin; rows stay owner-locked).
    *******************************************************************************/
   private boolean mayQueryConversationsTable()
   {
      if(userId == null || QContext.getQInstance() == null || QContext.getQInstance().getTable(AssistantConversation.TABLE_NAME) == null)
      {
         return (false);
      }
      return (PermissionsHelper.hasTablePermission(new QueryInput(AssistantConversation.TABLE_NAME), AssistantConversation.TABLE_NAME, TablePermissionSubType.READ));
   }



   /*******************************************************************************
    ** A remote run loses its lease, exceeds the absolute deadline, or has a
    ** cancellation request that its owner did not acknowledge in time.
    *******************************************************************************/
   private boolean orphaned(AssistantTurn turn)
   {
      Instant now = runtime.getClock().instant();
      Instant heartbeat = turn.getHeartbeatAt() == null ? turn.getStartedAt() : turn.getHeartbeatAt();
      return ((heartbeat != null && heartbeat.isBefore(now.minusSeconds(config.getTurnLeaseSeconds())))
         || (turn.getStartedAt() != null && turn.getStartedAt().isBefore(now.minusSeconds(maxStreamSeconds())))
         || ("CANCELLING".equals(turn.getStatus()) && turn.getCancelRequestedAt() != null
         && turn.getCancelRequestedAt().isBefore(now.minusSeconds(config.getTurnLeaseSeconds()))));
   }



   /*******************************************************************************
    ** Recover an abandoned run and leave a terminal replay for refreshes.
    *******************************************************************************/
   AssistantTurn reapIfOrphaned(AssistantTurn turn) throws QException
   {
      synchronized(store)
      {
         if(!isRunning(turn) || runtime.getRunningTurn(turn.getId()) != null || !orphaned(turn))
         {
            return (turn);
         }
         String reason = "CANCELLING".equals(turn.getStatus()) && turn.getCancelRequestedAt() != null
            && turn.getCancelRequestedAt().isBefore(runtime.getClock().instant().minusSeconds(config.getTurnLeaseSeconds()))
            ? (turn.getCancelReason() == null ? "USER" : turn.getCancelReason()) : null;
         return (reap(turn, reason));
      }
   }



   /*******************************************************************************
    ** Re-read before recovery; never overwrite an already terminal row or
    ** append another terminal event. Each persistence step is independent.
    *******************************************************************************/
   private AssistantTurn reap(AssistantTurn turn, String cancelReason) throws QException
   {
      AssistantTurn current = store.getTurn(userId, turn.getId());
      if(!isRunning(current))
      {
         return (current);
      }
      if(!orphaned(current))
      {
         return (cancelReason == null ? current : requestStop(current, cancelReason));
      }
      // Recovery only appends fixed notices to already redacted stored parts (or
      // crash placeholders). It never reloads model/tool values or raw user text.
      AbandonedTurns.finalizeRun(store, runtime.getClock().instant(), userId, current, cancelReason);
      return (store.getTurn(userId, current.getId()));
   }



   /*******************************************************************************
    ** POST /messages/{id}/feedback
    *******************************************************************************/
   public void feedback(Integer messageId, Map<String, Object> body) throws QException, AssistantApiException
   {
      requireAccess();
      AssistantMessage message = store.getMessage(userId, messageId);
      if(message == null)
      {
         throw (new AssistantApiException(404, "Message not found."));
      }
      if(!"ASSISTANT".equals(message.getRole()))
      {
         throw (new AssistantApiException(400, "Feedback is only for assistant messages."));
      }
      Object rating = body.get("rating");
      if(!(rating instanceof Number number) || (number.intValue() != 1 && number.intValue() != -1) || number.doubleValue() != number.intValue())
      {
         throw (new AssistantApiException(400, "rating must be 1 or -1."));
      }
      String reason  = body.get("reason") instanceof String s ? truncate(s, 64) : null;
      String comment = body.get("comment") instanceof String s ? truncate(s, 4000) : null;

      store.insert(new AssistantFeedback()
         .withMessageId(messageId)
         .withConversationId(message.getConversationId())
         .withUserId(userId)
         .withRating(number.intValue())
         .withReason(reason)
         .withComment(comment));
   }



   /*******************************************************************************
    ** POST /client-errors: an error the panel hit, reported by the user's own
    ** browser. Any signed-in user may report (also when the assistant is off
    ** for them); only bounded, scrubbed fields are stored (ClientErrors), and
    ** conversation / message / turn ids only when they are the user's own.
    ** Over the per-user rate limit the report is acknowledged but dropped
    ** (accepted: false), never a 429, so a looping client is not spammed.
    *******************************************************************************/
   public Map<String, Object> reportClientError(Map<String, Object> body) throws QException, AssistantApiException
   {
      if(userId == null)
      {
         throw (new AssistantApiException(403, "NO_PERMISSION", "Sign in to report errors."));
      }
      if(body == null)
      {
         throw (new AssistantApiException(400, "A JSON object is required."));
      }
      String scope = ClientErrors.token(body.get("scope"), ClientErrors.SCOPE_MAX);
      if(scope == null)
      {
         throw (new AssistantApiException(400, "scope is required."));
      }
      String message = ClientErrors.text(body.get("message"), ClientErrors.MESSAGE_MAX);
      if(message == null)
      {
         throw (new AssistantApiException(400, "message is required."));
      }
      if(!runtime.getClientErrors().tryAcquire(userId, config.getClientErrorsPerUserPerMinute()))
      {
         return (Map.of("accepted", false));
      }

      Integer conversationId = ClientErrors.id(body.get("conversationId"));
      Integer messageId      = ClientErrors.id(body.get("messageId"));
      Integer turnId         = ClientErrors.id(body.get("turnId"));
      AssistantClientError row = new AssistantClientError()
         .withUserId(userId)
         .withScope(scope)
         .withMessage(message)
         .withErrorName(ClientErrors.token(body.get("errorName"), ClientErrors.ERROR_NAME_MAX))
         .withStack(ClientErrors.text(body.get("stack"), ClientErrors.STACK_MAX))
         .withComponentStack(ClientErrors.text(body.get("componentStack"), ClientErrors.COMPONENT_STACK_MAX))
         .withRequestId(ClientErrors.token(body.get("requestId"), ClientErrors.REQUEST_ID_MAX))
         .withRoute(ClientErrors.route(body.get("route")))
         .withConversationId(conversationId != null && store.getConversation(userId, conversationId) != null ? conversationId : null)
         .withMessageId(messageId != null && store.getMessage(userId, messageId) != null ? messageId : null)
         .withTurnId(turnId != null && store.getTurn(userId, turnId) != null ? turnId : null)
         .withPartType(ClientErrors.token(body.get("partType"), ClientErrors.PART_TYPE_MAX))
         .withRenderType(ClientErrors.token(body.get("renderType"), ClientErrors.RENDER_TYPE_MAX))
         .withAppVersion(ClientErrors.token(body.get("appVersion"), ClientErrors.APP_VERSION_MAX))
         .withOccurredAt(runtime.getClientErrors().occurredAt(body.get("occurredAt")));
      AssistantClientError saved = store.insert(row);

      //////////////////////////////////////////////////////////////////////
      // structured, no reported text: the row holds the (scrubbed) text //
      //////////////////////////////////////////////////////////////////////
      LOG.info("Assistant client error reported", logPair("clientErrorId", saved.getId()), logPair("scope", row.getScope()),
         logPair("partType", row.getPartType()), logPair("renderType", row.getRenderType()), logPair("conversationId", row.getConversationId()),
         logPair("messageId", row.getMessageId()), logPair("turnId", row.getTurnId()));
      return (Map.of("accepted", true));
   }



   /*******************************************************************************
    ** The user's action state. Also used by extensions to recheck a proposal
    ** during a review. This path must never invoke a review callback.
    *******************************************************************************/
   public Map<String, Object> actionState(Integer id) throws QException, AssistantApiException
   {
      requireAccess();
      return (describe(expireIfDue(requireAction(id))));
   }



   /*******************************************************************************
    ** Read a single card, including any review supplied by a registered tool.
    *******************************************************************************/
   public Map<String, Object> getAction(Integer id) throws QException, AssistantApiException
   {
      var card = actionState(id);
      if(AssistantPendingAction.STATUS_PENDING.equals(card.get("status")) && card.get("toolName") instanceof String tool)
      {
         var changes = runtime.getToolCalls().review(person(), id, tool);
         if(changes != null)
         {
            card.put("changes", changes);
         }
      }
      return (card);
   }



   /*******************************************************************************
    ** On-demand detail for a single action. Lists, decision receipts and
    ** model context never receive the extension's additional review text.
    *******************************************************************************/
   public Map<String, Object> actionCard(Integer id) throws QException, AssistantApiException
   {
      Map<String, Object> card = getAction(id);
      if(!"PENDING".equals(card.get("status")) || !(card.get("toolName") instanceof String tool)
         || !tool.equals(card.get("actionKind")) || session != QContext.getQSession())
      {
         return (card);
      }
      for(var family : config.getToolFamilies())
      {
         if(family instanceof ExtensionToolFamily extension && extension.ownsWrite(tool))
         {
            try
            {
               var policy = runtime.getPolicyService().current(true);
               if(!policy.killSwitch() && policy.tools().allows(tool))
               {
                  String review = extension.review(tool, id);
                  if(StringUtils.hasContent(review))
                  {
                     card.put("changes", List.of(Map.of("field", "Review", "label", "Review", "value", review)));
                  }
               }
            }
            catch(QException | RuntimeException unavailable)
            {
               // A stale or inaccessible proposal can still be rejected by its owner.
               // Do not expose the exception or proposal data in the card or logs.
            }
            break;
         }
      }
      return (card);
   }



   /*******************************************************************************
    ** GET /actions?status=&conversationId=: the user's own pending actions,
    ** newest first, of one status (PENDING for what still waits for them) and
    ** of one conversation when asked. Expiry is evaluated as they are read: an
    ** action past its time is marked, and reported, as EXPIRED.
    *******************************************************************************/
   public Map<String, Object> listActions(String status, Integer conversationId) throws QException, AssistantApiException
   {
      requireAccess();
      String wanted = StringUtils.hasContent(status) ? status.trim().toUpperCase(Locale.ROOT) : null;
      if(wanted != null && !ACTION_STATUSES.contains(wanted))
      {
         throw (new AssistantApiException(400, "Unknown status. Use one of " + String.join(", ", ACTION_STATUSES) + "."));
      }
      List<Map<String, Object>> list = new ArrayList<>();
      for(AssistantPendingAction action : store.listOwnPendingActions(userId, wanted, conversationId, MAX_LISTED_ACTIONS))
      {
         action = expireIfDue(action);
         if(wanted == null || wanted.equals(action.getStatus()))
         {
            list.add(describe(action));
         }
      }
      return (Map.of("actions", list));
   }



   /*******************************************************************************
    ** POST /actions/{id}/confirm: have the tool-call service run the proposed
    ** write with THIS request's person (the user's own session), then put the
    ** result into the conversation. The service does the rest itself: it loads
    ** the stored action of this user, checks it, claims it so it never runs
    ** twice, runs it, marks it and writes its tool-call log row.
    *******************************************************************************/
   public Map<String, Object> confirmAction(Integer id) throws QException, AssistantApiException
   {
      requireAccess();
      ToolCallService.Confirmation confirmation;
      try
      {
         confirmation = runtime.getToolCalls().confirm(person(), id);
      }
      catch(ToolCallService.ConfirmationRefused e)
      {
         throw (switch(e.getReason())
         {
            case NOT_FOUND -> new AssistantApiException(404, e.getMessage());
            case NOT_PENDING, TURN_RUNNING, ALREADY_HANDLED -> new AssistantApiException(409, e.getMessage());
            case KILL_SWITCH -> new AssistantApiException(503, "KILL_SWITCH", KILL_SWITCH_MESSAGE);
            case NO_ACCESS, NOT_ALLOWED -> new AssistantApiException(403, "NOT_ALLOWED", e.getMessage());
         });
      }

      AssistantPendingAction action  = confirmation.action();
      UiApiToolbox.Outcome   outcome = confirmation.outcome();
      AiToolResult           result  = outcome.getResult();
      reportDecision(action, result, result.getOutcome() == AiToolOutcome.OK);

      Map<String, Object> rs = describe(action);
      rs.put("outcome", result.getOutcome() == null ? null : result.getOutcome().name());
      rs.put("message", result.getModelContent());
      if(outcome.getAuditHref() != null)
      {
         rs.put("href", outcome.getAuditHref());
      }
      else if(!result.getRecordRefs().isEmpty() && TurnEngine.isAppHref(result.getRecordRefs().get(0).getHref()))
      {
         //////////////////////////////////////////////////////////////
         // e.g. the job a confirmed bulk load launched              //
         //////////////////////////////////////////////////////////////
         rs.put("href", result.getRecordRefs().get(0).getHref());
      }
      return (rs);
   }



   /*******************************************************************************
    ** Put the outcome of a confirmed action into the conversation, as a message
    ** of the assistant: what was done (or that it was not) and links to the
    ** records. The user sees it in the thread, and the model reads it as history
    ** on the next question, so work that continues after a confirmation knows
    ** what exists. A failure to store it never fails the confirmation.
    *******************************************************************************/
   private void reportDecision(AssistantPendingAction action, AiToolResult result, boolean ok)
   {
      if(action.getConversationId() == null)
      {
         return;
      }
      try
      {
         List<Map<String, Object>> refs  = new ArrayList<>();
         StringBuilder             links = new StringBuilder();
         for(AiRecordRef ref : result.getRecordRefs() == null ? List.<AiRecordRef>of() : result.getRecordRefs())
         {
            if(ref.getHref() != null && TurnEngine.isAppHref(ref.getHref()))
            {
               Map<String, Object> one = new LinkedHashMap<>();
               one.put("tableName", ref.getTableName());
               one.put("tableLabel", ref.getTableLabel());
               one.put("id", ref.getId());
               one.put("label", ref.getLabel());
               one.put("href", ref.getHref());
               refs.add(one);
               links.append("\n- [").append(String.valueOf(ref.getLabel()).replace("[", "(").replace("]", ")")).append("](").append(ref.getHref()).append(")");
            }
         }
         String summary = StringUtils.hasContent(result.getSummary()) ? result.getSummary() : (ok ? "The change was made" : "The change was not made");
         String text    = (ok ? "Done. " : "That did not work. ") + summary + (summary.endsWith(".") ? "" : ".") + links;
         ///////////////////////////////////////////////////////////////////////
         // the outcome of a tool whose summary can repeat what the           //
         // application said (a process run) is text for the person and data  //
         // for a model that reads the thread later                           //
         ///////////////////////////////////////////////////////////////////////
         MessageParts parts = MessageParts.decisionReceipt(config, action.getToolName(), truncate(text, 2000));
         if(!refs.isEmpty())
         {
            parts.addRecordRefs(refs);
         }
         store.insert(new AssistantMessage()
            .withConversationId(action.getConversationId())
            .withUserId(userId)
            .withRole("ASSISTANT")
            .withStatus("COMPLETE")
            .withSeq(store.nextMessageSeq(userId, action.getConversationId()))
            .withPartsJson(parts.toJson()));
      }
      catch(QException | RuntimeException e)
      {
         LOG.warn("Could not add the outcome of a confirmed action to its conversation", logPair("actionId", action.getId()), logPair("errorClass", e.getClass().getSimpleName()));
      }
   }



   /*******************************************************************************
    ** POST /actions/{id}/reject: nothing runs.
    *******************************************************************************/
   public Map<String, Object> rejectAction(Integer id) throws QException, AssistantApiException
   {
      requireAccess();
      try
      {
         return (describe(runtime.getToolCalls().cancel(person(), id)));
      }
      catch(ToolCallService.ConfirmationRefused e)
      {
         throw (switch(e.getReason())
         {
            case NOT_FOUND -> new AssistantApiException(404, e.getMessage());
            case NO_ACCESS, NOT_ALLOWED -> new AssistantApiException(403, "NOT_ALLOWED", e.getMessage());
            default -> new AssistantApiException(409, e.getMessage());
         });
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantPendingAction requireAction(Integer id) throws QException, AssistantApiException
   {
      AssistantPendingAction action = id == null ? null : store.getPendingAction(userId, id);
      if(action == null)
      {
         throw (new AssistantApiException(404, "Action not found."));
      }
      return (action);
   }



   /*******************************************************************************
    ** The action as it is now, expired first when its time has passed. Expiry
    ** is decided by the tool-call service, through the same single decision as
    ** a confirmation or a cancellation: an action another request has just
    ** confirmed is never marked EXPIRED, and comes back as what it really is.
    *******************************************************************************/
   private AssistantPendingAction expireIfDue(AssistantPendingAction action) throws QException
   {
      AssistantPendingAction current = runtime.getToolCalls().expiredIfDue(userId, action);
      return (current == null ? action : current);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   static Map<String, Object> toJson(AssistantPendingAction action)
   {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("id", action.getId());
      map.put("status", action.getStatus());
      map.put("toolName", action.getToolName());
      map.put("actionKind", actionKind(action));
      map.put("conversationId", action.getConversationId());
      map.put("tableName", action.getTableName());
      map.put("recordId", action.getRecordId());
      map.put("summary", action.getSummary());
      map.put("httpStatus", action.getHttpStatus());
      map.put("resultSummary", action.getResultSummary());
      map.put("createdAt", action.getCreateDate() == null ? null : action.getCreateDate().toString());
      map.put("expiresAt", action.getExpiresAt() == null ? null : action.getExpiresAt().toString());
      map.put("decidedAt", action.getDecidedAt() == null ? null : action.getDecidedAt().toString());
      return (map);
   }



   /*******************************************************************************
    ** What a pending action proposes. One stored before kinds were kept is a
    ** record change by its tool's name, or else the tool's name.
    *******************************************************************************/
   static String actionKind(AssistantPendingAction action)
   {
      if(StringUtils.hasContent(action.getActionKind()))
      {
         return (action.getActionKind());
      }
      return (switch(String.valueOf(action.getToolName()))
      {
         case UiApiToolbox.CREATE_RECORD -> ActionKinds.RECORD_CREATE;
         case UiApiToolbox.UPDATE_RECORD -> ActionKinds.RECORD_UPDATE;
         case UiApiToolbox.DELETE_RECORD -> ActionKinds.RECORD_DELETE;
         default -> action.getToolName();
      });
   }



   /*******************************************************************************
    ** A pending action as its owner's card needs it: its state; for a process
    ** run the process and the lines of its card (the process, every input, the
    ** records it runs over, where it stops); and for a
    ** change to one record the table's label, a link to the record, and one
    ** line per field (an update: the value before and after; a create: the
    ** value; a delete: what the record held). The values before are what was
    ** stored with the proposal, after the exposure rules of get_record.
    *******************************************************************************/
   private Map<String, Object> describe(AssistantPendingAction action)
   {
      Map<String, Object> map  = toJson(action);
      String              kind = actionKind(action);
      if(ActionKinds.PROCESS_RUN.equals(kind))
      {
         ///////////////////////////////////////////////////////////////////////
         // a process run: the lines its card showed when it was proposed     //
         // (the process, every input, the records, where it stops), as they //
         // were stored with the proposal                                     //
         ///////////////////////////////////////////////////////////////////////
         Map<String, Object> plan = storedObject(action.getParamsJson());
         if(plan != null)
         {
            map.put("processName", plan.get("process"));
            map.put("processLabel", plan.get("label"));
            map.put("changes", plan.get("card") instanceof List<?> card ? card : List.of());
            if(plan.get("records") instanceof List<?> records && !records.isEmpty())
            {
               //////////////////////////////////////////////////////////////////
               // a run over a set: every record of the set by name (the card  //
               // lists them and scrolls), and what was kept of them as they   //
               // were: how many, and a capped sample of their values           //
               //////////////////////////////////////////////////////////////////
               map.put("recordCount", plan.get("count"));
               map.put("records", ActionKinds.recordLinks(action.getTableName(), records));
               Map<String, Object> before = action.getBeforeJson() == null ? null : storedObject(action.getBeforeJson());
               if(before != null)
               {
                  map.put("recordsBefore", before);
               }
            }
         }
         if(action.getTableName() != null && runtime.getQInstance().getTable(action.getTableName()) != null)
         {
            QTableMetaData table = runtime.getQInstance().getTable(action.getTableName());
            map.put("tableLabel", table.getLabel() == null ? action.getTableName() : table.getLabel());
         }
         return (map);
      }
      if(!ActionKinds.isRecordWrite(kind) || action.getTableName() == null)
      {
         return (map);
      }
      QTableMetaData table = runtime.getQInstance().getTable(action.getTableName());
      map.put("tableLabel", table == null || table.getLabel() == null ? action.getTableName() : table.getLabel());
      if(action.getRecordId() != null)
      {
         map.put("recordHref", AiLinkBuilder.recordHref(action.getTableName(), action.getRecordId()));
      }
      Map<String, Object> values = storedObject(action.getParamsJson());
      Map<String, Object> before = action.getBeforeJson() == null ? null : storedObject(action.getBeforeJson());
      map.put("changes", ActionKinds.changes(table, values == null ? Map.of() : values, ActionKinds.RECORD_UPDATE.equals(kind) ? before : null));
      if(ActionKinds.RECORD_DELETE.equals(kind))
      {
         map.put("before", ActionKinds.fieldLines(table, before));
      }
      return (map);
   }



   /*******************************************************************************
    ** A stored JSON object, or null when it cannot be read.
    *******************************************************************************/
   private static Map<String, Object> storedObject(String json)
   {
      try
      {
         return (json == null ? null : JsonUtils.toObject(json, new TypeReference<LinkedHashMap<String, Object>>() {}));
      }
      catch(Exception e)
      {
         return (null);
      }
   }



   /*******************************************************************************
    ** GET /access?table=&prompt=: "explain access" for the calling user: per
    ** table, the user's UI permissions (GET /qqq/v1/metaData with their own
    ** session), the assistant's data access, and each tool's verdict with the
    ** reason.
    *******************************************************************************/
   public Map<String, Object> access(String table, String prompt) throws QException, AssistantApiException
   {
      return (access(table, prompt, null));
   }



   /*******************************************************************************
    ** A supplied turn must belong to this user before using it for attribution.
    *******************************************************************************/
   public Map<String, Object> access(String table, String prompt, Integer turnId) throws QException, AssistantApiException
   {
      requireAccess();
      if(turnId != null)
      {
         requireTurn(turnId);
      }
      List<Map<String, Object>> tables = new ArrayList<>();
      for(AccessExplainer.TableAccess access : runtime.getAccessExplainer().explain(session.getUuid(), person().credentials(), runtime.getPolicyService().current(false).tools(), table, prompt, turnId == null ? null : String.valueOf(turnId)))
      {
         if(!access.uiVisible() && access.mode() == DataAccessMode.NONE)
         {
            continue;
         }
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("table", access.table());
         row.put("label", access.label());
         row.put("dataAccess", access.mode().name());
         row.put("dataAccessSource", access.modeSource());
         row.put("ui", Map.of("visible", access.uiVisible(), "read", access.uiRead(), "insert", access.uiInsert(), "edit", access.uiEdit(), "delete", access.uiDelete()));
         List<Map<String, Object>> operations = new ArrayList<>();
         for(AccessExplainer.OperationCheck check : access.operations())
         {
            operations.add(Map.of("tool", check.tool(), "operation", check.operation(), "allowed", check.allowed(), "reason", check.reason()));
         }
         row.put("operations", operations);
         tables.add(row);
      }
      return (Map.of("tables", tables));
   }



   /*******************************************************************************
    ** The configured turn time limit (replay loops are capped by it).
    *******************************************************************************/
   public int maxTurnSeconds()
   {
      return (config.getMaxTurnSeconds());
   }



   /*******************************************************************************
    ** Hard upper bound for remote stream polling and stale-run recovery.
    *******************************************************************************/
   public long maxStreamSeconds()
   {
      return (config.getMaxTurnSeconds() + (long) config.getTurnForceFinalizeGraceSeconds() + config.getTurnLeaseSeconds());
   }



   /*******************************************************************************
    ** The user may use the panel: enabled, signed in, assistant.hasAccess.
    *******************************************************************************/
   public boolean hasAccess()
   {
      return (userId != null && session.hasPermission(AssistantQBitConfig.ACCESS_PERMISSION));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private void requireAccess() throws AssistantApiException
   {
      if(!config.isEffectivelyEnabled())
      {
         throw (new AssistantApiException(503, "DISABLED", DISABLED_MESSAGE));
      }
      if(!hasAccess())
      {
         if(activeProviderOrNull() == null)
         {
            throw (new AssistantApiException(503, NOT_CONFIGURED, NO_MODEL_PROVIDER_MESSAGE));
         }
         throw (new AssistantApiException(403, "NO_PERMISSION", NO_PERMISSION_MESSAGE));
      }
   }



   /*******************************************************************************
    ** The active provider, or null when none is usable or it cannot be read
    ** (only used to pick the clearer refusal).
    *******************************************************************************/
   private ProviderService.Active activeProviderOrNull()
   {
      try
      {
         return (activeProvider());
      }
      catch(QException | RuntimeException e)
      {
         return (null);
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantConversation requireConversation(Integer id) throws QException, AssistantApiException
   {
      AssistantConversation conversation = id == null ? null : store.getConversation(userId, id);
      if(conversation == null)
      {
         throw (new AssistantApiException(404, "Conversation not found."));
      }
      return (conversation);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantTurn requireTurn(Integer id) throws QException, AssistantApiException
   {
      AssistantTurn turn = id == null ? null : store.getTurn(userId, id);
      if(turn == null)
      {
         throw (new AssistantApiException(404, "Turn not found."));
      }
      return (turn);
   }



   /*******************************************************************************
    ** A title from the first user message (phase 1; Haiku titles in phase 2).
    *******************************************************************************/
   static String deriveTitle(String text)
   {
      String line = text.strip().split("\\R", 2)[0].replaceAll("\\s+", " ").strip();
      if(line.length() <= TITLE_MAX_CHARS)
      {
         return (line);
      }
      String cut = line.substring(0, TITLE_MAX_CHARS - 1);
      int    space = cut.lastIndexOf(' ');
      if(space > TITLE_MAX_CHARS / 2)
      {
         cut = cut.substring(0, space);
      }
      return (cut + "…");
   }



   /*******************************************************************************
    ** Conversation JSON (contract type Conversation).
    *******************************************************************************/
   static Map<String, Object> toJson(AssistantConversation conversation)
   {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("id", conversation.getId());
      map.put("title", conversation.getTitle());
      map.put("status", conversation.getStatus());
      map.put("pinned", Boolean.TRUE.equals(conversation.getPinned()));
      map.put("lastMessageAt", conversation.getLastMessageAt() == null ? null : conversation.getLastMessageAt().toString());
      map.put("unreadCount", conversation.getUnreadCount() == null ? 0 : conversation.getUnreadCount());
      map.put("createDate", conversation.getCreateDate() == null ? null : conversation.getCreateDate().toString());
      return (map);
   }



   /*******************************************************************************
    ** Message JSON (contract type Message).
    *******************************************************************************/
   private Map<String, Object> toJson(AssistantMessage message)
   {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("id", message.getId());
      map.put("role", message.getRole());
      map.put("status", message.getStatus());
      map.put("turnId", message.getTurnId());
      map.put("createDate", message.getCreateDate() == null ? null : message.getCreateDate().toString());
      map.put("parts", MessageParts.fromJson(message.getPartsJson()).forDisplay(config));
      return (map);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static String truncate(String value, int max)
   {
      return (value == null || value.length() <= max ? value : value.substring(0, max));
   }



   /*******************************************************************************
    ** Whether files attached in the panel are read: enabled in the QBit config
    ** and uploads configured in core (an uploads storage table).
    *******************************************************************************/
   private boolean attachmentsSupported()
   {
      return (Boolean.TRUE.equals(config.getAttachments().getEnabled()) && UploadRefSource.configured());
   }



   /*******************************************************************************
    ** Whether the model that answers reads images.
    *******************************************************************************/
   private boolean visionModel() throws QException
   {
      ProviderService.Active active = activeProvider();
      if(active == null || active.provider() == null)
      {
         return (false);
      }
      ModelCapabilities capabilities = active.provider().getCapabilities(active.model());
      return (capabilities != null && Boolean.TRUE.equals(capabilities.getVision()));
   }



   /*******************************************************************************
    ** The provider answers would come from now, or null.
    *******************************************************************************/
   private ProviderService.Active activeProvider() throws QException
   {
      return (runtime.getProviderService().resolve(runtime.getPolicyService().current(false).mainModel()));
   }

}
