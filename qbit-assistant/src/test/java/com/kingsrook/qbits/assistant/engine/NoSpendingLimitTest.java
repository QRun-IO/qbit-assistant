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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.api.AssistantApiException;
import com.kingsrook.qbits.assistant.model.AssistantBudget;
import com.kingsrook.qbits.assistant.model.AssistantBudgetOverride;
import com.kingsrook.qbits.assistant.model.AssistantConversation;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.spi.ModelPart;
import com.kingsrook.qbits.assistant.spi.ModelResponse;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ADMIN;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ANALYST;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.OTHER_EDITOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** The assistant answers nobody for whom no spending limit is in force: a
 ** turn is refused before any model call, with a message that says an
 ** administrator must restore a limit, and a tool call is refused the same
 ** way. Restoring a limit restores service on the next request.
 **
 ** "In force" is BudgetService.limitInForce: a hard limit above zero in the
 ** code configuration or on the policy row, or a budget row that is switched
 ** on, has a limit above zero and applies to the person. Each way a limit can
 ** be there without being in force is a case here.
 *******************************************************************************/
class NoSpendingLimitTest extends BaseAssistantTest
{
   private final List<AssistantBudget> unvalidated = new ArrayList<>();



   /*******************************************************************************
    ** A runtime whose store can also hold budget rows the record screen would
    ** refuse (a zero or a negative limit: a database can still hold one), and
    ** no spending limit of the fixture's.
    *******************************************************************************/
   @BeforeEach
   void noLimitYet()
   {
      config.getRuntime().close();
      config.setRuntime(new AssistantRuntime(qInstance, config, Clock.systemUTC(), new AssistantStore(config)
      {
         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         public List<AssistantBudget> budgets() throws QException
         {
            List<AssistantBudget> rs = new ArrayList<>(super.budgets());
            rs.addAll(unvalidated);
            return (rs);
         }
      }));
      AssistantTestFixture.withoutSpendingLimit(config);
      UiApiTestServer.SCHEDULED_REQUESTS.clear();
   }



   /*******************************************************************************
    ** No budget row and no hard limit in the code configuration: refused, with
    ** nothing started, stored or asked of a model or of the UI API.
    *******************************************************************************/
   @Test
   void withNoLimitAtAllNobodyIsAnsweredAndNothingStarts() throws Exception
   {
      assertRefused(EDITOR);
      assertRefused(ADMIN);
      assertThat(provider.getRequests()).as("no model was called").isEmpty();
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("no UI API request was made").isEmpty();
      assertThat(asAdmin(() -> store().query(AssistantToolCall.TABLE_NAME, new QQueryFilter(), AssistantToolCall.class))).as("the refused tool calls are logged").allSatisfy(row ->
      {
         assertThat(row.getOutcome()).isEqualTo("DENIED");
         assertThat(row.getPermissionCheck()).isEqualTo(ToolCallService.CHECK_BUDGET);
         assertThat(row.getHttpStatus()).isNull();
      });
      assertThat(BudgetService.NO_LIMIT_MESSAGE).contains("no spending limit is in force").contains("An administrator must");
   }



   /*******************************************************************************
    ** A budget row that is switched off limits nothing.
    *******************************************************************************/
   @Test
   void aDisabledRowIsNotInForce() throws Exception
   {
      AssistantBudget budget = budget("Everyone, a month", "INSTANCE", null, new BigDecimal("50"));
      assertAnswered(EDITOR);

      asAdmin(() ->
      {
         store().updateFields(AssistantBudget.TABLE_NAME, new QRecord().withValue("id", budget.getId()).withValue("enabled", false));
         return (null);
      });
      assertRefused(EDITOR);
   }



   /*******************************************************************************
    ** A row whose limit is zero, negative or missing limits nothing: it is not
    ** in force, and it does not break the evaluation of a budget that is.
    *******************************************************************************/
   @Test
   void aZeroLimitIsNotInForce() throws Exception
   {
      unvalidated.add(new AssistantBudget().withId(9001).withName("Zero").withEnabled(true).withScopeType("INSTANCE").withPeriod("MONTH").withMetric("COST_USD")
         .withLimitValue(BigDecimal.ZERO).withWarnPercent(80).withAtLimitAction("STOP").withHardCeilingPercent(120));
      unvalidated.add(new AssistantBudget().withId(9002).withName("Negative").withEnabled(true).withScopeType("USER").withScopeValue(EDITOR).withPeriod("DAY").withMetric("TOKENS")
         .withLimitValue(new BigDecimal("-5")).withWarnPercent(80).withAtLimitAction("STOP").withHardCeilingPercent(120));
      unvalidated.add(new AssistantBudget().withId(9003).withName("Missing").withEnabled(true).withScopeType("INSTANCE").withPeriod("MONTH").withMetric("TOKENS")
         .withWarnPercent(80).withAtLimitAction("STOP").withHardCeilingPercent(120));
      for(AssistantBudget notALimit : unvalidated)
      {
         assertThat(BudgetService.isLimit(notALimit)).as(notALimit.getName()).isFalse();
      }
      assertRefused(EDITOR);

      budget("Everyone, a month", "INSTANCE", null, new BigDecimal("50"));
      assertAnswered(EDITOR);
      assertThat(asUser(EDITOR, () -> config.getRuntime().getBudgetService().snapshot(unvalidated.get(0), EDITOR)).state()).isEqualTo("NO_LIMIT");
   }



   /*******************************************************************************
    ** A row for somebody else, or for a permission the person does not hold,
    ** is not a limit on this person; one for them, or for a permission they
    ** hold, is.
    *******************************************************************************/
   @Test
   void aRowThatDoesNotApplyToThePersonIsNotInForceForThem() throws Exception
   {
      budget("The other editor's", "USER", OTHER_EDITOR, new BigDecimal("5"));
      budget("Administrators", "ROLE", AssistantQBitConfig.ADMIN_PERMISSION, new BigDecimal("5"));
      assertRefused(EDITOR);
      assertAnswered(OTHER_EDITOR);
      assertAnswered(ADMIN);

      budget("Everybody who may use the assistant", "ROLE", AssistantQBitConfig.ACCESS_PERMISSION, new BigDecimal("5"));
      assertAnswered(EDITOR);
      assertAnswered(ANALYST);
   }



   /*******************************************************************************
    ** A soft limit only warns: alone, it is not a spending limit. Neither is a
    ** hard limit of zero. A hard limit above zero in the code configuration is
    ** one: the person's own daily limit, or the shared monthly one.
    *******************************************************************************/
   @Test
   void onlyAHardLimitInTheCodeConfigurationCounts() throws Exception
   {
      config.getBudgets().setUserDailyTokensSoft(1_000L);
      config.getBudgets().setInstanceMonthlyCostMicrosSoft(1_000_000L);
      assertRefused(EDITOR);

      config.getBudgets().setUserDailyTokensHard(0L);
      config.getBudgets().setUserDailyTokensSoft(null);
      assertRefused(EDITOR);

      config.getBudgets().setUserDailyTokensHard(1_000_000L);
      assertAnswered(EDITOR);

      config.getBudgets().setUserDailyTokensHard(null);
      assertRefused(EDITOR);
      config.getBudgets().setInstanceMonthlyCostMicrosHard(50_000_000L);
      assertAnswered(EDITOR);
   }



   /*******************************************************************************
    ** A budget row has no end date: it is in force in every period. An
    ** override is an administrator's dated exception to a budget that stays in
    ** force: one that has run out changes nothing, and one that is running
    ** (here: no limit until tomorrow) does not take the budget out of force.
    *******************************************************************************/
   @Test
   void anOverrideDoesNotTakeABudgetOutOfForce() throws Exception
   {
      AssistantBudget budget = budget("Everyone, a month", "INSTANCE", null, new BigDecimal("50"));
      Instant         now    = Instant.now();
      asAdmin(() -> store().insert(new AssistantBudgetOverride().withBudgetId(budget.getId()).withReason("Quarter end").withUnlimitedUntil(now.plusSeconds(1800)).withExpiresAt(now.plusSeconds(3600))));
      assertThat(asUser(EDITOR, () -> config.getRuntime().getBudgetService().snapshot(budget, EDITOR)).state()).isEqualTo("UNLIMITED");
      assertAnswered(EDITOR);

      asAdmin(() ->
      {
         store().delete(AssistantBudgetOverride.TABLE_NAME, new QQueryFilter());
         return (null);
      });
      unvalidatedOverride(budget, now.minusSeconds(7200), now.minusSeconds(3600));
      assertThat(asUser(EDITOR, () -> config.getRuntime().getBudgetService().snapshot(budget, EDITOR)).state()).as("the override has run out: the budget's own limit").isEqualTo("OK");
      assertAnswered(EDITOR);
   }



   /*******************************************************************************
    ** An administrator who switches the limit back on restores service on the
    ** next request, and one who switches it off stops it on the next request,
    ** with no restart: a turn, and a tool call of a caller with no chat.
    *******************************************************************************/
   @Test
   void switchingALimitBackOnRestoresServiceOnTheNextRequest() throws Exception
   {
      assertRefused(EDITOR);
      AssistantBudget budget = budget("Everyone, a month", "INSTANCE", null, new BigDecimal("50"));
      assertAnswered(EDITOR);

      for(boolean enabled : List.of(false, true, false))
      {
         asAdmin(() ->
         {
            store().updateFields(AssistantBudget.TABLE_NAME, new QRecord().withValue("id", budget.getId()).withValue("enabled", enabled));
            return (null);
         });
         if(enabled)
         {
            assertAnswered(EDITOR);
         }
         else
         {
            assertRefused(EDITOR);
         }
      }
   }



   /*******************************************************************************
    ** A limit switched off while an answer is being made stops the answer at
    ** its next step: no further model call is made.
    *******************************************************************************/
   @Test
   void aLimitSwitchedOffDuringAnAnswerStopsItBeforeTheNextModelCall() throws Exception
   {
      config.getBudgets().setInstanceMonthlyCostMicrosHard(50_000_000L);
      provider.thenRespond(request ->
      {
         ///////////////////////////////////////////////////////////////////
         // while the model answers its first call, the limit is removed  //
         ///////////////////////////////////////////////////////////////////
         config.getBudgets().setInstanceMonthlyCostMicrosHard(null);
         return (new ModelResponse().withParts(new ArrayList<>(List.of(ModelPart.toolUse("toolu_0_0", UiApiToolbox.LIST_TABLES, Map.of())))).withStopReason(ModelResponse.STOP_TOOL_USE));
      }).thenText("never reached");

      TurnRunner.Outcome outcome = runner.run(EDITOR, "Which tables are there?");
      assertThat(outcome.errorCode()).isEqualTo("BUDGET");
      assertThat(String.valueOf(outcome.events(TurnEvent.ERROR).get(0).get("message"))).isEqualTo(BudgetService.NO_LIMIT_MESSAGE);
      assertThat(provider.getRequests()).as("the model was called once, before the limit went").hasSize(1);
      assertThat(outcome.toolCalls()).as("the step's tool call was refused, and logged").singleElement().satisfies(row -> assertThat(row.getPermissionCheck()).isEqualTo(ToolCallService.CHECK_BUDGET));
   }



   /*******************************************************************************
    ** A turn is refused with 429 BUDGET and the message, before anything is
    ** stored; a tool call with no chat around it is refused by the service.
    *******************************************************************************/
   private void assertRefused(String person) throws Exception
   {
      int requests      = provider.getRequests().size();
      int conversations = conversations(person);
      assertThatThrownBy(() -> runner.run(person, "How many pages are there?")).as(person).isInstanceOfSatisfying(AssistantApiException.class, e ->
      {
         assertThat(e.getStatus()).isEqualTo(429);
         assertThat(e.getCode()).isEqualTo("BUDGET");
         assertThat(e.getMessage()).isEqualTo(BudgetService.NO_LIMIT_MESSAGE);
      });
      assertThat(provider.getRequests()).as("no model call").hasSize(requests);
      assertThat(conversations(person)).as("the runner's conversation aside, nothing was stored for the turn").isLessThanOrEqualTo(conversations + 1);

      ToolCallOutcome call = config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, person, UiApiToolbox.LIST_TABLES, Map.of()), null, false);
      assertThat(call.result().getOutcome()).as(person).isEqualTo(AiToolOutcome.DENIED);
      assertThat(call.result().getPermissionCheck()).isEqualTo(ToolCallService.CHECK_BUDGET);
      assertThat(call.result().getModelContent()).isEqualTo(BudgetService.NO_LIMIT_MESSAGE);
   }



   /*******************************************************************************
    ** A turn is answered, and a tool call runs.
    *******************************************************************************/
   private void assertAnswered(String person) throws Exception
   {
      provider.thenText("There are twelve.");
      TurnRunner.Outcome outcome = runner.run(person, "How many pages are there?");
      assertThat(outcome.errorCode()).as(person).isNull();
      assertThat(outcome.text()).contains("twelve");
      assertThat(config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, person, UiApiToolbox.LIST_TABLES, Map.of()), null, false).result().getOutcome()).as(person).isEqualTo(AiToolOutcome.OK);
   }



   /*******************************************************************************
    ** A budget row an administrator adds on the record screen.
    *******************************************************************************/
   private AssistantBudget budget(String name, String scopeType, String scopeValue, BigDecimal limit) throws Exception
   {
      return (asAdmin(() -> store().insert(new AssistantBudget().withName(name).withScopeType(scopeType).withScopeValue(scopeValue).withPeriod("MONTH").withMetric("COST_USD").withLimitValue(limit)
         .withAtLimitAction("STOP"))));
   }



   /*******************************************************************************
    ** An override that has already run out (the record screen accepts one whose
    ** expiry is in the past only by accident of time; it is written here as it
    ** is some hours after it was granted).
    *******************************************************************************/
   private void unvalidatedOverride(AssistantBudget budget, Instant unlimitedUntil, Instant expiresAt) throws Exception
   {
      asAdmin(() -> store().insert(new AssistantBudgetOverride().withBudgetId(budget.getId()).withReason("Last quarter end").withUnlimitedUntil(unlimitedUntil).withExpiresAt(expiresAt)));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private int conversations(String person) throws Exception
   {
      return (asUser(person, () -> store().query(AssistantConversation.TABLE_NAME, new QQueryFilter(), AssistantConversation.class)).size());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantStore store()
   {
      return (config.getRuntime().getStore());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private <T> T asAdmin(Work<T> work) throws Exception
   {
      return (asUser(ADMIN, work));
   }



   /*******************************************************************************
    ** Something done with a person's session as the thread's context.
    *******************************************************************************/
   private <T> T asUser(String person, Work<T> work) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(person, config));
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

}
