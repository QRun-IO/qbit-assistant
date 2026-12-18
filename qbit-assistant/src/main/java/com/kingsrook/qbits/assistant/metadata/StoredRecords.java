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
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import com.kingsrook.qqq.backend.core.model.actions.AbstractActionInput;
import com.kingsrook.qqq.backend.core.model.actions.AbstractTableActionInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.QInputSource;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.fields.DynamicDefaultValueBehavior;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.model.statusmessages.BadInputStatusMessage;
import com.kingsrook.qqq.backend.core.utils.ValueUtils;


/*******************************************************************************
 ** The stored rows QQQ hands a table customizer with an update, matched to
 ** the records being saved.
 **
 ** A record being saved carries what its caller put in it. A save from a
 ** screen carries text: the primary key comes from the request's path, and
 ** every value of a multipart body is a string. The stored row carries the
 ** types of the table's fields. So a record is never matched to its stored row
 ** by comparing the two keys as they come, and a value being saved is never
 ** compared with a stored one as it comes: both are first read as the type of
 ** their field. This is the one place the customizers do either.
 *******************************************************************************/
final class StoredRecords
{
   private static final String DEFAULT_KEY_FIELD = "id";

   private final QTableMetaData             table;
   private final String                     keyField;
   private final Map<Serializable, QRecord> byKey = new HashMap<>();



   /*******************************************************************************
    **
    *******************************************************************************/
   private StoredRecords(QTableMetaData table, List<QRecord> stored)
   {
      this.table = table;
      this.keyField = table == null || table.getPrimaryKeyField() == null ? DEFAULT_KEY_FIELD : table.getPrimaryKeyField();
      for(QRecord row : stored)
      {
         Serializable key = key(row);
         if(key != null)
         {
            byKey.put(key, row);
         }
      }
   }



   /*******************************************************************************
    ** The stored rows of this insert or update (none for an insert).
    *******************************************************************************/
   static StoredRecords of(AbstractActionInput input, Optional<List<QRecord>> oldRecordList)
   {
      QTableMetaData table = input instanceof AbstractTableActionInput tableInput ? tableInput.getTable() : null;
      return (new StoredRecords(table, oldRecordList.orElse(List.of())));
   }



   /*******************************************************************************
    ** The stored rows of a save that is about to be made, after taking out of
    ** a person's records what a person does not decide.
    **
    ** A field that is not editable is the server's: an id, a date, who granted
    ** an override, a test result, a counter. QQQ's record screens do not offer
    ** such a field, but a request can carry any field, and QQQ stores what a
    ** request carries. So for a save made by a person (its input source is
    ** USER, which every table route sets) every value of a field that is not
    ** editable is taken out of the record before a rule sees it or it is
    ** stored: the stored value stays. A client that sends a whole record back
    ** keeps working, and what it sent for such a field changes nothing.
    **
    ** Left in: the primary key of an update (it names the row; the route takes
    ** it from the path), and the dates QQQ itself has just set on this save
    ** (the modify date; on an insert the create date too). The assistant's own
    ** saves are not touched: they set these fields.
    *******************************************************************************/
   static StoredRecords ofSave(AbstractActionInput input, List<QRecord> records, Optional<List<QRecord>> oldRecordList)
   {
      StoredRecords stored = of(input, oldRecordList);
      if(stored.table != null && input instanceof AbstractTableActionInput tableInput && tableInput.getInputSource() == QInputSource.USER)
      {
         boolean update = input instanceof UpdateInput;
         for(QRecord record : records)
         {
            for(String fieldName : new ArrayList<>(record.getValues().keySet()))
            {
               if(stored.isTheServers(fieldName, update))
               {
                  record.removeValue(fieldName);
               }
            }
         }
      }
      return (stored);
   }



   /*******************************************************************************
    ** Whether a person's save may not set this field.
    *******************************************************************************/
   private boolean isTheServers(String fieldName, boolean update)
   {
      QFieldMetaData field = table.getFields().get(fieldName);
      if(field == null || field.getIsEditable() || (update && fieldName.equals(keyField)))
      {
         return (false);
      }
      DynamicDefaultValueBehavior setByQqq = field.getBehaviorOnlyIfSet(DynamicDefaultValueBehavior.class);
      return (!(setByQqq == DynamicDefaultValueBehavior.MODIFY_DATE || (!update && setByQqq == DynamicDefaultValueBehavior.CREATE_DATE)));
   }



   /*******************************************************************************
    ** The stored row of a record being saved, or null: for an insert, and for
    ** a key that is no row QQQ read.
    *******************************************************************************/
   QRecord of(QRecord record)
   {
      Serializable key = key(record);
      return (key == null ? null : byKey.get(key));
   }



   /*******************************************************************************
    ** The record as it will be stored: the stored row, with the values being
    ** saved laid over it, each as the type of its field. This is what a rule
    ** is judged on, so that a save of one field is held to the same rules as a
    ** save of the whole record. A value that cannot be read as the type of its
    ** field is refused on the record being saved, and the stored value is kept
    ** here.
    *******************************************************************************/
   QRecord merged(QRecord record)
   {
      QRecord merged = new QRecord();
      QRecord stored = of(record);
      if(stored != null)
      {
         merged.setValues(new LinkedHashMap<>(stored.getValues()));
      }
      for(Map.Entry<String, Serializable> entry : new ArrayList<>(record.getValues().entrySet()))
      {
         try
         {
            merged.setValue(entry.getKey(), typed(entry.getKey(), entry.getValue()));
         }
         catch(RuntimeException e)
         {
            ///////////////////////////////////////////////////////////////////////
            // the value itself is not repeated: it may be something to keep safe //
            ///////////////////////////////////////////////////////////////////////
            record.addError(new BadInputStatusMessage("The value given for " + label(entry.getKey()) + " is not valid."));
         }
      }
      return (merged);
   }



   /*******************************************************************************
    ** Whether two records differ in a field, each value read as the type of
    ** the field (so text and the number it spells are the same, and so are two
    ** decimals of different scale).
    *******************************************************************************/
   boolean differs(QRecord one, QRecord other, String fieldName)
   {
      return (!same(readable(fieldName, one.getValue(fieldName)), readable(fieldName, other.getValue(fieldName))));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static boolean same(Serializable one, Serializable other)
   {
      if(one instanceof BigDecimal oneDecimal && other instanceof BigDecimal otherDecimal)
      {
         return (oneDecimal.compareTo(otherDecimal) == 0);
      }
      return (Objects.equals(one, other));
   }



   /*******************************************************************************
    ** A key as the type of the key field; null when it is no key of this table.
    *******************************************************************************/
   private Serializable key(QRecord record)
   {
      Serializable key = readable(keyField, record.getValue(keyField));
      return (key instanceof Unreadable ? null : key);
   }



   /*******************************************************************************
    ** A value as the type of its field, or a marker that equals nothing when
    ** it cannot be read as that.
    *******************************************************************************/
   private Serializable readable(String fieldName, Serializable value)
   {
      try
      {
         return (typed(fieldName, value));
      }
      catch(RuntimeException e)
      {
         return (new Unreadable());
      }
   }



   /*******************************************************************************
    ** A value as the type of its field. A name that is no field of the table
    ** is left as it is.
    *******************************************************************************/
   private Serializable typed(String fieldName, Serializable value)
   {
      QFieldMetaData field = table == null ? null : table.getFields().get(fieldName);
      return (field == null || value == null ? value : ValueUtils.getValueAsFieldType(field.getType(), value));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private String label(String fieldName)
   {
      QFieldMetaData field = table == null ? null : table.getFields().get(fieldName);
      return (field == null || field.getLabel() == null ? fieldName : field.getLabel());
   }



   /*******************************************************************************
    ** A value that could not be read as the type of its field.
    *******************************************************************************/
   private static final class Unreadable implements Serializable
   {
   }
}
