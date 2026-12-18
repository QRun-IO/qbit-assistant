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


import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.SignedInPerson;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.model.AssistantBudget;
import com.kingsrook.qbits.assistant.model.AssistantBudgetUsage;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantPendingActionClaim;
import com.kingsrook.qbits.assistant.model.AssistantPolicy;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.model.AssistantUsage;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.tables.QueryAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QueryInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.data.QRecordEntity;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ADMIN;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** The guarantees of the tool-call service that a third review asked for,
 ** each called on the service directly:
 ** - a pending action is decided once, by exactly one request, however many
 **   arrive together;
 ** - whatever fails after the claim ends in FAILED (or EXECUTED) with a row,
 **   never in an action left RUNNING;
 ** - the policy a call runs under is the administrator's row as it is now;
 ** - the hard budget is read on every call without reading the usage rows;
 ** - a log row's input is redacted with the administrator's patterns too.
 *******************************************************************************/
class PendingActionDecisionTest extends BaseAssistantTest
{
   private static final String EMPLOYEE_NUMBER = "EMP-481516";

   private final GatedClock  clock = new GatedClock();
   private       FaultyStore store;



   /*******************************************************************************
    ** An administrator's own redaction pattern, a long policy cache (so a test
    ** would see a stale policy if the service used it), and a runtime whose
    ** clock and store the tests can hold up and break.
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.withCustomRedactionPatterns(List.of("EMP-\\d{6}"));
      config.withPolicyCacheSeconds(3600);
   }



   /*******************************************************************************
    ** Replace the produced runtime with one on the test's clock and store.
    *******************************************************************************/
   private void useTestRuntime()
   {
      config.getRuntime().close();
      store = new FaultyStore(config);
      config.setRuntime(new AssistantRuntime(qInstance, config, clock, store));
   }



   /*******************************************************************************
    ** Two confirmations of one action that arrive together: both have read the
    ** action as PENDING before either claims it (the gate holds them there).
    ** Exactly one runs the change; the other is told the action is already
    ** handled. One record, one confirmation row. With a claim that is an
    ** unconditional update followed by a re-read, both ran and two records were
    ** created.
    *******************************************************************************/
   @Test
   void twoConfirmationsAtOnceRunTheChangeOnce() throws Exception
   {
      useTestRuntime();
      Integer actionId = proposeAPost("Confirmed twice at once");

      clock.gate = new CyclicBarrier(2);
      ExecutorService pool = Executors.newFixedThreadPool(2, runnable -> new Thread(runnable, GatedClock.GATED_THREAD));
      List<Future<Object>> answers = new ArrayList<>();
      try
      {
         for(int i = 0; i < 2; i++)
         {
            answers.add(pool.submit(() ->
            {
               try
               {
                  return (service().confirm(person(ADMIN), actionId));
               }
               catch(ToolCallService.ConfirmationRefused refused)
               {
                  return (refused);
               }
               finally
               {
                  QContext.clear();
               }
            }));
         }
         pool.shutdown();
         assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).isTrue();
      }
      finally
      {
         clock.gate = null;
         pool.shutdownNow();
      }

      List<Object> results = List.of(answers.get(0).get(), answers.get(1).get());
      assertThat(clock.passed.get()).as("both requests had read the action before either claimed it").isEqualTo(2);
      assertThat(results).filteredOn(ToolCallService.Confirmation.class::isInstance).as("one request ran the change").hasSize(1);
      assertThat(results).filteredOn(ToolCallService.ConfirmationRefused.class::isInstance).as("the other was refused").singleElement()
         .satisfies(refused -> assertThat(((ToolCallService.ConfirmationRefused) refused).getReason()).isEqualTo(ToolCallService.ConfirmationRefused.Reason.ALREADY_HANDLED));

      assertThat(postsTitled("Confirmed twice at once")).as("the record was created once").hasSize(1);
      assertThat(own(AssistantPendingActionClaim.TABLE_NAME, AssistantPendingActionClaim.class)).as("one claim").hasSize(1);
      assertThat(pendingAction(actionId).getStatus()).isEqualTo(AssistantPendingAction.STATUS_EXECUTED);
      assertThat(own(AssistantToolCall.TABLE_NAME, AssistantToolCall.class)).filteredOn(row -> actionId.equals(row.getPendingActionId()) && String.valueOf(row.getResultSummary()).startsWith("Confirmed"))
         .as("one row of a confirmed change").hasSize(1);
   }



   /*******************************************************************************
    ** A confirmation and a cancellation are the same single decision: once one
    ** of them has it, the other is refused, in either order.
    *******************************************************************************/
   @Test
   void anActionIsConfirmedOrCancelledNeverBoth() throws Exception
   {
      Integer cancelled = proposeAPost("Cancelled first");
      assertThat(service().cancel(person(ADMIN), cancelled).getStatus()).isEqualTo(AssistantPendingAction.STATUS_REJECTED);
      assertRefused(() -> service().confirm(person(ADMIN), cancelled), ToolCallService.ConfirmationRefused.Reason.NOT_PENDING);
      assertThat(postsTitled("Cancelled first")).isEmpty();

      Integer confirmed = proposeAPost("Confirmed first");
      assertThat(service().confirm(person(ADMIN), confirmed).action().getStatus()).isEqualTo(AssistantPendingAction.STATUS_EXECUTED);
      assertRefused(() -> service().cancel(person(ADMIN), confirmed), ToolCallService.ConfirmationRefused.Reason.NOT_PENDING);
      assertRefused(() -> service().cancel(person(EDITOR), confirmed), ToolCallService.ConfirmationRefused.Reason.NOT_FOUND);
      assertThat(postsTitled("Confirmed first")).hasSize(1);
   }



   /*******************************************************************************
    ** The action cannot be read back after its change ran: the person still
    ** gets the outcome of their change, the action is EXECUTED and has its row.
    *******************************************************************************/
   @Test
   void aConfirmationThatCannotBeReadBackStillAnswersAndHasItsRow() throws Exception
   {
      useTestRuntime();
      Integer actionId = proposeAPost("Read back fails");

      store.failReadingDecided = true;
      ToolCallService.Confirmation confirmation;
      try
      {
         confirmation = service().confirm(person(ADMIN), actionId);
      }
      finally
      {
         store.failReadingDecided = false;
      }
      assertThat(confirmation.outcome().getResult().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(confirmation.action().getStatus()).as("answered from what was written").isEqualTo(AssistantPendingAction.STATUS_EXECUTED);
      assertThat(pendingAction(actionId).getStatus()).isEqualTo(AssistantPendingAction.STATUS_EXECUTED);
      assertThat(postsTitled("Read back fails")).hasSize(1);
      assertThat(own(AssistantToolCall.TABLE_NAME, AssistantToolCall.class)).filteredOn(row -> actionId.equals(row.getPendingActionId())).as("the proposal's row and the confirmation's").hasSize(2);
   }



   /*******************************************************************************
    ** The action is claimed and then cannot be marked RUNNING: its change is
    ** not run, it ends FAILED with a row, and it can never be decided again.
    *******************************************************************************/
   @Test
   void aClaimThatCannotBeMarkedEndsFailedWithARowAndIsNeverRun() throws Exception
   {
      useTestRuntime();
      Integer actionId = proposeAPost("Never started");

      store.failMarkingRunning = true;
      ToolCallService.Confirmation confirmation;
      try
      {
         confirmation = service().confirm(person(ADMIN), actionId);
      }
      finally
      {
         store.failMarkingRunning = false;
      }
      assertThat(confirmation.outcome().getResult().getOutcome()).isEqualTo(AiToolOutcome.ERROR);
      assertThat(confirmation.action().getStatus()).isEqualTo(AssistantPendingAction.STATUS_FAILED);
      assertThat(pendingAction(actionId).getStatus()).as("never left RUNNING or PENDING").isEqualTo(AssistantPendingAction.STATUS_FAILED);
      assertThat(postsTitled("Never started")).as("nothing was written").isEmpty();
      assertThat(own(AssistantToolCall.TABLE_NAME, AssistantToolCall.class)).filteredOn(row -> actionId.equals(row.getPendingActionId()) && "ERROR".equals(row.getOutcome())).as("the failed confirmation's row").hasSize(1);
      assertRefused(() -> service().confirm(person(ADMIN), actionId), ToolCallService.ConfirmationRefused.Reason.NOT_PENDING);
   }



   /*******************************************************************************
    ** A tool the administrator switches off is refused on the very next call,
    ** although the policy cache (an hour here) still holds the row that allowed
    ** it. Without a policy row every registered tool is allowed: the defaults
    ** are code, and a row only narrows them.
    *******************************************************************************/
   @Test
   void aToolSwitchedOffIsRefusedOnTheNextCall() throws Exception
   {
      assertThat(execute(EDITOR, UiApiToolbox.LIST_TABLES, Map.of()).result().getOutcome()).as("no policy row: the defaults").isEqualTo(AiToolOutcome.OK);
      assertThat(config.getRuntime().getPolicyService().current(false).tools().allows(UiApiToolbox.LIST_TABLES)).isTrue();

      asAdmin(() -> config.getRuntime().getStore().insert(new AssistantPolicy().withName("default").withAllowedTools(UiApiToolbox.COUNT_RECORDS)));
      ToolCallOutcome refused = execute(EDITOR, UiApiToolbox.LIST_TABLES, Map.of());
      assertThat(refused.result().getOutcome()).as("switched off, with the cache not yet expired").isEqualTo(AiToolOutcome.INVALID_INPUT);
      assertThat(refused.result().getSummary()).isEqualTo("Unknown tool");
      assertThat(service().offers(person(EDITOR), UiApiToolbox.LIST_TABLES)).isFalse();
      assertThat(service().offers(person(EDITOR), UiApiToolbox.COUNT_RECORDS)).isTrue();
   }



   /*******************************************************************************
    ** The hard budget is checked on every call and stops a person who is over
    ** it, and the check never reads a usage row: what was used is one
    ** aggregate query per budget, however many rows there are.
    *******************************************************************************/
   @Test
   void theHardBudgetIsReadOnEveryCallWithoutReadingUsageRows() throws Exception
   {
      useTestRuntime();
      asAdmin(() ->
      {
         store.insert(new AssistantBudget().withName("Everyone, a month").withScopeType("INSTANCE").withPeriod("MONTH").withMetric("TOKENS").withLimitValue(BigDecimal.valueOf(1000)).withAtLimitAction("STOP"));
         for(int i = 0; i < 25; i++)
         {
            store.insert(new AssistantUsage().withUserId(ADMIN).withPurpose("TURN").withStatus("OK").withCostMicros(10L).withInputTokens(10L).withOutputTokens(10L));
         }
         return (null);
      });

      store.usageRowReads.set(0);
      store.usageSums.set(0);
      assertThat(execute(EDITOR, UiApiToolbox.LIST_TABLES, Map.of()).result().getOutcome()).as("500 of 1000 tokens used").isEqualTo(AiToolOutcome.OK);
      assertThat(execute(EDITOR, UiApiToolbox.LIST_TABLES, Map.of()).result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(store.usageSums.get()).as("read on every call").isEqualTo(2);
      assertThat(store.usageRowReads.get()).as("no usage row was read").isZero();

      asAdmin(() -> store.insert(new AssistantUsage().withUserId(ADMIN).withPurpose("TURN").withStatus("OK").withCostMicros(10L).withInputTokens(600L).withOutputTokens(0L)));
      store.usageRowReads.set(0);
      ToolCallOutcome stopped = execute(EDITOR, UiApiToolbox.LIST_TABLES, Map.of());
      assertThat(stopped.result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(stopped.result().getPermissionCheck()).isEqualTo(ToolCallService.CHECK_BUDGET);
      assertThat(store.usageRowReads.get()).isZero();
   }



   /*******************************************************************************
    ** The input a log row keeps is redacted with the administrator's own
    ** patterns, as a tool result is: for a call and for a confirmed change.
    *******************************************************************************/
   @Test
   void aLogRowsInputIsRedactedWithTheAdministratorsPatterns() throws Exception
   {
      writable("blog_post");
      ToolCallOutcome proposed = service().executeAndLog(ToolCalls.call(config, ADMIN, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "Badge " + EMPLOYEE_NUMBER))), null, false);
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      service().confirm(person(ADMIN), proposed.extras().getPendingActionId());

      List<AssistantToolCall> rows = own(AssistantToolCall.TABLE_NAME, AssistantToolCall.class);
      assertThat(rows).as("the proposal's row and the confirmation's").hasSize(2).allSatisfy(row ->
      {
         assertThat(row.getInputJson()).as("the row keeps the input").contains("Badge");
         assertThat(row.getInputJson()).as("with the administrator's pattern applied").doesNotContain(EMPLOYEE_NUMBER);
      });
   }



   /*******************************************************************************
    ** A proposed post of the administrator's: the pending action's id.
    *******************************************************************************/
   private Integer proposeAPost(String title) throws Exception
   {
      writable("blog_post");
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
    ** A call of a person's, in a scope of its own, with no turn and no row.
    *******************************************************************************/
   private ToolCallOutcome execute(String user, String toolName, Map<String, Object> input)
   {
      return (service().execute(ToolCalls.call(config, user, toolName, input), ToolCalls.scope()));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void assertRefused(Decision decision, ToolCallService.ConfirmationRefused.Reason reason)
   {
      assertThatThrownBy(decision::decide).isInstanceOfSatisfying(ToolCallService.ConfirmationRefused.class, refused -> assertThat(refused.getReason()).isEqualTo(reason));
   }



   /*******************************************************************************
    ** A confirmation or a cancellation.
    *******************************************************************************/
   private interface Decision
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      Object decide() throws Exception;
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
    **
    *******************************************************************************/
   private void writable(String tableName) throws Exception
   {
      asAdmin(() ->
      {
         if(config.getRuntime().getStore().query(AssistantDataAccess.TABLE_NAME, new QQueryFilter().withCriteria("objectName", QCriteriaOperator.EQUALS, tableName), AssistantDataAccess.class).isEmpty())
         {
            config.getRuntime().getStore().insert(new AssistantDataAccess().withObjectType(AssistantDataAccess.TYPE_TABLE).withObjectName(tableName).withMode(DataAccessMode.READ_WRITE.name()));
            config.getRuntime().getDataAccessService().invalidate();
         }
         return (null);
      });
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
    ** The system clock, with a gate two confirming threads meet at: a
    ** confirmation asks for the time after it has read the action and before
    ** it claims it.
    *******************************************************************************/
   private static final class GatedClock extends Clock
   {
      private static final String GATED_THREAD = "confirming";

      private final AtomicInteger        passed = new AtomicInteger();
      private final ThreadLocal<Boolean> met    = new ThreadLocal<>();
      private volatile CyclicBarrier gate;



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public Instant instant()
      {
         CyclicBarrier barrier = gate;
         if(barrier != null && GATED_THREAD.equals(Thread.currentThread().getName()) && !Boolean.TRUE.equals(met.get()))
         {
            met.set(true);
            try
            {
               barrier.await(20, TimeUnit.SECONDS);
               passed.incrementAndGet();
            }
            catch(Exception e)
            {
               ////////////////////////////////////////////////////////
               // the other request never came: go on without it     //
               ////////////////////////////////////////////////////////
            }
         }
         return (Instant.now());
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
    ** The store, with faults a test switches on and counts of how usage is
    ** read.
    *******************************************************************************/
   private static final class FaultyStore extends AssistantStore
   {
      private final AtomicInteger usageRowReads = new AtomicInteger();
      private final AtomicInteger usageSums     = new AtomicInteger();
      private volatile boolean    failReadingDecided;
      private volatile boolean    failMarkingRunning;



      /*******************************************************************************
       **
       *******************************************************************************/
      private FaultyStore(AssistantQBitConfig config)
      {
         super(config);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public AssistantPendingAction getPendingAction(String userId, Integer id) throws QException
      {
         AssistantPendingAction action = super.getPendingAction(userId, id);
         if(failReadingDecided && action != null && List.of(AssistantPendingAction.STATUS_EXECUTED, AssistantPendingAction.STATUS_FAILED).contains(action.getStatus()))
         {
            throw (new QException("The database went away."));
         }
         return (action);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void updateFields(String tableName, QRecord record) throws QException
      {
         if(failMarkingRunning && AssistantPendingAction.TABLE_NAME.equals(tableName) && AssistantPendingAction.STATUS_RUNNING.equals(record.getValueString("status")))
         {
            throw (new QException("The database went away."));
         }
         super.updateFields(tableName, record);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public <T extends QRecordEntity> List<T> query(String tableName, QQueryFilter filter, Class<T> entityClass) throws QException
      {
         if(AssistantUsage.TABLE_NAME.equals(tableName) || AssistantBudgetUsage.TABLE_NAME.equals(tableName))
         {
            usageRowReads.incrementAndGet();
         }
         return (super.query(tableName, filter, entityClass));
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public UsageTotals sumUsage(String tableName, QQueryFilter filter) throws QException
      {
         usageSums.incrementAndGet();
         return (super.sumUsage(tableName, filter));
      }
   }
}
