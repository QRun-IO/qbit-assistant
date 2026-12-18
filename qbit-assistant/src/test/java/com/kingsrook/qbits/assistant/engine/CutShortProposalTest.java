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


import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.SignedInPerson;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantPendingActionClaim;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCheck;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.tools.registry.ToolKind;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** A call the turn engine cut short leaves no proposal anybody could confirm:
 ** the model is told it took too long and the person is shown no card, so a
 ** pending action the call stored while it was being stopped is withdrawn,
 ** and one it would store later is never stored.
 *******************************************************************************/
class CutShortProposalTest extends BaseAssistantTest
{
   private static final String PROPOSES_THEN_LINGERS = "proposes_then_lingers";
   private static final String PROPOSES_TOO_LATE     = "proposes_too_late";

   private static final AtomicReference<String> LATE_ANSWER = new AtomicReference<>();
   private static volatile CountDownLatch       lateDone    = new CountDownLatch(1);



   /*******************************************************************************
    ** A one-second tool limit and the family of this test.
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.withToolCallTimeoutSeconds(1);
      config.withToolFamily(new SlowFamily());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @BeforeEach
   void forget()
   {
      LATE_ANSWER.set(null);
      lateDone = new CountDownLatch(1);
   }



   /*******************************************************************************
    ** The call stores its proposal and is still at work when its time is up:
    ** it finishes inside the moment the engine gives a stopped call. The
    ** proposal is there, but nobody saw a card for it, so it is withdrawn: it
    ** is not pending, it is claimed, and a confirmation is refused. (Before,
    ** it stayed PENDING and could be confirmed.)
    *******************************************************************************/
   @Test
   void aProposalOfACallThatRanOutOfTimeIsWithdrawn() throws Exception
   {
      provider.thenToolUse(PROPOSES_THEN_LINGERS, Map.of()).thenText("That took too long.");
      TurnRunner.Outcome outcome = runner.run(EDITOR, "propose it slowly");
      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      assertThat(outcome.events(TurnEvent.TOOL_RESULT)).singleElement().satisfies(result -> assertThat(result).containsEntry("outcome", "ERROR").containsEntry("summary", "Timed out"));

      List<AssistantPendingAction> actions = actions();
      assertThat(actions).as("the call did store its proposal").hasSize(1);
      AssistantPendingAction action = actions.get(0);
      assertThat(action.getStatus()).as("withdrawn, not waiting for anybody").isEqualTo(AssistantPendingAction.STATUS_EXPIRED);
      assertThat(claims()).as("and claimed, so no request can decide it").singleElement().satisfies(claim -> assertThat(claim.getPendingActionId()).isEqualTo(action.getId()));
      assertThat(outcome.toolCalls()).singleElement().satisfies(row -> assertThat(row.getPendingActionId()).as("the row still says what the call left behind").isEqualTo(action.getId()));

      SignedInPerson editor = SignedInPerson.ofSession(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      assertThatThrownBy(() -> runtime().getToolCalls().confirm(editor, action.getId()))
         .isInstanceOfSatisfying(ToolCallService.ConfirmationRefused.class, refused -> assertThat(refused.getReason()).isEqualTo(ToolCallService.ConfirmationRefused.Reason.NOT_PENDING));
   }



   /*******************************************************************************
    ** The call does not stop when it is cut short and proposes only after the
    ** engine has moved on: the service refuses to store the proposal, so there
    ** is no pending action at all.
    *******************************************************************************/
   @Test
   void aCallThatWasCutShortCanNoLongerPropose() throws Exception
   {
      provider.thenToolUse(PROPOSES_TOO_LATE, Map.of()).thenText("That took too long.");
      TurnRunner.Outcome outcome = runner.run(EDITOR, "propose it far too late");
      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      assertThat(outcome.events(TurnEvent.TOOL_RESULT)).singleElement().satisfies(result -> assertThat(result).containsEntry("outcome", "ERROR").containsEntry("summary", "Timed out"));

      assertThat(lateDone.await(30, TimeUnit.SECONDS)).as("the call did go on to propose").isTrue();
      assertThat(LATE_ANSWER.get()).as("and was refused").startsWith("refused:");
      assertThat(actions()).as("nothing was stored").isEmpty();
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantRuntime runtime()
   {
      return (config.getRuntime());
   }



   /*******************************************************************************
    ** Every pending action of the editor's.
    *******************************************************************************/
   private List<AssistantPendingAction> actions() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      try
      {
         return (runtime().getStore().query(AssistantPendingAction.TABLE_NAME, new QQueryFilter(), AssistantPendingAction.class));
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** Every claim of the editor's.
    *******************************************************************************/
   private List<AssistantPendingActionClaim> claims() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      try
      {
         return (runtime().getStore().query(AssistantPendingActionClaim.TABLE_NAME, new QQueryFilter(), AssistantPendingActionClaim.class));
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** Wait without giving way to an interrupt, as a call that does not stop.
    *******************************************************************************/
   private static void linger(long millis)
   {
      long until = System.currentTimeMillis() + millis;
      while(System.currentTimeMillis() < until)
      {
         try
         {
            Thread.sleep(Math.max(1, until - System.currentTimeMillis()));
         }
         catch(InterruptedException e)
         {
            /////////////////////////////////
            // this call does not stop    //
            /////////////////////////////////
         }
      }
   }



   /*******************************************************************************
    ** Two tools that propose a change and take longer than the limit.
    *******************************************************************************/
   private static final class SlowFamily implements ToolFamily
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<AssistantTool> tools(AssistantRuntime runtime)
      {
         return (List.of(new SlowTool(PROPOSES_THEN_LINGERS), new SlowTool(PROPOSES_TOO_LATE)));
      }
   }



   /*******************************************************************************
    ** One of them.
    *******************************************************************************/
   private static final class SlowTool implements AssistantTool
   {
      private final String name;



      /*******************************************************************************
       **
       *******************************************************************************/
      private SlowTool(String name)
      {
         this.name = name;
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String name()
      {
         return (name);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ToolKind kind()
      {
         return (ToolKind.PROPOSE);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<ToolCheck> checks()
      {
         return (List.of(ToolCheck.TOOL_SWITCH, ToolCheck.CONFIRMATION));
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ModelToolDefinition definition(ToolOffer offer)
      {
         return (offer.allows(name) ? new ModelToolDefinition().withName(name).withDescription("For tests.").withStrict(false).withInputSchema(Map.of("type", "object")) : null);
      }



      /*******************************************************************************
       ** One proposes and then lingers past the limit (0.6 s into the engine's
       ** moment for a stopped call); the other lingers past the limit and that
       ** moment (2.6 s) and only then proposes.
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         UiApiToolbox.ProposedWrite write = new UiApiToolbox.ProposedWrite(request.toolCallId(), name, "POST /nowhere", "blog_post", null, Map.of("title", "x"), "A change nobody was shown");
         AiToolResult               result = new AiToolResult().withToolCallId(request.toolCallId()).withToolName(name).withOutcome(AiToolOutcome.OK).withSummary("Proposed").withModelContent("Proposed.");
         if(PROPOSES_THEN_LINGERS.equals(name))
         {
            try
            {
               Integer actionId = request.context().pendingActions().propose(write);
               linger(1600);
               return (ToolCallOutcome.of(UiApiToolbox.Outcome.of(result, "POST /nowhere", null, actionId)));
            }
            catch(QException e)
            {
               throw (new IllegalStateException(e));
            }
         }

         linger(2600);
         try
         {
            Integer actionId = request.context().pendingActions().propose(write);
            LATE_ANSWER.set("stored:" + actionId);
            return (ToolCallOutcome.of(UiApiToolbox.Outcome.of(result, "POST /nowhere", null, actionId)));
         }
         catch(QException e)
         {
            LATE_ANSWER.set("refused:" + e.getMessage());
            return (ToolCallOutcome.of(result.withOutcome(AiToolOutcome.ERROR).withSummary("Not proposed").withModelContent("Not proposed.")));
         }
         finally
         {
            lateDone.countDown();
         }
      }
   }
}
