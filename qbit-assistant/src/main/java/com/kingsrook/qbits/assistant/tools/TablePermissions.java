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

package com.kingsrook.qbits.assistant.tools;


import java.util.Collection;
import java.util.Map;


/*******************************************************************************
 ** What a person may do to the records of a table, read from what the
 ** application tells that person's own screens about the table (GET
 ** /metaData/table/{tableName}, asked as the person).
 **
 ** It is used before a change is proposed, so that no card is offered for a
 ** change the application will certainly refuse. It only ever answers "may
 ** not" when the application says so itself; when the answer cannot be read it
 ** answers "may", and the application decides when the change is confirmed.
 ** It grants nothing: a confirmed change is decided by the UI API, as the
 ** person, whatever was answered here.
 *******************************************************************************/
public final class TablePermissions
{
   public static final String PATH = "/metaData/table/{tableName}";

   public static final String CHECK = "uiApi:GET " + PATH + ":";



   /*******************************************************************************
    ** A kind of change to a table's records.
    *******************************************************************************/
   public enum Change
   {
      CREATE("insertPermission", "TABLE_INSERT", "create"),
      EDIT("editPermission", "TABLE_UPDATE", "change"),
      DELETE("deletePermission", "TABLE_DELETE", "delete");

      private final String flag;
      private final String capability;
      private final String verb;



      /*******************************************************************************
       **
       *******************************************************************************/
      Change(String flag, String capability, String verb)
      {
         this.flag = flag;
         this.capability = capability;
         this.verb = verb;
      }



      /*******************************************************************************
       ** The name of the permission flag in the person's table metadata.
       *******************************************************************************/
      public String flag()
      {
         return (flag);
      }



      /*******************************************************************************
       ** The change as a verb: "create", "change", "delete".
       *******************************************************************************/
      public String verb()
      {
         return (verb);
      }
   }



   /*******************************************************************************
    ** Utility class.
    *******************************************************************************/
   private TablePermissions()
   {
   }



   /*******************************************************************************
    ** Whether the application says this person may not make this kind of
    ** change to the table's records: it answered the flag as false, or the
    ** table does not have the capability at all.
    **
    ** @param personsTable the table as the application described it to the
    **                     person; an answer that carries no permission flags is
    **                     no answer, and refuses nothing
    *******************************************************************************/
   public static boolean certainlyRefused(Map<String, Object> personsTable, Change change)
   {
      if(personsTable == null || !(personsTable.get(change.flag) instanceof Boolean allowed))
      {
         return (false);
      }
      if(!allowed)
      {
         return (true);
      }
      return (personsTable.get("capabilities") instanceof Collection<?> capabilities && !capabilities.contains(change.capability));
   }



   /*******************************************************************************
    ** What a person is told when they may not make a change: plain words, and
    ** what the assistant should do with them.
    *******************************************************************************/
   public static String refusal(String tableLabel, Change change)
   {
      return ("The user does not have permission to " + change.verb + " " + tableLabel + " records in this application, so nothing was proposed and there is no card. "
         + "Tell the user that plainly, in one sentence. Do not propose this change again.");
   }
}
