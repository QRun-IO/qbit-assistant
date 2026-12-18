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


import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.model.AssistantTurn;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.provider.fake.ScriptedModelProvider;
import com.kingsrook.qbits.assistant.spi.ModelEventListener;
import com.kingsrook.qbits.assistant.spi.ModelPart;
import com.kingsrook.qbits.assistant.spi.ModelRequest;
import com.kingsrook.qbits.assistant.spi.ModelResponse;
import com.kingsrook.qbits.assistant.spi.StreamHandle;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.logging.QCollectingLogger;
import com.kingsrook.qqq.backend.core.logging.QLogger;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.data.QRecordEntity;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** A turn must always end for the user, even when the database stops answering
 ** (a connection pool with every connection checked out blocks forever). These
 ** tests model that with a store whose calls park until the test releases
 ** them, and prove the user still gets an error and message.end.
 *******************************************************************************/
class StalledDatabaseTurnsTest extends BaseAssistantTest
{
   private final CountDownLatch dbGate         = new CountDownLatch(1);
   private final AtomicBoolean  stallHeartbeat = new AtomicBoolean();
   private final AtomicBoolean  stallAllCalls  = new AtomicBoolean();

   private QSession session;
   private AssistantApi api;
   private AssistantStore store;



   /*******************************************************************************
    ** Short lease, deadline and grace settings keep the tests bounded.
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.withTurnHeartbeatSeconds(1).withTurnLeaseSeconds(3).withTurnForceFinalizeGraceSeconds(1)
         .withMaxTurnSeconds(2).withKillSwitchPollMillis(50);
   }



   /*******************************************************************************
    ** Install the store whose calls can stall.
    *******************************************************************************/
   @BeforeEach
   void stallingBackend()
   {
      config.getRuntime().close();
      config.setRuntime(new AssistantRuntime(qInstance, config, Clock.systemUTC(), new StallingStore(config)));
      session = AssistantTestFixture.ownerSession(EDITOR, config);
      QContext.init(qInstance, session);
      api = new AssistantApi(config.getRuntime(), session);
      store = config.getRuntime().getStore();
   }



   /*******************************************************************************
    ** Never leave a parked thread behind.
    *******************************************************************************/
   @AfterEach
   void releaseDatabase()
   {
      dbGate.countDown();
   }



   /*******************************************************************************
    ** The incident's shape, part one: the heartbeat's database write never
    ** returns while a model call is wedged. The deadline must still fire and
    ** the turn must end as a TIMEOUT error, with the row written.
    *******************************************************************************/
   @Test
   void blockedHeartbeatDoesNotStopTheDeadline() throws Exception
   {
      stallHeartbeat.set(true);
      config.withModelProvider(new WedgedProvider());
      var logger = QLogger.activateCollectingLoggerForClass(TurnEngine.class);
      try
      {
         RunningTurn run = api.startTurn(conversation(), Map.of("text", "how many scanners are connected?"));
         await(() -> run.getLog().isClosed(), 8);

         List<TurnEvent> events = run.getLog().after(0, 1);
         assertThat(events).filteredOn(TurnEvent::isTerminal).hasSize(1);
         assertThat(events).filteredOn(event -> TurnEvent.ERROR.equals(event.getType())).singleElement()
            .satisfies(event -> assertThat(event.getData()).containsEntry("code", "TIMEOUT"));
         await(() -> config.getRuntime().getRunningTurn(run.getTurnId()) == null, 8);
         AssistantTurn row = store.getTurn(EDITOR, run.getTurnId());
         assertThat(row.getStatus()).isEqualTo("ERROR");
         assertThat(row.getErrorCode()).isEqualTo("TIMEOUT");
         assertThat(messages(logger)).anySatisfy(message -> assertThat(message).contains("Assistant watchdog is finalizing the turn"));
      }
      finally
      {
         QLogger.deactivateCollectingLoggerForClass(TurnEngine.class);
      }
   }



   /*******************************************************************************
    ** The incident's shape, part two: tools ran ("Described Mobile Devices"),
    ** then the database stopped answering for everything, so the second model
    ** call, the usage write and the terminal writes all hang. The stream must
    ** still end with an error and message.end instead of "Thinking" forever.
    *******************************************************************************/
   @Test
   void databaseStallAfterToolsStillEndsTheStream() throws Exception
   {
      stallHeartbeat.set(true);
      provider.thenToolUse("count_records", input("table", "blog_post", "filter", filter("AND")))
         .thenRespond(request ->
         {
            stallAllCalls.set(true);
            return (new ModelResponse().withParts(List.of(ModelPart.text("There are 3 scanners."))).withStopReason(ModelResponse.STOP_END_TURN));
         });
      var logger = QLogger.activateCollectingLoggerForClass(TurnEngine.class);
      try
      {
         RunningTurn run = api.startTurn(conversation(), Map.of("text", "how many scanners are connected?"));
         await(() -> run.getLog().isClosed(), 10);

         List<TurnEvent> events = run.getLog().after(0, 1);
         assertThat(events).extracting(TurnEvent::getType).contains(TurnEvent.TOOL_START, TurnEvent.TOOL_RESULT);
         assertThat(events).filteredOn(TurnEvent::isTerminal).hasSize(1);
         assertThat(events.getLast().isTerminal()).isTrue();
         assertThat(events).filteredOn(event -> TurnEvent.ERROR.equals(event.getType())).isNotEmpty();
         assertThat(messages(logger)).anySatisfy(message -> assertThat(message).contains("Assistant tool call finished"));
         assertThat(messages(logger)).anySatisfy(message -> assertThat(message).contains("Assistant model call started"));
      }
      finally
      {
         QLogger.deactivateCollectingLoggerForClass(TurnEngine.class);
      }
   }



   /*******************************************************************************
    ** A healthy turn logs every phase transition at INFO and is unchanged.
    *******************************************************************************/
   @Test
   void healthyTurnLogsEveryPhase() throws Exception
   {
      provider.thenToolUse("count_records", input("table", "blog_post", "filter", filter("AND"))).thenText("Three.");
      var logger = QLogger.activateCollectingLoggerForClass(TurnEngine.class);
      try
      {
         RunningTurn run = api.startTurn(conversation(), Map.of("text", "how many posts?"));
         await(() -> run.getLog().isClosed(), 8);
         await(() -> config.getRuntime().getRunningTurn(run.getTurnId()) == null, 8);

         assertThat(store.getTurn(EDITOR, run.getTurnId()).getStatus()).isEqualTo("COMPLETE");
         List<String> messages = messages(logger);
         assertThat(messages).anySatisfy(message -> assertThat(message).contains("Assistant turn started"));
         assertThat(messages.stream().filter(message -> message.contains("Assistant model call started")).count()).isEqualTo(2);
         assertThat(messages.stream().filter(message -> message.contains("Assistant model call finished")).count()).isEqualTo(2);
         assertThat(messages).anySatisfy(message -> assertThat(message).contains("Assistant tool call started"));
         assertThat(messages).anySatisfy(message -> assertThat(message).contains("Assistant tool call finished"));
         assertThat(messages).anySatisfy(message -> assertThat(message).contains("Assistant turn finished"));
         assertThat(messages).noneSatisfy(message -> assertThat(message).contains("watchdog is finalizing"));
      }
      finally
      {
         QLogger.deactivateCollectingLoggerForClass(TurnEngine.class);
      }
   }



   /*******************************************************************************
    ** The messages the collecting logger saw.
    *******************************************************************************/
   private static List<String> messages(QCollectingLogger logger)
   {
      return (logger.getCollectedMessages().stream().map(entry -> entry.getMessage()).toList());
   }



   /*******************************************************************************
    ** Create a user-owned conversation.
    *******************************************************************************/
   private Integer conversation() throws Exception
   {
      return ((Integer) api.createConversation(Map.of()).get("id"));
   }



   /*******************************************************************************
    ** Poll with a hard bound.
    *******************************************************************************/
   private static void await(BooleanSupplier condition, int seconds) throws InterruptedException
   {
      long until = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
      while(!condition.getAsBoolean() && System.nanoTime() < until)
      {
         Thread.sleep(10);
      }
      assertThat(condition.getAsBoolean()).as("condition reached within " + seconds + " seconds").isTrue();
   }



   /*******************************************************************************
    ** Park like a pool checkout that never returns: interruption does not help.
    *******************************************************************************/
   private static void awaitUninterruptibly(CountDownLatch latch)
   {
      boolean interrupted = false;
      while(latch.getCount() != 0)
      {
         try
         {
            latch.await(50, TimeUnit.MILLISECONDS);
         }
         catch(InterruptedException e)
         {
            interrupted = true;
         }
      }
      if(interrupted)
      {
         Thread.currentThread().interrupt();
      }
   }



   /*******************************************************************************
    ** A provider that ignores both its timeout and cancellation until the test ends.
    *******************************************************************************/
   private class WedgedProvider extends ScriptedModelProvider
   {
      /*******************************************************************************
       ** Start a stream that never completes.
       *******************************************************************************/
      @Override
      public StreamHandle stream(ModelRequest request, ModelEventListener listener)
      {
         return (new StreamHandle()
         {
            private volatile boolean cancelled;



            @Override
            public void cancel()
            {
               cancelled = true;
            }



            @Override
            public boolean isCancelled()
            {
               return (cancelled);
            }



            @Override
            public ModelResponse await(Duration timeout)
            {
               awaitUninterruptibly(dbGate);
               return (new ModelResponse().withParts(List.of(ModelPart.text("late"))).withStopReason(ModelResponse.STOP_CANCELLED));
            }
         });
      }
   }



   /*******************************************************************************
    ** The real store, except that chosen calls park until the test ends.
    *******************************************************************************/
   private class StallingStore extends AssistantStore
   {
      /*******************************************************************************
       ** Keep the configured persistence behavior.
       *******************************************************************************/
      StallingStore(AssistantQBitConfig config)
      {
         super(config);
      }



      /*******************************************************************************
       ** Heartbeat renewals (and everything, once the whole database is stalled).
       *******************************************************************************/
      @Override
      public void updateFields(String table, QRecord record) throws QException
      {
         stallIf(stallAllCalls.get() || (stallHeartbeat.get() && AssistantTurn.TABLE_NAME.equals(table) && record.getValue("heartbeatAt") != null));
         super.updateFields(table, record);
      }



      /*******************************************************************************
       ** Reads stall too once the whole database is stalled.
       *******************************************************************************/
      @Override
      public AssistantTurn getTurn(String userId, Integer id) throws QException
      {
         stallIf(stallAllCalls.get());
         return (super.getTurn(userId, id));
      }



      /*******************************************************************************
       ** The terminal row write.
       *******************************************************************************/
      @Override
      public boolean updateRunningTurn(String userId, QRecord changes) throws QException
      {
         stallIf(stallAllCalls.get());
         return (super.updateRunningTurn(userId, changes));
      }



      /*******************************************************************************
       ** Inserts (usage rows, tool-call audit rows, events) stall too.
       *******************************************************************************/
      @Override
      public <T extends QRecordEntity> T insert(T entity) throws QException
      {
         stallIf(stallAllCalls.get());
         return (super.insert(entity));
      }



      /*******************************************************************************
       ** Park when asked to.
       *******************************************************************************/
      private void stallIf(boolean stall)
      {
         if(stall)
         {
            awaitUninterruptibly(dbGate);
         }
      }
   }
}
