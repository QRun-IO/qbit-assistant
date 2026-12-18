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
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QueryInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.modules.backend.implementations.memory.MemoryRecordStore;


/*******************************************************************************
 ** Rows of the fixture's memory backend, put there and read back without any
 ** action of QQQ: no permission, no customizer, no validation. A test of what
 ** a table route refuses needs a row that is there whatever the routes allow,
 ** and needs to see afterwards exactly what is stored.
 *******************************************************************************/
public final class TableRows
{
   public static final Instant LONG_AGO = Instant.parse("2020-02-02T02:02:02Z");



   /*******************************************************************************
    ** Utility class - no instances.
    *******************************************************************************/
   private TableRows()
   {
   }



   /*******************************************************************************
    ** Store one row with a value in every field (the owner in userId, dates
    ** long ago), and return it as stored (with its id).
    *******************************************************************************/
   public static QRecord seed(QTableMetaData table, String ownerUserId) throws QException
   {
      QRecord record = new QRecord();
      for(QFieldMetaData field : table.getFields().values())
      {
         if(!field.getName().equals(table.getPrimaryKeyField()))
         {
            record.setValue(field.getName(), field.getName().equals("userId") ? ownerUserId : value(field, 1));
         }
      }
      InsertInput input = new InsertInput(table.getName()).withRecords(new ArrayList<>(List.of(record)));
      input.setTableMetaData(table);
      return (MemoryRecordStore.getInstance().insert(input, true).get(0));
   }



   /*******************************************************************************
    ** A value of the type of a field; a different one for each variant.
    *******************************************************************************/
   public static Serializable value(QFieldMetaData field, int variant)
   {
      return (switch(field.getType())
      {
         case STRING, TEXT, HTML, PASSWORD -> "value " + variant;
         case INTEGER -> 40 + variant;
         case LONG -> 4000L + variant;
         case DECIMAL -> new BigDecimal(variant + ".5");
         case BOOLEAN -> variant % 2 == 1;
         case DATE -> LocalDate.of(2020, 2, variant);
         case TIME -> LocalTime.of(variant, 0);
         case DATE_TIME -> LONG_AGO.plusSeconds(variant);
         case BLOB -> ("blob " + variant).getBytes(java.nio.charset.StandardCharsets.UTF_8);
      });
   }



   /*******************************************************************************
    ** Every row of a table, as stored.
    *******************************************************************************/
   public static List<QRecord> all(QTableMetaData table) throws QException
   {
      QueryInput input = new QueryInput(table.getName());
      input.setTableMetaData(table);
      return (MemoryRecordStore.getInstance().query(input));
   }



   /*******************************************************************************
    ** The values of every row of a table, as text: to see that nothing moved.
    *******************************************************************************/
   public static List<String> snapshot(QTableMetaData table) throws QException
   {
      return (all(table).stream().map(row -> new java.util.TreeMap<>(row.getValues()).toString()).sorted().toList());
   }
}
