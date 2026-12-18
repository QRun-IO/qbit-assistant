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


import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.metadata.AssistantTableWrites.Operation;
import com.kingsrook.qbits.assistant.model.AssistantBudgetUsage;
import com.kingsrook.qbits.assistant.model.AssistantClientError;
import com.kingsrook.qbits.assistant.model.AssistantConversation;
import com.kingsrook.qbits.assistant.model.AssistantFeedback;
import com.kingsrook.qbits.assistant.model.AssistantMessage;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantPendingActionClaim;
import com.kingsrook.qbits.assistant.model.AssistantScheduledRun;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.model.AssistantTurn;
import com.kingsrook.qbits.assistant.model.AssistantTurnEvent;
import com.kingsrook.qbits.assistant.model.AssistantUsage;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** The tables the assistant writes as it works (what was said and done, and
 ** what it cost) are written by nobody else. Through the real table routes, a
 ** person - the administrator of the assistant and an ordinary user alike -
 ** cannot add a row, change one (not even with an update that changes
 ** nothing), or delete one; nothing is stored and nothing moves. The
 ** assistant's own work still writes them.
 *******************************************************************************/
class TablesWrittenByTheAssistantTest extends BaseAssistantTest
{
   private static final String ADMIN  = AssistantTestFixture.ADMIN;
   private static final String EDITOR = AssistantTestFixture.EDITOR;
   private static final String AUTHOR = AssistantTestFixture.AUTHOR;

   private String base;



   /*******************************************************************************
    **
    *******************************************************************************/
   @BeforeEach
   void serve()
   {
      base = UiApiTestServer.serve(qInstance, config);
      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));
   }



   /*******************************************************************************
    ** Every table the assistant writes, with a row of the administrator's own
    ** and a row of the ordinary user's own in it: each of them is refused an
    ** insert, an update, an update that changes nothing and a delete, for
    ** either row, and afterwards every row is exactly what it was.
    *******************************************************************************/
   @Test
   void aPersonWritesNoRowOfATableTheAssistantWrites() throws Exception
   {
      List<String> tables = systemWritten();
      assertThat(tables).as("the accounting the spending limits are counted from is among them")
         .contains(AssistantUsage.TABLE_NAME, AssistantBudgetUsage.TABLE_NAME, AssistantToolCall.TABLE_NAME, AssistantScheduledRun.TABLE_NAME);

      for(String tableName : tables)
      {
         QTableMetaData table       = qInstance.getTable(tableName);
         QRecord        ofTheAdmin  = TableRows.seed(table, ADMIN);
         QRecord        ofTheEditor = TableRows.seed(table, EDITOR);
         List<String>   before      = TableRows.snapshot(table);

         for(String person : List.of(ADMIN, EDITOR))
         {
            RecordScreen screen = new RecordScreen(base, person);
            for(QRecord row : List.of(ofTheAdmin, ofTheEditor))
            {
               Object              id      = row.getValue("id");
               String              what    = tableName + ", as " + person + ", row " + id;
               Map<String, String> changed = changedValues(table);

               refused(screen.save(tableName, id, changed, null), what + ": update", person, table, "changed");
               refused(screen.saveJson(tableName, id, "{}"), what + ": update that changes nothing", person, table, "changed");
               refused(screen.saveJson(tableName, id, "{\"modifyDate\":\"2031-01-01T00:00:00Z\"}"), what + ": update of the modify date", person, table, "changed");
               refused(screen.delete(tableName, id), what + ": delete", person, table, "deleted");
            }
            refused(screen.create(tableName, changedValues(table)), tableName + ", as " + person + ": insert", person, table, "added");
            refused(screen.createJson(tableName, "{}"), tableName + ", as " + person + ": empty insert", person, table, "added");
         }

         assertThat(TableRows.snapshot(table)).as(tableName + ": every row is what it was, and there is no new one").isEqualTo(before);
      }
   }



   /*******************************************************************************
    ** What the application tells a screen: a table the assistant writes has no
    ** capability to insert, update or delete, so a screen offers no button for
    ** it, and QQQ defines no bulk action for it.
    *******************************************************************************/
   @Test
   void aScreenIsOfferedNoWriteOfATableTheAssistantWrites() throws Exception
   {
      RecordScreen screen = new RecordScreen(base, ADMIN);
      for(String tableName : systemWritten())
      {
         UiApiResult metaData = screen.tableMetaData(tableName);
         assertThat(metaData.status()).as(tableName + ": " + metaData.body()).isEqualTo(200);
         assertThat(metaData.body()).as(tableName).contains("TABLE_QUERY").doesNotContain("TABLE_INSERT").doesNotContain("TABLE_UPDATE").doesNotContain("TABLE_DELETE");
         for(String bulk : List.of(".bulkInsert", ".bulkEdit", ".bulkEditWithFile", ".bulkDelete"))
         {
            assertThat(qInstance.getProcess(tableName + bulk)).as(tableName + bulk).isNull();
         }
      }

      UiApiResult settings = screen.tableMetaData("assistant_budget");
      assertThat(settings.body()).as("a settings table keeps its buttons").contains("TABLE_INSERT").contains("TABLE_UPDATE").contains("TABLE_DELETE");
   }



   /*******************************************************************************
    ** A conversation is started by the assistant, never added on a screen. Its
    ** owner still renames it and deletes it through the table routes, and what
    ** belongs to a deleted conversation goes with it.
    *******************************************************************************/
   @Test
   void aConversationIsRenamedAndDeletedByItsOwnerButNotAdded() throws Exception
   {
      provider.thenText("Four posts are published.");
      TurnRunner.Outcome outcome = runner.run(EDITOR, "How many posts are published?");
      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));

      /////////////////////////////////////////////////////////////////////////////////////
      // the owner key of a person, as a host sign-in sets it on the session of a screen //
      /////////////////////////////////////////////////////////////////////////////////////
      AssistantTestFixture.giveKey(EDITOR, config.getOwnerSecurityKeyType(), EDITOR);
      RecordScreen screen = new RecordScreen(base, EDITOR);

      UiApiResult added = screen.create(AssistantConversation.TABLE_NAME, Map.of("title", "Mine", "userId", EDITOR));
      assertThat(added.status()).as(added.body()).isEqualTo(403);
      assertThat(added.body()).contains("Rows of Conversations are written by the assistant; they cannot be added.");
      assertThat(store().query(AssistantConversation.TABLE_NAME, new QQueryFilter(), AssistantConversation.class)).hasSize(1);

      AssistantConversation asked   = store().query(AssistantConversation.TABLE_NAME, new QQueryFilter(), AssistantConversation.class).get(0);
      UiApiResult           refused = screen.saveJson(AssistantConversation.TABLE_NAME, outcome.conversationId(), "{\"title\":\"Published posts\",\"totalCostMicros\":0,\"unreadCount\":99}");
      assertThat(refused.status()).as("QQQ refuses a save of what the server decides: " + refused.body()).isEqualTo(400);
      assertThat(refused.body()).contains("Unread Count cannot be changed.");
      assertThat(store().query(AssistantConversation.TABLE_NAME, new QQueryFilter(), AssistantConversation.class).get(0).getTitle()).as("and writes nothing").isNotEqualTo("Published posts");
      UiApiResult           renamed = screen.saveJson(AssistantConversation.TABLE_NAME, outcome.conversationId(), "{\"title\":\"Published posts\"}");
      assertThat(renamed.status()).as(renamed.body()).isEqualTo(200);
      AssistantConversation conversation = store().query(AssistantConversation.TABLE_NAME, new QQueryFilter(), AssistantConversation.class).get(0);
      assertThat(conversation.getTitle()).isEqualTo("Published posts");
      assertThat(conversation.getTotalCostMicros()).as("what it cost is not something a save sets").isEqualTo(asked.getTotalCostMicros());
      assertThat(conversation.getUnreadCount()).isEqualTo(asked.getUnreadCount());

      UiApiResult givenAway = screen.saveJson(AssistantConversation.TABLE_NAME, outcome.conversationId(), "{\"title\":\"Somebody's\",\"userId\":\"somebody-else\"}");
      assertThat(givenAway.status()).as("nor its owner: " + givenAway.body()).isGreaterThanOrEqualTo(400);
      assertThat(store().query(AssistantConversation.TABLE_NAME, new QQueryFilter(), AssistantConversation.class).get(0).getUserId()).isEqualTo(EDITOR);

      assertThat(store().query(AssistantMessage.TABLE_NAME, new QQueryFilter(), AssistantMessage.class)).isNotEmpty();
      UiApiResult deleted = screen.delete(AssistantConversation.TABLE_NAME, outcome.conversationId());
      assertThat(deleted.status()).as(deleted.body()).isEqualTo(200);
      assertThat(store().query(AssistantConversation.TABLE_NAME, new QQueryFilter(), AssistantConversation.class)).isEmpty();
      assertThat(store().query(AssistantMessage.TABLE_NAME, new QQueryFilter(), AssistantMessage.class)).as("its messages went with it").isEmpty();
      assertThat(store().query(AssistantTurn.TABLE_NAME, new QQueryFilter(), AssistantTurn.class)).isEmpty();
   }



   /*******************************************************************************
    ** The assistant's own work still writes its tables: an answer with a tool
    ** call and a change that is proposed and confirmed, a rating and a client
    ** error sent to the assistant's own API. (Scheduled runs and budget events
    ** are written in ScheduledTasksTest and BudgetServiceTest.)
    *******************************************************************************/
   @Test
   void theAssistantsOwnWorkStillWritesItsTables() throws Exception
   {
      provider.thenToolUse("update_record", input("table", "page", "id", "12", "values", Map.of("title", "About us"))).thenText("Please confirm.");
      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Rename page 12 to About us");
      Integer            pending = outcome.toolCalls().get(0).getPendingActionId();
      assertThat(pending).as("the change was proposed").isNotNull();

      AssistantApi        api       = new AssistantApi(config.getRuntime(), AssistantTestFixture.ownerSession(AUTHOR, config));
      Map<String, Object> confirmed = api.confirmAction(pending);
      assertThat(confirmed.get("status")).isEqualTo(AssistantPendingAction.STATUS_EXECUTED);

      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));
      AssistantMessage answer = store().query(AssistantMessage.TABLE_NAME, new QQueryFilter().withCriteria("role", QCriteriaOperator.EQUALS, "ASSISTANT"), AssistantMessage.class).get(0);
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AUTHOR, config));
      api.feedback(answer.getId(), Map.of("rating", 1));
      assertThat(api.reportClientError(Map.of("scope", "panel", "message", "It did not draw."))).containsEntry("accepted", true);

      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));
      Map<String, Integer> rows = new LinkedHashMap<>();
      for(String tableName : List.of(AssistantConversation.TABLE_NAME, AssistantMessage.TABLE_NAME, AssistantTurn.TABLE_NAME, AssistantTurnEvent.TABLE_NAME,
         AssistantToolCall.TABLE_NAME, AssistantPendingAction.TABLE_NAME, AssistantPendingActionClaim.TABLE_NAME, AssistantUsage.TABLE_NAME, AssistantBudgetUsage.TABLE_NAME,
         AssistantFeedback.TABLE_NAME, AssistantClientError.TABLE_NAME))
      {
         rows.put(tableName, TableRows.all(qInstance.getTable(tableName)).size());
      }
      assertThat(rows).allSatisfy((tableName, count) -> assertThat(count).as("rows written to " + tableName).isPositive());
      assertThat(rows.get(AssistantBudgetUsage.TABLE_NAME)).as("one accounting row for every model call").isEqualTo(rows.get(AssistantUsage.TABLE_NAME));
   }



   /*******************************************************************************
    ** The tables a person writes nothing of.
    *******************************************************************************/
   private List<String> systemWritten()
   {
      List<String> tables = new ArrayList<>();
      for(QTableMetaData table : qInstance.getTables().values())
      {
         Set<Operation> byAPerson = AssistantTableWrites.byAPerson(table.getName());
         if(byAPerson != null && byAPerson.isEmpty())
         {
            tables.add(table.getName());
         }
      }
      assertThat(tables).hasSizeGreaterThanOrEqualTo(14);
      return (tables);
   }



   /*******************************************************************************
    ** A value for every text field of a table (other than its key and owner):
    ** what a request that tried to change a row would carry.
    *******************************************************************************/
   private static Map<String, String> changedValues(QTableMetaData table)
   {
      Map<String, String> values = new LinkedHashMap<>();
      for(QFieldMetaData field : table.getFields().values())
      {
         if(!field.getName().equals("id") && !field.getName().equals("userId") && (field.getType() == QFieldType.STRING || field.getType() == QFieldType.TEXT))
         {
            values.put(field.getName(), "changed");
         }
         else if(field.getType() == QFieldType.INTEGER && !field.getName().equals("id"))
         {
            values.put(field.getName(), "0");
         }
         else if(field.getType() == QFieldType.LONG)
         {
            values.put(field.getName(), "0");
         }
      }
      assertThat(values).as("something to change in " + table.getName()).isNotEmpty();
      return (values);
   }



   /*******************************************************************************
    ** A request was refused with 403. The administrator, who may do everything
    ** a person may do to the assistant, is told why.
    *******************************************************************************/
   private static void refused(UiApiResult result, String what, String person, QTableMetaData table, String done)
   {
      assertThat(result.status()).as(what + ": " + result.body()).isEqualTo(403);
      if(person.equals(ADMIN))
      {
         assertThat(result.body()).as(what).contains("Rows of " + table.getLabel() + " are written by the assistant; they cannot be " + done + ".");
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantStore store()
   {
      return (config.getRuntime().getStore());
   }
}
