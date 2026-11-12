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
import java.util.TreeSet;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.access.DataAccessService;
import com.kingsrook.qqq.backend.core.actions.permissions.PermissionsHelper;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunProcessInput;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.session.QSession;


/*******************************************************************************
 ** The reviewed list of processes the assistant can run, for a host's own
 ** build.
 **
 ** By default a process the signed-in person may run can be run through the
 ** assistant, once that person confirmed it on a card. A default that opens
 ** needs a gate: a process an application adds, or one that arrives with an
 ** upgraded QBit, would become runnable through the assistant without anybody
 ** having decided so. This class is that gate. A host commits the list of
 ** runnable processes as a file and asserts it in a test of its own:
 **
 **    RunnableProcessReview.assertReviewed(qInstance, session, Path.of("src/test/resources/assistant-runnable-processes.txt"));
 **
 ** The test fails when the list differs from the file, and says which
 ** processes are new (or gone). Somebody then reads the difference and either
 ** accepts the process (adds its line to the file) or keeps the assistant away
 ** from it: QPermissionRules.withDeniedClients(Set.of("assistant")) on the
 ** process, ClientChannelsMetaData for a process of somebody else's, or
 ** AssistantQBitConfig.withProcessAccess(name, DataAccessMode.NONE). No
 ** process becomes runnable by the assistant without a reviewed line in
 ** version control.
 **
 ** The list is what versioned code allows: the same rules the tools apply
 ** ({@link ProcessRunnability}), with the data access the code declares and no
 ** administrator's row (a row can only narrow it, and a build has no
 ** database). It needs the instance with the assistant QBit produced, and no
 ** server.
 **
 ** For whom: pass the session of a person with the permissions of the roles
 ** to review (as the host's own tests build one), and the list is what that
 ** person could run through the assistant. Pass null and it is every process
 ** anybody could: the list for a person who holds every permission, which is
 ** the one to commit when in doubt.
 **
 ** The file has one process name per line, sorted; blank lines and lines that
 ** start with # are ignored, so a line can carry the reason it was accepted.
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
    ** The names of the processes that can be run through the assistant, sorted.
    **
    ** @param qInstance the host's instance, with the assistant QBit produced
    ** @param person    a person's session, for what that person could run; null
    **                  for what a person with every permission could
    *******************************************************************************/
   public static List<String> runnableProcesses(QInstance qInstance, QSession person)
   {
      AssistantRuntime runtime = AssistantRuntime.of(qInstance);
      if(runtime == null)
      {
         throw (new IllegalStateException("The instance has no assistant QBit: produce it before reviewing its runnable processes."));
      }
      DataAccessService dataAccess    = runtime.getDataAccessService();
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
            if(!ProcessRunnability.of(qInstance, name, dataAccess::forProcessInCode, dataAccess::forTableInCode).runnable())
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
    ** Fail (AssertionError) unless the processes that can be run through the
    ** assistant are exactly the ones in the committed file.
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
    ** Fail (AssertionError) unless the processes that can be run through the
    ** assistant are exactly the reviewed ones.
    **
    ** @param reviewed the reviewed names; blank lines and # comments ignored
    *******************************************************************************/
   public static void assertReviewed(QInstance qInstance, QSession person, List<String> reviewed)
   {
      assertReviewed(qInstance, person, reviewed, "the reviewed list");
   }



   /*******************************************************************************
    ** The lines of a reviewed file, for a host that writes it the first time.
    *******************************************************************************/
   public static String render(List<String> runnable)
   {
      return ("# Processes the assistant can run for a person who may run them, after that person confirms.\n"
         + "# Reviewed by hand: a new line here is a decision. See RunnableProcessReview.\n"
         + String.join("\n", runnable) + (runnable.isEmpty() ? "" : "\n"));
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
      List<String> runnable = runnableProcesses(qInstance, person);
      List<String> added    = runnable.stream().filter(name -> !accepted.contains(name)).toList();
      List<String> gone     = accepted.stream().filter(name -> !runnable.contains(name)).toList();
      if(added.isEmpty() && gone.isEmpty())
      {
         return;
      }
      StringBuilder message = new StringBuilder("The processes the assistant can run differ from " + where + ".\n");
      if(!added.isEmpty())
      {
         message.append("Runnable through the assistant, and not reviewed:\n");
         added.forEach(name -> message.append("  + ").append(name).append('\n'));
         message.append("For each: accept it (add its line to the list), or keep the assistant away from it: QPermissionRules.withDeniedClients(Set.of(\"assistant\")) on the process, "
            + "ClientChannelsMetaData for a process that is not yours, or AssistantQBitConfig.withProcessAccess(name, DataAccessMode.NONE).\n");
      }
      if(!gone.isEmpty())
      {
         message.append("Reviewed, and no longer runnable through the assistant (remove the line):\n");
         gone.forEach(name -> message.append("  - ").append(name).append('\n'));
      }
      throw (new AssertionError(message.toString()));
   }
}
