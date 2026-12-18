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

package com.kingsrook.qbits.assistant.engine;


import java.io.Serializable;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.SignedInPerson;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.metadata.AssistantMetaDataBuilder;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantPendingActionClaim;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.processes.AssistantRetentionStep;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.processes.RunProcessAction;
import com.kingsrook.qqq.backend.core.actions.tables.QueryAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunProcessInput;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunProcessOutput;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QueryInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.data.QRecordEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ADMIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** A pending action is decided once, and expiry is one of the decisions:
 ** - an action somebody confirmed is never marked EXPIRED afterwards, by a
 **   list that read it before it was confirmed, or by anything else;
 ** - of a confirmation and an expiry that arrive together exactly one wins;
 ** - an action left RUNNING by a server that stopped is ended as FAILED
 **   ("outcome unknown") by the retention process, with a log row, and then
 **   removed like any other once it is old enough.
 *******************************************************************************/
class PendingActionExpiryTest extends BaseAssistantTest
{
   private static final String LISTING = "listing";

   private final MovingClock clock = new MovingClock();
   private       RacingStore store;



   /*******************************************************************************
    ** A runtime on a clock the test moves and a store whose list can be held
    ** between its read and what its caller does next.
    *******************************************************************************/
   @BeforeEach
   void useTestRuntime()
   {
      config.getRuntime().close();
      store = new RacingStore(config);
      config.setRuntime(new AssistantRuntime(qInstance, config, clock, store));
   }



   /*******************************************************************************
    ** The review's case. A list reads the action while it is still pending, a
    ** moment before its time is up. The person's confirmation, made in that
    ** moment, claims it and runs the change. The time passes, and the list goes
    ** on to expire what it read. The action stays EXECUTED and is reported as
    ** EXECUTED: the person is never told "expired, nothing changed" about a
    ** change that was made (they would ask for it again, and a create would be
    ** made twice).
    *******************************************************************************/
   @Test
   void aListThatReadTheActionBeforeItWasConfirmedDoesNotExpireItAfterwards() throws Exception
   {
      Integer actionId = proposeAPost("Confirmed a moment before it lapsed");
      Instant expires  = pendingAction(actionId).getExpiresAt();
      clock.now = expires.minusSeconds(1);

      store.readByTheList = new CountDownLatch(1);
      store.letTheListGoOn = new CountDownLatch(1);
      ExecutorService pool = Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, LISTING));
      Future<Map<String, Object>> listing;
      try
      {
         listing = pool.submit(() ->
         {
            QContext.init(qInstance, AssistantTestFixture.sessionFor(ADMIN));
            try
            {
               return (new AssistantApi(config.getRuntime(), QContext.getQSession()).listActions(null, null));
            }
            finally
            {
               QContext.clear();
            }
         });
         assertThat(store.readByTheList.await(30, TimeUnit.SECONDS)).as("the list has read the action as PENDING").isTrue();

         ToolCallService.Confirmation confirmation = service().confirm(person(ADMIN), actionId);
         assertThat(confirmation.action().getStatus()).isEqualTo(AssistantPendingAction.STATUS_EXECUTED);

         clock.now = expires.plusSeconds(5);
         store.letTheListGoOn.countDown();
         Map<String, Object> listed = listing.get(30, TimeUnit.SECONDS);

         @SuppressWarnings("unchecked")
         List<Map<String, Object>> actions = (List<Map<String, Object>>) listed.get("actions");
         assertThat(actions).singleElement().satisfies(action ->
         {
            assertThat(action).as("reported as what it is").containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
            assertThat(String.valueOf(action.get("resultSummary"))).doesNotContain("Expired");
         });
      }
      finally
      {
         store.letTheListGoOn.countDown();
         pool.shutdownNow();
      }

      AssistantPendingAction stored = pendingAction(actionId);
      assertThat(stored.getStatus()).as("the status of a change that was made is not overwritten").isEqualTo(AssistantPendingAction.STATUS_EXECUTED);
      assertThat(stored.getResultSummary()).doesNotContain("Expired");
      assertThat(postsTitled("Confirmed a moment before it lapsed")).as("made once").hasSize(1);
      assertThat(own(AssistantPendingActionClaim.TABLE_NAME, AssistantPendingActionClaim.class)).singleElement()
         .satisfies(claim -> assertThat(claim.getDecision()).as("the one decision was the confirmation").isEqualTo(AssistantPendingAction.STATUS_RUNNING));

      ///////////////////////////////////////////////////////////////////////
      // a second click after the time is up finds it done, not expired    //
      ///////////////////////////////////////////////////////////////////////
      assertThatThrownBy(() -> service().confirm(person(ADMIN), actionId)).isInstanceOfSatisfying(ToolCallService.ConfirmationRefused.class,
         refused -> assertThat(refused.getMessage()).contains("executed"));
      assertThatThrownBy(() -> service().cancel(person(ADMIN), actionId)).isInstanceOf(ToolCallService.ConfirmationRefused.class);
      assertThat(pendingAction(actionId).getStatus()).isEqualTo(AssistantPendingAction.STATUS_EXECUTED);
      assertThat(postsTitled("Confirmed a moment before it lapsed")).hasSize(1);
   }



   /*******************************************************************************
    ** Two threads, one action, again and again: one claims it for a
    ** confirmation while the other expires it. Exactly one of them is answered
    ** true every time, there is one claim, and the action's status is the
    ** winner's: never EXPIRED over RUNNING, never RUNNING over EXPIRED.
    *******************************************************************************/
   @Test
   void ofAConfirmationAndAnExpiryAtOnceExactlyOneWins() throws Exception
   {
      int confirmedFirst = 0;
      for(int round = 0; round < 20; round++)
      {
         Integer         actionId = proposeAPost("Raced " + round);
         Instant         now      = clock.instant();
         CyclicBarrier   together = new CyclicBarrier(2);
         ExecutorService pool     = Executors.newFixedThreadPool(2);
         try
         {
            Future<Boolean> confirming = pool.submit(() -> decide(together, () -> store.decidePendingAction(ADMIN, actionId, AssistantPendingAction.STATUS_RUNNING, null, now)));
            Future<Boolean> expiring   = pool.submit(() -> decide(together, () -> store.expirePendingAction(ADMIN, actionId, now)));
            boolean confirmed = confirming.get(30, TimeUnit.SECONDS);
            boolean expired   = expiring.get(30, TimeUnit.SECONDS);

            assertThat(confirmed ^ expired).as("round " + round + ": exactly one decision").isTrue();
            AssistantPendingAction stored = pendingAction(actionId);
            assertThat(stored.getStatus()).as("round " + round).isEqualTo(confirmed ? AssistantPendingAction.STATUS_RUNNING : AssistantPendingAction.STATUS_EXPIRED);
            assertThat(own(AssistantPendingActionClaim.TABLE_NAME, AssistantPendingActionClaim.class)).filteredOn(claim -> actionId.equals(claim.getPendingActionId())).singleElement()
               .satisfies(claim -> assertThat(claim.getDecision()).isEqualTo(stored.getStatus()));
            confirmedFirst += confirmed ? 1 : 0;
         }
         finally
         {
            pool.shutdownNow();
         }
      }
      assertThat(confirmedFirst).as("rounds the confirmation won, of 20").isBetween(0, 20);
   }



   /*******************************************************************************
    ** Expiry goes through the single decision and nothing else: it is refused
    ** for an action that is running, done, cancelled or already expired, and
    ** made, with its claim, for one that is pending. An action is never
    ** expired before its time, whatever the caller's copy of it says. A
    ** subclass of the store cannot replace the decision.
    *******************************************************************************/
   @Test
   void expiryIsADecisionLikeTheOthers() throws Exception
   {
      Instant now = clock.instant();

      Integer running = proposeAPost("Running");
      assertThat(asAdmin(() -> store.decidePendingAction(ADMIN, running, AssistantPendingAction.STATUS_RUNNING, null, now))).isTrue();
      assertThat(asAdmin(() -> store.expirePendingAction(ADMIN, running, now.plusSeconds(3600)))).as("a running action is not expired").isFalse();
      assertThat(pendingAction(running).getStatus()).isEqualTo(AssistantPendingAction.STATUS_RUNNING);

      Integer cancelled = proposeAPost("Cancelled");
      service().cancel(person(ADMIN), cancelled);
      assertThat(asAdmin(() -> store.expirePendingAction(ADMIN, cancelled, now.plusSeconds(3600)))).isFalse();
      assertThat(pendingAction(cancelled).getStatus()).isEqualTo(AssistantPendingAction.STATUS_REJECTED);

      Integer lapsed = proposeAPost("Lapsed");
      assertThat(asAdmin(() -> store.expirePendingAction(ADMIN, lapsed, now.plusSeconds(3600)))).isTrue();
      assertThat(asAdmin(() -> store.expirePendingAction(ADMIN, lapsed, now.plusSeconds(3600)))).as("once").isFalse();
      AssistantPendingAction expired = pendingAction(lapsed);
      assertThat(expired.getStatus()).isEqualTo(AssistantPendingAction.STATUS_EXPIRED);
      assertThat(expired.getResultSummary()).isEqualTo(AssistantStore.EXPIRED_SUMMARY);
      assertThat(own(AssistantPendingActionClaim.TABLE_NAME, AssistantPendingActionClaim.class)).filteredOn(claim -> lapsed.equals(claim.getPendingActionId())).singleElement()
         .satisfies(claim -> assertThat(claim.getDecision()).isEqualTo(AssistantPendingAction.STATUS_EXPIRED));
      assertThatThrownBy(() -> service().confirm(person(ADMIN), lapsed)).isInstanceOfSatisfying(ToolCallService.ConfirmationRefused.class,
         refused -> assertThat(refused.getReason()).isEqualTo(ToolCallService.ConfirmationRefused.Reason.NOT_PENDING));
      assertThat(postsTitled("Lapsed")).isEmpty();

      ///////////////////////////////////////////////////////////////////////
      // a caller's copy that claims the time is up does not expire an     //
      // action whose time is not                                          //
      ///////////////////////////////////////////////////////////////////////
      Integer notDue = proposeAPost("Not due");
      AssistantPendingAction copy = pendingAction(notDue);
      copy.setExpiresAt(now.minusSeconds(60));
      AssistantPendingAction answered = asAdmin(() -> service().expiredIfDue(ADMIN, copy));
      assertThat(answered.getStatus()).isEqualTo(AssistantPendingAction.STATUS_PENDING);
      assertThat(pendingAction(notDue).getStatus()).isEqualTo(AssistantPendingAction.STATUS_PENDING);
      assertThat(asAdmin(() -> service().expiredIfDue(AssistantTestFixture.EDITOR, copy))).as("not this person's").isNull();

      AssistantPendingAction due = pendingAction(notDue);
      clock.now = due.getExpiresAt().plusSeconds(1);
      assertThat(asAdmin(() -> service().expiredIfDue(ADMIN, due)).getStatus()).isEqualTo(AssistantPendingAction.STATUS_EXPIRED);

      for(String decision : List.of("decidePendingAction", "expirePendingAction", "failAbandonedPendingAction"))
      {
         assertThat(AssistantStore.class.getMethods()).filteredOn(method -> method.getName().equals(decision)).as(decision).isNotEmpty()
            .allSatisfy(method -> assertThat(Modifier.isFinal(method.getModifiers())).as(decision + " cannot be overridden").isTrue());
      }
   }



   /*******************************************************************************
    ** A confirmed change whose server stopped while it ran stays RUNNING: its
    ** end was never recorded. The retention process leaves it alone for an
    ** hour, then ends it as FAILED with "outcome unknown, check the record" and
    ** a tool-call log row; it can never be confirmed again; and once it is
    ** older than approvalRetentionDays it is removed, with what it kept of the
    ** record before the change, like any other decided action.
    *******************************************************************************/
   @Test
   void anActionLeftRunningIsEndedAsFailedAndThenRemoved() throws Exception
   {
      ToolCallOutcome proposed = service().executeAndLog(ToolCalls.call(config, ADMIN, UiApiToolbox.UPDATE_RECORD, input("table", "page", "id", "12", "values", Map.of("title", "Never finished"))), null, false);
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      Integer actionId = proposed.extras().getPendingActionId();
      Instant claimed  = clock.instant();
      assertThat(pendingAction(actionId).getBeforeJson()).as("what the card showed of the record").contains("About");

      ///////////////////////////////////////////////////////////////////////
      // the confirmation claims it, and the server stops before the end   //
      ///////////////////////////////////////////////////////////////////////
      assertThat(asAdmin(() -> store.decidePendingAction(ADMIN, actionId, AssistantPendingAction.STATUS_RUNNING, null, claimed))).isTrue();

      AssistantRetentionStep.Result soon = asAdmin(() -> AssistantRetentionStep.purge(config.getRuntime(), claimed.plus(Duration.ofMinutes(59))));
      assertThat(soon.pendingActionsFailed()).as("it may still be running").isZero();
      assertThat(pendingAction(actionId).getStatus()).isEqualTo(AssistantPendingAction.STATUS_RUNNING);
      AssistantRetentionStep.Result yearOfRunning = asAdmin(() -> AssistantRetentionStep.purge(config, store, claimed.plus(Duration.ofDays(400))));
      assertThat(yearOfRunning.pendingActionsDeleted()).as("without the first step a running action is kept for ever").isZero();

      AssistantRetentionStep.Result later = asAdmin(() -> AssistantRetentionStep.purge(config.getRuntime(), claimed.plus(Duration.ofMinutes(61))));
      assertThat(later.pendingActionsFailed()).isEqualTo(1);
      assertThat(later.pendingActionsDeleted()).as("not old enough to be removed").isZero();
      AssistantPendingAction failed = pendingAction(actionId);
      assertThat(failed.getStatus()).isEqualTo(AssistantPendingAction.STATUS_FAILED);
      assertThat(failed.getResultSummary()).isEqualTo(ToolCallService.ABANDONED_SUMMARY).contains("Outcome unknown").contains("Check the record");
      assertThat(own(AssistantToolCall.TABLE_NAME, AssistantToolCall.class)).filteredOn(row -> actionId.equals(row.getPendingActionId()) && "ERROR".equals(row.getOutcome())).singleElement().satisfies(row ->
      {
         assertThat(row.getUserId()).as("the row is the person's whose change it was").isEqualTo(ADMIN);
         assertThat(row.getToolName()).isEqualTo(UiApiToolbox.UPDATE_RECORD);
         assertThat(row.getTableName()).isEqualTo("page");
         assertThat(row.getResultSummary()).isEqualTo("Confirmed: " + ToolCallService.ABANDONED_SUMMARY);
      });
      assertThatThrownBy(() -> service().confirm(person(ADMIN), actionId)).isInstanceOfSatisfying(ToolCallService.ConfirmationRefused.class,
         refused -> assertThat(refused.getReason()).isEqualTo(ToolCallService.ConfirmationRefused.Reason.NOT_PENDING));
      assertThat(asAdmin(() -> AssistantRetentionStep.purge(config.getRuntime(), claimed.plus(Duration.ofMinutes(90)))).pendingActionsFailed()).as("once").isZero();

      AssistantRetentionStep.Result old = asAdmin(() -> AssistantRetentionStep.purge(config.getRuntime(), claimed.plus(Duration.ofDays(config.getApprovalRetentionDays() + 1))));
      assertThat(old.pendingActionsDeleted()).isEqualTo(1);
      assertThat(pendingAction(actionId)).as("gone, with the values it kept").isNull();
      assertThat(own(AssistantPendingActionClaim.TABLE_NAME, AssistantPendingActionClaim.class)).isEmpty();
   }



   /*******************************************************************************
    ** The retention process, as the scheduler runs it, does both steps.
    *******************************************************************************/
   @Test
   void theRetentionProcessEndsActionsLeftRunning() throws Exception
   {
      Integer actionId = proposeAPost("Left running");
      assertThat(asAdmin(() -> store.decidePendingAction(ADMIN, actionId, AssistantPendingAction.STATUS_RUNNING, null, clock.instant()))).isTrue();
      clock.now = clock.instant().plus(Duration.ofHours(2));

      RunProcessOutput output = asAdmin(() ->
      {
         RunProcessInput input = new RunProcessInput();
         input.setProcessName(AssistantMetaDataBuilder.RETENTION_PROCESS_NAME);
         input.setFrontendStepBehavior(RunProcessInput.FrontendStepBehavior.SKIP);
         return (new RunProcessAction().execute(input));
      });
      assertThat(output.getValues()).containsEntry("pendingActionsFailed", (Serializable) 1);
      assertThat(pendingAction(actionId).getStatus()).isEqualTo(AssistantPendingAction.STATUS_FAILED);
      assertThat(postsTitled("Left running")).as("nothing was run by the retention process").isEmpty();
   }



   /*******************************************************************************
    ** One decision, started when both threads are ready.
    *******************************************************************************/
   private boolean decide(CyclicBarrier together, Work<Boolean> decision) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));
      try
      {
         together.await(20, TimeUnit.SECONDS);
         return (decision.run());
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** A proposed post of the administrator's: the pending action's id.
    *******************************************************************************/
   private Integer proposeAPost(String title) throws Exception
   {
      ToolCallOutcome proposed = service().executeAndLog(ToolCalls.call(config, ADMIN, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", title, "status", "DRAFT"))), null, false);
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      return (proposed.extras().getPendingActionId());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private ToolCallService service()
   {
      return (config.getRuntime().getToolCalls());
   }



   /*******************************************************************************
    ** A fixture person, with a session of their own.
    *******************************************************************************/
   private SignedInPerson person(String user)
   {
      return (SignedInPerson.ofSession(qInstance, AssistantTestFixture.ownerSession(user, config)));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantPendingAction pendingAction(Integer actionId) throws Exception
   {
      return (asAdmin(() -> config.getRuntime().getStore().getPendingAction(ADMIN, actionId)));
   }



   /*******************************************************************************
    ** Every row of one of the assistant's tables, oldest first.
    *******************************************************************************/
   private <T extends QRecordEntity> List<T> own(String tableName, Class<T> entity) throws Exception
   {
      return (asAdmin(() -> config.getRuntime().getStore().query(tableName, new QQueryFilter(), entity)));
   }



   /*******************************************************************************
    ** The posts of a title, read from the application's own table.
    *******************************************************************************/
   private List<QRecord> postsTitled(String title) throws Exception
   {
      return (asAdmin(() -> new QueryAction().execute(new QueryInput("blog_post").withFilter(new QQueryFilter().withCriteria("title", QCriteriaOperator.EQUALS, title))).getRecords()));
   }



   /*******************************************************************************
    ** Something done with the administrator's session as the thread's context.
    *******************************************************************************/
   private <T> T asAdmin(Work<T> work) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));
      try
      {
         return (work.run());
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private interface Work<T>
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      T run() throws Exception;
   }



   /*******************************************************************************
    ** A clock the test moves.
    *******************************************************************************/
   private static final class MovingClock extends Clock
   {
      private volatile Instant now = Instant.now();



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public Instant instant()
      {
         return (now);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ZoneId getZone()
      {
         return (ZoneId.of("UTC"));
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public Clock withZone(ZoneId zone)
      {
         return (this);
      }
   }



   /*******************************************************************************
    ** The store, with a list that can be held after it has read: what a slow
    ** request looks like to the one that overtakes it.
    *******************************************************************************/
   private static final class RacingStore extends AssistantStore
   {
      private volatile CountDownLatch readByTheList;
      private volatile CountDownLatch letTheListGoOn;



      /*******************************************************************************
       **
       *******************************************************************************/
      private RacingStore(AssistantQBitConfig config)
      {
         super(config);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<AssistantPendingAction> listOwnPendingActions(String userId, String status, Integer conversationId, int limit) throws QException
      {
         List<AssistantPendingAction> read = new ArrayList<>(super.listOwnPendingActions(userId, status, conversationId, limit));
         CountDownLatch               hold = letTheListGoOn;
         if(hold != null && LISTING.equals(Thread.currentThread().getName()))
         {
            readByTheList.countDown();
            try
            {
               hold.await(30, TimeUnit.SECONDS);
            }
            catch(InterruptedException e)
            {
               Thread.currentThread().interrupt();
            }
         }
         return (read);
      }
   }

}
