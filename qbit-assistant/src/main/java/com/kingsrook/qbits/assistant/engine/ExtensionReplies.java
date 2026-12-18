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


import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.spi.ModelEventListener;
import com.kingsrook.qbits.assistant.spi.ModelPart;
import com.kingsrook.qbits.assistant.spi.ModelRequest;
import com.kingsrook.qbits.assistant.spi.ModelResponse;
import com.kingsrook.qbits.assistant.tools.registry.ExtensionToolFamily;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;


/*******************************************************************************
 ** Per-turn check for extensions with separate preview and proposal tools.
 ** A displayed example or a printed call is never a tool invocation. Only
 ** structured calls returned by the provider can enter the tool service.
 *******************************************************************************/
final class ExtensionReplies
{
   // Model prose cannot establish whether a requested review exists. Match
   // only direct requests in this turn, never page context or tool data.
   private static final Pattern REQUEST = Pattern.compile(
      "(?i)(?:^|[.!?]\\s+)(?:please\\s+)?(?:propose\\s+saving|save)\\s+(?:(?:the|this|a|my)\\s+)?(?:(?:shared|private)\\s+)?draft\\b");
   private static final Pattern PUBLICATION = Pattern.compile(
      "(?i)^(?:please\\s+)?propose\\s+publishing\\b");
   private static final Pattern CLAIM = Pattern.compile(
      "(?i)\\b(?:please confirm(?:[.!]|$)|confirm (?:this|the) (?:draft|save|proposal|change|action)|(?:confirmation|review) (?:card|panel) (?:is|has|that)|"
         + "(?:i(?:'ve| have)|successfully|done\\.) (?:saved|published)|saved draft revision)\\b");
   private static final String FORMAT = "\n\nYour response contained unprocessed function markup. No tool ran for that text. "
      + "Answer the original request. If it requires a tool, issue a native tool call first without an introduction. "
      + "Never print tool markup. Do not repeat any completed steps or infer new authorization.";
   private final Set<String> tools = new HashSet<>();
   private final Map<String, String> previews = new HashMap<>();
   private final boolean draftRequested;
   private String publication;
   private boolean proposed;
   private String preview;
   private boolean retriedFormat;
   private boolean retriedReview;
   private String problem;


   /*******************************************************************************
    ** Only tools actually offered to this person participate. Never suggest an
    ** action removed by the profile, application permissions or tool policy.
    *******************************************************************************/
   ExtensionReplies(AssistantQBitConfig config, ModelRequest request, String userText)
   {
      boolean requested = userText != null && PUBLICATION.matcher(userText.strip()).find();
      Set<String> publishers = new HashSet<>();
      draftRequested = userText != null && REQUEST.matcher(userText.strip()).find();
      for(var family : config.getToolFamilies())
      {
         if(family instanceof ExtensionToolFamily extension)
         {
            for(var tool : request.getTools())
            {
               String name = tool.getName();
               if(extension.guards(name))
               {
                  tools.add(name);
                  if(requested && extension.proposesPublication(name))
                  {
                     publishers.add(name);
                  }
                  String write = extension.proposalFor(name);
                  if(write != null && request.getTools().stream().anyMatch(t -> write.equals(t.getName())))
                  {
                     previews.put(name, write);
                  }
               }
            }
         }
      }
      publication = publishers.size() == 1 ? publishers.iterator().next() : null;
   }



   /*******************************************************************************
    ** Only the turn engine can observe a completed step or a real pending card.
    *******************************************************************************/
   void completed(String name, AiToolOutcome outcome, boolean card)
   {
      // Every result proves a call was attempted. A failed step must never prompt
      // a write based on an earlier preview or be counted as a confirmation card.
      publication = null;
      if(!AiToolOutcome.OK.equals(outcome))
      {
         preview = null;
         return;
      }
      if(card)
      {
         proposed = true;
         preview = null;
      }
      else if(!proposed && previews.containsKey(name))
      {
         preview = previews.get(name);
      }
   }



   /*******************************************************************************
    ** Each invocation has a new buffer. Ordinary replies continue to stream.
    *******************************************************************************/
   Output output(ModelEventListener listener)
   {
      problem = null;
      return (new Output(listener));
   }



   /*******************************************************************************
    ** Return false when the answer should be delivered. An invalid answer is
    ** never appended to the request or interpreted as an action.
    *******************************************************************************/
   private boolean withheld(ModelResponse response)
   {
      if(tools.isEmpty() || !ModelResponse.STOP_END_TURN.equals(response.getStopReason()) || !response.getToolUses().isEmpty())
      {
         return (false);
      }
      String text = response.getText();
      if(text.contains("</tool_call>") && !text.contains("```") && tools.stream().anyMatch(name -> text.contains("<function=" + name + ">")))
      {
         problem = FORMAT;
      }
      else if(publication != null && (!retriedReview || CLAIM.matcher(text).find()))
      {
         problem = "\n\nNo publication card was requested in this turn. Nothing has been published. "
            + "Check the person's request. If the saved app and revision are clear and eligible, call " + publication
            + " to propose publication for separate confirmation. Otherwise ask for the missing details. "
            + "Do not claim approval or create any other changes.";
      }
      else if(preview != null && (CLAIM.matcher(text).find() || (draftRequested && !retriedReview)))
      {
         problem = "\n\nOnly a preview exists. No confirmation was requested and nothing was saved. "
            + "Recheck the person's original request. If they explicitly asked for a draft and the preview is complete, "
            + "call " + preview + " with the latest previewId now. If the user has already asked for a draft, "
            + "the card itself is the confirmation request. If anything is unclear, ask the user. "
            + "Never claim a card exists or that a change was approved. Do not publish.";
      }
      return (problem != null);
   }



   /*******************************************************************************
    ** One correction per failure mode through the normal loop. All previous
    ** results stay in place and the newest user message keeps its cache hint.
    *******************************************************************************/
   boolean retry(ModelRequest request)
   {
      if(proposed || problem == null || (FORMAT.equals(problem) ? retriedFormat : retriedReview))
      {
         return (false);
      }
      retriedFormat |= FORMAT.equals(problem);
      retriedReview |= !FORMAT.equals(problem);
      request.getMessages().getLast().withPart(ModelPart.text(problem));
      return (true);
   }



   /*******************************************************************************
    ** End-of-turn feedback is based on a real preview or card, never model prose.
    *******************************************************************************/
   String notice()
   {
      if(problem != null)
      {
         return ("The assistant could not complete the tool request. Check the recorded steps before trying again.");
      }
      if(publication != null)
      {
         return ("No publication request was created. The live revision has not changed.");
      }
      return (preview == null ? null : "Preview only. No confirmation request was created for this change.");
   }



   /*******************************************************************************
    ** A failed correction must not be shown as a successful operation.
    *******************************************************************************/
   boolean incomplete()
   {
      return (problem != null);
   }



   /*******************************************************************************
    ** Hold only a preview's answer or a possible markup suffix until the call
    ** ends. Never forward hidden reasoning, raw parameters or discarded text.
    *******************************************************************************/
   final class Output implements ModelEventListener
   {
      private final ModelEventListener listener;
      private final StringBuilder deferred = new StringBuilder();
      private boolean closed;


      /*******************************************************************************
       ** The normal delta listener owns links, message parts and SSE events.
       *******************************************************************************/
      private Output(ModelEventListener listener)
      {
         this.listener = listener;
      }



      /*******************************************************************************
       ** A tag can span multiple chunks. Once a potential tag begins, hold the
       ** remaining suffix until the provider completes the response.
       *******************************************************************************/
      @Override
      public synchronized void onTextDelta(String text)
      {
         if(closed)
         {
            return;
         }
         if(!tools.isEmpty() && (preview != null || publication != null || !deferred.isEmpty() || text.contains("<")))
         {
            deferred.append(text);
         }
         else
         {
            listener.onTextDelta(text);
         }
      }



      /*******************************************************************************
       ** Called on the turn thread after await. A failed call cannot flush a
       ** deferred fragment into the next attempt.
       *******************************************************************************/
      synchronized void finish(ModelResponse response)
      {
         closed = true;
         if(response != null && !withheld(response) && !deferred.isEmpty())
         {
            listener.onTextDelta(deferred.toString());
         }
         deferred.setLength(0);
      }
   }
}
