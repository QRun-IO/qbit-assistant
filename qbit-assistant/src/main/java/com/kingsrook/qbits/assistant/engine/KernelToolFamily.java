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

package com.kingsrook.qbits.assistant.engine;


import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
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
import com.kingsrook.qqq.backend.core.actions.ai.AiToolCall;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolDefinition;


/*******************************************************************************
 ** The two tools that stay on the core AI tool kernel
 ** ({@link ContextBuilder#KERNEL_TOOLS}: navigate and search_help, which read
 ** no records) as registered tools. The kernel keeps all of their behaviour.
 **
 ** This family lives here, and the runtime names it, because nothing under
 ** the tools package may touch the kernel (ArchitectureTest).
 *******************************************************************************/
public class KernelToolFamily implements ToolFamily
{
   private static final List<ToolCheck> CHECKS = List.of(ToolCheck.TOOL_SWITCH, ToolCheck.KERNEL);



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   public List<AssistantTool> tools(AssistantRuntime runtime)
   {
      List<AssistantTool> tools = new ArrayList<>();
      for(String name : new TreeSet<>(ContextBuilder.KERNEL_TOOLS))
      {
         tools.add(new Tool(runtime, name));
      }
      return (tools);
   }



   /*******************************************************************************
    ** One kernel tool.
    *******************************************************************************/
   private static final class Tool implements AssistantTool
   {
      private final AssistantRuntime runtime;
      private final String           name;



      /*******************************************************************************
       **
       *******************************************************************************/
      private Tool(AssistantRuntime runtime, String name)
      {
         this.runtime = runtime;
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
       ** navigate only builds an /app link for the panel to open (the page
       ** enforces permission when it opens); search_help reads help text.
       *******************************************************************************/
      @Override
      public ToolKind kind()
      {
         return ("navigate".equals(name) ? ToolKind.DISPLAY : ToolKind.READ);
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
       ** The kernel's own definition, when the policy allows the tool.
       *******************************************************************************/
      @Override
      public ModelToolDefinition definition(ToolOffer offer)
      {
         Map<String, ModelToolDefinition> offered = offer.once(KernelToolFamily.class, () ->
         {
            Map<String, ModelToolDefinition> byName = new HashMap<>();
            for(AiToolDefinition definition : runtime.getKernel().getToolDefinitions())
            {
               if(ContextBuilder.KERNEL_TOOLS.contains(definition.getName()) && offer.allows(definition.getName()))
               {
                  byName.put(definition.getName(), new ModelToolDefinition()
                     .withName(definition.getName())
                     .withDescription(definition.getDescription())
                     .withInputSchema(definition.getInputSchema())
                     .withStrict(ToolRegistry.isStrict(runtime.getConfig(), definition.getName(), !Boolean.FALSE.equals(definition.getStrict()))));
               }
            }
            return (byName);
         });
         return (offered.get(name));
      }



      /*******************************************************************************
       ** No records are read: the kernel runs the call with the person's session.
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         return (ToolCallOutcome.of(runtime.getKernel().execute(request.session(), new AiToolCall().withId(request.toolCallId()).withName(request.toolName()).withInput(request.input()))));
      }
   }
}
