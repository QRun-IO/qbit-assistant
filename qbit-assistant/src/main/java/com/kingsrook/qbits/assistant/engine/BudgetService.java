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
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import com.kingsrook.qbits.assistant.AssistantBudgets;
import com.kingsrook.qbits.assistant.model.AssistantBudget;
import com.kingsrook.qbits.assistant.model.AssistantBudgetEvent;
import com.kingsrook.qbits.assistant.model.AssistantBudgetOverride;
import com.kingsrook.qbits.assistant.model.AssistantBudgetUsage;
import com.kingsrook.qbits.assistant.model.AssistantModel;
import com.kingsrook.qbits.assistant.model.AssistantUsage;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qqq.backend.core.alerts.AlertSeverity;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;


/*******************************************************************************
 ** Data-driven budgets layered on the existing policy and provider caps.
 ** Evaluation occurs at dispatch boundaries, never during streaming tokens.
 **
 ** The budget rows are read from their table at every evaluation and nothing
 ** of them is cached, so a limit an administrator changes applies to the next
 ** question and to the next model call of a running answer, with no restart.
 **
 ** Periods are UTC: a DAY starts at 00:00 UTC, a WEEK on Monday at 00:00 UTC
 ** (the ISO week) and a MONTH on the first of the month at 00:00 UTC.
 **
 ** The assistant answers nobody for whom no spending limit is in force
 ** ({@link #limitInForce}): a turn, a tool call and an embedding request are
 ** refused before any model is called, until an administrator restores a
 ** limit. It applies to the next request, with no restart.
 *******************************************************************************/
public class BudgetService
{
   public static final String PERIOD_DAY   = "DAY";
   public static final String PERIOD_WEEK  = "WEEK";
   public static final String PERIOD_MONTH = "MONTH";

   public static final List<String> PERIODS = List.of(PERIOD_DAY, PERIOD_WEEK, PERIOD_MONTH);

   public static final String NO_LIMIT_MESSAGE = "The assistant is not answering because no spending limit is in force. An administrator must set or switch on a budget (Assistant > Budgets) before it can be used.";

   private static final DateTimeFormatter RESET_DAY = DateTimeFormatter.ofPattern("EEEE d MMMM uuuu", Locale.ENGLISH);

   private final AssistantStore store;
   private final ProviderService providers;
   private final Clock clock;



   /*******************************************************************************
    ** Read-only budget snapshot, also used by the app home.
    *******************************************************************************/
   public record Snapshot(AssistantBudget budget, String scopeKey, Instant periodStart, BigDecimal used, BigDecimal limit, BigDecimal percent, String state, List<AssistantBudgetOverride> overrides)
   {
   }



   /*******************************************************************************
    ** Strictest decision and newly raised notices.
    *******************************************************************************/
   public record Decision(boolean stopped, String reason, ProviderService.Active active, List<String> notices)
   {
   }



   /*******************************************************************************
    ** A safe terminal budget error, distinct from provider failures.
    *******************************************************************************/
   public static class Blocked extends QException
   {
      /*******************************************************************************
       ** Name the budget that refused this dispatch.
       *******************************************************************************/
      public Blocked(String reason)
      {
         super(reason);
      }
   }



   /*******************************************************************************
    ** Production constructor.
    *******************************************************************************/
   public BudgetService(AssistantStore store, ProviderService providers, Clock clock)
   {
      this.store = store;
      this.providers = providers;
      this.clock = clock;
   }



   /*******************************************************************************
    ** Whether a budget row is a limit at all: switched on (the store reads only
    ** those) with a limit greater than zero. A row that is switched off, or
    ** whose limit is zero, negative or missing, limits nothing: it is not in
    ** force, it is never evaluated, and it does not count as a spending limit.
    *******************************************************************************/
   public static boolean isLimit(AssistantBudget budget)
   {
      return (budget != null && !Boolean.FALSE.equals(budget.getEnabled()) && budget.getLimitValue() != null && budget.getLimitValue().signum() > 0);
   }



   /*******************************************************************************
    ** The budget rows that are limits (see {@link #isLimit}), read now.
    *******************************************************************************/
   private List<AssistantBudget> limits() throws QException
   {
      List<AssistantBudget> rs = new ArrayList<>();
      for(AssistantBudget budget : store.budgets())
      {
         if(isLimit(budget))
         {
            rs.add(budget);
         }
      }
      return (rs);
   }



   /*******************************************************************************
    ** Whether a spending limit is in force for a person now, for the provider
    ** and model their request would use. One is, when either holds:
    ** - a hard limit greater than zero is declared in the code configuration or
    **   on the policy row: the person's own (userDailyTokensHard,
    **   userDailyCostMicrosHard) or the shared one (instanceMonthlyTokensHard,
    **   instanceMonthlyCostMicrosHard). A soft limit only warns, so it is not a
    **   spending limit;
    ** - a budget row is a limit ({@link #isLimit}: switched on, limit above
    **   zero) and applies to the person: the shared ones (INSTANCE; PROVIDER or
    **   MODEL for the provider or model in use) or the person's own (USER for
    **   them; ROLE for a permission they hold now).
    **
    ** What does not put a limit in force: a row that is switched off, a row
    ** with a zero limit, a row for somebody else or for a permission the person
    ** does not hold, a soft limit alone. A budget row has no end date: its
    ** count starts again each period and it stays in force. An override is an
    ** administrator's dated exception to a budget that stays in force: an
    ** override that has run out changes nothing, and one that is running
    ** (more allowance, or no limit until a time) is that budget's decision for
    ** as long as it runs, never past its required expiry.
    **
    ** Asked with the person's session in context (a ROLE budget is matched
    ** against their permissions). It only reads.
    *******************************************************************************/
   public boolean limitInForce(String userId, ProviderService.Active active, AssistantBudgets configured) throws QException
   {
      if(configured != null && (positive(configured.getUserDailyTokensHard()) || positive(configured.getUserDailyCostMicrosHard())
         || positive(configured.getInstanceMonthlyTokensHard()) || positive(configured.getInstanceMonthlyCostMicrosHard())))
      {
         return (true);
      }
      for(AssistantBudget budget : limits())
      {
         if(applies(budget, userId, active))
         {
            return (true);
         }
      }
      return (false);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static boolean positive(Long limit)
   {
      return (limit != null && limit > 0);
   }



   /*******************************************************************************
    ** Evaluate all applicable budgets. STOP wins; a downgrade is checked against
    ** the original and target scopes so switching cannot evade another budget.
    *******************************************************************************/
   public Decision evaluate(String userId, ProviderService.Active active, boolean requiresHipaa, boolean preflight) throws QException
   {
      List<String> notices = new ArrayList<>();
      ProviderService.Active selected = active;
      List<AssistantBudget> budgets = limits();
      List<Integer> applied = new ArrayList<>();
      List<Snapshot> pending = new ArrayList<>();
      List<String> messages = new ArrayList<>();
      for(int pass = 0; pass <= budgets.size(); pass++)
      {
         boolean changed = false;
         for(AssistantBudget budget : budgets)
         {
            if(applied.contains(budget.getId()) || (!applies(budget, userId, active) && !applies(budget, userId, selected)))
            {
               continue;
            }
            applied.add(budget.getId());
            Snapshot snapshot = snapshot(budget, userId);
            String state = snapshot.state();
            String message = null;
            ProviderService.Active target = null;
            if("DOWNGRADED".equals(state))
            {
               target = providers.budgetDowngrade(budget.getDowngradeModelId(), requiresHipaa, active);
               if(target == null)
               {
                  state = "STOPPED";
               }
               else
               {
                  message = "Budget reached: switched to " + target.model() + " for the rest of the period.";
               }
            }
            if("STOPPED".equals(state))
            {
               message = stoppedMessage(snapshot);
            }
            if("WARNED".equals(state))
            {
               message = "You have used " + snapshot.percent().setScale(0, RoundingMode.DOWN) + "% of the "
                  + periodWord(budget.getPeriod()) + " assistant budget '" + budget.getName() + "'.";
            }
            if("STOPPED".equals(state))
            {
               if(transition(snapshot, state, userId, message))
               {
                  notices.add(message);
               }
               return (new Decision(true, message, selected, notices));
            }
            if(message != null && (!preflight || !"DOWNGRADED".equals(state)))
            {
               pending.add(snapshot);
               messages.add(message);
            }
            if(target != null)
            {
               selected = target;
               changed = true;
            }
         }
         if(!changed)
         {
            break;
         }
      }
      for(int i = 0; i < pending.size(); i++)
      {
         Snapshot snapshot = pending.get(i);
         String message = "DOWNGRADED".equals(snapshot.state()) ? "Budget reached: switched to " + selected.model() + " for the rest of the period." : messages.get(i);
         if(transition(snapshot, snapshot.state(), userId, message))
         {
            notices.add(message);
         }
      }
      return (new Decision(false, null, selected, notices));
   }



   /*******************************************************************************
    ** The budgets that are this person's own: scoped to them (USER) or to a
    ** permission they hold (ROLE, where every holder is counted separately), with
    ** what that person has used in the current period. It is asked with that
    ** person's session, so the usage read is their own rows and nobody else's.
    ** Budgets shared by several people (INSTANCE, PROVIDER, MODEL) are left out:
    ** their count is other people's spending too.
    *******************************************************************************/
   public List<Snapshot> own(String userId) throws QException
   {
      List<Snapshot> rs = new ArrayList<>();
      if(userId == null)
      {
         return (rs);
      }
      for(AssistantBudget budget : limits())
      {
         boolean mine = switch(budget.getScopeType())
         {
            case "USER" -> Objects.equals(budget.getScopeValue(), userId);
            case "ROLE" -> QContext.getQSession().hasPermission(budget.getScopeValue());
            default -> false;
         };
         if(mine)
         {
            rs.add(snapshot(budget, userId));
         }
      }
      return (rs);
   }



   /*******************************************************************************
    ** What a person is told when a budget that applies to them (and to this
    ** provider and model, when there is one) has stopped them, or null. It only
    ** reads: no budget event is stored and no alert raised, so asking does not
    ** take the warning or the stop away from the model call that reports it.
    *******************************************************************************/
   public String stoppedReason(String userId, ProviderService.Active active) throws QException
   {
      for(AssistantBudget budget : limits())
      {
         if(applies(budget, userId, active))
         {
            Snapshot snapshot = snapshot(budget, userId);
            if("STOPPED".equals(snapshot.state()))
            {
               return (stoppedMessage(snapshot));
            }
         }
      }
      return (null);
   }



   /*******************************************************************************
    ** One of a person's own budgets as a sentence: what is used, of how much, and
    ** when the count starts again.
    *******************************************************************************/
   public static String ownLine(Snapshot snapshot)
   {
      AssistantBudget budget = snapshot.budget();
      Instant end = periodEnd(budget.getPeriod(), snapshot.periodStart());
      return (periodWord(budget.getPeriod()) + " budget '" + budget.getName() + "': " + amount(budget, snapshot.used()) + " used"
         + (snapshot.limit() == null ? ", no limit at the moment" : " of " + amount(budget, snapshot.limit()) + " (" + snapshot.percent().setScale(0, RoundingMode.DOWN) + "%)")
         + "; the count starts again on " + RESET_DAY.format(LocalDate.ofInstant(end, ZoneOffset.UTC)) + " at 00:00 UTC");
   }



   /*******************************************************************************
    ** Whether the caller and selected provider/model are within this scope.
    *******************************************************************************/
   private boolean applies(AssistantBudget budget, String userId, ProviderService.Active active) throws QException
   {
      return (switch(budget.getScopeType())
      {
         case "INSTANCE" -> true;
         case "USER" -> Objects.equals(budget.getScopeValue(), userId);
         case "ROLE" -> QContext.getQSession().hasPermission(budget.getScopeValue());
         case "PROVIDER" -> active != null && Objects.equals(budget.getScopeValue(), String.valueOf(active.providerId()));
         case "MODEL" -> modelMatches(budget, active);
         default -> false;
      });
   }



   /*******************************************************************************
    ** Model scope is a registry row id, never an ambiguous cross-provider name.
    *******************************************************************************/
   private boolean modelMatches(AssistantBudget budget, ProviderService.Active active) throws QException
   {
      AssistantModel model = scopedModel(budget);
      return (model != null && active != null && Objects.equals(model.getProviderId(), active.providerId()) && Objects.equals(model.getModelId(), active.model()));
   }



   /*******************************************************************************
    ** Resolve the scoped registry model.
    *******************************************************************************/
   private AssistantModel scopedModel(AssistantBudget budget) throws QException
   {
      return (store.listModels().stream().filter(m -> String.valueOf(m.getId()).equals(budget.getScopeValue())).findFirst().orElse(null));
   }



   /*******************************************************************************
    ** The first instant of the period that holds `now`: 00:00 UTC of the day, of
    ** the Monday of the week (ISO week) or of the first of the month.
    *******************************************************************************/
   public static Instant periodStart(String period, Instant now)
   {
      LocalDate day = LocalDate.ofInstant(now, ZoneOffset.UTC);
      LocalDate start = switch(String.valueOf(period))
      {
         case PERIOD_MONTH -> day.withDayOfMonth(1);
         case PERIOD_WEEK -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
         default -> day;
      };
      return (start.atStartOfDay().toInstant(ZoneOffset.UTC));
   }



   /*******************************************************************************
    ** The first instant after the period that starts at `start`, which is when
    ** its count starts again at zero.
    *******************************************************************************/
   public static Instant periodEnd(String period, Instant start)
   {
      LocalDate day = LocalDate.ofInstant(start, ZoneOffset.UTC);
      LocalDate end = switch(String.valueOf(period))
      {
         case PERIOD_MONTH -> day.plusMonths(1);
         case PERIOD_WEEK -> day.plusWeeks(1);
         default -> day.plusDays(1);
      };
      return (end.atStartOfDay().toInstant(ZoneOffset.UTC));
   }



   /*******************************************************************************
    ** "daily", "weekly" or "monthly".
    *******************************************************************************/
   public static String periodWord(String period)
   {
      return (switch(String.valueOf(period))
      {
         case PERIOD_MONTH -> "monthly";
         case PERIOD_WEEK -> "weekly";
         default -> "daily";
      });
   }



   /*******************************************************************************
    ** A limit as a person reads it: US dollars with cents, or whole tokens.
    *******************************************************************************/
   public static String amount(AssistantBudget budget, BigDecimal value)
   {
      return ("COST_USD".equals(budget.getMetric()) ? "$" + String.format(Locale.ENGLISH, "%,.2f", value.setScale(2, RoundingMode.HALF_UP))
         : String.format(Locale.ENGLISH, "%,d", value.toBigInteger()) + " tokens");
   }



   /*******************************************************************************
    ** What a person is told when a budget refuses: which limit, how much it is,
    ** when its count starts again, and who can change it.
    *******************************************************************************/
   static String stoppedMessage(Snapshot snapshot)
   {
      AssistantBudget budget = snapshot.budget();
      Instant end = periodEnd(budget.getPeriod(), snapshot.periodStart());
      return ("The assistant has reached the " + periodWord(budget.getPeriod()) + " limit" + (snapshot.limit() == null ? "" : " of " + amount(budget, snapshot.limit()))
         + " of the budget '" + budget.getName() + "'. It starts again on " + RESET_DAY.format(LocalDate.ofInstant(end, ZoneOffset.UTC))
         + " at 00:00 UTC. An administrator can raise the limit or grant an override.");
   }



   /*******************************************************************************
    ** UTC period, usage, active overrides and effective state, without events.
    ** ROLE allowances are per permission holder, evaluated with their session.
    *******************************************************************************/
   public Snapshot snapshot(AssistantBudget budget, String userId) throws QException
   {
      userId = "USER".equals(budget.getScopeType()) ? budget.getScopeValue() : userId;
      Instant now = clock.instant();
      Instant from = periodStart(budget.getPeriod(), now);
      Instant until = periodEnd(budget.getPeriod(), from);
      String scopeKey = budget.getScopeType() + ":" + ("ROLE".equals(budget.getScopeType()) ? budget.getScopeValue() + ":" + userId : Objects.toString(budget.getScopeValue(), ""));
      boolean shared = List.of("INSTANCE", "PROVIDER", "MODEL").contains(budget.getScopeType());
      String dateField = shared ? "occurredAt" : "createDate";
      QQueryFilter filter = new QQueryFilter().withCriteria(dateField, QCriteriaOperator.GREATER_THAN_OR_EQUALS, from)
         .withCriteria(dateField, QCriteriaOperator.LESS_THAN, until);
      switch(budget.getScopeType())
      {
         case "USER" -> filter.withCriteria("userId", QCriteriaOperator.EQUALS, budget.getScopeValue());
         case "ROLE" -> filter.withCriteria("userId", QCriteriaOperator.EQUALS, userId);
         case "PROVIDER" -> filter.withCriteria("providerId", QCriteriaOperator.EQUALS, Integer.valueOf(budget.getScopeValue()));
         case "MODEL" ->
         {
            AssistantModel model = scopedModel(budget);
            filter.withCriteria("providerId", QCriteriaOperator.EQUALS, model == null ? -1 : model.getProviderId());
            filter.withCriteria("model", QCriteriaOperator.EQUALS, model == null ? "" : model.getModelId());
         }
         default ->
         {
            // Shared accounting contains no conversation or request data.
         }
      }
      ///////////////////////////////////////////////////////////////////////
      // one aggregate query, whatever the number of usage rows: this runs //
      // before every model call and every tool call                       //
      ///////////////////////////////////////////////////////////////////////
      AssistantStore.UsageTotals totals = store.sumUsage(shared ? AssistantBudgetUsage.TABLE_NAME : AssistantUsage.TABLE_NAME, filter);
      BigDecimal used = "COST_USD".equals(budget.getMetric()) ? BigDecimal.valueOf(totals.costMicros(), 6) : BigDecimal.valueOf(totals.tokens());
      BigDecimal limit = budget.getLimitValue();
      boolean unlimited = false;
      List<AssistantBudgetOverride> overrides = new ArrayList<>();
      for(AssistantBudgetOverride override : store.budgetOverrides(budget.getId()))
      {
         if(override.getExpiresAt() == null || !override.getExpiresAt().isAfter(now)
            || (override.getScopeValue() != null && !override.getScopeValue().isBlank() && !override.getScopeValue().equals(userId)))
         {
            continue;
         }
         overrides.add(override);
         if(override.getUnlimitedUntil() != null && override.getUnlimitedUntil().isAfter(now))
         {
            unlimited = true;
         }
         if(override.getExtraValue() != null)
         {
            limit = limit.add(override.getExtraValue());
         }
      }
      ///////////////////////////////////////////////////////////////////////
      // a row whose limit is not above zero limits nothing (isLimit); it  //
      // is only ever shown, never evaluated                               //
      ///////////////////////////////////////////////////////////////////////
      boolean noLimit = limit == null || limit.signum() <= 0;
      BigDecimal percent = unlimited || noLimit ? BigDecimal.ZERO : used.multiply(BigDecimal.valueOf(100)).divide(limit, 2, RoundingMode.DOWN);
      String state = unlimited ? "UNLIMITED" : noLimit ? "NO_LIMIT" : percent.compareTo(BigDecimal.valueOf(budget.getHardCeilingPercent())) >= 0 ? "STOPPED"
         : percent.compareTo(BigDecimal.valueOf(100)) >= 0 ? ("STOP".equals(budget.getAtLimitAction()) ? "STOPPED" : "DOWNGRADED")
         : percent.compareTo(BigDecimal.valueOf(budget.getWarnPercent())) >= 0 ? "WARNED" : "OK";
      return (new Snapshot(budget, scopeKey, from, used, unlimited ? null : limit, percent, state, overrides));
   }



   /*******************************************************************************
    ** The persisted unique key is also the warning/alert deduplication record.
    ** Resolution on period rollover or override recovery needs an active-alert
    ** lifecycle: these immutable events cannot re-raise a resolved state within
    ** the same period, and user-specific overrides must not resolve shared alerts.
    ** Track active keys and recurrence before calling QAlerts.resolve here.
    *******************************************************************************/
   private boolean transition(Snapshot snapshot, String state, String userId, String message) throws QException
   {
      if(!store.budgetEvent(new AssistantBudgetEvent().withBudgetId(snapshot.budget().getId()).withScopeKey(snapshot.scopeKey())
         .withPeriodStart(snapshot.periodStart()).withState(state).withUsedValue(snapshot.used()).withLimitValue(snapshot.limit())
         .withUserId(userId).withCreateDate(clock.instant())))
      {
         return (false);
      }
      String type = "assistant.budget." + switch(state)
      {
         case "WARNED" -> "warning";
         case "DOWNGRADED" -> "downgraded";
         default -> "stopped";
      };
      BudgetAlerts.raise(type, snapshot.budget().getId() + ":" + snapshot.scopeKey() + ":" + snapshot.periodStart(),
         "STOPPED".equals(state) ? AlertSeverity.ERROR : AlertSeverity.WARNING, "Assistant budget " + snapshot.budget().getName(), message);
      return (true);
   }



   /*******************************************************************************
    ** Null usage counters are zero.
    *******************************************************************************/
   private static long nz(Long value)
   {
      return (value == null ? 0 : value);
   }
}
