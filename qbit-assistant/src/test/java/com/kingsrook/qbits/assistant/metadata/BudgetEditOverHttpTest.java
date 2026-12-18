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

package com.kingsrook.qbits.assistant.metadata;


import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.model.AssistantBudget;
import com.kingsrook.qbits.assistant.model.AssistantBudgetOverride;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.actions.tables.QueryAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QFilterOrderBy;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QueryInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.audits.AuditLevel;
import com.kingsrook.qqq.backend.core.model.metadata.audits.QAuditRules;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** An administrator edits a spending limit on its record screen. The screen
 ** saves through the UI API's table update route (see RecordScreen): only the
 ** fields that were changed, with the version that was read. The record's id
 ** comes from the request's path, so it reaches the table customizer as text,
 ** and so does every value.
 **
 ** The rules a budget is held to are the same for such a partial save as for a
 ** whole one, and they are judged on the stored row with the change applied.
 *******************************************************************************/
class BudgetEditOverHttpTest extends BaseAssistantTest
{
   private static final String ADMIN = AssistantTestFixture.ADMIN;

   private static final String BUDGET   = AssistantBudget.TABLE_NAME;
   private static final String OVERRIDE = AssistantBudgetOverride.TABLE_NAME;

   private static final String OVER_THE_CEILING = "A cost limit must not be more than 1000 US dollars for one period.";

   private RecordScreen screen;



   /*******************************************************************************
    ** The host's ceiling on a cost limit, and field-by-field audit of budgets:
    ** both are a host's to turn on.
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.setBudgetCostLimitCeilingUsd(new BigDecimal("1000"));
      config.setTableMetaDataCustomizer((qInstance, table) ->
      {
         if(BUDGET.equals(table.getName()))
         {
            table.withAuditRules(new QAuditRules().withAuditLevel(AuditLevel.FIELD));
         }
         return (table);
      });
   }



   /*******************************************************************************
    ** The limit, the enabled flag, the period, the name, the notes and a
    ** threshold, each saved alone from the version that was read: each is
    ** stored, and nothing else of the budget changes.
    *******************************************************************************/
   @Test
   void oneChangedFieldIsSavedAndEveryOtherFieldIsKept() throws Exception
   {
      AssistantBudget     budget   = weekly();
      Map<String, Object> expected = screen.read(BUDGET, budget.getId());

      Map<String, String> changes = new LinkedHashMap<>();
      changes.put("limitValue", "750");
      changes.put("enabled", "false");
      changes.put("period", "MONTH");
      changes.put("name", "Everyone, a month");
      changes.put("notes", "Raised for the quarter end.");
      changes.put("warnPercent", "90");

      for(Map.Entry<String, String> change : changes.entrySet())
      {
         UiApiResult saved = screen.change(BUDGET, budget.getId(), Map.of(change.getKey(), change.getValue()));
         assertThat(saved.status()).as("saving only " + change.getKey() + ": " + saved.body()).isEqualTo(200);

         Map<String, Object> after = screen.read(BUDGET, budget.getId());
         assertThat(after.get(change.getKey())).as(change.getKey() + " was stored").isNotEqualTo(expected.get(change.getKey()));
         expected.put(change.getKey(), after.get(change.getKey()));
         expected.put("modifyDate", after.get("modifyDate"));
         assertThat(after).as("only " + change.getKey() + " changed").isEqualTo(expected);
      }

      AssistantBudget stored = store().budget(budget.getId());
      assertThat(stored.getLimitValue()).isEqualByComparingTo("750");
      assertThat(stored.getEnabled()).isFalse();
      assertThat(stored.getPeriod()).isEqualTo("MONTH");
      assertThat(stored.getName()).isEqualTo("Everyone, a month");
      assertThat(stored.getNotes()).isEqualTo("Raised for the quarter end.");
      assertThat(stored.getWarnPercent()).isEqualTo(90);
      assertThat(stored.getScopeType()).isEqualTo("INSTANCE");
      assertThat(stored.getScopeValue()).isNull();
      assertThat(stored.getMetric()).isEqualTo("COST_USD");
      assertThat(stored.getHardCeilingPercent()).isEqualTo(120);
      assertThat(stored.getAtLimitAction()).isEqualTo("STOP");
      assertThat(stored.getCreateDate()).isEqualTo(budget.getCreateDate());
   }



   /*******************************************************************************
    ** Two people read the same budget; the second save is from a version that
    ** is no longer the stored one. It is refused, and stores nothing.
    *******************************************************************************/
   @Test
   void aSecondSaveFromTheStaleVersionIsRefusedAndStoresNothing() throws Exception
   {
      AssistantBudget budget  = weekly();
      String          version = RecordScreen.version(screen.read(BUDGET, budget.getId()));

      assertThat(screen.save(BUDGET, budget.getId(), Map.of("limitValue", "750"), version).status()).isEqualTo(200);
      Map<String, Object> afterTheFirst = screen.read(BUDGET, budget.getId());

      UiApiResult stale = screen.save(BUDGET, budget.getId(), Map.of("enabled", "false"), version);
      assertThat(stale.status()).as(stale.body()).isEqualTo(409);
      assertThat(screen.read(BUDGET, budget.getId())).as("nothing of the refused save is stored").isEqualTo(afterTheFirst);
      assertThat(store().budget(budget.getId()).getEnabled()).isTrue();

      assertThat(screen.save(BUDGET, budget.getId(), Map.of("enabled", "false"), RecordScreen.version(afterTheFirst)).status()).as("from the version now stored").isEqualTo(200);
      assertThat(store().budget(budget.getId()).getEnabled()).isFalse();
      assertThat(store().budget(budget.getId()).getLimitValue()).isEqualByComparingTo("750");
   }



   /*******************************************************************************
    ** The host's ceiling holds for a partial save exactly as for a whole one,
    ** with the same message, and it is judged on the budget as it would be
    ** stored: a save that only turns a token limit into a cost limit is over
    ** the ceiling with the limit that is already stored.
    *******************************************************************************/
   @Test
   void aPartialSaveIsHeldToTheHostsCeilingLikeAWholeOne() throws Exception
   {
      AssistantBudget     budget = weekly();
      Map<String, Object> before = screen.read(BUDGET, budget.getId());

      UiApiResult partial = screen.change(BUDGET, budget.getId(), Map.of("limitValue", "1000.01"));
      assertThat(partial.status()).isEqualTo(400);
      assertThat(partial.body()).contains(OVER_THE_CEILING);

      Map<String, String> whole = new LinkedHashMap<>();
      for(String field : List.of("name", "enabled", "scopeType", "period", "metric", "warnPercent", "atLimitAction", "hardCeilingPercent"))
      {
         whole.put(field, String.valueOf(before.get(field)));
      }
      whole.put("limitValue", "1000.01");
      UiApiResult wholeSave = screen.change(BUDGET, budget.getId(), whole);
      assertThat(wholeSave.status()).isEqualTo(400);
      assertThat(message(wholeSave)).as("the same refusal, in the same words").isEqualTo(message(partial));
      assertThat(screen.read(BUDGET, budget.getId())).as("nothing stored").isEqualTo(before);

      assertThat(screen.change(BUDGET, budget.getId(), Map.of("limitValue", "1000")).status()).as("the ceiling itself is allowed").isEqualTo(200);

      AssistantBudget tokens = store().insert(new AssistantBudget().withName("Tokens, a week").withScopeType("INSTANCE").withPeriod("WEEK")
         .withMetric("TOKENS").withLimitValue(new BigDecimal("5000000")).withAtLimitAction("STOP"));
      UiApiResult metricOnly = screen.change(BUDGET, tokens.getId(), Map.of("metric", "COST_USD"));
      assertThat(metricOnly.status()).as("5,000,000 tokens would become 5,000,000 dollars").isEqualTo(400);
      assertThat(metricOnly.body()).contains(OVER_THE_CEILING);
      assertThat(store().budget(tokens.getId()).getMetric()).isEqualTo("TOKENS");

      UiApiResult created = screen.create(BUDGET, Map.of("name", "New", "scopeType", "USER", "scopeValue", "someone", "period", "DAY", "metric", "COST_USD", "limitValue", "2000"));
      assertThat(created.status()).as("and for a new budget").isEqualTo(400);
      assertThat(created.body()).contains(OVER_THE_CEILING);
   }



   /*******************************************************************************
    ** A partial save cannot blank what a budget must have, and cannot leave it
    ** with a value no whole save could give it. Each is refused, and nothing
    ** is stored.
    *******************************************************************************/
   @Test
   void aPartialSaveIsHeldToEveryRuleOfAWholeOne() throws Exception
   {
      AssistantBudget     budget = weekly();
      Map<String, Object> before = screen.read(BUDGET, budget.getId());

      Map<Map<String, String>, String> refused = new LinkedHashMap<>();
      refused.put(Map.of("name", ""), "Name");
      refused.put(Map.of("limitValue", ""), "Limit");
      refused.put(Map.of("period", ""), "Period");
      refused.put(Map.of("metric", ""), "Metric");
      refused.put(Map.of("scopeType", ""), "Scope Type");
      refused.put(Map.of("period", "FORTNIGHT"), "Invalid period.");
      refused.put(Map.of("scopeType", "TEAM"), "Invalid scopeType.");
      refused.put(Map.of("metric", "REQUESTS"), "Invalid metric.");
      refused.put(Map.of("atLimitAction", "IGNORE"), "Invalid atLimitAction.");
      refused.put(Map.of("scopeType", "USER"), "Scope value must be empty for INSTANCE and present for every other scope.");
      refused.put(Map.of("scopeValue", "someone"), "Scope value must be empty for INSTANCE and present for every other scope.");
      refused.put(Map.of("scopeType", "PROVIDER", "scopeValue", "987654"), "Scope value must reference an existing provider or model registry row.");
      refused.put(Map.of("scopeType", "MODEL", "scopeValue", "main"), "Scope value must be a numeric record id.");
      refused.put(Map.of("downgradeModelId", "987654"), "Downgrade model must reference an existing model registry row.");
      refused.put(Map.of("limitValue", "0"), "Limit must be positive; token limits must be whole numbers.");
      refused.put(Map.of("limitValue", "-5"), "Limit must be positive; token limits must be whole numbers.");
      refused.put(Map.of("limitValue", "a lot"), "Limit Value");
      refused.put(Map.of("metric", "TOKENS", "limitValue", "10.5"), "Limit must be positive; token limits must be whole numbers.");
      refused.put(Map.of("warnPercent", "100"), "Warning percent must be 0 through 99 and hard ceiling must be at least 100.");
      refused.put(Map.of("hardCeilingPercent", "99"), "Warning percent must be 0 through 99 and hard ceiling must be at least 100.");

      for(Map.Entry<Map<String, String>, String> entry : refused.entrySet())
      {
         UiApiResult result = screen.change(BUDGET, budget.getId(), entry.getKey());
         assertThat(result.status()).as("saving only " + entry.getKey() + ": " + result.body()).isEqualTo(400);
         assertThat(message(result)).as("saving only " + entry.getKey()).contains(entry.getValue()).doesNotContain("a lot");
         assertThat(screen.read(BUDGET, budget.getId())).as("nothing stored by " + entry.getKey()).isEqualTo(before);
      }

      UiApiResult scope = screen.change(BUDGET, budget.getId(), Map.of("scopeType", "USER", "scopeValue", "someone"));
      assertThat(scope.status()).as("a scope and its value together: " + scope.body()).isEqualTo(200);
      assertThat(store().budget(budget.getId()).getScopeValue()).isEqualTo("someone");
   }



   /*******************************************************************************
    ** A setting a budget may be without gets its default back when a save
    ** blanks it, as it does on a whole save that leaves it out: a budget is
    ** never stored without a threshold or an action.
    *******************************************************************************/
   @Test
   void aBlankedSettingGetsItsDefault() throws Exception
   {
      AssistantBudget budget = weekly();
      assertThat(screen.change(BUDGET, budget.getId(), Map.of("warnPercent", "50", "hardCeilingPercent", "150", "enabled", "false")).status()).isEqualTo(200);

      UiApiResult blanked = screen.change(BUDGET, budget.getId(), Map.of("warnPercent", "", "hardCeilingPercent", "", "atLimitAction", "", "enabled", ""));
      assertThat(blanked.status()).as(blanked.body()).isEqualTo(200);
      AssistantBudget stored = store().budget(budget.getId());
      assertThat(stored.getWarnPercent()).isEqualTo(80);
      assertThat(stored.getHardCeilingPercent()).isEqualTo(120);
      assertThat(stored.getAtLimitAction()).isEqualTo("DOWNGRADE");
      assertThat(stored.getEnabled()).as("a blanked switch is a limit in force, never no limit").isTrue();
      assertThat(stored.getLimitValue()).isEqualByComparingTo("500");
   }



   /*******************************************************************************
    ** What the server decides stays the server's: a save cannot name another
    ** record in its body, set the date a budget was created or the version it
    ** is saved as, or say who granted an override. A person's save of a field that
    ** is not editable (with a value other than the stored one) is refused by QQQ
    ** and writes nothing.
    *******************************************************************************/
   @Test
   void aSaveSetsNothingTheServerDecides() throws Exception
   {
      AssistantBudget     budget = weekly();
      AssistantBudget     other  = store().insert(new AssistantBudget().withName("Another").withScopeType("USER").withScopeValue("someone").withPeriod("DAY")
         .withMetric("COST_USD").withLimitValue(BigDecimal.TEN));
      Map<String, Object> before = screen.read(BUDGET, budget.getId());

      Map<String, String> changed = new LinkedHashMap<>();
      changed.put("id", String.valueOf(other.getId()));
      changed.put("createDate", "2001-01-01T00:00:00Z");
      changed.put("modifyDate", "2001-01-01T00:00:00Z");
      changed.put("notes", "Mine.");
      UiApiResult refused = screen.change(BUDGET, budget.getId(), changed);
      assertThat(refused.status()).as(refused.body()).isEqualTo(400);
      assertThat(refused.body()).contains("Create Date cannot be changed.");
      assertThat(screen.read(BUDGET, budget.getId()).get("notes")).as("a refused save writes nothing").isNotEqualTo("Mine.");
      changed.remove("createDate");
      UiApiResult saved = screen.change(BUDGET, budget.getId(), changed);
      assertThat(saved.status()).as(saved.body()).isEqualTo(200);

      Map<String, Object> after = screen.read(BUDGET, budget.getId());
      assertThat(after.get("notes")).isEqualTo("Mine.");
      assertThat(after.get("createDate")).as("the create date is the server's").isEqualTo(before.get("createDate"));
      assertThat(Instant.parse(String.valueOf(after.get("modifyDate")))).as("the modify date is the server's").isAfterOrEqualTo(Instant.parse(String.valueOf(before.get("modifyDate"))));
      assertThat(store().budget(other.getId()).getNotes()).as("the record of the path is the one saved").isNull();

      Instant     expiry  = Instant.now().plusSeconds(3600);
      UiApiResult granted = screen.create(OVERRIDE, Map.of("budgetId", String.valueOf(budget.getId()), "reason", "Quarter end", "extraValue", "50",
         "expiresAt", expiry.toString(), "grantedBy", "somebody-else"));
      assertThat(granted.status()).as(granted.body()).isEqualTo(200);
      AssistantBudgetOverride override = store().query(OVERRIDE, new QQueryFilter(), AssistantBudgetOverride.class).get(0);
      assertThat(override.getGrantedBy()).as("who granted it is the session's").isEqualTo(ADMIN);

      UiApiResult created = screen.create(BUDGET, Map.of("id", "987654", "createDate", "2001-01-01T00:00:00Z", "name", "New", "scopeType", "USER", "scopeValue", "someone",
         "period", "DAY", "metric", "COST_USD", "limitValue", "5"));
      assertThat(created.status()).as(created.body()).isEqualTo(200);
      AssistantBudget fresh = store().query(BUDGET, new QQueryFilter().withCriteria("name", QCriteriaOperator.EQUALS, "New"), AssistantBudget.class).get(0);
      assertThat(fresh.getId()).as("a new budget gets its id from the server").isNotEqualTo(987654);
      assertThat(fresh.getCreateDate()).isAfter(Instant.parse("2020-01-01T00:00:00Z"));

      UiApiResult refusedEdit = screen.change(OVERRIDE, override.getId(), Map.of("reason", "Quarter end, extended", "grantedBy", "somebody-else"));
      assertThat(refusedEdit.status()).as(refusedEdit.body()).isEqualTo(400);
      assertThat(refusedEdit.body()).contains("Granted By cannot be changed.");
      UiApiResult edited = screen.change(OVERRIDE, override.getId(), Map.of("reason", "Quarter end, extended"));
      assertThat(edited.status()).as(edited.body()).isEqualTo(200);
      AssistantBudgetOverride stored = store().query(OVERRIDE, new QQueryFilter(), AssistantBudgetOverride.class).get(0);
      assertThat(stored.getGrantedBy()).isEqualTo(ADMIN);
      assertThat(stored.getReason()).isEqualTo("Quarter end, extended");
   }



   /*******************************************************************************
    ** An override of a budget is edited the same way, and held to its rules on
    ** the stored row with the change applied.
    *******************************************************************************/
   @Test
   void anOverrideIsSavedOneFieldAtATime() throws Exception
   {
      AssistantBudget         budget   = weekly();
      Instant                 expiry   = Instant.parse("2099-01-01T00:00:00Z");
      AssistantBudgetOverride override = store().insert(new AssistantBudgetOverride().withBudgetId(budget.getId()).withReason("Quarter end")
         .withExtraValue(new BigDecimal("50")).withExpiresAt(expiry));
      Map<String, Object> expected = screen.read(OVERRIDE, override.getId());

      UiApiResult saved = screen.change(OVERRIDE, override.getId(), Map.of("extraValue", "75"));
      assertThat(saved.status()).as(saved.body()).isEqualTo(200);
      Map<String, Object> after = screen.read(OVERRIDE, override.getId());
      expected.put("extraValue", after.get("extraValue"));
      expected.put("modifyDate", after.get("modifyDate"));
      assertThat(after).as("only the extra value changed").isEqualTo(expected);
      AssistantBudgetOverride stored = store().query(OVERRIDE, new QQueryFilter(), AssistantBudgetOverride.class).get(0);
      assertThat(stored.getExtraValue()).isEqualByComparingTo("75");
      assertThat(stored.getExpiresAt()).isEqualTo(expiry);
      assertThat(stored.getBudgetId()).isEqualTo(budget.getId());

      Map<Map<String, String>, String> refused = new LinkedHashMap<>();
      refused.put(Map.of("reason", ""), "Reason");
      refused.put(Map.of("expiresAt", ""), "Expires At");
      refused.put(Map.of("extraValue", ""), "Set exactly one of extra value or unlimited until.");
      refused.put(Map.of("unlimitedUntil", "2098-01-01T00:00:00Z"), "Set exactly one of extra value or unlimited until.");
      refused.put(Map.of("extraValue", "-1"), "Extra value must be positive; token values must be whole numbers.");
      refused.put(Map.of("budgetId", "987654"), "Budget must reference an existing budget.");
      for(Map.Entry<Map<String, String>, String> entry : refused.entrySet())
      {
         UiApiResult result = screen.change(OVERRIDE, override.getId(), entry.getKey());
         assertThat(result.status()).as("saving only " + entry.getKey() + ": " + result.body()).isEqualTo(400);
         assertThat(message(result)).as("saving only " + entry.getKey()).contains(entry.getValue());
         assertThat(screen.read(OVERRIDE, override.getId())).as("nothing stored by " + entry.getKey()).isEqualTo(after);
      }

      UiApiResult swapped = screen.change(OVERRIDE, override.getId(), Map.of("extraValue", "", "unlimitedUntil", "2098-01-01T00:00:00Z"));
      assertThat(swapped.status()).as(swapped.body()).isEqualTo(200);
      UiApiResult late = screen.change(OVERRIDE, override.getId(), Map.of("unlimitedUntil", "2099-06-01T00:00:00Z"));
      assertThat(late.status()).isEqualTo(400);
      assertThat(message(late)).contains("Unlimited until cannot be after expiry.");
   }



   /*******************************************************************************
    ** Where a host audits budgets field by field, a save of one field records
    ** that field, with its old and its new value, and no other: the stored row
    ** the rules are judged on is not what is saved.
    *******************************************************************************/
   @Test
   void theAuditOfAPartialSaveNamesOnlyTheChangedField() throws Exception
   {
      AssistantBudget budget = weekly();
      assertThat(screen.change(BUDGET, budget.getId(), Map.of("limitValue", "750")).status()).isEqualTo(200);

      List<QRecord> details = editDetails(budget.getId());
      assertThat(details).as("one field was saved, one field is recorded").hasSize(1);
      assertThat(details.get(0).getValueString("fieldName")).isEqualTo("limitValue");
      assertThat(new BigDecimal(details.get(0).getValueString("oldValue"))).isEqualByComparingTo("500");
      assertThat(new BigDecimal(details.get(0).getValueString("newValue"))).isEqualByComparingTo("750");

      assertThat(screen.change(BUDGET, budget.getId(), Map.of("enabled", "false", "notes", "Paused.")).status()).isEqualTo(200);
      assertThat(editDetails(budget.getId())).extracting(detail -> detail.getValueString("fieldName")).containsExactlyInAnyOrder("limitValue", "enabled", "notes");
   }



   /*******************************************************************************
    ** A person without assistant.admin is refused at the door, and nothing is
    ** stored.
    *******************************************************************************/
   @Test
   void onlyAnAdministratorSavesABudget() throws Exception
   {
      AssistantBudget budget = weekly();
      String          version = RecordScreen.version(screen.read(BUDGET, budget.getId()));
      UiApiResult     refused = new RecordScreen(UiApiTestServer.serve(qInstance, config), AssistantTestFixture.EDITOR).save(BUDGET, budget.getId(), Map.of("limitValue", "1"), version);
      assertThat(refused.status()).as(refused.body()).isEqualTo(403);
      assertThat(store().budget(budget.getId()).getLimitValue()).isEqualByComparingTo("500");
   }



   /*******************************************************************************
    ** A budget of 500 dollars a week for everyone, and the administrator's
    ** screen.
    *******************************************************************************/
   private AssistantBudget weekly() throws Exception
   {
      screen = new RecordScreen(UiApiTestServer.serve(qInstance, config), ADMIN);
      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));
      AssistantBudget budget = store().insert(new AssistantBudget().withName("Everyone, a week").withScopeType("INSTANCE").withPeriod("WEEK").withMetric("COST_USD")
         .withLimitValue(new BigDecimal("500")).withAtLimitAction("STOP"));
      return (store().budget(budget.getId()));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantStore store()
   {
      return (config.getRuntime().getStore());
   }



   /*******************************************************************************
    ** The refusal a screen shows.
    *******************************************************************************/
   private static String message(UiApiResult result)
   {
      return (String.valueOf(result.json().get("error")));
   }



   /*******************************************************************************
    ** The field lines of the audits of one budget's edits (every audit after
    ** the first, which is the audit of its creation).
    *******************************************************************************/
   private List<QRecord> editDetails(Integer budgetId) throws Exception
   {
      List<QRecord> audits = new QueryAction().execute(new QueryInput("audit").withFilter(new QQueryFilter()
         .withCriteria("auditTable.name", QCriteriaOperator.EQUALS, BUDGET).withCriteria("recordId", QCriteriaOperator.EQUALS, budgetId)
         .withOrderBy(new QFilterOrderBy("id", true)))).getRecords();
      assertThat(audits).as("the creation and at least one edit are audited").hasSizeGreaterThan(1);
      return (new QueryAction().execute(new QueryInput("auditDetail").withFilter(new QQueryFilter()
         .withCriteria("auditId", QCriteriaOperator.IN, audits.stream().skip(1).map(audit -> audit.getValue("id")).toList())
         .withCriteria("fieldName", QCriteriaOperator.IS_NOT_BLANK))).getRecords());
   }
}
