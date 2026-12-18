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

package com.kingsrook.qbits.assistant.tools;


import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.access.AccessExplainer;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ConfirmedToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCheck;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.tools.registry.ToolKind;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;
import com.kingsrook.qbits.assistant.tools.registry.ToolRegistry;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.logging.QLogger;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import static com.kingsrook.qbits.assistant.tools.registry.ToolCheck.CONFIRMATION;
import static com.kingsrook.qbits.assistant.tools.registry.ToolCheck.DATA_ACCESS;
import static com.kingsrook.qbits.assistant.tools.registry.ToolCheck.FIELD_EXPOSURE;
import static com.kingsrook.qbits.assistant.tools.registry.ToolCheck.PERSON_PERMISSIONS;
import static com.kingsrook.qbits.assistant.tools.registry.ToolCheck.SPECD_OPERATION;
import static com.kingsrook.qbits.assistant.tools.registry.ToolCheck.TOOL_SWITCH;
import static com.kingsrook.qqq.backend.core.logging.LogUtils.logPair;


/*******************************************************************************
 ** The UI API data tools ({@link UiApiToolbox}, with the analysis tools it
 ** carries) as registered tools: one per operation the toolbox knows. The
 ** toolbox keeps all of their behaviour; this class only says which tools
 ** there are and hands each call to it.
 *******************************************************************************/
public class UiApiToolFamily implements ToolFamily
{
   private static final QLogger LOG = QLogger.getLogger(UiApiToolFamily.class);

   private static final Object WRITABLE_TABLES = new Object();

   private static final List<ToolCheck> READ_THEN_EXPOSE  = List.of(TOOL_SWITCH, SPECD_OPERATION, DATA_ACCESS, PERSON_PERMISSIONS, FIELD_EXPOSURE);
   private static final List<ToolCheck> EXPOSE_THEN_READ  = List.of(TOOL_SWITCH, SPECD_OPERATION, DATA_ACCESS, FIELD_EXPOSURE, PERSON_PERMISSIONS);
   private static final List<ToolCheck> PROPOSED_WRITE    = List.of(TOOL_SWITCH, SPECD_OPERATION, DATA_ACCESS, FIELD_EXPOSURE, CONFIRMATION, PERSON_PERMISSIONS);

   ///////////////////////////////////////////////////////////////////////////
   // the checks of each tool, in the order the toolbox first applies them   //
   ///////////////////////////////////////////////////////////////////////////
   private static final Map<String, List<ToolCheck>> CHECKS = Map.ofEntries(
      Map.entry(UiApiToolbox.LIST_TABLES, List.of(TOOL_SWITCH, SPECD_OPERATION, PERSON_PERMISSIONS, DATA_ACCESS)),
      Map.entry(UiApiToolbox.DESCRIBE_TABLE, READ_THEN_EXPOSE),
      Map.entry(UiApiToolbox.QUERY_RECORDS, EXPOSE_THEN_READ),
      Map.entry(UiApiToolbox.COUNT_RECORDS, EXPOSE_THEN_READ),
      Map.entry(UiApiToolbox.GET_RECORD, READ_THEN_EXPOSE),
      Map.entry(UiApiToolbox.SEARCH_RECORDS, EXPOSE_THEN_READ),
      Map.entry(UiApiToolbox.RENDER_WIDGET, List.of(TOOL_SWITCH, SPECD_OPERATION, DATA_ACCESS, PERSON_PERMISSIONS)),
      Map.entry(UiApiToolbox.RECORD_HISTORY, READ_THEN_EXPOSE),
      Map.entry(FileTools.READ_FILE, EXPOSE_THEN_READ),
      Map.entry(UiApiToolbox.CREATE_RECORD, PROPOSED_WRITE),
      Map.entry(UiApiToolbox.UPDATE_RECORD, PROPOSED_WRITE),
      Map.entry(UiApiToolbox.DELETE_RECORD, PROPOSED_WRITE),
      Map.entry(AnalysisTools.ANALYZE_RECORDS, EXPOSE_THEN_READ),
      Map.entry(AnalysisTools.SAVE_ANALYSIS, List.of(TOOL_SWITCH, SPECD_OPERATION, DATA_ACCESS, FIELD_EXPOSURE, PERSON_PERMISSIONS, CONFIRMATION)));

   private final UiApiToolbox toolbox;



   /*******************************************************************************
    ** The toolbox is handed over by the runtime that made it; nothing outside
    ** this package can reach it to run a tool around the service.
    *******************************************************************************/
   public UiApiToolFamily(UiApiToolbox toolbox)
   {
      this.toolbox = toolbox;
   }



   /*******************************************************************************
    ** The tables the person of an offer may change through the assistant now:
    ** those the UI API says that person may create, edit or delete records in
    ** (GET /metaData, asked as the person: the answer the screens get) and
    ** whose data access allows writes. Worked out once per offer.
    **
    ** The write tools are offered to a person only when this is not empty, so
    ** they follow the person's own permissions with no settings row, and a
    ** person who may change nothing is not offered them. When the UI API
    ** cannot be asked, or does not answer within the time one tool call may
    ** take (toolCallTimeoutSeconds), the answer is "none": no write tool is
    ** offered, and the question never holds up the answer it is asked for.
    *******************************************************************************/
   public static Set<String> writableTables(AssistantRuntime runtime, ToolOffer offer)
   {
      return (offer.once(WRITABLE_TABLES, () ->
      {
         Set<String> writable = new TreeSet<>();
         if(offer.session() == null || offer.session().getUuid() == null)
         {
            return (writable);
         }
         Future<List<AccessExplainer.TableAccess>> asked = null;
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
                  return (runtime.getAccessExplainer().explain(offer.session().getUuid(), offer.credentials(), offer.policy(), null, null, offer.turnId()));
               }
               finally
               {
                  QContext.clear();
               }
            });
            for(AccessExplainer.TableAccess table : asked.get(seconds == null ? 60 : seconds, TimeUnit.SECONDS))
            {
               if(table.mode().allowsWrite() && table.uiVisible() && (table.uiInsert() || table.uiEdit() || table.uiDelete()))
               {
                  writable.add(table.table());
               }
            }
         }
         catch(InterruptedException e)
         {
            Thread.currentThread().interrupt();
            asked.cancel(true);
            writable.clear();
         }
         catch(TimeoutException | ExecutionException | RuntimeException e)
         {
            if(asked != null)
            {
               asked.cancel(true);
            }
            LOG.warn("Could not ask the UI API what the person may change; offering no write tool (fail closed)", logPair("errorClass", e.getClass().getSimpleName()));
            writable.clear();
         }
         return (writable);
      }));
   }



   /*******************************************************************************
    ** The toolbox, for this package (and its tests).
    *******************************************************************************/
   UiApiToolbox toolbox()
   {
      return (toolbox);
   }



   /*******************************************************************************
    ** One tool per operation of the toolbox (the optional extensions' included;
    ** whether a host has them is decided when the tool is offered).
    *******************************************************************************/
   @Override
   public List<AssistantTool> tools(AssistantRuntime runtime)
   {
      TreeSet<String> names = new TreeSet<>(UiApiToolbox.OPERATIONS.keySet());
      names.addAll(UiApiToolbox.EXTENSION_OPERATIONS.keySet());

      List<AssistantTool> tools = new ArrayList<>();
      for(String name : names)
      {
         tools.add(new Tool(runtime, toolbox, name));
      }
      return (tools);
   }



   /*******************************************************************************
    ** One UI API data tool.
    *******************************************************************************/
   private static final class Tool implements AssistantTool
   {
      private final AssistantRuntime runtime;
      private final UiApiToolbox     toolbox;
      private final String           name;



      /*******************************************************************************
       **
       *******************************************************************************/
      private Tool(AssistantRuntime runtime, UiApiToolbox toolbox, String name)
      {
         this.runtime = runtime;
         this.toolbox = toolbox;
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
       ** The record writes and save_analysis propose; everything else reads.
       *******************************************************************************/
      @Override
      public ToolKind kind()
      {
         return (UiApiToolbox.WRITE_TOOLS.contains(name) || AnalysisTools.WRITE_TOOLS.contains(name) ? ToolKind.PROPOSE : ToolKind.READ);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<ToolCheck> checks()
      {
         return (CHECKS.get(name));
      }



      /*******************************************************************************
       ** The toolbox's definitions for the policy are built once per offer (the
       ** write tools only when the person may change some table: see
       ** {@link UiApiToolFamily#writableTables}).
       *******************************************************************************/
      @Override
      public ModelToolDefinition definition(ToolOffer offer)
      {
         Map<String, ModelToolDefinition> offered = offer.once(UiApiToolFamily.class, () ->
         {
            Map<String, ModelToolDefinition> byName = new HashMap<>();
            ///////////////////////////////////////////////////////////////////
            // what the person may change is asked only when the policy lets //
            // a tool that needs the answer be offered at all                //
            ///////////////////////////////////////////////////////////////////
            boolean asks = offer.allows(AnalysisTools.SAVE_ANALYSIS) || UiApiToolbox.WRITE_TOOLS.stream().anyMatch(offer::allows);
            for(ModelToolDefinition definition : toolbox.definitions(offer.policy(), asks ? writableTables(runtime, offer) : Set.of()))
            {
               byName.put(definition.getName(), definition.withStrict(ToolRegistry.isStrict(runtime.getConfig(), definition.getName(), true)));
            }
            return (byName);
         });
         return (offered.get(name));
      }



      /*******************************************************************************
       ** The log keeps what was read of a file, never the file's content.
       *******************************************************************************/
      @Override
      public String forLog(String json)
      {
         return (FileTools.READ_FILE.equals(name) ? FileTools.forLog(json) : json);
      }



      /*******************************************************************************
       ** A /qqq/v1 call with the person's session.
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         return (request.inPersonsContext(runtime.getQInstance(), () ->
            ToolCallOutcome.of(toolbox.execute(request.context(), request.toolCallId(), request.toolName(), request.input()))));
      }



      /*******************************************************************************
       ** A saved analysis and its schedule are created as, and emailed to, the
       ** person who confirms; every other name goes to the record write, which
       ** refuses a tool that is not one.
       *******************************************************************************/
      @Override
      public UiApiToolbox.Outcome executeConfirmed(ConfirmedToolCall call)
      {
         if(AnalysisTools.WRITE_TOOLS.contains(name))
         {
            return (toolbox.executeConfirmedAnalysis(call.context(), call.toolCallId(), call.toolName(), call.values(), call.userId()));
         }
         return (toolbox.executeConfirmedWrite(call.context(), call.toolCallId(), call.toolName(), call.tableName(), call.recordId(), call.values(), call.recordVersion()));
      }
   }
}
