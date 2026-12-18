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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.core.type.TypeReference;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.tools.registry.ExtensionToolFamily;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;
import com.kingsrook.qqq.backend.core.utils.StringUtils;


/*******************************************************************************
 ** The UI parts of a message (contract section 3 "Part"), as stored in
 ** assistantMessage.partsJson and returned by the API:
 **   {type:"text", text} | {type:"tool", toolCallId, name, summary, outcome, render?}
 **   | {type:"record_refs", refs:[...]} | {type:"navigate", href}
 **   | {type:"notice", level, text} | {type:"presentation", summary, blocks, markdown}
 ** Consecutive text is merged into one part. Thread-safe.
 *******************************************************************************/
public class MessageParts
{
   private final List<Map<String, Object>> parts = new ArrayList<>();



   /*******************************************************************************
    ** Parts read back from JSON (empty for null / bad JSON).
    *******************************************************************************/
   public static MessageParts fromJson(String json)
   {
      MessageParts result = new MessageParts();
      if(StringUtils.hasContent(json))
      {
         try
         {
            List<Object> list = JsonUtils.toObject(json, new TypeReference<List<Object>>() {});
            //////////////////////////////////////////////////////////////////////
            // stored parts are repaired on read: older rows may lack empty     //
            // render lists, and a part that cannot be shown becomes a notice   //
            //////////////////////////////////////////////////////////////////////
            result.parts.addAll(RenderShapes.parts(list));
         }
         catch(Exception e)
         {
            ///////////////////////////////////////
            // unreadable parts: show no content //
            ///////////////////////////////////////
         }
      }
      return (result);
   }



   /*******************************************************************************
    ** Append text, merging with a trailing text part.
    *******************************************************************************/
   public synchronized MessageParts addText(String text)
   {
      if(text == null || text.isEmpty())
      {
         return (this);
      }
      if(!parts.isEmpty() && "text".equals(parts.get(parts.size() - 1).get("type")) && parts.get(parts.size() - 1).get("source") == null)
      {
         Map<String, Object> last = parts.get(parts.size() - 1);
         last.put("text", last.get("text") + text);
      }
      else
      {
         parts.add(part("text", "text", text));
      }
      return (this);
   }



   /*******************************************************************************
    ** Append text that repeats what the application said for a tool (the
    ** outcome of a confirmed process run). A person reads it like any text; a
    ** model reads it as data ({@link #modelText}). Always a part of its own.
    *******************************************************************************/
   public synchronized MessageParts addToolText(String toolName, String text)
   {
      if(text == null || text.isEmpty())
      {
         return (this);
      }
      Map<String, Object> part = part("text", "text", text);
      part.put("source", toolName);
      parts.add(part);
      return (this);
   }



   /*******************************************************************************
    ** The API records a confirmation receipt separately from the answer that
    ** proposed it. Keep that text for the person. A model receives the earlier
    ** extension decision once, as context on its next request.
    *******************************************************************************/
   public static MessageParts decisionReceipt(com.kingsrook.qbits.assistant.AssistantQBitConfig config, String toolName, String text)
   {
      MessageParts receipt = new MessageParts();
      if(ExtensionHistory.owns(config, toolName))
      {
         receipt.addToolText(toolName, text);
         if(!receipt.parts.isEmpty())
         {
            receipt.parts.getFirst().put("extensionReceipt", true);
         }
         return (receipt);
      }
      return (ToolLabels.summaryIsData(toolName) ? receipt.addToolText(toolName, text) : receipt.addText(text));
   }



   /*******************************************************************************
    ** The marker is attached by the API, never inferred from model or user text.
    *******************************************************************************/
   synchronized boolean isExtensionReceipt()
   {
      return (!parts.isEmpty() && Boolean.TRUE.equals(parts.getFirst().get("extensionReceipt")));
   }



   /*******************************************************************************
    ** Append a tool step.
    *******************************************************************************/
   public synchronized MessageParts addTool(String toolCallId, String name, String summary, String outcome, Map<String, Object> render)
   {
      Map<String, Object> part = part("tool", "toolCallId", toolCallId);
      part.put("name", name);
      part.put("summary", summary);
      part.put("outcome", outcome);
      if(render != null)
      {
         part.put("render", render);
      }
      parts.add(part);
      return (this);
   }



   /*******************************************************************************
    ** Append a server-built presentation, one part per successful tool call.
    *******************************************************************************/
   public synchronized MessageParts addPresentation(Map<String, Object> presentation)
   {
      parts.add(new LinkedHashMap<>(presentation));
      return (this);
   }



   /*******************************************************************************
    ** Append record references.
    *******************************************************************************/
   public synchronized MessageParts addRecordRefs(List<Map<String, Object>> refs)
   {
      if(refs != null && !refs.isEmpty())
      {
         parts.add(part("record_refs", "refs", refs));
      }
      return (this);
   }



   /*******************************************************************************
    ** Append a navigation.
    *******************************************************************************/
   public synchronized MessageParts addNavigate(String href)
   {
      parts.add(part("navigate", "href", href));
      return (this);
   }



   /*******************************************************************************
    ** Append a notice (info / warning / error).
    *******************************************************************************/
   public synchronized MessageParts addNotice(String level, String text)
   {
      Map<String, Object> part = part("notice", "level", level);
      part.put("text", text);
      parts.add(part);
      return (this);
   }



   /*******************************************************************************
    ** Remove record data (retention): the render payloads of tool parts and
    ** the record_refs and presentation parts. Tool summaries, text, navigation and notices
    ** stay. Returns whether anything was removed.
    *******************************************************************************/
   public synchronized boolean stripRecordData()
   {
      boolean changed = parts.removeIf(p -> ("record_refs".equals(p.get("type")) || "presentation".equals(p.get("type"))));
      for(Map<String, Object> part : parts)
      {
         if("tool".equals(part.get("type")) && part.remove("render") != null)
         {
            changed = true;
         }
      }
      return (changed);
   }



   /*******************************************************************************
    ** Text and presentation fallbacks joined (for model history and titles).
    *******************************************************************************/
   public synchronized String text()
   {
      StringBuilder builder = new StringBuilder();
      for(Map<String, Object> part : parts)
      {
         if("text".equals(part.get("type")) && part.get("text") != null)
         {
            builder.append(part.get("text"));
         }
         else if("presentation".equals(part.get("type")))
         {
            builder.append("\n").append(part.get("markdown")).append("\n");
         }
      }
      return (builder.toString());
   }



   /*******************************************************************************
    ** The text of a message as a model reads it in a later request: like
    ** {@link #text}, with text that repeats what the application said for a
    ** tool ({@link #addToolText}) inside the data envelope.
    *******************************************************************************/
   public synchronized String modelText()
   {
      if(isExtensionReceipt())
      {
         return ("");
      }
      StringBuilder builder = new StringBuilder();
      for(Map<String, Object> part : parts)
      {
         if("text".equals(part.get("type")) && part.get("text") != null)
         {
            builder.append(part.get("source") == null ? part.get("text") : ToolLabels.forModel(String.valueOf(part.get("source")), String.valueOf(part.get("text"))));
         }
         else if("presentation".equals(part.get("type")))
         {
            builder.append("\n").append(part.get("markdown")).append("\n");
         }
      }
      return (builder.toString());
   }



   /*******************************************************************************
    ** One line per tool step ("[looked up: Queried Blog Posts · 4 rows]"), for
    ** the model's view of earlier turns (whose tool results are cleared). The
    ** summary of a step that can repeat text of the application is told as
    ** data ({@link ToolLabels#forModel}).
    *******************************************************************************/
   public synchronized String toolSummaries()
   {
      return (toolSummaries(null));
   }



   /*******************************************************************************
    ** Extension proposals can contain builder-defined labels. Keep those summaries
    ** in the data envelope when rendering the history of an earlier tool call.
    *******************************************************************************/
   synchronized String toolSummaries(com.kingsrook.qbits.assistant.AssistantQBitConfig config)
   {
      StringBuilder builder = new StringBuilder();
      for(Map<String, Object> part : parts)
      {
         if("tool".equals(part.get("type")))
         {
            String name = String.valueOf(part.get("name"));
            if(ExtensionHistory.owns(config, name) || (part.get("render") instanceof Map<?, ?> render
               && "pending_action".equals(render.get("type")) && !canReplayChanges(config, name)))
            {
               builder.append("[earlier step ").append(name).append(" (").append(part.get("outcome")).append(")]\n");
               continue;
            }
            Object summary = part.get("summary") == null ? null : ToolLabels.forModel(name, String.valueOf(part.get("summary")));
            builder.append("[earlier step ").append(part.get("name")).append(": ").append(summary).append(" (").append(part.get("outcome")).append(")]\n");
         }
      }
      return (builder.toString());
   }



   /*******************************************************************************
    ** A copy of the parts.
    *******************************************************************************/
   public synchronized List<Map<String, Object>> list()
   {
      List<Map<String, Object>> copy = new ArrayList<>();
      for(Map<String, Object> part : parts)
      {
         copy.add(new LinkedHashMap<>(part));
      }
      return (copy);
   }



   /*******************************************************************************
    ** Reopen a conversation without replaying protected previews stored by earlier
    ** versions. Preserve the action ID for a fresh, authorized review or rejection.
    *******************************************************************************/
   public List<Map<String, Object>> forDisplay(AssistantQBitConfig config)
   {
      var displayed = list();
      displayed.replaceAll(part -> "tool".equals(part.get("type")) ? replayTool(config, part) : part);
      return (displayed);
   }



   /*******************************************************************************
    ** Unknown owners include extensions removed since the message was stored.
    ** Keep only their summary. An installed extension controls its own previews.
    *******************************************************************************/
   private static boolean canReplayChanges(AssistantQBitConfig config, String name)
   {
      if(config == null)
      {
         return (false);
      }
      for(var family : config.getToolFamilies())
      {
         if(family instanceof ExtensionToolFamily extension && extension.ownsWrite(name))
         {
            return (!extension.requiresLiveReview(name));
         }
      }
      var runtime = config.getRuntime();
      return (runtime != null && runtime.getToolCalls().hasProposalTool(name));
   }



   /*******************************************************************************
    ** Apply the registered owner's review policy to both tool parts and tool.result
    ** events. Never modify the original render being streamed to the proposer.
    *******************************************************************************/
   static Map<String, Object> replayTool(AssistantQBitConfig config, Map<String, Object> part)
   {
      if(part.get("render") instanceof Map<?, ?> render && "pending_action".equals(render.get("type"))
         && !(part.get("name") instanceof String name && canReplayChanges(config, name)))
      {
         var safe = new LinkedHashMap<String, Object>();
         for(String key : List.of("type", "actionId", "actionKind", "toolName", "tableName", "tableLabel", "summary"))
         {
            if(render.containsKey(key))
            {
               safe.put(key, render.get(key));
            }
         }
         safe.put("changes", List.of());
         var copy = new LinkedHashMap<>(part);
         copy.put("render", safe);
         return (copy);
      }
      return (part);
   }



   /*******************************************************************************
    ** JSON for partsJson.
    *******************************************************************************/
   public synchronized String toJson()
   {
      return (RenderShapes.toJson(RenderShapes.parts(parts)));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static Map<String, Object> part(String type, String key, Object value)
   {
      Map<String, Object> part = new LinkedHashMap<>();
      part.put("type", type);
      part.put(key, value);
      return (part);
   }

}
