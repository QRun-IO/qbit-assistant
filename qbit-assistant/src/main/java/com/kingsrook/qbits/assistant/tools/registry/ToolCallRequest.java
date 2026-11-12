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
import java.util.function.Supplier;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.session.QSession;


/*******************************************************************************
 ** One tool call as a tool is run with it, for one person. Only
 ** engine.ToolCallService makes one (ArchUnit), from the {@link ToolCall} a
 ** caller handed it: the context, with the gateway, the policy in force and
 ** where a proposed write is kept, is the service's own, never a caller's.
 **
 ** @param session    the signed-in person's own session
 ** @param context    that same session for the UI API (its sessionUUID is the
 **                   session's, its credentials the person's own), with the
 **                   runtime's gateway, the administrator's policy as the
 **                   service read it and where a proposed write is kept
 ** @param toolCallId the model's id of the call
 ** @param toolName   the tool called
 ** @param input      the model's input
 ** @param scope      where the call runs
 *******************************************************************************/
public record ToolCallRequest(QSession session, UiApiToolbox.Context context, String toolCallId, String toolName, Map<String, Object> input, ToolCallScope scope)
{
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
}
