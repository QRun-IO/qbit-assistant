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


import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import com.kingsrook.qbits.assistant.api.AssistantConversationCustomizer;
import com.kingsrook.qbits.assistant.metadata.AssistantTableWrites.Operation;
import com.kingsrook.qbits.assistant.model.AssistantBudget;
import com.kingsrook.qbits.assistant.model.AssistantConversation;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qqq.backend.core.actions.customizers.QCodeLoader;
import com.kingsrook.qqq.backend.core.actions.customizers.TableCustomizerInterface;
import com.kingsrook.qqq.backend.core.actions.customizers.TableCustomizers;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.exceptions.QPermissionDeniedException;
import com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource;
import com.kingsrook.qqq.backend.core.model.actions.tables.delete.DeleteInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QueryInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.replace.ReplaceInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.ConditionalUpdateInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.backend.core.model.metadata.fields.DynamicDefaultValueBehavior;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.tables.Capability;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** Every table of the assistant has a decision about who writes it, and the
 ** table as it is built follows the decision. A table that is added without a
 ** decision fails here, and cannot be built at all.
 *******************************************************************************/
class AssistantTableWritesTest extends BaseAssistantTest
{
   private static final Set<Class<?>> CHECKERS = Set.of(AssistantAdminPermissionChecker.class, AssistantAccessPermissionChecker.class, AssistantWrittenByTheAssistantPermissionChecker.class);



   /*******************************************************************************
    ** Every table has a decision; a table without one is not built.
    *******************************************************************************/
   @Test
   void everyTableHasADecisionAndIsBuiltToIt() throws Exception
   {
      List<QTableMetaData> tables = assistantTables();
      assertThat(tables).hasSizeGreaterThanOrEqualTo(27);

      for(QTableMetaData table : tables)
      {
         Set<Operation> byAPerson = AssistantTableWrites.byAPerson(table.getName());
         assertThat(byAPerson).as(table.getName() + " has a decision in AssistantTableWrites").isNotNull();

         assertThat(table.isCapabilityEnabled(qInstance.getBackend(table.getBackendName()), Capability.TABLE_INSERT)).as(table.getName() + " insert").isEqualTo(byAPerson.contains(Operation.INSERT));
         assertThat(table.isCapabilityEnabled(qInstance.getBackend(table.getBackendName()), Capability.TABLE_UPDATE)).as(table.getName() + " update").isEqualTo(byAPerson.contains(Operation.UPDATE));
         assertThat(table.isCapabilityEnabled(qInstance.getBackend(table.getBackendName()), Capability.TABLE_DELETE)).as(table.getName() + " delete").isEqualTo(byAPerson.contains(Operation.DELETE));

         QCodeReference checker = table.getPermissionRules().getCustomPermissionChecker();
         assertThat(checker).as(table.getName() + " has a permission checker that refuses what a person may not write").isNotNull();
         assertThat(CHECKERS).as(table.getName()).anySatisfy(type -> assertThat(type.getName()).isEqualTo(checker.getName()));
      }

      assertThatThrownBy(() -> AssistantTableWrites.apply(new QTableMetaData().withName("assistant_added_tomorrow")))
         .isInstanceOf(QException.class).hasMessageContaining("assistant_added_tomorrow has no decision");
      assertThat(AssistantTableWrites.byAPerson("page")).as("not a table of the assistant").isNull();
      assertThat(AssistantTableWrites.isEditedByAPerson("page")).isFalse();
      assertThat(AssistantTableWrites.isEditedByAPerson(AssistantBudget.TABLE_NAME)).isTrue();
      assertThat(AssistantTableWrites.isEditedByAPerson(AssistantToolCall.TABLE_NAME)).isFalse();
   }



   /*******************************************************************************
    ** The checkers refuse every kind of write a table route can ask for, and
    ** nothing else: a read, a table that is not the assistant's and the
    ** assistant's own write are not refused.
    *******************************************************************************/
   @Test
   void theCheckersRefuseEveryKindOfWriteAndNothingElse() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.ADMIN, config));
      QTableMetaData toolCalls     = qInstance.getTable(AssistantToolCall.TABLE_NAME);
      QTableMetaData conversations = qInstance.getTable(AssistantConversation.TABLE_NAME);
      QTableMetaData budgets       = qInstance.getTable(AssistantBudget.TABLE_NAME);

      for(var input : List.of(new InsertInput(toolCalls.getName()), new UpdateInput(toolCalls.getName()), new DeleteInput(toolCalls.getName()),
         new ReplaceInput(), new ConditionalUpdateInput(toolCalls.getName())))
      {
         assertThatThrownBy(() -> new AssistantAdminPermissionChecker().checkPermissionsThrowing(input, toolCalls)).as(input.getClass().getSimpleName())
            .isInstanceOf(QPermissionDeniedException.class).hasMessageContaining("Rows of Tool Calls are written by the assistant; they cannot be");
         assertThatThrownBy(() -> new AssistantWrittenByTheAssistantPermissionChecker().checkPermissionsThrowing(input, toolCalls)).isInstanceOf(QPermissionDeniedException.class);
      }
      new AssistantAdminPermissionChecker().checkPermissionsThrowing(new QueryInput(toolCalls.getName()), toolCalls);
      new AssistantAdminPermissionChecker().checkPermissionsThrowing(null, toolCalls);

      new AssistantAccessPermissionChecker().checkPermissionsThrowing(new UpdateInput(conversations.getName()), conversations);
      new AssistantAccessPermissionChecker().checkPermissionsThrowing(new DeleteInput(conversations.getName()), conversations);
      assertThatThrownBy(() -> new AssistantAccessPermissionChecker().checkPermissionsThrowing(new InsertInput(conversations.getName()), conversations))
         .hasMessage("Rows of Conversations are written by the assistant; they cannot be added.");
      assertThatThrownBy(() -> new AssistantAccessPermissionChecker().checkPermissionsThrowing(new ReplaceInput(), conversations))
         .hasMessageContaining("cannot be added");

      for(var input : List.of(new InsertInput(budgets.getName()), new UpdateInput(budgets.getName()), new DeleteInput(budgets.getName()), new ReplaceInput()))
      {
         new AssistantAdminPermissionChecker().checkPermissionsThrowing(input, budgets);
      }

      QTableMetaData pages = qInstance.getTable("page");
      new AssistantWrittenByTheAssistantPermissionChecker().checkPermissionsThrowing(new DeleteInput("page"), pages);
      new AssistantWrittenByTheAssistantPermissionChecker().checkPermissionsThrowing(new DeleteInput(toolCalls.getName()), qInstance.getProcesses().values().iterator().next());
   }



   /*******************************************************************************
    ** Every table a person edits has a customizer before an insert and before
    ** an update that takes the fields the server decides out of a person's
    ** save: sent with a value for every field that is not editable, the record
    ** it is handed keeps none of them but its key. The assistant's own save
    ** keeps them.
    *******************************************************************************/
   @Test
   void aPersonsSaveOfASettingsTableKeepsNoFieldTheServerDecides() throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.ADMIN, config));
      Integer tablesChecked = 0;
      for(QTableMetaData table : assistantTables())
      {
         Set<Operation> byAPerson = AssistantTableWrites.byAPerson(table.getName());
         if(!byAPerson.contains(Operation.UPDATE))
         {
            continue;
         }
         tablesChecked++;
         Optional<TableCustomizerInterface> beforeUpdate = QCodeLoader.getTableCustomizer(table, TableCustomizers.PRE_UPDATE_RECORD.getRole());
         assertThat(beforeUpdate).as(table.getName() + " has a customizer before an update").isPresent();
         if(byAPerson.contains(Operation.INSERT))
         {
            assertThat(QCodeLoader.getTableCustomizer(table, TableCustomizers.PRE_INSERT_RECORD.getRole())).as(table.getName() + " has a customizer before an insert").isPresent();
         }

         Set<String> theServers = new TreeSet<>();
         for(QFieldMetaData field : table.getFields().values())
         {
            if(!field.getIsEditable() && !field.getName().equals(table.getPrimaryKeyField())
               && field.getBehaviorOnlyIfSet(DynamicDefaultValueBehavior.class) != DynamicDefaultValueBehavior.MODIFY_DATE)
            {
               theServers.add(field.getName());
            }
         }
         assertThat(theServers).as(table.getName() + " has fields the server decides").contains("createDate");
         if(table.getName().equals(AssistantConversation.TABLE_NAME))
         {
            ///////////////////////////////////////////////////////////////////////////////
            // its own customizer says what its owner changes on a screen, by name //
            ///////////////////////////////////////////////////////////////////////////////
            theServers.removeAll(AssistantConversationCustomizer.USER_EDITABLE_FIELDS);
         }

         for(QInputSource source : QInputSource.values())
         {
            QRecord stored = new QRecord().withValue("id", 41);
            QRecord saved  = new QRecord().withValue("id", "41");
            for(QFieldMetaData field : table.getFields().values())
            {
               if(!field.getName().equals("id"))
               {
                  stored.setValue(field.getName(), TableRows.value(field, 1));
               }
            }
            for(String fieldName : theServers)
            {
               saved.setValue(fieldName, (Serializable) TableRows.value(table.getField(fieldName), 2));
            }
            UpdateInput input = new UpdateInput(table.getName()).withInputSource(source);
            input.setRecords(new ArrayList<>(List.of(saved)));
            try
            {
               beforeUpdate.get().preUpdate(input, input.getRecords(), false, Optional.of(List.of(stored)));
            }
            catch(QException e)
            {
               ///////////////////////////////////////////////////////////////////////////////////
               // a rule of the table may refuse the made-up row; what was taken out stays out //
               ///////////////////////////////////////////////////////////////////////////////////
               assertThat(e).hasMessageNotContaining("NullPointer");
            }

            if(source == QInputSource.USER)
            {
               assertThat(saved.getValues().keySet()).as(table.getName() + ": a person's save keeps no field the server decides").doesNotContainAnyElementsOf(theServers).contains("id");
            }
            else if(!table.getName().equals(AssistantConversation.TABLE_NAME))
            {
               assertThat(saved.getValues().keySet()).as(table.getName() + ": the assistant's own save sets them").contains("createDate");
            }
         }
      }
      assertThat(tablesChecked).as("the settings tables and the conversation table").isGreaterThanOrEqualTo(13);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private List<QTableMetaData> assistantTables()
   {
      return (qInstance.getTables().values().stream().filter(table -> table.getName().startsWith("assistant_")).toList());
   }
}
