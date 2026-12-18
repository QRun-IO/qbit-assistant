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


import java.util.Map;
import java.util.Set;
import com.kingsrook.qqq.backend.core.actions.ai.output.AiDataEnvelope;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;


/*******************************************************************************
 ** Human labels for tool steps shown before a result arrives (tool.start)
 ** and as a fallback summary; and how the summary of a step is told to a
 ** model in a later request ({@link #forModel}).
 *******************************************************************************/
public class ToolLabels
{
   private static final Map<String, String[]> LABELS = Map.ofEntries(
      Map.entry("present_results", new String[] { "Presenting results", "Presented results" }),
      Map.entry("list_tables", new String[] { "Listing tables", "Listed tables" }),
      Map.entry("describe_table", new String[] { "Reading table details", "Read table details" }),
      Map.entry("query_records", new String[] { "Querying records", "Queried records" }),
      Map.entry("count_records", new String[] { "Counting records", "Counted records" }),
      Map.entry("analyze_records", new String[] { "Grouping and counting records", "Analyzed records" }),
      Map.entry("save_analysis", new String[] { "Preparing the saved analysis", "Prepared the saved analysis" }),
      Map.entry("get_record", new String[] { "Opening a record", "Read a record" }),
      Map.entry("search_records", new String[] { "Searching", "Searched" }),
      Map.entry("get_record_history", new String[] { "Reading the change history", "Read the change history" }),
      Map.entry("render_widget", new String[] { "Rendering a widget", "Rendered a widget" }),
      Map.entry("read_file", new String[] { "Reading a file", "Read a file" }),
      Map.entry("search_help", new String[] { "Searching help", "Searched help" }),
      Map.entry("navigate", new String[] { "Opening a screen", "Opened a screen" }),
      Map.entry("bulk_profiles_list", new String[] { "Listing saved bulk load profiles", "Listed saved bulk load profiles" }),
      Map.entry("bulk_profile_describe", new String[] { "Reading a bulk load profile", "Read a bulk load profile" }),
      Map.entry("bulk_file_attach", new String[] { "Reading the attached file", "Read the attached file" }),
      Map.entry("bulk_mapping_suggest", new String[] { "Suggesting a column mapping", "Suggested a column mapping" }),
      Map.entry("bulk_load_dry_run", new String[] { "Checking the mapping (dry run)", "Checked the mapping (dry run)" }),
      Map.entry("bulk_profile_save", new String[] { "Preparing to save the profile", "Prepared to save the profile" }),
      Map.entry("bulk_load_run", new String[] { "Preparing the load", "Prepared the load" }),
      Map.entry("list_processes", new String[] { "Listing processes", "Listed processes" }),
      Map.entry("describe_process", new String[] { "Reading a process's inputs", "Read a process's inputs" }),
      Map.entry("run_process", new String[] { "Preparing the run", "Prepared the run" }),
      Map.entry("get_run_status", new String[] { "Checking the run", "Checked the run" })
   );



   ///////////////////////////////////////////////////////////////////////////
   // the tools whose summary can repeat text of the application: what a     //
   // process said when it ended, stopped or failed, or what the application //
   // answered a run. A person reads that summary as it is; a model reads it //
   // as data                                                                //
   ///////////////////////////////////////////////////////////////////////////
   private static final Set<String> SUMMARY_IS_DATA = Set.of("list_processes", "describe_process", "run_process", "get_run_status");



   /*******************************************************************************
    ** Whether the summary of a tool's step can repeat text of the application.
    *******************************************************************************/
   public static boolean summaryIsData(String toolName)
   {
      return (toolName != null && SUMMARY_IS_DATA.contains(toolName));
   }



   /*******************************************************************************
    ** The summary of a step as a later request tells it to the model: as it
    ** is, or, for a tool whose summary can repeat text of the application,
    ** inside the data envelope every tool result uses.
    *******************************************************************************/
   public static String forModel(String toolName, String summary)
   {
      if(summary == null || !summaryIsData(toolName))
      {
         return (summary);
      }
      return (AiDataEnvelope.wrap(toolName, null, JsonUtils.toJson(Map.of("summary", summary))));
   }



   /*******************************************************************************
    ** "Querying records" style label.
    *******************************************************************************/
   public static String running(String toolName)
   {
      String[] labels = LABELS.get(toolName);
      return (labels == null ? "Working" : labels[0]);
   }



   /*******************************************************************************
    ** "Queried records" style label.
    *******************************************************************************/
   public static String done(String toolName)
   {
      String[] labels = LABELS.get(toolName);
      return (labels == null ? "Done" : labels[1]);
   }

}
