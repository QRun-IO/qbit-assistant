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


import java.util.Map;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.RuntimeInternals;
import com.kingsrook.qbits.assistant.engine.PolicyService;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.uiapi.UiApiCall;
import com.kingsrook.qbits.assistant.uiapi.UiApiGateway;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.metadata.security.DataClassification;
import com.kingsrook.qqq.middleware.javalin.specs.invoke.UiApiCredentials;


/*******************************************************************************
 ** The toolboxes of a runtime, for tests. Main code outside the tools
 ** packages cannot reach a toolbox (the runtime has no getter for one, and
 ** the entry points that run a tool are package-private); a test that checks
 ** what a toolbox does on its own, without the tool-call service in front of
 ** it, gets it here.
 *******************************************************************************/
public final class Toolboxes
{
   /*******************************************************************************
    ** Utility class.
    *******************************************************************************/
   private Toolboxes()
   {
   }



   /*******************************************************************************
    ** The runtime's UI API data toolbox.
    *******************************************************************************/
   public static UiApiToolbox data(AssistantRuntime runtime)
   {
      for(ToolFamily family : RuntimeInternals.ownToolFamilies(runtime))
      {
         if(family instanceof UiApiToolFamily dataTools)
         {
            return (dataTools.toolbox());
         }
      }
      throw (new IllegalStateException("The runtime has no UI API tool family."));
   }



   /*******************************************************************************
    ** The runtime's knowledge tool.
    *******************************************************************************/
   public static KnowledgeTool knowledge(AssistantRuntime runtime)
   {
      for(ToolFamily family : RuntimeInternals.ownToolFamilies(runtime))
      {
         if(family instanceof KnowledgeToolFamily knowledgeTools)
         {
            return (knowledgeTools.knowledgeTool());
         }
      }
      throw (new IllegalStateException("The runtime has no knowledge tool family."));
   }



   /*******************************************************************************
    ** Run a data tool straight on the toolbox, with no service in front of it.
    *******************************************************************************/
   public static UiApiToolbox.Outcome execute(AssistantRuntime runtime, UiApiToolbox.Context context, String toolCallId, String toolName, Map<String, Object> input)
   {
      return (data(runtime).execute(context, toolCallId, toolName, input));
   }



   /*******************************************************************************
    ** Run the knowledge search straight on the tool, with no service in front
    ** of it.
    *******************************************************************************/
   public static AiToolResult search(AssistantRuntime runtime, UiApiToolbox.Context context, String callId, Map<String, Object> input, DataClassification classification, Integer conversationId, Integer turnId)
   {
      return (knowledge(runtime).execute(context, callId, input, classification, conversationId, turnId));
   }



   /*******************************************************************************
    ** A context as a test makes it. Main code cannot: the context of a tool
    ** call is the tool-call service's, and one for a read has nowhere to keep
    ** a proposed change.
    *******************************************************************************/
   public static UiApiToolbox.Context context(String sessionUUID, String userTimezone, UiApiGateway gateway, PolicyService.ToolPolicy policy, UiApiToolbox.PendingActions pendingActions,
      UiApiCredentials credentials, String turnId)
   {
      return (new UiApiToolbox.Context(sessionUUID, userTimezone, gateway, policy, pendingActions, credentials, turnId));
   }



   /*******************************************************************************
    ** With the request credentials, outside a turn.
    *******************************************************************************/
   public static UiApiToolbox.Context context(String sessionUUID, String userTimezone, UiApiGateway gateway, PolicyService.ToolPolicy policy, UiApiToolbox.PendingActions pendingActions,
      UiApiCredentials credentials)
   {
      return (new UiApiToolbox.Context(sessionUUID, userTimezone, gateway, policy, pendingActions, credentials, null));
   }



   /*******************************************************************************
    ** With the session UUID only.
    *******************************************************************************/
   public static UiApiToolbox.Context context(String sessionUUID, String userTimezone, UiApiGateway gateway, PolicyService.ToolPolicy policy, UiApiToolbox.PendingActions pendingActions)
   {
      return (new UiApiToolbox.Context(sessionUUID, userTimezone, gateway, policy, pendingActions, null, null));
   }



   /*******************************************************************************
    ** The version of a record as a session can read it now: what a proposed
    ** update or delete keeps, for a test that stores a pending action itself.
    *******************************************************************************/
   public static String recordVersion(AssistantRuntime runtime, String sessionUUID, String tableName, String recordId) throws QException
   {
      UiApiResult got = RuntimeInternals.gateway(runtime).invoke(new UiApiCall("GET", "/table/{tableName}/{primaryKey}").withPathParam("tableName", tableName).withPathParam("primaryKey", recordId)
         .withSessionUUID(sessionUUID));
      return (UiApiToolbox.recordVersion(tableName, recordId, UiApiToolbox.asMap(UiApiToolbox.asMap(got.json()).get("record"))));
   }
}
