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

package com.kingsrook.qbits.assistant.home;


import java.util.ArrayList;
import java.util.List;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.access.AccessExplainer;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.metadata.AssistantMetaDataBuilder;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qqq.backend.core.actions.dashboard.widgets.AbstractWidgetRenderer;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.widgets.RenderWidgetInput;
import com.kingsrook.qqq.backend.core.model.actions.widgets.RenderWidgetOutput;
import com.kingsrook.qqq.backend.core.model.dashboard.widgets.MultiStatisticsData;
import com.kingsrook.qqq.backend.core.model.dashboard.widgets.WidgetType;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.backend.core.model.metadata.dashboard.QWidgetMetaData;
import com.kingsrook.qqq.backend.core.utils.StringUtils;


/*******************************************************************************
 ** "Explain access" on the Assistant home: for the viewing user, a summary of
 ** the assistant's data access, with one group per access level (how many
 ** tables are at that level, and how many of their tool operations the
 ** assistant could call or would be denied, given the user's own UI permissions
 ** from GET /qqq/v1/metaData made with their session). The summary has a fixed
 ** size however many tables the instance has, and links to the Data Access table,
 ** where each table's setting is edited. Optional widget inputs `table` and
 ** `prompt` narrow it.
 *******************************************************************************/
public final class AssistantAccessWidget
{
   public static final String WIDGET_NAME = "assistantAccess";



   /*******************************************************************************
    ** Utility class.
    *******************************************************************************/
   private AssistantAccessWidget()
   {
   }



   /*******************************************************************************
    ** The widget.
    *******************************************************************************/
   public static QWidgetMetaData widget()
   {
      return (new QWidgetMetaData()
         .withName(WIDGET_NAME)
         .withLabel("Data access: what the assistant can do for you")
         .withType(WidgetType.MULTI_STATISTICS.getType())
         .withCodeReference(new QCodeReference(Renderer.class))
         .withGridColumns(12)
         .withIsCard(true)
         .withPermissionRules(AssistantMetaDataBuilder.adminRules()));
   }



   /*******************************************************************************
    ** The summary of an explanation: counts per access level, never a block per
    ** table. Tables that are not visible to the user and have no assistant access
    ** are not counted.
    *******************************************************************************/
   public static MultiStatisticsData render(List<AccessExplainer.TableAccess> tables, String userLabel, String prefix)
   {
      String                                        dataAccessUrl = prefix + "/" + AssistantDataAccess.TABLE_NAME;
      List<MultiStatisticsData.StatisticsGroupData> groups        = new ArrayList<>();
      List<AccessExplainer.TableAccess>             counted       = tables.stream().filter(table -> table.uiVisible() || table.mode() != DataAccessMode.NONE).toList();

      groups.add(new MultiStatisticsData.StatisticsGroupData().withIcon("admin_panel_settings").withHeader("Computed for " + userLabel)
         .withSubheader(counted.isEmpty() ? "No table matches."
            : "From the UI API (GET /qqq/v1/metaData with your session) and the assistant's data access settings. Every call is still checked by the UI API itself.")
         .withStatisticList(List.of(new MultiStatisticsData.StatisticsGroupData.Statistic("Tables (change the data access)", counted.size(), dataAccessUrl))));

      for(DataAccessMode mode : List.of(DataAccessMode.READ_WRITE, DataAccessMode.READ, DataAccessMode.NONE))
      {
         List<AccessExplainer.TableAccess> atLevel = counted.stream().filter(table -> table.mode() == mode).toList();
         int allowed = 0;
         int denied  = 0;
         for(AccessExplainer.TableAccess table : atLevel)
         {
            long ok = table.operations().stream().filter(AccessExplainer.OperationCheck::allowed).count();
            allowed += (int) ok;
            denied += table.operations().size() - (int) ok;
         }
         groups.add(new MultiStatisticsData.StatisticsGroupData()
            .withIcon(mode == DataAccessMode.NONE ? "block" : mode == DataAccessMode.READ ? "visibility" : "edit")
            .withHeader(mode.getLabel())
            .withSubheader("Assistant access: " + mode.getLabel().toLowerCase())
            .withStatisticList(List.of(
               new MultiStatisticsData.StatisticsGroupData.Statistic("Tables", atLevel.size(), dataAccessUrl),
               new MultiStatisticsData.StatisticsGroupData.Statistic("Tools allowed", allowed, null),
               new MultiStatisticsData.StatisticsGroupData.Statistic("Tools denied", denied, null))));
      }
      return (new MultiStatisticsData().withStatisticsGroupData(groups));
   }



   /*******************************************************************************
    ** A statistics widget that only says something (the assistant is not running,
    ** or access cannot be computed).
    *******************************************************************************/
   private static MultiStatisticsData message(String header, String subheader)
   {
      return (new MultiStatisticsData().withStatisticsGroupData(List.of(new MultiStatisticsData.StatisticsGroupData().withIcon("info")
         .withHeader(header).withSubheader(subheader).withStatisticList(List.of()))));
   }



   /*******************************************************************************
    ** Renders for the viewing user.
    *******************************************************************************/
   public static class Renderer extends AbstractWidgetRenderer
   {
      /*******************************************************************************
       ** Render.
       *******************************************************************************/
      @Override
      public RenderWidgetOutput render(RenderWidgetInput input) throws QException
      {
         AssistantRuntime runtime = AssistantRuntime.of(QContext.getQInstance());
         if(runtime == null)
         {
            return (new RenderWidgetOutput(message("The assistant is not running on this server.", "")));
         }
         String table  = input.getQueryParams() == null ? null : input.getQueryParams().get("table");
         String prompt = input.getQueryParams() == null ? null : input.getQueryParams().get("prompt");
         List<AccessExplainer.TableAccess> tables;
         try
         {
            tables = runtime.getAccessExplainer().explain(QContext.getQSession().getUuid(), null, runtime.getPolicyService().current(false).tools(), table, prompt, null);
         }
         catch(QException e)
         {
            ////////////////////////////////////////////////////////////////////
            // the UI API is not reachable (no assistant request has told the  //
            // server its port yet, or the call failed): say so, don't guess  //
            ////////////////////////////////////////////////////////////////////
            return (new RenderWidgetOutput(message("Access could not be computed from the UI API right now",
               e.getMessage() + ". Open the assistant panel once, or set uiApiBaseUrl, then refresh.")));
         }
         String user = QContext.getQSession().getUser() == null ? "you" : StringUtils.hasContent(QContext.getQSession().getUser().getFullName())
            ? QContext.getQSession().getUser().getFullName() : QContext.getQSession().getUser().getIdReference();
         return (new RenderWidgetOutput(AssistantAccessWidget.render(tables, user, runtime.getConfig().getTablePathPrefix())));
      }
   }

}
