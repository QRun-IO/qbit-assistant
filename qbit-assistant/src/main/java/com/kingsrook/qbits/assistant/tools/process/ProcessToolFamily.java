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


import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.AssistantSecurity;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ConfirmedToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCheck;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.tools.registry.ToolKind;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.logging.QLogger;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import static com.kingsrook.qbits.assistant.tools.registry.ToolCheck.CONFIRMATION;
import static com.kingsrook.qbits.assistant.tools.registry.ToolCheck.DATA_ACCESS;
import static com.kingsrook.qbits.assistant.tools.registry.ToolCheck.PERSON_PERMISSIONS;
import static com.kingsrook.qbits.assistant.tools.registry.ToolCheck.SPECD_OPERATION;
import static com.kingsrook.qbits.assistant.tools.registry.ToolCheck.TOOL_SWITCH;
import static com.kingsrook.qqq.backend.core.logging.LogUtils.logPair;


/*******************************************************************************
 ** The process tools ({@link ProcessTools}) as registered tools. The tools
 ** keep all of their behaviour; this class says which tools there are, to
 ** whom they are offered, and hands each call to them.
 **
 ** They are offered to a person only when that person may run at least one
 ** process through the assistant now ({@link #runnableProcesses}); a person
 ** who may run none is offered none of the four.
 *******************************************************************************/
public class ProcessToolFamily implements ToolFamily
{
   private static final QLogger LOG = QLogger.getLogger(ProcessToolFamily.class);

   private static final Object RUNNABLE_PROCESSES = new Object();

   private static final List<ToolCheck> READ_CHECKS    = List.of(TOOL_SWITCH, SPECD_OPERATION, DATA_ACCESS, PERSON_PERMISSIONS);
   private static final List<ToolCheck> PROPOSE_CHECKS = List.of(TOOL_SWITCH, SPECD_OPERATION, DATA_ACCESS, PERSON_PERMISSIONS, CONFIRMATION);

   private final ProcessTools processTools;



   /*******************************************************************************
    ** The process tools are handed over by the runtime that made them; nothing
    ** outside this package can reach them to run a tool around the service.
    *******************************************************************************/
   public ProcessToolFamily(ProcessTools processTools)
   {
      this.processTools = processTools;
   }



   /*******************************************************************************
    ** The process tools, for this package (and its tests).
    *******************************************************************************/
   ProcessTools processTools()
   {
      return (processTools);
   }



   /*******************************************************************************
    ** The processes the person of an offer may run through the assistant now:
    ** those the UI API lists for that person with permission (GET /metaData,
    ** asked as the person: the answer the screens get) that can be run through
    ** the assistant at all. Worked out once per offer. When the UI API cannot
    ** be asked, or does not answer within the time one tool call may take
    ** (toolCallTimeoutSeconds), the answer is "none": no process tool is
    ** offered, and the question never holds up the answer it is asked for.
    *******************************************************************************/
   public static Set<String> runnableProcesses(AssistantRuntime runtime, ProcessTools processTools, ToolOffer offer)
   {
      return (offer.once(RUNNABLE_PROCESSES, () ->
      {
         if(offer.session() == null || offer.session().getUuid() == null)
         {
            return (Set.<String>of());
         }
         Future<Set<String>> asked = null;
         try
         {
            QInstance instance = QContext.getQInstance() == null ? runtime.getQInstance() : QContext.getQInstance();
            QSession  session  = QContext.getQSession() == null ? offer.session() : QContext.getQSession();
            Integer   seconds  = runtime.getConfig().getToolCallTimeoutSeconds();
            asked = runtime.getExecutor().submit(() ->
            {
               QContext.init(instance, session);
               try
               {
                  return (processTools.runnableNames(offer.session().getUuid(), offer.credentials(), offer.turnId()));
               }
               finally
               {
                  QContext.clear();
               }
            });
            return (asked.get(seconds == null ? 60 : seconds, TimeUnit.SECONDS));
         }
         catch(InterruptedException e)
         {
            Thread.currentThread().interrupt();
            asked.cancel(true);
            return (Set.<String>of());
         }
         catch(TimeoutException | ExecutionException | RuntimeException e)
         {
            if(asked != null)
            {
               asked.cancel(true);
            }
            LOG.warn("Could not ask the UI API which processes the person may run; offering no process tool (fail closed)", logPair("errorClass", e.getClass().getSimpleName()));
            return (Set.<String>of());
         }
      }));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   public List<AssistantTool> tools(AssistantRuntime runtime)
   {
      List<AssistantTool> tools = new ArrayList<>();
      for(String name : ProcessTools.NAMES)
      {
         tools.add(new Tool(runtime, processTools, name));
      }
      return (tools);
   }



   /*******************************************************************************
    ** One process tool.
    *******************************************************************************/
   private static final class Tool implements AssistantTool
   {
      private final AssistantRuntime runtime;
      private final ProcessTools     processTools;
      private final String           name;



      /*******************************************************************************
       **
       *******************************************************************************/
      private Tool(AssistantRuntime runtime, ProcessTools processTools, String name)
      {
         this.runtime = runtime;
         this.processTools = processTools;
         this.name = name;
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String name()
      {
         return (name);
      }



      /*******************************************************************************
       ** run_process proposes; the rest read.
       *******************************************************************************/
      @Override
      public ToolKind kind()
      {
         return (ProcessTools.WRITE_TOOLS.contains(name) ? ToolKind.PROPOSE : ToolKind.READ);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<ToolCheck> checks()
      {
         return (ProcessTools.WRITE_TOOLS.contains(name) ? PROPOSE_CHECKS : READ_CHECKS);
      }



      /*******************************************************************************
       ** Offered to a person who may run at least one process through the
       ** assistant; the definitions are built once per offer, and the person's
       ** processes are asked for only when the policy lets a process tool be
       ** offered at all.
       *******************************************************************************/
      @Override
      public ModelToolDefinition definition(ToolOffer offer)
      {
         Map<String, ModelToolDefinition> offered = offer.once(ProcessToolFamily.class, () ->
         {
            Map<String, ModelToolDefinition> byName = new HashMap<>();
            if(ProcessTools.NAMES.stream().anyMatch(offer::allows) && !runnableProcesses(runtime, processTools, offer).isEmpty())
            {
               for(ModelToolDefinition definition : processTools.definitions())
               {
                  if(offer.allows(definition.getName()))
                  {
                     byName.put(definition.getName(), definition);
                  }
               }
            }
            return (byName);
         });
         return (offered.get(name));
      }



      /*******************************************************************************
       ** /qqq/v1 calls with the person's session.
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         return (request.inPersonsContext(runtime.getQInstance(), () ->
            ToolCallOutcome.of(processTools.execute(request.context(), AssistantSecurity.userId(request.session()), request.toolCallId(), request.toolName(), request.input()))));
      }



      /*******************************************************************************
       ** A confirmed run, as the person who confirmed; the tools that propose
       ** nothing refuse.
       *******************************************************************************/
      @Override
      public UiApiToolbox.Outcome executeConfirmed(ConfirmedToolCall call)
      {
         if(!ProcessTools.WRITE_TOOLS.contains(name))
         {
            return (AssistantTool.super.executeConfirmed(call));
         }
         return (processTools.executeConfirmed(call.context(), call.userId(), call.toolCallId(), call.toolName(), call.values()));
      }
   }
}
