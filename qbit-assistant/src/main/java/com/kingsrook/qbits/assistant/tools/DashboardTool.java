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


import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ConfirmedToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCheck;
import com.kingsrook.qbits.assistant.tools.registry.ToolKind;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;
import com.kingsrook.qbits.assistant.uiapi.UiApiCall;
import com.kingsrook.qqq.backend.core.actions.ai.AiRecordRef;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.actions.ai.exposure.AiExposurePolicy;
import com.kingsrook.qqq.backend.core.actions.ai.output.AiDataEnvelope;
import com.kingsrook.qqq.backend.core.actions.ai.output.AiLinkBuilder;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;
import static com.kingsrook.qqq.backend.core.actions.ai.tools.AiJsonSchema.array;
import static com.kingsrook.qqq.backend.core.actions.ai.tools.AiJsonSchema.enumOf;
import static com.kingsrook.qqq.backend.core.actions.ai.tools.AiJsonSchema.integer;
import static com.kingsrook.qqq.backend.core.actions.ai.tools.AiJsonSchema.object;
import static com.kingsrook.qqq.backend.core.actions.ai.tools.AiJsonSchema.properties;
import static com.kingsrook.qqq.backend.core.actions.ai.tools.AiJsonSchema.string;


/*******************************************************************************
 ** Design tools only. The model can neither submit a workspace action nor read
 ** result rows, saved queries, grant lists, navigation state or review receipts.
 *******************************************************************************/
final class DashboardTool implements AssistantTool.Reviewable
{
   static final String LIST    = "list_dashboards";
   static final String INSPECT = "inspect_dashboard";
   static final String CATALOG = "list_dashboard_sources";
   static final String SOURCE  = "describe_dashboard_source";
   static final String SAVE    = "save_dashboard";
   private static final String LIBRARY = "myDashboard";
   private static final String PATH = "/qbit/dashboards/workspace";
   private static final String OPERATION = "POST " + PATH;
   private static final Set<String> FIELDS = Set.of("category", "series", "measure", "dateField", "filter");
   private final AssistantRuntime runtime;
   private final Set<String> sources;
   private final String name;


   /*******************************************************************************
    ** The runtime is still being constructed here.
    *******************************************************************************/
   DashboardTool(AssistantRuntime runtime, Set<String> sources, String name)
   {
      this.runtime = runtime;
      this.sources = sources;
      this.name = name;
   }


   /*******************************************************************************
    ** Registry key.
    *******************************************************************************/
   @Override
   public String name()
   {
      return (name);
   }


   /*******************************************************************************
    ** A write always needs the normal pending-action card.
    *******************************************************************************/
   @Override
   public ToolKind kind()
   {
      return (SAVE.equals(name) ? ToolKind.PROPOSE : ToolKind.READ);
   }


   /*******************************************************************************
    ** Declare the checks performed by this family.
    *******************************************************************************/
   @Override
   public List<ToolCheck> checks()
   {
      var checks = new ArrayList<>(List.of(ToolCheck.TOOL_SWITCH, ToolCheck.SPECD_OPERATION, ToolCheck.DATA_ACCESS,
         ToolCheck.FIELD_EXPOSURE, ToolCheck.PERSON_PERMISSIONS));
      if(SAVE.equals(name))
      {
         checks.add(ToolCheck.CONFIRMATION);
      }
      return (List.copyOf(checks));
   }


   /*******************************************************************************
    ** Application and administrator access is a ceiling on the signed-in user's rights.
    *******************************************************************************/
   private boolean available(QSession session)
   {
      if(session == null || !session.hasPermission("dashboards.read"))
      {
         return (false);
      }
      var access = runtime.getDataAccessService();
      var mode = access.forTable(LIBRARY).mode();
      return (mode.allowsRead() && visible(LIBRARY, "name") && visible(LIBRARY, "id") && visible(LIBRARY, "revision")
         && access.forProcess("dashboardsBrowse").mode().allowsWrite()
         && (!SAVE.equals(name) || (mode.allowsWrite() && (access.forProcess("dashboardsEdit").mode().allowsWrite()
         || (session.hasPermission("dashboards.create") && access.forProcess("dashboardsCreate").mode().allowsWrite())))));
   }


   /*******************************************************************************
    ** Reject fields with restricted AI exposure, including classified inputs.
    *******************************************************************************/
   private boolean visible(String table, String field)
   {
      var meta = runtime.getQInstance().getTable(table);
      var exposure = new AiExposurePolicy(AssistantRuntime.kernelSettings(runtime.getConfig()));
      return (meta != null && meta.getFields().containsKey(field)
         && exposure.getFieldExposure(meta, meta.getFields().get(field)).allowsValues());
   }


   /*******************************************************************************
    ** Only offer tools on a configured instance to a person who can use them.
    *******************************************************************************/
   @Override
   public ModelToolDefinition definition(ToolOffer offer)
   {
      if(!offer.allows(name) || !available(offer.session()))
      {
         return (null);
      }
      var result = new ModelToolDefinition().withName(name).withStrict(false);
      var id = string("Exact dashboard ID returned by list_dashboards.");
      return (switch(name)
      {
         case LIST -> result.withDescription("Find my own or shared My Dashboards by name.")
            .withInputSchema(object(properties("query", string("Optional dashboard name search.")), List.of()));
         case INSPECT -> result.withDescription("Inspect a dashboard's current revision and supported widgets before editing. No result rows.")
            .withInputSchema(object(properties("id", id), List.of("id")));
         case CATALOG -> result.withDescription("Find authorized dashboard sources by label or source ID. Includes tables, registered report views, saved reports and APIs.")
            .withInputSchema(object(properties("query", string("Optional search text."), "offset", integer("Continue with nextOffset from a previous result.")), List.of()));
         case SOURCE -> result.withDescription("Check a registered source's authorized output fields before designing widgets. Supply exactly one of source or table.")
            .withInputSchema(object(properties("source", string("Exact source ID from list_dashboard_sources."), "table", string("QQQ table name.")), List.of()));
         default -> result.withDescription("Propose one private My Dashboards draft or edit one revision. Confirm in the panel. "
            + "Use list_dashboard_sources and describe_dashboard_source first. For this week use period week on each relevant widget and the user's time zone. "
            + "Set source to the exact catalog ID on every change, including report and API widgets. Omit table when using source. "
            + "Ask which date or exception rule to use if ambiguous. Use the application's real fields and confirmed filter values. "
            + "Omitted widgets and settings stay unchanged. Never publishes, shares or deletes a dashboard.")
            .withInputSchema(object(properties("id", id, "revision", integer("Required with id, from inspect_dashboard."),
               "name", string("Required for a new dashboard. Supply on edit only to rename."),
               "changes", array(changeSchema(), "Ordered widget changes for one revision, up to 24.")), List.of("changes")));
      });
   }


   /*******************************************************************************
    ** Typed schema for the standard dashboard form fields. The QBit validates
    ** source compatibility and applies the same form defaults as screen edits.
    *******************************************************************************/
   private static Map<String, Object> changeSchema()
   {
      return (object(properties(
         "action", enumOf(List.of("add", "edit", "remove"), "Change one widget."),
         "source", string("Exact ID from list_dashboard_sources. Use source or table, never both."),
         "table", string("Optional shorthand for a table source only. Use the bare name instead of source. Omit for reports and APIs."),
         "id", string("Existing widget ID for edit or remove only. Remove takes only action, source and id."),
         "title", string("Required when adding."), "display", string("Required when adding, e.g. kpi, bar, line, table, pivot, donut, summary."),
         "operation", enumOf(List.of("COUNT", "COUNT_DISTINCT", "SUM", "AVG", "MIN", "MAX"), "Defaults to COUNT."),
         "category", string("Group by this field."), "series", string("Second dimension, e.g. pivot columns."),
         "measure", string("Measure field for non-COUNT operations."), "filter", string("Fixed equality field. Supply with match."),
         "match", string("Exact authorized value. Never invent a value."), "dateField", string("Date or timestamp field."),
         "period", enumOf(List.of("all", "today", "yesterday", "week", "previousWeek", "last7", "last30", "month", "previousMonth", "year"),
            "week is the current local Monday through Sunday. last7 is a rolling seven days."),
         "zone", string("IANA time zone."), "grain", string("Group dates by day, week, month, quarter or year."),
         "bindings", array(object(properties("slot", integer("Dashboard filter 1 to 100."), "field", string("Field, or empty to clear.")),
            List.of("slot", "field")), "Connect shared dashboard filters by slot."),
         "width", integer("Grid columns: 3, 4, 6, 8 or 12."), "position", integer("Optional one-based position.")),
         List.of("action")));
   }


   /*******************************************************************************
    ** One read or one proposal. An incoming model call is never a confirmation.
    *******************************************************************************/
   @Override
   public ToolCallOutcome execute(ToolCallRequest request)
   {
      return (ToolCallOutcome.of(run(request.context(), request.session(), request.toolCallId(), request.input(), false)));
   }


   /*******************************************************************************
    ** The service supplies the stored arguments and the confirming identity.
    *******************************************************************************/
   @Override
   public UiApiToolbox.Outcome executeConfirmed(ConfirmedToolCall call)
   {
      if(!SAVE.equals(name) || !name.equals(call.toolName()) || !LIBRARY.equals(call.tableName()))
      {
         return (AssistantTool.Reviewable.super.executeConfirmed(call));
      }
      return (run(call.context(), call.session(), call.toolCallId(), call.values(), true));
   }


   /*******************************************************************************
    ** Keep names, filter literals and the design out of audit payloads.
    *******************************************************************************/
   @Override
   public String forLog(String json)
   {
      return ("{}");
   }


   /*******************************************************************************
    ** Never accept a method, route, state or arbitrary workspace command from the model.
    *******************************************************************************/
   private static Map<String, Object> invoke(UiApiToolbox.Context context, String action, Map<String, String> state, Map<String, String> values) throws QException
   {
      var body = Map.of("action", action, "state", JsonUtils.toJson(state), "values", values);
      var response = context.gateway().invoke(context.prepare(new UiApiCall("POST", PATH).withJsonBody(body)));
      if(!response.isSuccess())
      {
         throw (new Rejected(response.status()));
      }
      return (response.json());
   }


   /*******************************************************************************
    ** Preserve the operation status without forwarding server text or data.
    *******************************************************************************/
   private static final class Rejected extends RuntimeException
   {
      private final int status;

      /*******************************************************************************
       ** Store the response code only.
       *******************************************************************************/
      private Rejected(int status)
      {
         this.status = status;
      }
   }


   /*******************************************************************************
    ** A single fail-closed boundary for model input, policy and confirmations.
    *******************************************************************************/
   private UiApiToolbox.Outcome run(UiApiToolbox.Context context, QSession session, String id, Map<String, Object> input, boolean confirmed)
   {
      var result = new AiToolResult().withToolName(name).withToolCallId(id).withTableName(LIBRARY);
      long start = System.nanoTime();
      int status;
      try
      {
         if(!available(session) || (context.policy() != null && !context.policy().allows(name)) || !context.gateway().isInvocable("POST", PATH))
         {
            throw (new Rejected(403));
         }
         if(SAVE.equals(name))
         {
            return (save(context, session, result, input, confirmed));
         }
         var data = read(context, input);
         result.withOutcome(AiToolOutcome.OK).withSummary("Dashboard information").withPermissionCheck("uiApi:" + OPERATION)
            .withModelContent(AiDataEnvelope.wrap(name, LIBRARY, JsonUtils.toJson(data)));
         return (UiApiToolbox.Outcome.of(result, OPERATION, 200, null));
      }
      catch(Rejected refusal)
      {
         status = refusal.status;
      }
      catch(IOException | QException | RuntimeException unavailable)
      {
         status = 500;
      }
      finally
      {
         result.setDurationMs((System.nanoTime() - start) / 1_000_000L);
      }
      String message = switch(status)
      {
         case 400 -> "Check the source, widget settings and required fields. Use describe_dashboard_source before proposing changes.";
         case 409 -> "The dashboard changed. Inspect the current revision before proposing another change.";
         default -> "The dashboard operation is unavailable. Check My Dashboards before retrying.";
      };
      var outcome = status == 400 || status == 409 ? AiToolOutcome.INVALID_INPUT : status >= 500 ? AiToolOutcome.ERROR : AiToolOutcome.DENIED;
      result.withOutcome(outcome).withSummary(message).withModelContent(message).withPermissionCheck("uiApi:" + OPERATION + ":" + status);
      return (UiApiToolbox.Outcome.of(result, OPERATION, status, null));
   }


   /*******************************************************************************
    ** Reject malformed or unknown settings instead of silently dropping a filter.
    *******************************************************************************/
   private static void check(boolean condition)
   {
      if(!condition)
      {
         throw (new Rejected(400));
      }
   }


   /*******************************************************************************
    ** Parse a required input without coercing objects or null.
    *******************************************************************************/
   private static String text(Map<String, Object> input, String key)
   {
      Object value = input.get(key);
      check(value instanceof String s && !s.isBlank() && s.length() <= 512);
      return ((String) value);
   }


   /*******************************************************************************
    ** The workspace uses string form values, including integer settings.
    *******************************************************************************/
   private static String integerValue(Object value)
   {
      check(value instanceof Integer || value instanceof Long);
      return (value.toString());
   }


   /*******************************************************************************
    ** The old table shorthand and the gallery source ID are mutually exclusive.
    *******************************************************************************/
   private String sourceId(Map<String, Object> input)
   {
      check(input.containsKey("source") != input.containsKey("table"));
      String source = input.containsKey("source") ? text(input, "source") : "table:" + text(input, "table");
      if(!sources.contains(source))
      {
         throw (new Rejected(403));
      }
      return (source);
   }


   /*******************************************************************************
    ** A saved report has a table behind it. Only trust the workspace for its name.
    *******************************************************************************/
   private static boolean savedReport(String source)
   {
      return (source.startsWith("report:") && source.indexOf(':', 7) < 0);
   }


   /*******************************************************************************
    ** Only table-backed projections have a QTableMetaData to check. Named reports
    ** and registered APIs expose the output projection explicitly approved by the host.
    *******************************************************************************/
   private boolean readable(String source, String table)
   {
      if(!sources.contains(source))
      {
         return (false);
      }
      if(source.startsWith("table:"))
      {
         table = source.substring(6);
      }
      else if(!savedReport(source))
      {
         return (true);
      }
      return (table != null && !table.isBlank() && runtime.getDataAccessService().forTable(table).mode().allowsRead());
   }


   /*******************************************************************************
    ** Page through the caller's gallery. Apply the host allowlist before returning
    ** identifiers or labels to the model, including on partially visible pages.
    *******************************************************************************/
   private Map<String, Object> catalog(UiApiToolbox.Context context, Map<String, Object> input) throws QException
   {
      check(Set.of("query", "offset").containsAll(input.keySet()));
      long offset = Long.parseLong(integerValue(input.getOrDefault("offset", 0)));
      check(offset >= 0 && offset <= 1_000_000);
      var query = input.containsKey("query") ? Map.of("query", text(input, "query")) : Map.<String, String>of();
      var response = invoke(context, "sourceCatalog", Map.of("page", String.valueOf(offset)), query);
      int limit = context.policy() == null ? 20 : context.policy().maxRowsPerCall();
      var items = new ArrayList<Map<String, Object>>();
      boolean more = !UiApiToolbox.asList(response.get("actions")).isEmpty();
      for(Object item : UiApiToolbox.asList(response.get("fields")))
      {
         if(items.size() >= limit)
         {
            more = true;
            break;
         }
         offset++;
         var field = UiApiToolbox.asMap(item);
         String source = text(field, "key");
         if(readable(source, (String) field.get("value")))
         {
            items.add(Map.of("source", source, "label", text(field, "label")));
         }
      }
      return (more ? Map.of("sources", items, "nextOffset", offset) : Map.of("sources", items));
   }


   /*******************************************************************************
    ** Project only the requested metadata. Never forward the complete workspace.
    *******************************************************************************/
   private Map<String, Object> read(UiApiToolbox.Context context, Map<String, Object> input) throws QException, IOException
   {
      List<Map<String, Object>> items = new ArrayList<>();
      if(CATALOG.equals(name))
      {
         return (catalog(context, input));
      }
      if(SOURCE.equals(name))
      {
         check(input.size() == 1);
         String source = sourceId(input);
         boolean direct = source.startsWith("table:");
         String table = direct ? source.substring(6) : "";
         if(direct && !readable(source, table))
         {
            throw (new Rejected(403));
         }
         var response = invoke(context, direct ? "sourceFields:" + table : "describeSource:" + source, Map.of(), Map.of());
         if(savedReport(source))
         {
            table = text(response, "subtitle");
            if(!readable(source, table))
            {
               throw (new Rejected(403));
            }
         }
         for(Object item : UiApiToolbox.asList(response.get("fields")))
         {
            var field = UiApiToolbox.asMap(item);
            String key = text(field, "key");
            if(table.isEmpty() || visible(table, key))
            {
               items.add(Map.of("name", key, "type", text(field, "fieldType"), "label", field.getOrDefault("label", key)));
            }
         }
         return (direct ? Map.of("source", source, "table", table, "fields", items) : Map.of("source", source, "fields", items));
      }
      if(LIST.equals(name))
      {
         check(Set.of("query").containsAll(input.keySet()));
         var response = input.isEmpty() ? invoke(context, "list", Map.of(), Map.of())
            : invoke(context, "search", Map.of(), Map.of("query", text(input, "query")));
         int limit = context.policy() == null ? 20 : context.policy().maxRowsPerCall();
         for(Object item : UiApiToolbox.asList(response.get("cards")))
         {
            if(items.size() >= limit)
            {
               break;
            }
            var card = UiApiToolbox.asMap(item);
            for(Object command : UiApiToolbox.asList(card.get("actions")))
            {
               String open = text(UiApiToolbox.asMap(command), "id");
               if(open.startsWith("open:"))
               {
                  items.add(Map.of("id", open.substring(5), "name", text(card, "title")));
               }
            }
         }
         return (Map.of("dashboards", items, "more", UiApiToolbox.asList(response.get("actions")).stream()
            .anyMatch(action -> "next".equals(UiApiToolbox.asMap(action).get("id"))) || UiApiToolbox.asList(response.get("cards")).size() > limit));
      }
      check(input.size() == 1);
      String id = text(input, "id");
      var outline = invoke(context, "outline:" + id, Map.of(), Map.of());
      var backingTables = new LinkedHashMap<String, String>();
      for(Object item : UiApiToolbox.asList(outline.get("fields")))
      {
         var field = UiApiToolbox.asMap(item);
         backingTables.put(text(field, "key"), (String) field.get("value"));
      }
      for(Object item : UiApiToolbox.asList(outline.get("cards")))
      {
         var card = UiApiToolbox.asMap(item);
         String source = text(card, "subtitle");
         if(!readable(source, backingTables.get(source)))
         {
            continue;
         }
         var widget = new LinkedHashMap<String, Object>();
         widget.put("title", text(card, "title"));
         widget.put("display", text(card, "kind"));
         widget.put("source", source);
         if(source.startsWith("table:"))
         {
            widget.put("table", source.substring(6));
         }
         for(Object command : UiApiToolbox.asList(card.get("actions")))
         {
            String edit = text(UiApiToolbox.asMap(command), "id");
            if(edit.startsWith("edit:"))
            {
               widget.put("id", edit.substring(5));
            }
         }
         items.add(widget);
      }
      var state = JsonUtils.toObject(text(outline, "state"), Map.class);
      return (Map.of("id", id, "name", text(outline, "title"), "revision", Integer.valueOf(state.get("revision").toString()),
         "editable", !UiApiToolbox.asList(outline.get("actions")).isEmpty(), "widgets", items));
   }


   /*******************************************************************************
    ** Convert a declared change to a dashboard form. The server revalidates
    ** every field against the current gallery and user's permissions.
    *******************************************************************************/
   private Map<String, String> widget(Map<String, Object> change, UiApiToolbox.Context context, Map<String, String> backingTables) throws QException
   {
      String source = sourceId(change);
      String action = text(change, "action");
      if(savedReport(source) && !backingTables.containsKey(source))
      {
         var info = invoke(context, "describeSource:" + source, Map.of(), Map.of());
         backingTables.put(source, text(info, "subtitle"));
      }
      String table = source.startsWith("table:") ? source.substring(6) : backingTables.get(source);
      if(!readable(source, table))
      {
         throw (new Rejected(403));
      }
      var fields = new TreeMap<String, String>();
      var schema = UiApiToolbox.asMap(changeSchema().get("properties"));
      check(schema.keySet().containsAll(change.keySet()));
      for(var field : change.entrySet())
      {
         String key = field.getKey();
         Object value = field.getValue();
         if("bindings".equals(key))
         {
            check(value instanceof List<?> && UiApiToolbox.asList(value).size() <= 100);
            for(Object item : UiApiToolbox.asList(value))
            {
               var binding = UiApiToolbox.asMap(item);
               check(binding.size() == 2 && binding.get("field") instanceof String);
               long slot = Long.parseLong(integerValue(binding.get("slot")));
               check(slot > 0 && slot <= 100);
               check(fields.put("binding" + (slot == 1 ? "" : slot), (String) binding.get("field")) == null);
            }
         }
         else if("position".equals(key) || "width".equals(key))
         {
            fields.put(key, integerValue(value));
         }
         else
         {
            check(value instanceof String);
            fields.put(key, (String) value);
         }
      }
      for(var field : fields.entrySet())
      {
         if((FIELDS.contains(field.getKey()) || field.getKey().startsWith("binding"))
            && !field.getValue().isEmpty() && table != null && !visible(table, field.getValue()))
         {
            throw (new Rejected(403));
         }
      }
      if("add".equals(action) && fields.containsKey("period") && !"all".equals(fields.get("period")))
      {
         String timezone = context.userTimezone();
         fields.putIfAbsent("zone", timezone == null || timezone.isBlank() ? "UTC" : timezone);
      }
      return (fields);
   }


   /*******************************************************************************
    ** Present form choices as labelled lines on the standard review card.
    *******************************************************************************/
   private static String reviewLine(Map<String, String> form)
   {
      var parts = new ArrayList<String>();
      form.forEach((key, value) ->
      {
         if(!"action".equals(key))
         {
            String label = switch(key)
            {
               case "id" -> "Widget ID";
               case "dateField" -> "Date field";
               case "zone" -> "Time zone";
               case "match" -> "Equals";
               default -> Character.toUpperCase(key.charAt(0)) + key.substring(1);
            };
            parts.add(label + " = " + (value.isEmpty() ? "(clear)" : value));
         }
      });
      return (String.join(" · ", parts));
   }


   /*******************************************************************************
    ** Revalidate the stored plan using the registered workspace preview only.
    *******************************************************************************/
   @Override
   public List<Map<String, Object>> review(UiApiToolbox.Context context, QSession session, Map<String, Object> values) throws QException
   {
      check(SAVE.equals(name) && available(session) && context.gateway().isInvocable("POST", PATH));
      return (prepareDraft(context, session, values, false).lines());
   }


   /*******************************************************************************
    ** A workspace preview carries a normalized plan and labelled changes.
    ** A completed write carries only the saved dashboard's identity.
    *******************************************************************************/
   private record Draft(String id, Map<String, Object> proposal, List<Map<String, Object>> lines) {}


   /*******************************************************************************
    ** Preview and confirm use the same plan, including the resolved time zone
    ** and expected revision. Only confirmation selects a mutating action.
    *******************************************************************************/
   private Draft prepareDraft(UiApiToolbox.Context context, QSession session, Map<String, Object> input, boolean confirmed) throws QException
   {
      check(Set.of("name", "id", "revision", "changes").containsAll(input.keySet()));
      boolean create = !input.containsKey("id");
      check(create != input.containsKey("revision"));
      if((create && !session.hasPermission("dashboards.create"))
         || !runtime.getDataAccessService().forProcess(create ? "dashboardsCreate" : "dashboardsEdit").mode().allowsWrite())
      {
         throw (new Rejected(403));
      }
      var state = create ? Map.<String, String>of() : Map.of("id", text(input, "id"), "revision", integerValue(input.get("revision")));
      Map<String, String> values = new LinkedHashMap<>();
      if(create || input.containsKey("name"))
      {
         values.put("name", text(input, "name"));
      }
      check(input.get("changes") instanceof List<?> && UiApiToolbox.asList(input.get("changes")).size() <= 24);
      var changes = new ArrayList<Map<String, String>>();
      var approved = new ArrayList<Map<String, Object>>();
      var backingTables = new LinkedHashMap<String, String>();
      for(Object item : UiApiToolbox.asList(input.get("changes")))
      {
         var original = UiApiToolbox.asMap(item);
         var form = widget(original, context, backingTables);
         var copy = new LinkedHashMap<>(original);
         if(form.containsKey("zone"))
         {
            copy.put("zone", form.get("zone"));
         }
         approved.add(copy);
         changes.add(form);
      }
      values.put("changes", JsonUtils.toJson(changes));
      String action = confirmed ? (create ? "createDraft" : "editDraft") : (create ? "previewCreate" : "previewEdit");
      var response = invoke(context, action, state, values);
      if(confirmed)
      {
         check("draftSaved".equals(response.get("view")));
         return (new Draft(text(response, "dashboardId"), Map.of(), List.of()));
      }
      check("draftPreview".equals(response.get("view")));
      var proposal = new LinkedHashMap<>(input);
      proposal.put("changes", approved);
      var lines = new ArrayList<Map<String, Object>>();
      lines.add(Map.of("field", "name", "label", "Dashboard", "value", text(response, "title")));
      if(!create)
      {
         lines.add(Map.of("field", "id", "label", "Dashboard ID and revision", "value", state.get("id") + " · " + state.get("revision")));
      }
      var review = UiApiToolbox.asList(response.get("cards"));
      check(review.size() == changes.size());
      for(int i = 0; i < changes.size(); i++)
      {
         var form = changes.get(i);
         var priorTitle = text(UiApiToolbox.asMap(review.get(i)), "title");
         String label = switch(form.get("action"))
         {
            case "add" -> "Add widget";
            case "remove" -> "Remove widget";
            default -> "Edit widget";
         };
         String line = "add".equals(form.get("action")) ? reviewLine(form) : priorTitle + " · " + reviewLine(form);
         lines.add(Map.of("field", "widget" + i, "label", label, "value", line));
      }
      return (new Draft(state.get("id"), proposal, lines));
   }


   /*******************************************************************************
    ** A preview only becomes a proposal during a turn. A review cannot create one.
    *******************************************************************************/
   private UiApiToolbox.Outcome save(UiApiToolbox.Context context, QSession session, AiToolResult result, Map<String, Object> input, boolean confirmed) throws QException
   {
      var draft = prepareDraft(context, session, input, confirmed);
      if(confirmed)
      {
         String href = AiLinkBuilder.recordHref(LIBRARY, draft.id());
         result.getRecordRefs().add(new AiRecordRef().withTableName(LIBRARY).withTableLabel("My Dashboards")
            .withId(draft.id()).withLabel("Open dashboard record").withHref(href));
         result.withOutcome(AiToolOutcome.OK).withSummary("Saved dashboard draft").withPermissionCheck("uiApi:" + OPERATION)
            .withModelContent("Draft saved in My Dashboards. Open the record at " + href + ". No publication or sharing changes.");
         return (UiApiToolbox.Outcome.of(result, OPERATION, 200, null));
      }
      check(context.pendingActions() != null);
      boolean create = draft.id() == null;
      String summary = create ? "Create a private dashboard draft" : "Save dashboard draft changes without publishing";
      Integer pending = context.pendingActions().propose(new UiApiToolbox.ProposedWrite(result.getToolCallId(), name,
         OPERATION, LIBRARY, draft.id(), draft.proposal(), summary));
      result.withOutcome(AiToolOutcome.OK).withSummary(summary).withPermissionCheck("pending:" + pending)
         .withRender(Map.of("type", "pending_action", "actionId", pending, "actionKind", name,
            "toolName", create ? UiApiToolbox.CREATE_RECORD : UiApiToolbox.UPDATE_RECORD, "tableName", LIBRARY,
            "tableLabel", "My Dashboards", "summary", summary, "changes", draft.lines()))
         .withModelContent("Waiting for the user's confirmation in the panel. No change saved. Do not repeat this proposal.");
      return (UiApiToolbox.Outcome.of(result, OPERATION, 200, pending));
   }
}
