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


import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import com.kingsrook.qbits.assistant.model.AssistantBudget;
import com.kingsrook.qbits.assistant.model.AssistantBudgetEvent;
import com.kingsrook.qbits.assistant.model.AssistantBudgetOverride;
import com.kingsrook.qbits.assistant.model.AssistantBudgetUsage;
import com.kingsrook.qbits.assistant.model.AssistantClientError;
import com.kingsrook.qbits.assistant.model.AssistantConversation;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantDataAudit;
import com.kingsrook.qbits.assistant.model.AssistantFeedback;
import com.kingsrook.qbits.assistant.model.AssistantMessage;
import com.kingsrook.qbits.assistant.model.AssistantModel;
import com.kingsrook.qbits.assistant.model.AssistantModelPrice;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantPendingActionClaim;
import com.kingsrook.qbits.assistant.model.AssistantPolicy;
import com.kingsrook.qbits.assistant.model.AssistantProfile;
import com.kingsrook.qbits.assistant.model.AssistantProfileSkill;
import com.kingsrook.qbits.assistant.model.AssistantProvider;
import com.kingsrook.qbits.assistant.model.AssistantRagSource;
import com.kingsrook.qbits.assistant.model.AssistantScheduledRun;
import com.kingsrook.qbits.assistant.model.AssistantScheduledTask;
import com.kingsrook.qbits.assistant.model.AssistantSkill;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.model.AssistantTurn;
import com.kingsrook.qbits.assistant.model.AssistantTurnEvent;
import com.kingsrook.qbits.assistant.model.AssistantUsage;
import com.kingsrook.qbits.assistant.model.AssistantUsageDaily;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.exceptions.QPermissionDeniedException;
import com.kingsrook.qqq.backend.core.model.actions.AbstractActionInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.delete.DeleteInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.replace.ReplaceInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.ConditionalUpdateInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.MetaDataWithPermissionRules;
import com.kingsrook.qqq.backend.core.model.metadata.tables.Capability;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;


/*******************************************************************************
 ** Who writes each table of the assistant.
 **
 ** Some tables are settings a person edits on a record screen: budgets,
 ** providers, profiles. The others are written by the assistant itself as it
 ** works: what was asked and answered, what a tool did, what a model call
 ** cost. Those are the record of what happened, and the spending limit is
 ** counted from them: a person changes none of them through a table route,
 ** whoever the person is. An administrator who could edit or delete a row of
 ** the accounting could give themselves any spending limit.
 **
 ** Every table has a decision here, by operation. A table without one cannot
 ** be built ({@link #apply}), so a new table is decided when it is added. The
 ** decision is enforced by the assistant itself, in two ways that need nothing
 ** of the QQQ version underneath:
 **
 ** - the table does not have the capability (insert, update, delete) a person
 **   may not use, so the metadata a screen reads offers no button for it and
 **   QQQ defines no bulk action for it;
 ** - the permission checker of every table refuses the write
 **   ({@link #refuseWhatAPersonMayNotWrite}): a table route asks it before it
 **   does anything, with the insert, update or delete it is about to make.
 **
 ** The assistant's own writes are not asked: they are made by
 ** {@link AssistantStore}, in code, never through a table route.
 *******************************************************************************/
public final class AssistantTableWrites
{
   /*******************************************************************************
    ** What a table route can do to a row.
    *******************************************************************************/
   public enum Operation
   {
      INSERT(Capability.TABLE_INSERT, "added"),
      UPDATE(Capability.TABLE_UPDATE, "changed"),
      DELETE(Capability.TABLE_DELETE, "deleted");

      private final Capability capability;
      private final String     done;



      /*******************************************************************************
       **
       *******************************************************************************/
      Operation(Capability capability, String done)
      {
         this.capability = capability;
         this.done = done;
      }
   }



   private static final Set<Operation> EVERYTHING = Set.copyOf(EnumSet.allOf(Operation.class));
   private static final Set<Operation> NOTHING    = Set.of();

   /////////////////////////////////////////////////////////////////////////////////////////
   // what a person does to each table through a table route. everything else is done by //
   // the assistant (AssistantStore), in code.                                            //
   /////////////////////////////////////////////////////////////////////////////////////////
   private static final Map<String, Set<Operation>> BY_A_PERSON = Map.ofEntries(
      ////////////////////////////////////////////////////////
      // settings: an administrator's, on its record screen //
      ////////////////////////////////////////////////////////
      Map.entry(AssistantPolicy.TABLE_NAME, EVERYTHING),
      Map.entry(AssistantProvider.TABLE_NAME, EVERYTHING),
      Map.entry(AssistantModel.TABLE_NAME, EVERYTHING),
      Map.entry(AssistantModelPrice.TABLE_NAME, EVERYTHING),
      Map.entry(AssistantProfile.TABLE_NAME, EVERYTHING),
      Map.entry(AssistantSkill.TABLE_NAME, EVERYTHING),
      Map.entry(AssistantProfileSkill.TABLE_NAME, EVERYTHING),
      Map.entry(AssistantDataAccess.TABLE_NAME, EVERYTHING),
      Map.entry(AssistantRagSource.TABLE_NAME, EVERYTHING),
      Map.entry(AssistantScheduledTask.TABLE_NAME, EVERYTHING),
      Map.entry(AssistantBudget.TABLE_NAME, EVERYTHING),
      Map.entry(AssistantBudgetOverride.TABLE_NAME, EVERYTHING),

      /////////////////////////////////////////////////////////////////////////////////////
      // a conversation is started by the assistant (a question is asked through its own  //
      // API); its owner renames, pins, archives and deletes it, also on a record screen  //
      // (AssistantConversationCustomizer says which fields, and deletes what belongs to  //
      // a deleted conversation)                                                          //
      /////////////////////////////////////////////////////////////////////////////////////
      Map.entry(AssistantConversation.TABLE_NAME, Set.of(Operation.UPDATE, Operation.DELETE)),

      ///////////////////////////////////////////////////////////////////////////////////
      // what was said and done: written through the assistant's own API and its turn  //
      // engine. a rating and a client error are sent to the assistant's API too, not  //
      // to a table route.                                                             //
      ///////////////////////////////////////////////////////////////////////////////////
      Map.entry(AssistantMessage.TABLE_NAME, NOTHING),
      Map.entry(AssistantTurn.TABLE_NAME, NOTHING),
      Map.entry(AssistantTurnEvent.TABLE_NAME, NOTHING),
      Map.entry(AssistantToolCall.TABLE_NAME, NOTHING),
      Map.entry(AssistantPendingAction.TABLE_NAME, NOTHING),
      Map.entry(AssistantPendingActionClaim.TABLE_NAME, NOTHING),
      Map.entry(AssistantFeedback.TABLE_NAME, NOTHING),
      Map.entry(AssistantClientError.TABLE_NAME, NOTHING),
      Map.entry(AssistantDataAudit.TABLE_NAME, NOTHING),
      Map.entry(AssistantScheduledRun.TABLE_NAME, NOTHING),

      //////////////////////////////////////////////////////////////////
      // what was spent: the spending limits are counted from these //
      //////////////////////////////////////////////////////////////////
      Map.entry(AssistantUsage.TABLE_NAME, NOTHING),
      Map.entry(AssistantUsageDaily.TABLE_NAME, NOTHING),
      Map.entry(AssistantBudgetUsage.TABLE_NAME, NOTHING),
      Map.entry(AssistantBudgetEvent.TABLE_NAME, NOTHING));



   /*******************************************************************************
    ** Utility class - no instances.
    *******************************************************************************/
   private AssistantTableWrites()
   {
   }



   /*******************************************************************************
    ** What a person may do to a table through a table route; null for a table
    ** that is not the assistant's.
    *******************************************************************************/
   public static Set<Operation> byAPerson(String tableName)
   {
      return (BY_A_PERSON.get(tableName));
   }



   /*******************************************************************************
    ** Whether a person edits this table on a record screen (anything at all).
    *******************************************************************************/
   public static boolean isEditedByAPerson(String tableName)
   {
      Set<Operation> operations = byAPerson(tableName);
      return (operations != null && !operations.isEmpty());
   }



   /*******************************************************************************
    ** Take from a table every capability a person may not use on it. A table
    ** nobody decided about is not built.
    *******************************************************************************/
   static QTableMetaData apply(QTableMetaData table) throws QException
   {
      Set<Operation> byAPerson = byAPerson(table.getName());
      if(byAPerson == null)
      {
         throw (new QException("The table " + table.getName() + " has no decision in AssistantTableWrites: say who writes it, a person on a record screen or the assistant."));
      }
      for(Operation operation : Operation.values())
      {
         if(!byAPerson.contains(operation))
         {
            table.withoutCapability(operation.capability);
         }
      }
      return (table);
   }



   /*******************************************************************************
    ** Refuse an insert, update or delete of a table of the assistant that a
    ** person may not make. Called by the permission checkers of the assistant's
    ** tables, which a table route asks before it does anything. Anything else
    ** (a read, another kind of object, a table that is not the assistant's,
    ** the assistant's own write) is not refused here.
    *******************************************************************************/
   static void refuseWhatAPersonMayNotWrite(AbstractActionInput input, MetaDataWithPermissionRules metaData) throws QPermissionDeniedException
   {
      Set<Operation> asked = operations(input);
      if(asked.isEmpty() || !(metaData instanceof QTableMetaData table) || AssistantStore.isOwnWrite(input))
      {
         return;
      }

      Set<Operation> byAPerson = byAPerson(table.getName());
      if(byAPerson == null)
      {
         return;
      }
      for(Operation operation : Operation.values())
      {
         if(asked.contains(operation) && !byAPerson.contains(operation))
         {
            throw (new QPermissionDeniedException("Rows of " + label(table) + " are written by the assistant; they cannot be " + operation.done + "."));
         }
      }
   }



   /*******************************************************************************
    ** The operations an action input is about to make; none for a read.
    *******************************************************************************/
   private static Set<Operation> operations(AbstractActionInput input)
   {
      if(input instanceof InsertInput)
      {
         return (Set.of(Operation.INSERT));
      }
      if(input instanceof UpdateInput || input instanceof ConditionalUpdateInput)
      {
         return (Set.of(Operation.UPDATE));
      }
      if(input instanceof DeleteInput)
      {
         return (Set.of(Operation.DELETE));
      }
      if(input instanceof ReplaceInput)
      {
         return (EVERYTHING);
      }
      return (NOTHING);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static String label(QTableMetaData table)
   {
      return (table.getLabel() == null ? table.getName() : table.getLabel());
   }
}
