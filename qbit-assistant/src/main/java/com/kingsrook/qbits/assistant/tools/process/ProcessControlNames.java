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


import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QBackendStepMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QStepMetaData;


/*******************************************************************************
 ** The names an input of a process may never have when it is set through the
 ** assistant: the values a process keeps for itself.
 **
 ** The guarantee: a value the assistant passes to a process is only ever one
 ** of the values that process's screens ask a person for. A screen's field
 ** whose name is one a process uses for its own working is left out of the
 ** inputs, and the person is told it cannot be set through the assistant; the
 ** process stays runnable for its other fields.
 **
 ** Two sources, both applied ({@link #of}):
 ** - the inputs the process's own backend steps declare, read from its
 **   metadata, whatever they are called;
 ** - the fixed set below, owned by this QBit: the names QQQ's streamed and
 **   bulk steps and its process runner read from a run's values, and the names
 **   the process operations carry a run's records and timing in. It was read
 **   from the QQQ version this repository builds against (4.1.0-RC.32), and
 **   ProcessControlNamesTest fails when a later QQQ declares a name that is
 **   not here.
 *******************************************************************************/
public final class ProcessControlNames
{
   ///////////////////////////////////////////////////////////////////////////
   // what the streamed process and its steps read from a run's values:      //
   // StreamedETLWithFrontendProcess, StreamedETLProcess, the preview,       //
   // validate and execute steps, ExtractViaQueryStep, the LoadVia... steps  //
   // and the bulk edit and bulk delete steps                                //
   ///////////////////////////////////////////////////////////////////////////
   public static final Set<String> STREAMED = Set.of(
      "extract", "transform", "load", "extract_expectedType", "transform_expectedType", "load_expectedType",
      "sourceTable", "destinationTable", "recordCount", "defaultQueryFilter", "queryFilterJson", "fetchHeavyFields", "includeAssociations",
      "supportsFullValidation", "doFullValidation", "validationSummary", "processResults", "previewMessage",
      "transactionLevel", "skipUniqueKeyCheck", "doNotUpdateModifyDateFieldName", "doNotTriggerAutomationsFieldName", "recordPipeCapacity", "mappingJSON", "apiVersion",
      "isBulkEdit", "bulkEditEnabledFields", "nonDistinctPVSFields", "possibleValueFilterValue");

   ///////////////////////////////////////////////////////////////////////////
   // what the process runner itself reads from a run's values:              //
   // RunProcessAction and RunBackendStepAction                              //
   ///////////////////////////////////////////////////////////////////////////
   public static final Set<String> RUNNER = Set.of(
      "basepullKeyValue", "basepullThisRuntimeKey", "basepullLastRuntimeKey", "basepullTimestampField", "basepullConfiguration", "basepullReadyToUpdateTimestamp",
      "basepullDidQueryUsingTimestamp", "oneTimeSecretsMasked", "processTracerCodeReference", "initRecordsFilterJSON", "maxStateMachineProcessStepFlowStackDepth",
      "tableName", "recordId", "recordIds");

   ///////////////////////////////////////////////////////////////////////////
   // what the process operations carry beside a run's values: its records,  //
   // its identity and its timing                                            //
   ///////////////////////////////////////////////////////////////////////////
   public static final Set<String> TRANSPORT = Set.of("recordsParam", "recordIds", "filterJSON", "tableName", "bulkEditEnabledFields", "processUUID", "stepTimeoutMillis", "_qStepTimeoutMillis");

   public static final Set<String> RESERVED;

   static
   {
      Set<String> all = new TreeSet<>(STREAMED);
      all.addAll(RUNNER);
      all.addAll(TRANSPORT);
      RESERVED = Collections.unmodifiableSet(all);
   }



   /*******************************************************************************
    ** Names only.
    *******************************************************************************/
   private ProcessControlNames()
   {
   }



   /*******************************************************************************
    ** Every name an input of this process may not have: the fixed set, and the
    ** inputs its own backend steps declare.
    *******************************************************************************/
   public static Set<String> of(QProcessMetaData process)
   {
      Set<String> names = new TreeSet<>(RESERVED);
      if(process != null)
      {
         if(process.getAllSteps() != null)
         {
            process.getAllSteps().values().forEach(step -> addInputs(names, step));
         }
         if(process.getStepList() != null)
         {
            process.getStepList().forEach(step -> addInputs(names, step));
         }
      }
      return (names);
   }



   /*******************************************************************************
    ** Whether a field of one of this process's screens has a name the process
    ** keeps for itself.
    *******************************************************************************/
   public static boolean isReserved(QProcessMetaData process, String fieldName)
   {
      return (fieldName == null || of(process).contains(fieldName));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void addInputs(Set<String> names, QStepMetaData step)
   {
      if(step instanceof QBackendStepMetaData backend && backend.getInputMetaData() != null && backend.getInputMetaData().getFieldList() != null)
      {
         for(QFieldMetaData field : backend.getInputMetaData().getFieldList())
         {
            if(field != null && field.getName() != null)
            {
               names.add(field.getName());
            }
         }
      }
   }
}
