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


import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import com.kingsrook.qbits.assistant.access.DataAccessService;
import com.kingsrook.qbits.assistant.api.extension.ProcessApprovalVersion;
import com.kingsrook.qqq.backend.core.actions.permissions.PermissionsHelper;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.layout.QAppMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.ClientChannelsMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QComponentType;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QFrontendComponentMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QFrontendStepMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QStepMetaData;


/*******************************************************************************
 ** Whether a process can be run through the assistant at all, whoever asks:
 ** the one decision the process tools and a host's build-time review
 ** ({@link RunnableProcessReview}) share. It is read from the instance's
 ** metadata and the assistant's data access; it grants nothing. Whether a
 ** given person may run the process is decided by the application, when the
 ** tools ask it as that person.
 **
 ** A process is never runnable through the assistant when any of these holds:
 ** 1. it is denied to the assistant client channel: by its own rules
 **    (QPermissionRules.withDeniedClients(Set.of("assistant"))), by the host's
 **    ClientChannelsMetaData (by name or by pattern) or by core's default
 **    patterns. Core refuses every operation on such a process beneath the
 **    assistant as well; the tools do not ask it.
 ** 2. its data access does not allow a run: the assistant's own processes
 **    (pinned NONE in code, nothing raises it), a pin or a default in code
 **    that is not READ_WRITE, or an administrator's row that narrowed it.
 ** 3. it is hidden, unless it is a table's own bulk edit or bulk delete (the
 **    hidden processes the record list offers for that table).
 ** 4. no screen of the application offers it: it is in no app and is no
 **    table's action. Such a process is an operation the application's own
 **    screens call for themselves (reading a record's history, storing a
 **    saved view), not something a person starts.
 ** 5. it works on a table the assistant may not change: a process over
 **    records is a change to them, so a table the assistant may only read (or
 **    may not see) is not reached through one of its processes. The same
 **    rule covers declared destinations, even with no input record.
 ** 6. one of its screens cannot be presented by the assistant
 **    ({@link #undrivable}): a file upload, a required password, a download,
 **    a mapping form, a folder picker, an embedded widget, custom content, or
 **    a component the assistant does not know.
 ** 7. it is not on the host's reviewed list
 **    (AssistantQBitConfig.withReviewedProcesses), unless it is a table's own
 **    bulk edit or bulk delete: those act on the records of a table the
 **    person may already change through the assistant, and rule 5 holds for
 **    them. A host that registered no list has no other runnable process.
 **    The list only ever names; rules 1 to 6 and the person's own permission
 **    hold for a listed process as for any other.
 *******************************************************************************/
public final class ProcessRunnability
{
   public static final String CHANNEL = ClientChannelsMetaData.CHANNEL_ASSISTANT;

   public static final String BULK_EDIT_SUFFIX   = ".bulkEdit";
   public static final String BULK_DELETE_SUFFIX = ".bulkDelete";

   ///////////////////////////////////////////////////////////////////////////
   // what the assistant can present: text to read, a form whose values the  //
   // person gave in the conversation and saw on the card, records and a     //
   // review it reports (and stops at), a result it reports. Anything else,  //
   // and anything core gains later, is not presented                        //
   ///////////////////////////////////////////////////////////////////////////
   static final Set<QComponentType> DRIVABLE = EnumSet.of(QComponentType.HELP_TEXT, QComponentType.EDIT_FORM, QComponentType.VIEW_FORM, QComponentType.RECORD_LIST,
      QComponentType.VALIDATION_REVIEW_SCREEN, QComponentType.PROCESS_SUMMARY_RESULTS, QComponentType.BULK_EDIT_FORM);



   /*******************************************************************************
    ** Why a process is not runnable.
    *******************************************************************************/
   public enum Reason
   {
      UNKNOWN,
      CHANNEL_DENIED,
      DATA_ACCESS,
      HIDDEN,
      NO_SCREEN,
      TABLE_ACCESS,
      NOT_REVIEWED,
      UNDRIVABLE
   }



   /*******************************************************************************
    ** The decision for one process.
    **
    ** @param reason null when the process can be run through the assistant
    ** @param check  the permission-check label a refusal is logged with
    ** @param detail for UNDRIVABLE: what cannot be presented, in words
    *******************************************************************************/
   public record Verdict(Reason reason, String check, String detail)
   {
      /*******************************************************************************
       ** Whether the process can be run through the assistant by a person who
       ** may run it themselves.
       *******************************************************************************/
      public boolean runnable()
      {
         return (reason == null);
      }
   }



   /*******************************************************************************
    ** Rules only.
    *******************************************************************************/
   private ProcessRunnability()
   {
   }



   /*******************************************************************************
    ** The decision for a process by name.
    **
    ** @param processAccess the assistant's data access for a process
    ** @param tableAccess   the assistant's data access for a table
    ** @param reviewed      the host's reviewed list; null when it registered none
    *******************************************************************************/
   public static Verdict of(QInstance qInstance, String processName, Function<String, DataAccessService.Decision> processAccess, Function<String, DataAccessService.Decision> tableAccess,
      Set<String> reviewed)
   {
      return (decide(qInstance, processName, processAccess, tableAccess, reviewed, true));
   }



   /*******************************************************************************
    ** Whether a process could be run through the assistant if the host listed
    ** it: rules 1 to 6, without the reviewed list. This is what a host reads
    ** when it decides what to list ({@link RunnableProcessReview}); nothing
    ** runs on this answer.
    *******************************************************************************/
   public static Verdict ifReviewed(QInstance qInstance, String processName, Function<String, DataAccessService.Decision> processAccess, Function<String, DataAccessService.Decision> tableAccess)
   {
      return (decide(qInstance, processName, processAccess, tableAccess, null, false));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static Verdict decide(QInstance qInstance, String processName, Function<String, DataAccessService.Decision> processAccess, Function<String, DataAccessService.Decision> tableAccess,
      Set<String> reviewed, boolean listed)
   {
      QProcessMetaData process = processName == null ? null : qInstance.getProcess(processName);
      if(process == null)
      {
         return (new Verdict(Reason.UNKNOWN, "process:unknown", null));
      }
      ClientChannelsMetaData channels = ClientChannelsMetaData.of(qInstance);
      if(channels != null && channels.isDenied(CHANNEL, process.getName(), PermissionsHelper.getEffectivePermissionRules(process, qInstance)))
      {
         return (new Verdict(Reason.CHANNEL_DENIED, "channel:" + CHANNEL, null));
      }
      DataAccessService.Decision decision = processAccess.apply(process.getName());
      if(decision == null || !decision.mode().allowsWrite())
      {
         return (new Verdict(Reason.DATA_ACCESS, "dataAccess:" + (decision == null ? "NONE" : decision.mode()), null));
      }
      if(process.getIsHidden() && !isTableBulkAction(process))
      {
         return (new Verdict(Reason.HIDDEN, "process:hidden", null));
      }
      if(!offeredByAScreen(qInstance, process))
      {
         return (new Verdict(Reason.NO_SCREEN, "process:noScreen", null));
      }
      Set<String> tables = new LinkedHashSet<>();
      if(process.getTableName() != null)
      {
         tables.add(process.getTableName());
      }
      ProcessApprovalVersion binding = ProcessApprovalVersion.from(process);
      if(binding != null)
      {
         tables.addAll(binding.writeTables());
      }
      for(String name : tables)
      {
         var target = qInstance.getTable(name);
         if(target == null)
         {
            return (new Verdict(Reason.TABLE_ACCESS, "dataAccess:table:NONE", null));
         }
         if(channels != null && channels.isDenied(CHANNEL, name, PermissionsHelper.getEffectivePermissionRules(target, qInstance)))
         {
            return (new Verdict(Reason.CHANNEL_DENIED, "channel:" + CHANNEL, null));
         }
         DataAccessService.Decision table = tableAccess.apply(name);
         if(table == null || !table.mode().allowsWrite())
         {
            return (new Verdict(Reason.TABLE_ACCESS, "dataAccess:table:" + (table == null ? "NONE" : table.mode()), null));
         }
      }
      if(listed && !isTableBulkAction(process) && (reviewed == null || !reviewed.contains(process.getName())))
      {
         return (new Verdict(Reason.NOT_REVIEWED, "process:notReviewed", null));
      }
      String undrivable = undrivable(process);
      if(undrivable != null)
      {
         return (new Verdict(Reason.UNDRIVABLE, "process:undrivable", undrivable));
      }
      return (new Verdict(null, null, null));
   }



   /*******************************************************************************
    ** Whether a process is a table's own bulk edit or bulk delete.
    *******************************************************************************/
   public static boolean isTableBulkAction(QProcessMetaData process)
   {
      String table = process.getTableName();
      return (table != null && (process.getName().equals(table + BULK_EDIT_SUFFIX) || process.getName().equals(table + BULK_DELETE_SUFFIX)));
   }



   /*******************************************************************************
    ** Whether a screen of the application offers a process to a person: it is
    ** a table's action (it has a table), or it is placed in an app.
    *******************************************************************************/
   public static boolean offeredByAScreen(QInstance qInstance, QProcessMetaData process)
   {
      if(process.getTableName() != null)
      {
         return (true);
      }
      for(QAppMetaData app : qInstance.getApps() == null ? List.<QAppMetaData>of() : qInstance.getApps().values())
      {
         if(app.getChildren() != null && app.getChildren().stream().anyMatch(child -> child instanceof QProcessMetaData && process.getName().equals(child.getName())))
         {
            return (true);
         }
         if(app.getSections() != null && app.getSections().stream().anyMatch(section -> section.getProcesses() != null && section.getProcesses().contains(process.getName())))
         {
            return (true);
         }
      }
      return (false);
   }



   /*******************************************************************************
    ** What of a process's screens the assistant cannot present, in words, or
    ** null when it can present all of them.
    *******************************************************************************/
   public static String undrivable(QProcessMetaData process)
   {
      for(QFrontendStepMetaData step : frontendSteps(process))
      {
         String label = step.getLabel() == null ? step.getName() : step.getLabel();
         for(QFrontendComponentMetaData component : step.getComponents() == null ? List.<QFrontendComponentMetaData>of() : step.getComponents())
         {
            if(component.getType() == null || !DRIVABLE.contains(component.getType()))
            {
               return ("its step \"" + label + "\" shows " + words(component.getType()) + ", which the assistant cannot present");
            }
         }
         for(QFieldMetaData field : step.getFormFields() == null ? List.<QFieldMetaData>of() : step.getFormFields())
         {
            if(field.getType() == QFieldType.BLOB && !has(step, QComponentType.BULK_EDIT_FORM))
            {
               return ("its step \"" + label + "\" needs a file upload");
            }
            if(field.getType() == QFieldType.PASSWORD && field.getIsRequired())
            {
               return ("its step \"" + label + "\" needs a password, which the assistant never handles");
            }
         }
      }
      return (null);
   }



   /*******************************************************************************
    ** A process's screens, in the order of its steps.
    *******************************************************************************/
   public static List<QFrontendStepMetaData> frontendSteps(QProcessMetaData process)
   {
      List<QStepMetaData> steps = process.getStepList() == null ? List.of() : process.getStepList();
      return (steps.stream().filter(QFrontendStepMetaData.class::isInstance).map(QFrontendStepMetaData.class::cast).toList());
   }



   /*******************************************************************************
    ** Whether a screen has a component of a type.
    *******************************************************************************/
   public static boolean has(QFrontendStepMetaData step, QComponentType type)
   {
      return (step != null && step.getComponents() != null && step.getComponents().stream().anyMatch(component -> component.getType() == type));
   }



   /*******************************************************************************
    ** Whether a screen is the last step of its process (nothing runs after it).
    *******************************************************************************/
   public static boolean isLastStep(QProcessMetaData process, String stepName)
   {
      List<QStepMetaData> steps = process.getStepList() == null ? List.of() : process.getStepList();
      return (!steps.isEmpty() && steps.get(steps.size() - 1).getName().equals(stepName));
   }



   /*******************************************************************************
    ** Whether a screen is the first step of its process (nothing runs before it).
    *******************************************************************************/
   public static boolean isFirstStep(QProcessMetaData process, String stepName)
   {
      List<QStepMetaData> steps = process.getStepList() == null ? List.of() : process.getStepList();
      return (!steps.isEmpty() && steps.get(0).getName().equals(stepName));
   }



   /*******************************************************************************
    ** A component type in words.
    *******************************************************************************/
   private static String words(QComponentType type)
   {
      if(type == null)
      {
         return ("a component the assistant does not know");
      }
      return (switch(type)
      {
         case DOWNLOAD_FORM -> "a file download";
         case GOOGLE_DRIVE_SELECT_FOLDER -> "a folder picker";
         case WIDGET -> "an embedded widget";
         case HTML -> "custom content";
         case BULK_LOAD_FILE_MAPPING_FORM, BULK_LOAD_VALUE_MAPPING_FORM, BULK_LOAD_PROFILE_FORM -> "a bulk load form (use the bulk load tools)";
         default -> "a component the assistant does not know";
      });
   }
}
