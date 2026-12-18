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

package com.kingsrook.qbits.assistant.tools.registry;


import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.kingsrook.qqq.backend.core.actions.ai.output.AiLinkBuilder;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;


/*******************************************************************************
 ** What a pending action proposes (assistant_pending_action.actionKind, and
 ** actionKind in the card and the API), and what the card of a change to one
 ** record shows. The card a client draws is chosen by the kind; a client that
 ** does not know a kind draws its plain card.
 **
 ** A proposing tool names its kind in UiApiToolbox.ProposedWrite. A proposal
 ** that names none has its tool's name as its kind, so a tool family of a host
 ** needs no entry here, and a later kind (a schedule, a report) is a new
 ** constant and no schema change.
 *******************************************************************************/
public final class ActionKinds
{
   public static final String RECORD_CREATE = "record_create";
   public static final String RECORD_UPDATE = "record_update";
   public static final String RECORD_DELETE = "record_delete";

   ///////////////////////////////////////////////////////////////////////////
   // a run of a process the person may start themselves (tools.process); its //
   // card shows the process, every input, the records it runs over and where //
   // it stops for the person                                                 //
   ///////////////////////////////////////////////////////////////////////////
   public static final String PROCESS_RUN = "process_run";



   /*******************************************************************************
    ** Constants only.
    *******************************************************************************/
   private ActionKinds()
   {
   }



   /*******************************************************************************
    ** Whether a kind is a change to one record (its card shows the record, and
    ** for an update or a delete its values as they were).
    *******************************************************************************/
   public static boolean isRecordWrite(String kind)
   {
      return (RECORD_CREATE.equals(kind) || RECORD_UPDATE.equals(kind) || RECORD_DELETE.equals(kind));
   }



   /*******************************************************************************
    ** What a card shows as the changes of a create or an update: one line per
    ** field written, with its label and the value after; for an update also
    ** the value before, as the person may see it.
    *******************************************************************************/
   public static List<Map<String, Object>> changes(QTableMetaData table, Map<String, Object> values, Map<String, Object> before)
   {
      List<Map<String, Object>> changes = new ArrayList<>();
      values.forEach((name, value) ->
      {
         Map<String, Object> change = new LinkedHashMap<>();
         change.put("field", name);
         change.put("label", fieldLabel(table, name));
         if(before != null)
         {
            change.put("before", before.get(name) == null ? null : String.valueOf(before.get(name)));
         }
         change.put("value", value == null ? null : String.valueOf(value));
         changes.add(change);
      });
      return (changes);
   }



   /*******************************************************************************
    ** What a card shows of a record that is to be deleted: one line per field
    ** the person may see, with its label and its value.
    *******************************************************************************/
   public static List<Map<String, Object>> fieldLines(QTableMetaData table, Map<String, Object> visible)
   {
      List<Map<String, Object>> lines = new ArrayList<>();
      (visible == null ? Map.<String, Object>of() : visible).forEach((name, value) ->
      {
         Map<String, Object> line = new LinkedHashMap<>();
         line.put("field", name);
         line.put("label", fieldLabel(table, name));
         line.put("value", value == null ? null : String.valueOf(value));
         lines.add(line);
      });
      return (lines);
   }



   /*******************************************************************************
    ** The records of a proposed run over a set as its card lists them: each
    ** with its name and a link into the application. The card lists all of
    ** them (it scrolls); its lines name only a few.
    **
    ** @param stored the records as the proposal kept them: a list of objects
    **               with an id and a label
    *******************************************************************************/
   public static List<Map<String, Object>> recordLinks(String tableName, Object stored)
   {
      List<Map<String, Object>> links = new ArrayList<>();
      for(Object item : stored instanceof List<?> list ? list : List.of())
      {
         if(!(item instanceof Map<?, ?> one))
         {
            continue;
         }
         Map<String, Object> link = new LinkedHashMap<>();
         link.put("id", one.get("id"));
         link.put("label", one.get("label") == null ? one.get("id") : one.get("label"));
         if(tableName != null && one.get("id") instanceof Serializable id)
         {
            link.put("href", AiLinkBuilder.recordHref(tableName, id));
         }
         links.add(link);
      }
      return (links);
   }



   /*******************************************************************************
    ** A field's label, or its name when the table does not know it.
    *******************************************************************************/
   private static String fieldLabel(QTableMetaData table, String name)
   {
      QFieldMetaData field = table == null ? null : table.getFields().get(name);
      return (field == null || field.getLabel() == null ? name : field.getLabel());
   }
}
