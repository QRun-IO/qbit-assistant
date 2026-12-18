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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.api.AssistantApiException;
import com.kingsrook.qbits.assistant.model.AssistantBudget;
import com.kingsrook.qbits.assistant.model.AssistantBudgetUsage;
import com.kingsrook.qbits.assistant.model.AssistantConversation;
import com.kingsrook.qbits.assistant.model.AssistantMessage;
import com.kingsrook.qbits.assistant.model.AssistantModel;
import com.kingsrook.qbits.assistant.model.AssistantModelPrice;
import com.kingsrook.qbits.assistant.model.AssistantPolicy;
import com.kingsrook.qbits.assistant.model.AssistantProvider;
import com.kingsrook.qbits.assistant.model.AssistantUsage;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.spi.ModelPart;
import com.kingsrook.qbits.assistant.spi.ModelResponse;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import com.kingsrook.qqq.backend.core.actions.tables.QueryAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QPermissionDeniedException;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QueryInput;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ADMIN;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.OTHER_EDITOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** The assistant on a host that enforces table permissions inside core actions
 ** (QInstance.enforcePermissionsInCoreActions): a person who may use the
 ** assistant and does not administer it gets answers, within their own
 ** permissions and their own budget, and sees none of its configuration.
 **
 ** The assistant's tables are of two kinds. A person's own data (conversations,
 ** messages, turns, tool calls, pending actions, usage) is owner-locked: the
 ** store reads and writes it with the person's session, so the record locks
 ** keep everybody else's rows out. The assistant's configuration and accounting
 ** (policy, providers, models, prices, budgets and their events, data access
 ** settings, the shared budget accounting) has no owner: the store reads it as
 ** trusted code, so the assistant can decide, and writes its accounting
 ** attributed to the person. In both cases only the table permission check is
 ** skipped, for the store's own calls; the tables' permission rules are
 ** unchanged for every other caller.
 *******************************************************************************/
class CoreEnforcementTest extends BaseAssistantTest
{
   /*******************************************************************************
    ** The fixture instance, enforcing table permissions inside core actions.
    *******************************************************************************/
   @Override
   protected AssistantTestFixture.InstanceCustomizer instanceCustomizer()
   {
      return (qInstance -> qInstance.setEnforcePermissionsInCoreActions(true));
   }



   /*******************************************************************************
    ** A person with assistant access and without assistant.admin asks a question
    ** that needs a tool, and gets the answer. The model call is accounted to them.
    *******************************************************************************/
   @Test
   void aPersonWhoDoesNotAdministerTheAssistantGetsAnAnswer() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      assertThat(QContext.getQSession().hasPermission("assistant.admin")).isFalse();
      assertThat(QContext.getQSession().hasPermission("assistant.hasAccess")).isTrue();

      provider.thenToolUse("count_records", input("table", "blog_post", "filter", filter("AND", "status", "EQUALS", List.of("PUBLISHED"))))
         .thenRespond(request -> new ModelResponse().withParts(new ArrayList<>(List.of(ModelPart.text("There are 4 published posts.")))).withStopReason("end_turn"));
      TurnRunner.Outcome outcome = runner.run(EDITOR, "how many published posts?");

      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      assertThat(outcome.text()).isEqualTo("There are 4 published posts.");
      assertThat(outcome.toolCalls()).hasSize(1);
      assertThat(outcome.toolCalls().get(0).getOutcome()).isEqualTo("OK");

      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));
      List<AssistantUsage> calls = config.getRuntime().getStore().query(AssistantUsage.TABLE_NAME, new QQueryFilter(), AssistantUsage.class);
      assertThat(calls).isNotEmpty().allMatch(call -> EDITOR.equals(call.getUserId()));
      assertThat(config.getRuntime().getStore().query(AssistantBudgetUsage.TABLE_NAME, new QQueryFilter(), AssistantBudgetUsage.class)).hasSameSizeAs(calls);
   }



   /*******************************************************************************
    ** The configuration stays closed to that person: the tables refuse them, and
    ** the assistant's own tools do not know the tables.
    *******************************************************************************/
   @Test
   void theConfigurationStaysClosedToThatPerson() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      for(String table : List.of(AssistantPolicy.TABLE_NAME, AssistantProvider.TABLE_NAME, AssistantModel.TABLE_NAME, AssistantModelPrice.TABLE_NAME, AssistantBudget.TABLE_NAME,
         AssistantBudgetUsage.TABLE_NAME, AssistantUsage.TABLE_NAME, AssistantMessage.TABLE_NAME))
      {
         assertThatThrownBy(() -> new QueryAction().execute(new QueryInput(table))).as(table).isInstanceOf(QPermissionDeniedException.class);
      }

      provider.thenToolUse("query_records", input("table", AssistantProvider.TABLE_NAME))
         .thenToolUse("count_records", input("table", AssistantBudget.TABLE_NAME))
         .thenText("I cannot see that.");
      TurnRunner.Outcome outcome = runner.run(EDITOR, "show me the assistant providers and count the budgets");
      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      assertThat(outcome.toolCalls()).hasSize(2).allMatch(call -> !"OK".equals(call.getOutcome()));
      assertThat(outcome.toolCalls()).noneMatch(call -> String.valueOf(call.getResultJson()).contains("apiKey") || String.valueOf(call.getResultJson()).contains("limitValue"));
   }



   /*******************************************************************************
    ** One person's conversation is not another's: the API answers as if it did
    ** not exist, and the store, asked with the other person's session, finds no
    ** row (the owner record lock, which the store does not skip).
    *******************************************************************************/
   @Test
   void aPersonsConversationIsNotAnothers() throws Exception
   {
      provider.thenText("Hello.");
      TurnRunner.Outcome outcome = runner.run(EDITOR, "Hello");
      Integer conversationId = outcome.conversationId();

      QContext.init(qInstance, AssistantTestFixture.ownerSession(OTHER_EDITOR, config));
      AssistantApi other = new AssistantApi(config.getRuntime(), QContext.getQSession());
      assertThatThrownBy(() -> other.getConversation(conversationId, null, null)).isInstanceOf(AssistantApiException.class)
         .satisfies(e -> assertThat(((AssistantApiException) e).getStatus()).isEqualTo(404));
      AssistantStore store = config.getRuntime().getStore();
      assertThat(store.query(AssistantConversation.TABLE_NAME, new QQueryFilter().withCriteria("id", QCriteriaOperator.EQUALS, conversationId), AssistantConversation.class)).isEmpty();
      assertThat(store.query(AssistantMessage.TABLE_NAME, new QQueryFilter().withCriteria("conversationId", QCriteriaOperator.EQUALS, conversationId), AssistantMessage.class)).isEmpty();
      assertThat(store.query(AssistantUsage.TABLE_NAME, new QQueryFilter(), AssistantUsage.class)).as("nor the other person's model calls").isEmpty();

      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      assertThat(store.query(AssistantMessage.TABLE_NAME, new QQueryFilter().withCriteria("conversationId", QCriteriaOperator.EQUALS, conversationId), AssistantMessage.class)).isNotEmpty();
   }



   /*******************************************************************************
    ** A person sees their own spending against their own limit, and nobody
    ** else's: in GET /config for the panel, and as a note beside their question
    ** so the assistant can answer "how much of my budget have I used?". The
    ** budget everyone shares is not listed, since its count is other people's
    ** spending too.
    *******************************************************************************/
   @Test
   void aPersonSeesTheirOwnSpendingAgainstTheirOwnLimit() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));
      AssistantStore store = config.getRuntime().getStore();
      store.insert(new AssistantBudget().withName("Each person, a day").withScopeType("ROLE").withScopeValue("assistant.hasAccess")
         .withPeriod("DAY").withMetric("COST_USD").withLimitValue(BigDecimal.valueOf(25)).withAtLimitAction("STOP").withHardCeilingPercent(100));
      store.insert(new AssistantBudget().withName("Everyone, a week").withScopeType("INSTANCE").withPeriod("WEEK")
         .withMetric("COST_USD").withLimitValue(BigDecimal.valueOf(500)).withAtLimitAction("STOP").withHardCeilingPercent(100));

      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      store.insert(new AssistantUsage().withUserId(EDITOR).withPurpose("TURN").withStatus("OK").withCostMicros(3_200_000L).withInputTokens(1L).withOutputTokens(1L).withCreateDate(Instant.now()));
      QContext.init(qInstance, AssistantTestFixture.ownerSession(OTHER_EDITOR, config));
      store.insert(new AssistantUsage().withUserId(OTHER_EDITOR).withPurpose("TURN").withStatus("OK").withCostMicros(7_000_000L).withInputTokens(1L).withOutputTokens(1L).withCreateDate(Instant.now()));

      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      List<Map<String, Object>> mine = budgetsOf(new AssistantApi(config.getRuntime(), QContext.getQSession()).config());
      assertThat(mine).hasSize(1);
      assertThat(mine.get(0)).containsEntry("name", "Each person, a day").containsEntry("period", "DAY").containsEntry("metric", "COST_USD").containsEntry("state", "OK");
      assertThat((BigDecimal) mine.get(0).get("used")).isEqualByComparingTo("3.2");
      assertThat((BigDecimal) mine.get(0).get("limit")).isEqualByComparingTo("25");
      assertThat((String) mine.get(0).get("text")).startsWith("daily budget 'Each person, a day': $3.20 used of $25.00 (12%); the count starts again on ").endsWith(" at 00:00 UTC");

      QContext.init(qInstance, AssistantTestFixture.ownerSession(OTHER_EDITOR, config));
      List<Map<String, Object>> theirs = budgetsOf(new AssistantApi(config.getRuntime(), QContext.getQSession()).config());
      assertThat(theirs).hasSize(1);
      assertThat((BigDecimal) theirs.get(0).get("used")).as("the other person's own spending, not the sum").isEqualByComparingTo("7");

      QContext.init(qInstance, AssistantTestFixture.sessionFor(AssistantTestFixture.NO_ACCESS));
      assertThat(new AssistantApi(config.getRuntime(), QContext.getQSession()).config()).as("somebody who may not use the assistant is told nothing").doesNotContainKey("budgets");

      provider.thenText("You have used $3.20 of your $25.00 for today.");
      TurnRunner.Outcome outcome = runner.run(EDITOR, "how much of my assistant budget have I used?");
      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      String sent = provider.getRequestJson().get(provider.getRequestJson().size() - 1);
      assertThat(sent).contains("<assistant_budget").contains("daily budget 'Each person, a day': $3.20 used of $25.00 (12%)")
         .doesNotContain("Everyone, a week").doesNotContain("$7.00").doesNotContain("$10.20");
   }



   /*******************************************************************************
    ** The budgets block of a config answer.
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private static List<Map<String, Object>> budgetsOf(Map<String, Object> config)
   {
      return ((List<Map<String, Object>>) config.get("budgets"));
   }



   /*******************************************************************************
    ** A person's own daily limit stops that person, with the sentence, and
    ** nobody else.
    *******************************************************************************/
   @Test
   void aPersonIsStoppedByTheirOwnLimitAndNobodyElseIs() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));
      AssistantStore store = config.getRuntime().getStore();
      store.insert(new AssistantBudget().withName("Each person, a day").withScopeType("ROLE").withScopeValue("assistant.hasAccess")
         .withPeriod("DAY").withMetric("COST_USD").withLimitValue(BigDecimal.valueOf(25)).withAtLimitAction("STOP").withHardCeilingPercent(100));

      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      store.insert(new AssistantUsage().withUserId(EDITOR).withPurpose("TURN").withStatus("OK").withCostMicros(25_000_000L).withInputTokens(1L).withOutputTokens(1L).withCreateDate(Instant.now()));

      assertThatThrownBy(() -> runner.run(EDITOR, "Hello")).isInstanceOf(AssistantApiException.class)
         .hasMessageStartingWith("The assistant has reached the daily limit of $25.00 of the budget 'Each person, a day'. It starts again on ")
         .satisfies(e -> assertThat(((AssistantApiException) e).getStatus()).isEqualTo(429));

      provider.thenText("Hello.");
      assertThat(runner.run(OTHER_EDITOR, "Hello").end()).containsEntry("status", "COMPLETE");
   }
}
