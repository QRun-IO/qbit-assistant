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


import java.util.List;
import com.kingsrook.qqq.backend.core.actions.customizers.AbstractPreInsertCustomizer;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.data.QRecord;


/*******************************************************************************
 ** For a table whose rows are written once and never change (a decision claim,
 ** a budget event): modifyDate equals createDate, exactly. QQQ's two date
 ** behaviors each read the clock on their own, so left alone the two values of
 ** one insert differ by a few microseconds. This runs after the behaviors and
 ** before the row is stored, and makes the second the same instant as the first.
 *******************************************************************************/
public class AssistantInsertOnlyDatesCustomizer extends AbstractPreInsertCustomizer
{

   /*******************************************************************************
    ** After the date behaviors ran (they run before the unique-key checks).
    *******************************************************************************/
   @Override
   public WhenToRun getWhenToRun()
   {
      return (WhenToRun.BEFORE_UNIQUE_KEY_CHECKS);
   }



   /*******************************************************************************
    ** modifyDate = createDate on every record.
    *******************************************************************************/
   @Override
   public List<QRecord> apply(List<QRecord> records) throws QException
   {
      for(QRecord record : records)
      {
         if(record.getValue("createDate") != null)
         {
            record.setValue("modifyDate", record.getValue("createDate"));
         }
      }
      return (records);
   }

}
