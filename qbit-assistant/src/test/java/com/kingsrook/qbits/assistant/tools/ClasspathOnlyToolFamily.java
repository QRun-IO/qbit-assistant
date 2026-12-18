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
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;


/*******************************************************************************
 ** A tool family as another jar could bring one: a public class with a public
 ** no-argument constructor under the assistant's tools package. Being on the
 ** classpath registers nothing (ToolRegistryTest); a host that wants it
 ** registers it with AssistantQBitConfig.withToolFamily.
 *******************************************************************************/
public class ClasspathOnlyToolFamily implements ToolFamily
{
   public static final String NAME = "classpath_only_tool";



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   public List<AssistantTool> tools(AssistantRuntime runtime)
   {
      return (List.of(new Tool()));
   }



   /*******************************************************************************
    ** A tool that reads nothing and says it ran.
    *******************************************************************************/
   private static final class Tool implements AssistantTool
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String name()
      {
         return (NAME);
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
         return (List.of(ToolCheck.TOOL_SWITCH));
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ModelToolDefinition definition(ToolOffer offer)
      {
         return (offer.allows(NAME) ? new ModelToolDefinition().withName(NAME).withDescription("Says that it ran.").withStrict(false).withInputSchema(Map.of("type", "object")) : null);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         return (ToolCallOutcome.of(new AiToolResult().withToolCallId(request.toolCallId()).withToolName(NAME).withOutcome(AiToolOutcome.OK).withSummary("Ran").withModelContent("ran")));
      }
   }
}
