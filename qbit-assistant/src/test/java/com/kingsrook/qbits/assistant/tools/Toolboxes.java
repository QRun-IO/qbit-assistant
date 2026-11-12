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


import java.util.Map;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.actions.ai.DataClassification;


/*******************************************************************************
 ** The toolboxes of a runtime, for tests. Main code outside the tools
 ** packages cannot reach a toolbox (the runtime has no getter for one, and
 ** the entry points that run a tool are package-private); a test that checks
 ** what a toolbox does on its own, without the tool-call service in front of
 ** it, gets it here.
 *******************************************************************************/
public final class Toolboxes
{
   /*******************************************************************************
    ** Utility class.
    *******************************************************************************/
   private Toolboxes()
   {
   }



   /*******************************************************************************
    ** The runtime's UI API data toolbox.
    *******************************************************************************/
   public static UiApiToolbox data(AssistantRuntime runtime)
   {
      for(ToolFamily family : runtime.ownToolFamilies())
      {
         if(family instanceof UiApiToolFamily dataTools)
         {
            return (dataTools.toolbox());
         }
      }
      throw (new IllegalStateException("The runtime has no UI API tool family."));
   }



   /*******************************************************************************
    ** The runtime's knowledge tool.
    *******************************************************************************/
   public static KnowledgeTool knowledge(AssistantRuntime runtime)
   {
      for(ToolFamily family : runtime.ownToolFamilies())
      {
         if(family instanceof KnowledgeToolFamily knowledgeTools)
         {
            return (knowledgeTools.knowledgeTool());
         }
      }
      throw (new IllegalStateException("The runtime has no knowledge tool family."));
   }



   /*******************************************************************************
    ** Run a data tool straight on the toolbox, with no service in front of it.
    *******************************************************************************/
   public static UiApiToolbox.Outcome execute(AssistantRuntime runtime, UiApiToolbox.Context context, String toolCallId, String toolName, Map<String, Object> input)
   {
      return (data(runtime).execute(context, toolCallId, toolName, input));
   }



   /*******************************************************************************
    ** Run the knowledge search straight on the tool, with no service in front
    ** of it.
    *******************************************************************************/
   public static AiToolResult search(AssistantRuntime runtime, UiApiToolbox.Context context, String callId, Map<String, Object> input, DataClassification classification, Integer conversationId, Integer turnId)
   {
      return (knowledge(runtime).execute(context, callId, input, classification, conversationId, turnId));
   }
}
