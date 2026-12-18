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
import java.util.Map;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCheck;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.tools.registry.ToolKind;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;
import com.kingsrook.qbits.assistant.tools.registry.ToolRegistry;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;


/*******************************************************************************
 ** present_results ({@link PresentResultsTool}) as a registered tool.
 ** PresentResultsTool keeps all of its behaviour.
 *******************************************************************************/
public class PresentResultsToolFamily implements ToolFamily
{
   ///////////////////////////////////////////////////////////////////////////
   // the tables a presentation links to are checked against the metadata    //
   // the person's own session is given                                      //
   ///////////////////////////////////////////////////////////////////////////
   private static final List<ToolCheck> CHECKS = List.of(ToolCheck.PERSON_PERMISSIONS);



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   public List<AssistantTool> tools(AssistantRuntime runtime)
   {
      return (List.of(new Tool(runtime)));
   }



   /*******************************************************************************
    ** The presentation.
    *******************************************************************************/
   private static final class Tool implements AssistantTool
   {
      private final AssistantRuntime runtime;



      /*******************************************************************************
       **
       *******************************************************************************/
      private Tool(AssistantRuntime runtime)
      {
         this.runtime = runtime;
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String name()
      {
         return (PresentResultsTool.NAME);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ToolKind kind()
      {
         return (ToolKind.DISPLAY);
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
       ** Always offered: the policy's allowed tools do not switch it off.
       *******************************************************************************/
      @Override
      public ModelToolDefinition definition(ToolOffer offer)
      {
         return (PresentResultsTool.definition(ToolRegistry.isStrict(runtime.getConfig(), PresentResultsTool.NAME, true)));
      }



      /*******************************************************************************
       ** One presenter per scope (in chat: per turn), shared by its calls.
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         PresentResultsTool presenter = request.scope().state(PresentResultsTool.class, () -> new PresentResultsTool(runtime.getQInstance()));
         return (ToolCallOutcome.of(presenter.execute(request.context(), request.toolCallId(), request.input())));
      }



      /*******************************************************************************
       ** The log keeps the presentation that was shown (checked and cut to what
       ** the person may see), never the model's raw input; nothing for a call
       ** that showed nothing.
       *******************************************************************************/
      @Override
      public Map<String, Object> inputForLog(Map<String, Object> input, AiToolResult result)
      {
         return (AiToolOutcome.OK.equals(result.getOutcome()) && result.getRender() != null ? result.getRender() : Map.of());
      }
   }
}
