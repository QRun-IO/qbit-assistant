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

package com.kingsrook.qbits.assistant.tools.bulkload;


import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.AssistantRuntime;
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


/*******************************************************************************
 ** The bulk-load tools ({@link BulkLoadTools}) as registered tools.
 ** BulkLoadTools keeps all of their behaviour; this class only says which
 ** tools there are and hands each call to it.
 *******************************************************************************/
public class BulkLoadToolFamily implements ToolFamily
{
   private static final List<String> NAMES = List.of(BulkLoadTools.LIST, BulkLoadTools.DESCRIBE, BulkLoadTools.ATTACH, BulkLoadTools.SUGGEST, BulkLoadTools.DRY_RUN,
      BulkLoadTools.SAVE, BulkLoadTools.RUN);

   private static final List<ToolCheck> READ_CHECKS    = List.of(ToolCheck.TOOL_SWITCH, ToolCheck.DATA_ACCESS, ToolCheck.PERSON_PERMISSIONS);
   private static final List<ToolCheck> PROPOSE_CHECKS = List.of(ToolCheck.TOOL_SWITCH, ToolCheck.DATA_ACCESS, ToolCheck.CONFIRMATION, ToolCheck.PERSON_PERMISSIONS);

   private final BulkLoadTools bulkLoadTools;
   private final UiApiToolbox  toolbox;



   /*******************************************************************************
    ** The bulk-load tools, and the data toolbox (which knows whether any table
    ** is writable), are handed over by the runtime that made them; nothing
    ** outside this package can reach them to run a tool around the service.
    *******************************************************************************/
   public BulkLoadToolFamily(BulkLoadTools bulkLoadTools, UiApiToolbox toolbox)
   {
      this.bulkLoadTools = bulkLoadTools;
      this.toolbox = toolbox;
   }



   /*******************************************************************************
    ** The bulk-load tools, for this package (and its tests).
    *******************************************************************************/
   BulkLoadTools bulkLoadTools()
   {
      return (bulkLoadTools);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   public List<AssistantTool> tools(AssistantRuntime runtime)
   {
      List<AssistantTool> tools = new ArrayList<>();
      for(String name : NAMES)
      {
         tools.add(new Tool(runtime, bulkLoadTools, toolbox, name));
      }
      return (tools);
   }



   /*******************************************************************************
    ** One bulk-load tool.
    *******************************************************************************/
   private static final class Tool implements AssistantTool
   {
      private final AssistantRuntime runtime;
      private final BulkLoadTools    bulkLoadTools;
      private final UiApiToolbox     toolbox;
      private final String           name;



      /*******************************************************************************
       **
       *******************************************************************************/
      private Tool(AssistantRuntime runtime, BulkLoadTools bulkLoadTools, UiApiToolbox toolbox, String name)
      {
         this.runtime = runtime;
         this.bulkLoadTools = bulkLoadTools;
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
       ** Saving a profile and running a load propose; the rest read.
       *******************************************************************************/
      @Override
      public ToolKind kind()
      {
         return (BulkLoadTools.WRITE_TOOLS.contains(name) ? ToolKind.PROPOSE : ToolKind.READ);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<ToolCheck> checks()
      {
         return (BulkLoadTools.WRITE_TOOLS.contains(name) ? PROPOSE_CHECKS : READ_CHECKS);
      }



      /*******************************************************************************
       ** Offered where the instance has saved bulk load profiles; the definitions
       ** for the policy are built once per offer (the write tools only when some
       ** table allows writes).
       *******************************************************************************/
      @Override
      public ModelToolDefinition definition(ToolOffer offer)
      {
         Map<String, ModelToolDefinition> offered = offer.once(BulkLoadToolFamily.class, () ->
         {
            Map<String, ModelToolDefinition> byName = new HashMap<>();
            if(bulkLoadTools.offered())
            {
               for(ModelToolDefinition definition : bulkLoadTools.definitions(offer.policy(), toolbox.anyWritableTable()))
               {
                  byName.put(definition.getName(), definition);
               }
            }
            return (byName);
         });
         return (offered.get(name));
      }



      /*******************************************************************************
       ** /qqq/v1 calls with the person's session; the X-QQQ-AI-Route they send is
       ** the scope's (the turn's provider's HIPAA eligibility), never the model's.
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         return (request.inPersonsContext(runtime.getQInstance(), () ->
            ToolCallOutcome.of(bulkLoadTools.execute(request.context(), request.toolCallId(), request.toolName(), request.input(), request.scope().hipaaRoute()))));
      }



      /*******************************************************************************
       ** A confirmed save or run; the tools that propose nothing refuse.
       *******************************************************************************/
      @Override
      public UiApiToolbox.Outcome executeConfirmed(ConfirmedToolCall call)
      {
         if(!BulkLoadTools.WRITE_TOOLS.contains(name))
         {
            return (AssistantTool.super.executeConfirmed(call));
         }
         return (bulkLoadTools.executeConfirmed(call.context(), call.toolCallId(), call.toolName(), call.tableName(), call.values()));
      }



      /*******************************************************************************
       ** The log keeps the profile and the counts, not the file's values.
       *******************************************************************************/
      @Override
      public String forLog(String json)
      {
         return (BulkLoadTools.forLog(json));
      }
   }
}
