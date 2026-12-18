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

package com.kingsrook.qbits.assistant.api.extension;


import java.util.Set;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QSupplementalProcessMetaData;


/*******************************************************************************
 ** Bind an Assistant run to the published definition of a mutable process.
 ** The host supplies a non-secret revision for the card and a reserved init
 ** value name. The backend must check that value before executing the process.
 ** This metadata grants no permission to discover or run the process.
 *******************************************************************************/
public final class ProcessApprovalVersion extends QSupplementalProcessMetaData
{
   private static final String TYPE = "assistant.processApprovalVersion";

   private final String      revision;
   private final String      initValue;
   private final Set<String> writeTables;



   /*******************************************************************************
    ** A revision must never be reused for a different process definition.
    *******************************************************************************/
   public ProcessApprovalVersion(String revision, String initValue)
   {
      this(revision, initValue, Set.of());
   }



   /*******************************************************************************
    ** Declare every table the process can change, including destinations that
    ** differ from the selected record's table. These only narrow eligibility.
    *******************************************************************************/
   public ProcessApprovalVersion(String revision, String initValue, Set<String> writeTables)
   {
      this.writeTables = Set.copyOf(writeTables);
      if(this.writeTables.stream().anyMatch(String::isBlank))
      {
         throw (new IllegalArgumentException("A process write destination must name a table."));
      }
      if(revision == null || !revision.matches("[A-Za-z0-9._-]{1,128}") || initValue == null || initValue.isBlank())
      {
         throw (new IllegalArgumentException("Provide a stable process revision and a reserved init value name."));
      }
      this.revision = revision;
      this.initValue = initValue;
   }



   /*******************************************************************************
    ** Return the binding, or null for an ordinary static process.
    *******************************************************************************/
   public static ProcessApprovalVersion from(QProcessMetaData process)
   {
      return ((ProcessApprovalVersion) process.getSupplementalMetaData(TYPE));
   }



   /*******************************************************************************
    ** {@inheritDoc}
    *******************************************************************************/
   @Override
   public String getType()
   {
      return (TYPE);
   }



   /*******************************************************************************
    ** The published revision shown on the confirmation card.
    *******************************************************************************/
   public String revision()
   {
      return (revision);
   }



   /*******************************************************************************
    ** Name of the backend init value reserved for the confirmed revision.
    *******************************************************************************/
   public String initValue()
   {
      return (initValue);
   }



   /*******************************************************************************
    ** Tables whose write policy must be checked in addition to the input table.
    *******************************************************************************/
   public Set<String> writeTables()
   {
      return (writeTables);
   }
}
