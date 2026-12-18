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


import java.util.List;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCheck;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.tools.registry.ToolKind;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;


/*******************************************************************************
 ** search_knowledge ({@link KnowledgeTool}) as a registered tool.
 ** KnowledgeTool keeps all of its behaviour.
 *******************************************************************************/
public class KnowledgeToolFamily implements ToolFamily
{
   private static final List<ToolCheck> CHECKS = List.of(ToolCheck.TOOL_SWITCH, ToolCheck.DATA_ACCESS, ToolCheck.CLASSIFICATION, ToolCheck.PERSON_PERMISSIONS, ToolCheck.FIELD_EXPOSURE);

   private final KnowledgeTool knowledgeTool;



   /*******************************************************************************
    ** The knowledge tool is handed over by the runtime that made it; nothing
    ** outside this package can reach it to run it around the service.
    *******************************************************************************/
   public KnowledgeToolFamily(KnowledgeTool knowledgeTool)
   {
      this.knowledgeTool = knowledgeTool;
   }



   /*******************************************************************************
    ** The knowledge tool, for this package (and its tests).
    *******************************************************************************/
   KnowledgeTool knowledgeTool()
   {
      return (knowledgeTool);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   public List<AssistantTool> tools(AssistantRuntime runtime)
   {
      return (List.of(new Tool(runtime, knowledgeTool)));
   }



   /*******************************************************************************
    ** The knowledge search.
    *******************************************************************************/
   private static final class Tool implements AssistantTool
   {
      private final AssistantRuntime runtime;
      private final KnowledgeTool    tool;



      /*******************************************************************************
       **
       *******************************************************************************/
      private Tool(AssistantRuntime runtime, KnowledgeTool tool)
      {
         this.runtime = runtime;
         this.tool = tool;
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String name()
      {
         return (KnowledgeTool.NAME);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ToolKind kind()
      {
         return (ToolKind.READ);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<ToolCheck> checks()
      {
         return (CHECKS);
      }



      /*******************************************************************************
       ** Offered to a person who can read an enabled source's table on screen.
       *******************************************************************************/
      @Override
      public ModelToolDefinition definition(ToolOffer offer)
      {
         return (tool.offered(offer.policy(), offer.session(), offer.turnId()) ? tool.definition() : null);
      }



      /*******************************************************************************
       ** Every hit is read again through the UI API with the person's session.
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         return (request.inPersonsContext(runtime.getQInstance(), () -> ToolCallOutcome.of(tool.execute(request.context(), request.toolCallId(), request.input(),
            request.scope().classification(), request.scope().conversationId(), request.scope().turnId()))));
      }



      /*******************************************************************************
       ** The operation each hit is read with.
       *******************************************************************************/
      @Override
      public String operationWithoutDetail()
      {
         return ("GET /table/{tableName}/{primaryKey}");
      }
   }
}
