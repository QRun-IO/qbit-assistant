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

package com.kingsrook.qbits.assistant.persistence;


import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import com.kingsrook.qbits.assistant.metadata.AssistantMetaDataBuilder;
import com.kingsrook.qbits.assistant.model.AssistantBudgetEvent;
import com.kingsrook.qbits.assistant.model.AssistantBudgetUsage;
import com.kingsrook.qbits.assistant.model.AssistantClientError;
import com.kingsrook.qbits.assistant.model.AssistantDataAudit;
import com.kingsrook.qbits.assistant.model.AssistantFeedback;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantPendingActionClaim;
import com.kingsrook.qbits.assistant.model.AssistantScheduledRun;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.model.AssistantTurnEvent;
import com.kingsrook.qbits.assistant.model.AssistantUsage;
import com.kingsrook.qbits.assistant.model.AssistantUsageDaily;
import com.kingsrook.qbits.assistant.spi.ModelUsage;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.fields.DynamicDefaultValueBehavior;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** The table standard: every table the QBit declares has a createDate and a
 ** modifyDate (date-time, not editable, set by QQQ), and every write path of
 ** the store sets them: an insert sets both, an update moves modifyDate and
 ** leaves createDate. A row of a table that is only ever inserted (a log, an
 ** audit row, a claim) has a modifyDate equal to its createDate, always.
 *******************************************************************************/
class TableStandardDatesTest extends BaseAssistantTest
{
   private static final String USER = AssistantTestFixture.ADMIN;



   /*******************************************************************************
    ** Every table the producer declares, found from the metadata and not listed
    ** by hand, has both dates as the standard says.
    *******************************************************************************/
   @Test
   void everyDeclaredTableHasBothDates() throws Exception
   {
      List<QTableMetaData> declared = new AssistantMetaDataBuilder(config).buildTables();
      assertThat(declared).hasSizeGreaterThan(20);
      for(QTableMetaData declaredTable : declared)
      {
         QTableMetaData table = qInstance.getTable(declaredTable.getName());
         assertThat(table).as(declaredTable.getName() + " is in the instance").isNotNull();
         assertDate(table, "createDate", DynamicDefaultValueBehavior.CREATE_DATE);
         assertDate(table, "modifyDate", DynamicDefaultValueBehavior.MODIFY_DATE);
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void assertDate(QTableMetaData table, String name, DynamicDefaultValueBehavior behavior)
   {
      QFieldMetaData field = table.getFields().get(name);
      assertThat(field).as(table.getName() + "." + name).isNotNull();
      assertThat(field.getType()).as(table.getName() + "." + name + " type").isEqualTo(QFieldType.DATE_TIME);
      assertThat(field.getIsEditable()).as(table.getName() + "." + name + " editable").isFalse();
      assertThat(field.getBehaviors()).as(table.getName() + "." + name + " behaviors").contains(behavior);
   }



   /*******************************************************************************
    ** A usage counter row that is incremented moves its modifyDate each time.
    *******************************************************************************/
   @Test
   void incrementedUsageCounterMovesModifyDate() throws Exception
   {
      AssistantStore store = store();
      LocalDate      day   = LocalDate.of(2026, 1, 15);
      ModelUsage     usage = new ModelUsage();

      store.addUsage(USER, day, usage, 10L, true);
      AssistantUsageDaily first = store.getUserUsage(USER, day);
      assertThat(first.getCreateDate()).isNotNull();
      assertThat(first.getModifyDate()).isNotNull();

      pause();
      store.addUsage(USER, day, usage, 10L, true);
      AssistantUsageDaily second = store.getUserUsage(USER, day);
      assertThat(second.getTurnCount()).isEqualTo(2);
      assertThat(second.getCreateDate()).isEqualTo(first.getCreateDate());
      assertThat(second.getModifyDate()).isAfter(first.getModifyDate());
   }



   /*******************************************************************************
    ** Rows written once (a decision claim, a budget event) have modifyDate equal
    ** to createDate, exactly: QQQ's two behaviors read the clock separately, so
    ** the table's insert customizer makes them one instant. Rows of the tables
    ** that are inserted and, only when a transcript is redacted, rewritten, have
    ** both dates set, modifyDate not before createDate.
    *******************************************************************************/
   @Test
   void insertOnlyRowsHaveEqualDates() throws Exception
   {
      AssistantStore store = store();
      Instant        now   = Instant.parse("2026-02-03T04:05:06Z");

      for(int i = 0; i < 20; i++)
      {
         AssistantBudgetEvent budgetEvent = store.insert(new AssistantBudgetEvent().withBudgetId(1).withScopeKey("k" + i).withPeriodStart(now).withState("WARN")
            .withUsedValue(BigDecimal.ONE).withLimitValue(BigDecimal.TEN));
         assertEqualDates(budgetEvent.getCreateDate(), budgetEvent.getModifyDate());

         AssistantPendingActionClaim claim = store.insert(new AssistantPendingActionClaim().withPendingActionId(100 + i).withUserId(USER).withDecision("EXECUTED"));
         assertEqualDates(claim.getCreateDate(), claim.getModifyDate());
      }

      AssistantTurnEvent event = store.insert(new AssistantTurnEvent().withTurnId(1).withUserId(USER).withSeq(1).withEventType("text.delta").withDataJson("{}"));
      assertBothSet(event.getCreateDate(), event.getModifyDate());

      AssistantFeedback feedback = store.insert(new AssistantFeedback().withUserId(USER).withRating(1));
      assertBothSet(feedback.getCreateDate(), feedback.getModifyDate());

      AssistantClientError error = store.insert(new AssistantClientError().withUserId(USER).withScope("test").withMessage("m"));
      assertBothSet(error.getCreateDate(), error.getModifyDate());

      AssistantDataAudit audit = store.insert(new AssistantDataAudit().withUserId(USER).withDecision("ALLOWED"));
      assertBothSet(audit.getCreateDate(), audit.getModifyDate());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void assertBothSet(Instant createDate, Instant modifyDate)
   {
      assertThat(createDate).isNotNull();
      assertThat(modifyDate).isNotNull().isAfterOrEqualTo(createDate);
   }



   /*******************************************************************************
    ** A decision of a pending action: the action moves its modifyDate, and the
    ** claim row is written once with equal dates.
    *******************************************************************************/
   @Test
   void pendingActionDecisionMovesTheActionAndInsertsTheClaim() throws Exception
   {
      AssistantStore store = store();
      Instant        now   = Instant.parse("2026-02-03T04:05:06Z");

      AssistantPendingAction action = store.insert(new AssistantPendingAction().withUserId(USER).withToolName("update_record").withStatus(AssistantPendingAction.STATUS_PENDING));
      assertThat(action.getCreateDate()).isNotNull();
      assertThat(action.getModifyDate()).isNotNull();

      pause();
      assertThat(store.decidePendingAction(USER, action.getId(), AssistantPendingAction.STATUS_RUNNING, null, now)).isTrue();

      AssistantPendingAction decided = store.getPendingAction(USER, action.getId());
      assertThat(decided.getStatus()).isEqualTo(AssistantPendingAction.STATUS_RUNNING);
      assertThat(decided.getCreateDate()).isEqualTo(action.getCreateDate());
      assertThat(decided.getModifyDate()).isAfter(action.getModifyDate());

      List<AssistantPendingActionClaim> claims = store.query(AssistantPendingActionClaim.TABLE_NAME,
         new QQueryFilter().withCriteria("pendingActionId", QCriteriaOperator.EQUALS, action.getId()), AssistantPendingActionClaim.class);
      assertThat(claims).hasSize(1);
      assertEqualDates(claims.get(0).getCreateDate(), claims.get(0).getModifyDate());

      pause();
      store.finishPendingAction(action.getId(), AssistantPendingAction.STATUS_EXECUTED, 200, "done");
      AssistantPendingAction finished = store.getPendingAction(USER, action.getId());
      assertThat(finished.getCreateDate()).isEqualTo(action.getCreateDate());
      assertThat(finished.getModifyDate()).isAfter(decided.getModifyDate());
   }



   /*******************************************************************************
    ** Clearing a tool call's result (the retention step) is an update.
    *******************************************************************************/
   @Test
   void clearingAToolResultMovesModifyDate() throws Exception
   {
      AssistantStore store = store();

      AssistantToolCall call = store.insert(new AssistantToolCall().withUserId(USER).withToolName("query_records").withResultJson("{}"));
      assertThat(call.getCreateDate()).isNotNull();
      assertThat(call.getModifyDate()).isNotNull();

      pause();
      assertThat(store.clearToolResultsBefore(Instant.now().plusSeconds(60), 10)).isEqualTo(1);

      AssistantToolCall cleared = store.query(AssistantToolCall.TABLE_NAME, new QQueryFilter().withCriteria("id", QCriteriaOperator.EQUALS, call.getId()), AssistantToolCall.class).get(0);
      assertThat(cleared.getResultJson()).isNull();
      assertThat(cleared.getCreateDate()).isEqualTo(call.getCreateDate());
      assertThat(cleared.getModifyDate()).isAfter(call.getModifyDate());
   }



   /*******************************************************************************
    ** A scheduled run is inserted when it is claimed and updated, as a whole
    ** entity, when it ends.
    *******************************************************************************/
   @Test
   void scheduledRunUpdateMovesModifyDate() throws Exception
   {
      AssistantStore store = store();

      AssistantScheduledRun run = store.insert(new AssistantScheduledRun().withTaskId(1).withUserId(USER).withScheduledFor(Instant.parse("2026-02-03T04:05:06Z")).withStatus("RUNNING"));
      assertThat(run.getCreateDate()).isNotNull();
      assertThat(run.getModifyDate()).isNotNull();

      pause();
      store.update(run.withStatus("SUCCEEDED"));

      AssistantScheduledRun ended = store.query(AssistantScheduledRun.TABLE_NAME, new QQueryFilter().withCriteria("id", QCriteriaOperator.EQUALS, run.getId()), AssistantScheduledRun.class).get(0);
      assertThat(ended.getStatus()).isEqualTo("SUCCEEDED");
      assertThat(ended.getCreateDate()).isEqualTo(run.getCreateDate());
      assertThat(ended.getModifyDate()).isAfter(run.getModifyDate());
   }



   /*******************************************************************************
    ** The budget accounting row is a projection of a usage row: written with
    ** the usage, and moved when the usage is updated.
    *******************************************************************************/
   @Test
   void budgetProjectionFollowsItsUsageRow() throws Exception
   {
      AssistantStore store = store();

      AssistantUsage usage = store.insert(new AssistantUsage().withUserId(USER).withModel("m").withCostMicros(5L));
      assertThat(usage.getCreateDate()).isNotNull();
      assertThat(usage.getModifyDate()).isNotNull();
      AssistantBudgetUsage projection = projectionOf(store, usage);
      assertThat(projection.getCreateDate()).isNotNull();
      assertThat(projection.getModifyDate()).isNotNull();

      pause();
      store.updateFields(AssistantUsage.TABLE_NAME, new QRecord().withValue("id", usage.getId()).withValue("costMicros", 9L));

      AssistantUsage updated = store.query(AssistantUsage.TABLE_NAME, new QQueryFilter().withCriteria("id", QCriteriaOperator.EQUALS, usage.getId()), AssistantUsage.class).get(0);
      assertThat(updated.getCreateDate()).isEqualTo(usage.getCreateDate());
      assertThat(updated.getModifyDate()).isAfter(usage.getModifyDate());

      AssistantBudgetUsage moved = projectionOf(store, usage);
      assertThat(moved.getCostMicros()).isEqualTo(9L);
      assertThat(moved.getCreateDate()).isEqualTo(projection.getCreateDate());
      assertThat(moved.getModifyDate()).isAfter(projection.getModifyDate());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static AssistantBudgetUsage projectionOf(AssistantStore store, AssistantUsage usage) throws Exception
   {
      List<AssistantBudgetUsage> rows = store.query(AssistantBudgetUsage.TABLE_NAME, new QQueryFilter().withCriteria("usageId", QCriteriaOperator.EQUALS, usage.getId()), AssistantBudgetUsage.class);
      assertThat(rows).hasSize(1);
      return (rows.get(0));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void assertEqualDates(Instant createDate, Instant modifyDate)
   {
      assertThat(createDate).isNotNull();
      assertThat(modifyDate).isNotNull().isEqualTo(createDate);
   }



   /*******************************************************************************
    ** The store, under an owner's session.
    *******************************************************************************/
   private AssistantStore store()
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(USER, config));
      return (config.getRuntime().getStore());
   }



   /*******************************************************************************
    ** Let the clock move, so a later write is told from an earlier one.
    *******************************************************************************/
   private static void pause() throws InterruptedException
   {
      Thread.sleep(25);
   }

}
