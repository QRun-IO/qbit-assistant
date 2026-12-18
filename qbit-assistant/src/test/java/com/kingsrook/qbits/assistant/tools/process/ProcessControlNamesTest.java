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

package com.kingsrook.qbits.assistant.tools.process;


import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import com.kingsrook.qqq.backend.core.actions.processes.RunProcessAction;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QBackendStepMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QFunctionInputMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.processes.implementations.bulk.edit.BulkEditLoadStep;
import com.kingsrook.qqq.backend.core.processes.implementations.bulk.edit.BulkEditTransformStep;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamed.StreamedETLProcess;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.ExtractViaQueryStep;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.LoadViaDeleteStep;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.LoadViaInsertOrUpdateStep;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.LoadViaInsertStep;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.LoadViaUpdateStep;
import com.kingsrook.qqq.backend.core.processes.implementations.etl.streamedwithfrontend.StreamedETLWithFrontendProcess;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** The names an input of a process may not have when it is set through the
 ** assistant ({@link ProcessControlNames}): the fixed set holds every name the
 ** QQQ version this repository builds against declares for the values its
 ** streamed and bulk steps and its process runner keep for themselves. A QQQ
 ** that declares a new one fails this test until the set has it.
 *******************************************************************************/
class ProcessControlNamesTest
{
   /*******************************************************************************
    ** The names a review listed, each by name.
    *******************************************************************************/
   @Test
   void theFixedSetHoldsTheNamesAProcessKeepsForItself()
   {
      assertThat(ProcessControlNames.RESERVED).contains(
         "sourceTable", "destinationTable", "extract", "transform", "load", "extract_expectedType", "transform_expectedType", "load_expectedType",
         "transactionLevel", "skipUniqueKeyCheck", "supportsFullValidation", "doFullValidation", "recordCount", "fetchHeavyFields", "includeAssociations", "previewMessage",
         "defaultQueryFilter", "validationSummary", "processResults",
         "recordsParam", "recordIds", "filterJSON", "tableName", "bulkEditEnabledFields", "processUUID", "stepTimeoutMillis");
      assertThat(ProcessControlNames.RESERVED).as("an ordinary input is not one of them").doesNotContain("note", "status", "title", "reason", "amount", "copies");
   }



   /*******************************************************************************
    ** Every name QQQ declares as a constant for a value of a streamed or bulk
    ** run, and for a value the process runner reads, is in the set.
    *******************************************************************************/
   @Test
   void everyNameTheFrameworkDeclaresForARunsOwnValuesIsInTheSet() throws Exception
   {
      Set<String> declared = new TreeSet<>();
      for(Class<?> type : List.of(StreamedETLWithFrontendProcess.class, StreamedETLProcess.class, ExtractViaQueryStep.class, LoadViaInsertStep.class, LoadViaInsertOrUpdateStep.class, LoadViaUpdateStep.class,
         LoadViaDeleteStep.class, BulkEditTransformStep.class, BulkEditLoadStep.class))
      {
         for(Field field : type.getDeclaredFields())
         {
            if(isStringConstant(field) && (field.getName().startsWith("FIELD_") || field.getName().endsWith("_FIELD_NAME")))
            {
               declared.add((String) field.get(null));
            }
         }
      }
      for(Field field : RunProcessAction.class.getDeclaredFields())
      {
         if(isStringConstant(field) && (field.getName().startsWith("BASEPULL_") || field.getName().startsWith("ONE_TIME_") || field.getName().startsWith("PROCESS_TRACER_") || field.getName().startsWith("INIT_RECORDS_")))
         {
            declared.add((String) field.get(null));
         }
      }
      assertThat(declared).as("the constants were found").hasSizeGreaterThan(20).contains("sourceTable", "skipUniqueKeyCheck", "basepullKeyValue", "bulkEditEnabledFields");
      assertThat(ProcessControlNames.RESERVED).containsAll(declared);
   }



   /*******************************************************************************
    ** Every input the backend steps of a streamed process declare is in the
    ** fixed set as well; and whatever a process's own backend steps declare is
    ** added for that process.
    *******************************************************************************/
   @Test
   void theInputsOfAProcesssBackendStepsAreNeverInputsOfAPerson()
   {
      QProcessMetaData streamed = StreamedETLWithFrontendProcess.defineProcessMetaData(ExtractViaQueryStep.class, BulkEditTransformStep.class, BulkEditLoadStep.class, new HashMap<>());
      Set<String>      inputs   = new TreeSet<>(ProcessControlNames.of(streamed));
      assertThat(inputs).contains("sourceTable", "transform", "load", "transactionLevel");
      inputs.removeAll(ProcessControlNames.RESERVED);
      assertThat(inputs).as("the fixed set already has every input a streamed process declares").isEmpty();

      QProcessMetaData own = new QProcessMetaData().withName("own")
         .withStep(new QBackendStepMetaData().withName("work").withCode(new QCodeReference(ProcessFixture.Work.class))
            .withInputData(new QFunctionInputMetaData().withField(new QFieldMetaData("ledger", QFieldType.STRING))));
      assertThat(ProcessControlNames.isReserved(own, "ledger")).isTrue();
      assertThat(ProcessControlNames.isReserved(own, "note")).isFalse();
      assertThat(ProcessControlNames.isReserved(new QProcessMetaData().withName("other"), "ledger")).as("only for the process that declares it").isFalse();
      assertThat(ProcessControlNames.isReserved(own, null)).isTrue();
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static boolean isStringConstant(Field field)
   {
      return (Modifier.isStatic(field.getModifiers()) && Modifier.isFinal(field.getModifiers()) && Modifier.isPublic(field.getModifiers()) && field.getType() == String.class);
   }
}
