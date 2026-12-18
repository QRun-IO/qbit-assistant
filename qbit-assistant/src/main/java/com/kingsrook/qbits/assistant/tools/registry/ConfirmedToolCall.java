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
import com.kingsrook.qbits.assistant.engine.ToolCallService;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qqq.backend.core.model.session.QSession;


/*******************************************************************************
 ** A proposed change the person has confirmed: the pending action's tool call,
 ** to be run once with the confirming request's own session (the context).
 **
 ** Only engine.ToolCallService can make one, from the stored pending action it
 ** loaded for that person and claimed: there is no public constructor, and
 ** {@link #of} needs the service's permit, which the service never hands out.
 ** A tool that is given one therefore knows the person saw the change on a
 ** card and confirmed it; a caller chooses none of the table, the record or
 ** the values, and nothing else can run a change.
 *******************************************************************************/
public final class ConfirmedToolCall
{
   private final QSession             session;
   private final UiApiToolbox.Context context;
   private final String               toolCallId;
   private final String               toolName;
   private final String               tableName;
   private final String               recordId;
   private final Map<String, Object>  values;
   private final String               userId;
   private final String               recordVersion;



   /*******************************************************************************
    ** For this package only (and its tests).
    *******************************************************************************/
   @SuppressWarnings("checkstyle:ParameterNumber")
   ConfirmedToolCall(QSession session, UiApiToolbox.Context context, String toolCallId, String toolName, String tableName, String recordId, Map<String, Object> values, String userId, String recordVersion)
   {
      this.session = session;
      this.context = context;
      this.toolCallId = toolCallId;
      this.toolName = toolName;
      this.tableName = tableName;
      this.recordId = recordId;
      this.values = values;
      this.userId = userId;
      this.recordVersion = recordVersion;
   }



   /*******************************************************************************
    ** The confirmed call of a claimed pending action, made by the tool-call
    ** service. Without the service's permit it is refused.
    **
    ** @param permit        the tool-call service's own permit
    ** @param session       the confirming person's own session
    ** @param context       that same session for the UI API, with the gateway
    **                      and the policy's tool settings
    ** @param toolCallId    the proposing tool call's id
    ** @param toolName      the tool that proposed the change
    ** @param tableName     the pending action's table
    ** @param recordId      the pending action's record, if it has one
    ** @param values        the stored values of the proposal
    ** @param userId        the confirming person (the session's)
    ** @param recordVersion the version of the record as it was when the change
    **                      was proposed, if the proposal kept one
    *******************************************************************************/
   @SuppressWarnings("checkstyle:ParameterNumber")
   public static ConfirmedToolCall of(ToolCallService.Permit permit, QSession session, UiApiToolbox.Context context, String toolCallId, String toolName, String tableName, String recordId,
      Map<String, Object> values, String userId, String recordVersion)
   {
      Objects.requireNonNull(permit, "Only the tool-call service makes a confirmed tool call.");
      return (new ConfirmedToolCall(session, context, toolCallId, toolName, tableName, recordId, values, userId, recordVersion));
   }



   /*******************************************************************************
    ** The confirming person's own session.
    *******************************************************************************/
   public QSession session()
   {
      return (session);
   }



   /*******************************************************************************
    ** That same session for the UI API, with the gateway and the policy's tool
    ** settings.
    *******************************************************************************/
   public UiApiToolbox.Context context()
   {
      return (context);
   }



   /*******************************************************************************
    ** The proposing tool call's id.
    *******************************************************************************/
   public String toolCallId()
   {
      return (toolCallId);
   }



   /*******************************************************************************
    ** The tool that proposed the change.
    *******************************************************************************/
   public String toolName()
   {
      return (toolName);
   }



   /*******************************************************************************
    ** The pending action's table.
    *******************************************************************************/
   public String tableName()
   {
      return (tableName);
   }



   /*******************************************************************************
    ** The pending action's record, if it has one.
    *******************************************************************************/
   public String recordId()
   {
      return (recordId);
   }



   /*******************************************************************************
    ** The stored values of the proposal.
    *******************************************************************************/
   public Map<String, Object> values()
   {
      return (values);
   }



   /*******************************************************************************
    ** The confirming person (the session's).
    *******************************************************************************/
   public String userId()
   {
      return (userId);
   }



   /*******************************************************************************
    ** The version of the record as it was when the change was proposed (see
    ** UiApiToolbox.ProposedWrite); null when the proposal kept none.
    *******************************************************************************/
   public String recordVersion()
   {
      return (recordVersion);
   }
}
