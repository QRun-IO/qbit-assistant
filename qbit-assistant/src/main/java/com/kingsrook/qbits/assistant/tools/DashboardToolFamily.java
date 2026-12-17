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
import java.util.Set;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;


/*******************************************************************************
 ** Optional My Dashboards integration. Hosts opt in to table sources by name.
 ** The Dashboards QBit is discovered through its registered UI API operation.
 *******************************************************************************/
public final class DashboardToolFamily implements ToolFamily
{
   private final Set<String> tables;


   /*******************************************************************************
    ** Only explicitly approved table sources may be used in designs.
    *******************************************************************************/
   public DashboardToolFamily(Set<String> tables)
   {
      this.tables = Set.copyOf(tables);
   }


   /*******************************************************************************
    ** Each tool uses the instance's normal policy, gateway and confirmation service.
    *******************************************************************************/
   @Override
   public List<AssistantTool> tools(AssistantRuntime runtime)
   {
      return (List.of(new DashboardTool(runtime, tables, DashboardTool.LIST),
         new DashboardTool(runtime, tables, DashboardTool.INSPECT),
         new DashboardTool(runtime, tables, DashboardTool.SOURCE),
         new DashboardTool(runtime, tables, DashboardTool.SAVE)));
   }
}
