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


import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;


/*******************************************************************************
 ** Optional My Dashboards integration. Hosts opt in to individual registered sources.
 ** The Dashboards QBit is discovered through its registered UI API operation.
 *******************************************************************************/
public final class DashboardToolFamily implements ToolFamily
{
   private final Set<String> sources = new LinkedHashSet<>();


   /*******************************************************************************
    ** Only explicitly approved table sources may be used in designs.
    *******************************************************************************/
   public DashboardToolFamily(Set<String> tables)
   {
      tables.forEach(table -> register("table:" + table));
   }


   /*******************************************************************************
    ** An approved view of a named QQQ report. The host owns all inputs.
    *******************************************************************************/
   public DashboardToolFamily withReport(String report, String view)
   {
      return (register("report:" + report + ":" + view));
   }


   /*******************************************************************************
    ** A saved report is also subject to its underlying table's access policy.
    *******************************************************************************/
   public DashboardToolFamily withSavedReport(int id)
   {
      return (register("report:" + id));
   }


   /*******************************************************************************
    ** A dashboard API key identifies a fixed, registered read operation.
    *******************************************************************************/
   public DashboardToolFamily withApi(String key)
   {
      return (register("api:" + key));
   }


   /*******************************************************************************
    ** Only gallery identifiers belong in tool configuration.
    *******************************************************************************/
   private DashboardToolFamily register(String key)
   {
      if(key.length() > 151 || !key.matches("[a-z]+:[A-Za-z0-9_.-]+(:[A-Za-z0-9_.-]+)*"))
      {
         throw (new IllegalArgumentException("Expected a registered dashboard source ID."));
      }
      sources.add(key);
      return (this);
   }


   /*******************************************************************************
    ** Each tool uses the instance's normal policy, gateway and confirmation service.
    *******************************************************************************/
   @Override
   public List<AssistantTool> tools(AssistantRuntime runtime)
   {
      var approved = Set.copyOf(sources);
      return (List.of(new DashboardTool(runtime, approved, DashboardTool.LIST),
         new DashboardTool(runtime, approved, DashboardTool.INSPECT),
         new DashboardTool(runtime, approved, DashboardTool.CATALOG),
         new DashboardTool(runtime, approved, DashboardTool.SOURCE),
         new DashboardTool(runtime, approved, DashboardTool.SAVE)));
   }
}
