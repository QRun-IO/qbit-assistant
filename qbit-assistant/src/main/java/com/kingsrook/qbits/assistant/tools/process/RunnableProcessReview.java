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


import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.access.DataAccessService;
import com.kingsrook.qqq.backend.core.actions.permissions.PermissionsHelper;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunProcessInput;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.session.QSession;


/*******************************************************************************
 ** The reviewed list of processes the assistant can run, checked in a host's
 ** own build.
 **
 ** What runs is decided when the application runs, by the list the host
 ** registered (AssistantQBitConfig.withReviewedProcesses, or
 ** withReviewedProcessesResource for a file on the classpath): the assistant
 ** runs a listed process and a table's own bulk edit and bulk delete, and no
 ** other; a host that registered no list has only those two. This class does
 ** not decide that. It is how a host notices that its list and its
 ** application drifted apart: a process was added (by the application, or by
 ** an upgraded QBit) that could be run through the assistant if it were
 ** listed, or a listed process is gone or can no longer be run.
 **
 ** A host commits the list as a file, registers that file, and asserts it in
 ** a test of its own:
 **
 **    config.withReviewedProcessesResource("assistant-runnable-processes.txt");
 **    ...
 **    RunnableProcessReview.assertReviewed(qInstance, session, Path.of("src/main/resources/assistant-runnable-processes.txt"));
 **
 ** The test fails, and names each process, when:
 ** - a process could be run through the assistant and is not in the file.
 **   Somebody then decides: accept it (add its line, which also registers
 **   it), or say in code that the assistant stays away from it:
 **   QPermissionRules.withDeniedClients(Set.of("assistant")) on the process,
 **   ClientChannelsMetaData for a process of somebody else's, or
 **   AssistantQBitConfig.withProcessAccess(name, DataAccessMode.NONE). Until
 **   then the process is not runnable: an unlisted process never is.
 ** - a line of the file names a process that is gone, or that a rule keeps
 **   the assistant from.
 ** - the file and the list registered for the application differ, or the
 **   file names processes and no list is registered: what was reviewed would
 **   not be what runs.
 **
 ** What "could be run" means here is what versioned code allows: the rules
 ** the tools apply ({@link ProcessRunnability}), with the data access the code
 ** declares and no administrator's row (a row can only narrow it, and a build
 ** has no database). It needs the instance with the assistant QBit produced,
 ** and no server.
 **
 ** For whom: pass the session of a person with the permissions of the roles
 ** to review (as the host's own tests build one), and the answer is for that
 ** person. Pass null and it is for a person who holds every permission, which
 ** is the one to commit when in doubt.
 **
 ** The file has one process name per line, sorted; blank lines and lines that
 ** start with # are ignored, so a line can carry the reason it was accepted.
 ** A table's own bulk edit and bulk delete need no line (one is accepted).
 *******************************************************************************/
public final class RunnableProcessReview
{
   /*******************************************************************************
    ** Static use only.
    *******************************************************************************/
   private RunnableProcessReview()
   {
   }



   /*******************************************************************************
    ** The names of the processes the assistant runs, sorted: with the list the
    ** host registered, as versioned code has it.
    **
    ** @param qInstance the host's instance, with the assistant QBit produced
    ** @param person    a person's session, for what that person could run; null
    **                  for what a person with every permission could
    *******************************************************************************/
   public static List<String> runnableProcesses(QInstance qInstance, QSession person)
   {
      return (processes(qInstance, person, true));
   }



   /*******************************************************************************
    ** The names of the processes that could be run through the assistant if
    ** the host listed them, sorted: what a host reads to decide its list. A
    ** table's own bulk edit and bulk delete are among them; they run without a
    ** line.
    *******************************************************************************/
   public static List<String> reviewableProcesses(QInstance qInstance, QSession person)
   {
      return (processes(qInstance, person, false));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static List<String> processes(QInstance qInstance, QSession person, boolean listed)
   {
      DataAccessService dataAccess    = dataAccess(qInstance);
      QInstance         priorInstance = QContext.getQInstance();
      QSession          priorSession  = QContext.getQSession();
      TreeSet<String>   names         = new TreeSet<>();
      try
      {
         if(person != null)
         {
            QContext.init(qInstance, person);
         }
         for(String name : qInstance.getProcesses().keySet())
         {
            ProcessRunnability.Verdict verdict = listed ? ProcessRunnability.of(qInstance, name, dataAccess::forProcessInCode, dataAccess::forTableInCode, dataAccess.reviewedProcesses())
               : ProcessRunnability.ifReviewed(qInstance, name, dataAccess::forProcessInCode, dataAccess::forTableInCode);
            if(!verdict.runnable())
            {
               continue;
            }
            if(person == null || PermissionsHelper.hasProcessPermission(new RunProcessInput(), name))
            {
               names.add(name);
            }
         }
      }
      finally
      {
         if(person != null)
         {
            if(priorInstance != null && priorSession != null)
            {
               QContext.init(priorInstance, priorSession);
            }
            else
            {
               QContext.clear();
            }
         }
      }
      return (new ArrayList<>(names));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static DataAccessService dataAccess(QInstance qInstance)
   {
      AssistantRuntime runtime = AssistantRuntime.of(qInstance);
      if(runtime == null)
      {
         throw (new IllegalStateException("The instance has no assistant QBit: produce it before reviewing its runnable processes."));
      }
      return (runtime.getDataAccessService());
   }



   /*******************************************************************************
    ** Fail (AssertionError) unless the processes that could be run through the
    ** assistant are exactly the ones in the committed file, and the file is
    ** the list the application registered.
    **
    ** @param reviewedFile the host's committed list; a missing file is an
    **                     empty list, so the first run says what to put in it
    *******************************************************************************/
   public static void assertReviewed(QInstance qInstance, QSession person, Path reviewedFile) throws IOException
   {
      List<String> lines = Files.exists(reviewedFile) ? Files.readAllLines(reviewedFile, StandardCharsets.UTF_8) : List.of();
      assertReviewed(qInstance, person, lines, String.valueOf(reviewedFile));
   }



   /*******************************************************************************
    ** Fail (AssertionError) unless the processes that could be run through the
    ** assistant are exactly the reviewed ones, and the reviewed ones are the
    ** list the application registered.
    **
    ** @param reviewed the reviewed names; blank lines and # comments ignored
    *******************************************************************************/
   public static void assertReviewed(QInstance qInstance, QSession person, List<String> reviewed)
   {
      assertReviewed(qInstance, person, reviewed, "the reviewed list");
   }



   /*******************************************************************************
    ** The lines of a reviewed file, for a host that writes it the first time
    ** (from {@link #reviewableProcesses}, less the ones it does not accept).
    *******************************************************************************/
   public static String render(List<String> reviewed)
   {
      return ("# Processes the assistant can run for a person who may run them, after that person confirms.\n"
         + "# Reviewed by hand: a new line here is a decision. Register this file with\n"
         + "# AssistantQBitConfig.withReviewedProcessesResource. See RunnableProcessReview.\n"
         + String.join("\n", reviewed) + (reviewed.isEmpty() ? "" : "\n"));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void assertReviewed(QInstance qInstance, QSession person, List<String> reviewed, String where)
   {
      TreeSet<String> accepted = new TreeSet<>();
      for(String line : reviewed == null ? List.<String>of() : reviewed)
      {
         String name = line == null ? "" : line.strip();
         if(!name.isEmpty() && !name.startsWith("#"))
         {
            accepted.add(name);
         }
      }
      List<String> reviewable = reviewableProcesses(qInstance, person);
      List<String> added      = reviewable.stream().filter(name -> !accepted.contains(name) && !isTableBulkAction(qInstance, name)).toList();
      List<String> gone       = accepted.stream().filter(name -> !reviewable.contains(name)).toList();

      ///////////////////////////////////////////////////////////////////////
      // what was reviewed is what runs only when the application          //
      // registered this same list                                         //
      ///////////////////////////////////////////////////////////////////////
      Set<String>  registered    = dataAccess(qInstance).reviewedProcesses();
      List<String> notRegistered = accepted.stream().filter(name -> !isTableBulkAction(qInstance, name) && (registered == null || !registered.contains(name))).toList();
      List<String> notReviewed   = registered == null ? List.of() : new TreeSet<>(registered).stream().filter(name -> !accepted.contains(name) && !isTableBulkAction(qInstance, name)).toList();
      if(added.isEmpty() && gone.isEmpty() && notRegistered.isEmpty() && notReviewed.isEmpty())
      {
         return;
      }
      StringBuilder message = new StringBuilder("The processes the assistant can run differ from " + where + ".\n");
      if(!added.isEmpty())
      {
         message.append("Could be run through the assistant, and not reviewed (not runnable until listed):\n");
         added.forEach(name -> message.append("  + ").append(name).append('\n'));
         message.append("For each: accept it (add its line to the list), or say in code that the assistant stays away from it: QPermissionRules.withDeniedClients(Set.of(\"assistant\")) on the process, "
            + "ClientChannelsMetaData for a process that is not yours, or AssistantQBitConfig.withProcessAccess(name, DataAccessMode.NONE).\n");
      }
      if(!gone.isEmpty())
      {
         message.append("Reviewed, and gone or no longer runnable through the assistant (remove the line):\n");
         gone.forEach(name -> message.append("  - ").append(name).append('\n'));
      }
      if(!notRegistered.isEmpty())
      {
         message.append(registered == null ? "Reviewed, but the application registered no list, so the assistant runs none of them (AssistantQBitConfig.withReviewedProcessesResource):\n"
            : "Reviewed, and not on the list the application registered (AssistantQBitConfig.withReviewedProcesses):\n");
         notRegistered.forEach(name -> message.append("  ? ").append(name).append('\n'));
      }
      if(!notReviewed.isEmpty())
      {
         message.append("On the list the application registered, and not reviewed here:\n");
         notReviewed.forEach(name -> message.append("  ! ").append(name).append('\n'));
      }
      throw (new AssertionError(message.toString()));
   }



   /*******************************************************************************
    ** Whether a name is a table's own bulk edit or bulk delete, which runs
    ** without a line.
    *******************************************************************************/
   private static boolean isTableBulkAction(QInstance qInstance, String name)
   {
      return (qInstance.getProcess(name) != null && ProcessRunnability.isTableBulkAction(qInstance.getProcess(name)));
   }
}
