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


import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import com.kingsrook.qbits.assistant.engine.ToolCallService;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.session.QSession;


/*******************************************************************************
 ** One tool call as a tool is run with it, for one person. Only
 ** engine.ToolCallService can make one, from the {@link ToolCall} a caller
 ** handed it: there is no public constructor, and {@link #of} needs the
 ** service's permit, which the service never hands out. A tool that is given
 ** a request therefore knows the service's checks ran first; nothing else can
 ** run a tool.
 **
 ** The context, with the gateway, the policy in force and where a proposed
 ** change is kept, is the service's own, never a caller's.
 *******************************************************************************/
public final class ToolCallRequest
{
   private final QSession             session;
   private final UiApiToolbox.Context context;
   private final String               toolCallId;
   private final String               toolName;
   private final Map<String, Object>  input;
   private final ToolCallScope        scope;



   /*******************************************************************************
    ** For this package only (and its tests).
    *******************************************************************************/
   ToolCallRequest(QSession session, UiApiToolbox.Context context, String toolCallId, String toolName, Map<String, Object> input, ToolCallScope scope)
   {
      this.session = session;
      this.context = context;
      this.toolCallId = toolCallId;
      this.toolName = toolName;
      this.input = input;
      this.scope = scope;
   }



   /*******************************************************************************
    ** The request of one call, made by the tool-call service. Without the
    ** service's permit it is refused.
    **
    ** @param permit     the tool-call service's own permit
    ** @param session    the signed-in person's own session
    ** @param context    that same session for the UI API, with the runtime's
    **                   gateway, the administrator's policy as the service read
    **                   it and where a proposed change is kept
    ** @param toolCallId the caller's id of the call
    ** @param toolName   the tool called
    ** @param input      the call's input
    ** @param scope      where the call runs
    *******************************************************************************/
   public static ToolCallRequest of(ToolCallService.Permit permit, QSession session, UiApiToolbox.Context context, String toolCallId, String toolName, Map<String, Object> input, ToolCallScope scope)
   {
      Objects.requireNonNull(permit, "Only the tool-call service makes a tool call request.");
      return (new ToolCallRequest(session, context, toolCallId, toolName, input, scope));
   }



   /*******************************************************************************
    ** Run a data tool with the person's session as the thread's QQQ context,
    ** and leave no context behind.
    *******************************************************************************/
   public <T> T inPersonsContext(QInstance qInstance, Supplier<T> call)
   {
      QContext.init(qInstance, session);
      try
      {
         return (call.get());
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    ** The signed-in person's own session.
    *******************************************************************************/
   public QSession session()
   {
      return (session);
   }



   /*******************************************************************************
    ** That same session for the UI API (its sessionUUID is the session's, its
    ** credentials the person's own).
    *******************************************************************************/
   public UiApiToolbox.Context context()
   {
      return (context);
   }



   /*******************************************************************************
    ** The caller's id of the call.
    *******************************************************************************/
   public String toolCallId()
   {
      return (toolCallId);
   }



   /*******************************************************************************
    ** The tool called.
    *******************************************************************************/
   public String toolName()
   {
      return (toolName);
   }



   /*******************************************************************************
    ** The call's input.
    *******************************************************************************/
   public Map<String, Object> input()
   {
      return (input);
   }



   /*******************************************************************************
    ** Where the call runs.
    *******************************************************************************/
   public ToolCallScope scope()
   {
      return (scope);
   }
}
