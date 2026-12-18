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


import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.session.QSession;


/*******************************************************************************
 ** One tool of the assistant, registered once in the {@link ToolRegistry}:
 ** its name, its kind, the checks it runs, its definition (description and
 ** input schema) and how one call of it is run.
 **
 ** A tool call always runs as the signed-in person: with that person's own
 ** session, current permissions and policy, never as the assistant.
 *******************************************************************************/
public interface AssistantTool
{
   /*******************************************************************************
    ** Optional read-only reconstruction of a proposal's labelled changes. A
    ** review has no pending-action sink or confirmation permit. Implementations
    ** must revalidate access and revision before returning display text.
    *******************************************************************************/
   interface Reviewable extends AssistantTool
   {
      /*******************************************************************************
       ** Rebuild the review from the owner's stored proposal under current access.
       *******************************************************************************/
      List<Map<String, Object>> review(UiApiToolbox.Context context, QSession session, Map<String, Object> values) throws QException;
   }


   /*******************************************************************************
    ** The name the model calls the tool by; unique in the registry.
    *******************************************************************************/
   String name();



   /*******************************************************************************
    ** Whether the tool reads, proposes a write or displays.
    *******************************************************************************/
   ToolKind kind();



   /*******************************************************************************
    ** The checks one call of this tool goes through, in the order each first
    ** applies.
    *******************************************************************************/
   List<ToolCheck> checks();



   /*******************************************************************************
    ** The definition (name, description, input schema, strict flag) this person
    ** is offered now under this policy, or null when the tool is not offered:
    ** the host lacks what it needs, the policy switched it off, or the person
    ** may not use it.
    *******************************************************************************/
   ModelToolDefinition definition(ToolOffer offer);



   /*******************************************************************************
    ** Run one call as the person of the request. Refusals and bad input are
    ** results, not exceptions.
    *******************************************************************************/
   ToolCallOutcome execute(ToolCallRequest request);



   /*******************************************************************************
    ** Run a write this tool proposed, now that the person confirmed it, with the
    ** confirming request's session. A tool that proposes nothing refuses, as the
    ** confirm route always has for such a name.
    *******************************************************************************/
   default UiApiToolbox.Outcome executeConfirmed(ConfirmedToolCall call)
   {
      return (UiApiToolbox.notAWriteTool(call.toolCallId(), call.toolName(), call.tableName()));
   }



   /*******************************************************************************
    ** What the tool-call log keeps as a call's input, before the service
    ** redacts it: the model's input, unless the tool's input is not what
    ** should be kept (a presentation keeps what was shown instead).
    *******************************************************************************/
   default Map<String, Object> inputForLog(Map<String, Object> input, AiToolResult result)
   {
      return (input);
   }



   /*******************************************************************************
    ** The input or result JSON as the tool-call log may keep it (a tool whose
    ** JSON can carry more than the log should hold reduces it here).
    *******************************************************************************/
   default String forLog(String json)
   {
      return (json);
   }



   /*******************************************************************************
    ** The UI API operation the tool-call log names for a call of this tool that
    ** has no operation detail of its own; null for none.
    *******************************************************************************/
   default String operationWithoutDetail()
   {
      return (null);
   }
}
