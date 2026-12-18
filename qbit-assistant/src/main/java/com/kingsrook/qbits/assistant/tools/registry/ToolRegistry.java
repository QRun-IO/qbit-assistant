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

package com.kingsrook.qbits.assistant.tools.registry;


import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qqq.backend.core.logging.QLogger;
import com.kingsrook.qqq.backend.core.utils.StringUtils;
import static com.kingsrook.qqq.backend.core.logging.LogUtils.logPair;


/*******************************************************************************
 ** Every tool the assistant has, sorted by name. The only place a tool is
 ** looked up: the chat's tool list, a tool call and a confirmed write all go
 ** through it, so they cannot disagree about which tools exist.
 **
 ** Tools come only from the {@link ToolFamily} instances the runtime is
 ** given: the QBit's own, which the runtime names, and those a host or
 ** another QBit registered with AssistantQBitConfig.withToolFamily. Nothing
 ** is looked for on the classpath: a class that merely exists is not a tool.
 *******************************************************************************/
public class ToolRegistry
{
   private static final QLogger LOG = QLogger.getLogger(ToolRegistry.class);

   private final Map<String, AssistantTool> tools;



   /*******************************************************************************
    ** A registry of exactly these tools. Two tools may not share a name, and a
    ** registry without a tool is an error, never an assistant without tools.
    *******************************************************************************/
   public ToolRegistry(Collection<AssistantTool> tools)
   {
      if(tools.isEmpty())
      {
         throw (new IllegalStateException("The assistant has no tools: no tool family was registered, or none has a tool"));
      }
      Map<String, AssistantTool> byName = new TreeMap<>();
      for(AssistantTool tool : tools)
      {
         if(!StringUtils.hasContent(tool.name()) || tool.kind() == null || tool.checks() == null)
         {
            throw (new IllegalStateException("An assistant tool must have a name, a kind and its checks: " + tool.getClass().getName()));
         }
         if(byName.put(tool.name(), tool) != null)
         {
            throw (new IllegalStateException("Two assistant tools are named " + tool.name()));
         }
      }
      this.tools = Collections.unmodifiableMap(byName);
   }



   /*******************************************************************************
    ** The registry of a runtime: the tools of exactly the families given, and
    ** one log line naming them. Starting fails when two tools share a name or
    ** there is no tool at all.
    *******************************************************************************/
   public static ToolRegistry of(AssistantRuntime runtime, List<ToolFamily> families)
   {
      List<AssistantTool> tools = new ArrayList<>();
      for(ToolFamily family : families)
      {
         tools.addAll(family.tools(runtime));
      }
      ToolRegistry registry = new ToolRegistry(tools);
      LOG.info("Assistant tools registered", logPair("count", registry.tools.size()), logPair("tools", String.join(",", registry.tools.keySet())),
         logPair("families", families.stream().map(family -> family.getClass().getName()).toList()));
      return (registry);
   }



   /*******************************************************************************
    ** Every tool, sorted by name.
    *******************************************************************************/
   public List<AssistantTool> tools()
   {
      return (new ArrayList<>(tools.values()));
   }



   /*******************************************************************************
    ** The tool of a name, or null when there is none.
    *******************************************************************************/
   public AssistantTool find(String name)
   {
      return (name == null ? null : tools.get(name));
   }



   /*******************************************************************************
    ** The definitions of the tools this offer's person is offered now, sorted by
    ** name, each input schema with the keys of every object sorted (a stable
    ** cache prefix). A schema built with Map.of iterates in an order that
    ** differs from one JVM to the next, and the provider mappings serialise a
    ** schema in the order it iterates; sorted here, every pod and every restart
    ** sends the same bytes, whichever family built the schema.
    *******************************************************************************/
   public List<ModelToolDefinition> definitions(ToolOffer offer)
   {
      List<ModelToolDefinition> definitions = new ArrayList<>();
      for(AssistantTool tool : tools.values())
      {
         ModelToolDefinition definition = tool.definition(offer);
         if(definition != null)
         {
            definitions.add(new ModelToolDefinition().withName(definition.getName()).withDescription(definition.getDescription()).withStrict(definition.getStrict())
               .withInputSchema(definition.getInputSchema() == null ? null : sortedObject(definition.getInputSchema())));
         }
      }
      return (definitions);
   }



   /*******************************************************************************
    ** A copy of a JSON object with its keys sorted, at every depth.
    *******************************************************************************/
   private static Map<String, Object> sortedObject(Map<?, ?> object)
   {
      Map<String, Object> sorted = new TreeMap<>();
      object.forEach((key, value) -> sorted.put(String.valueOf(key), sortedValue(value)));
      return (sorted);
   }



   /*******************************************************************************
    ** A JSON value with the keys of every object in it sorted. A list keeps its
    ** order, which is part of what it says.
    *******************************************************************************/
   private static Object sortedValue(Object value)
   {
      if(value instanceof Map<?, ?> object)
      {
         return (sortedObject(object));
      }
      if(value instanceof List<?> list)
      {
         List<Object> copy = new ArrayList<>();
         list.forEach(item -> copy.add(sortedValue(item)));
         return (copy);
      }
      return (value);
   }



   /*******************************************************************************
    ** Strict only when the host names the tool in strictToolNames: the provider
    ** compiles every strict schema of a request into one grammar, which it
    ** refuses when it grows too large.
    *******************************************************************************/
   public static boolean isStrict(AssistantQBitConfig config, String toolName, boolean strictCapable)
   {
      return (strictCapable && config.getStrictToolNames() != null && config.getStrictToolNames().contains(toolName));
   }
}
