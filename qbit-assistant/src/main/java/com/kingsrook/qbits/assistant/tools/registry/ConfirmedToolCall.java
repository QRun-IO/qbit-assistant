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
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qqq.backend.core.model.session.QSession;


/*******************************************************************************
 ** A proposed write the person has confirmed: the pending action's tool call,
 ** to be run once with the confirming request's own session (the context).
 ** Only engine.ToolCallService makes one (ArchUnit), from the stored pending
 ** action it loaded for that person and claimed; a caller chooses none of the
 ** table, the record or the values.
 **
 ** @param session    the confirming person's own session
 ** @param context    that same session for the UI API, with the gateway and
 **                   the policy's tool settings
 ** @param toolCallId the proposing tool call's id
 ** @param toolName   the tool that proposed the write
 ** @param tableName  the pending action's table
 ** @param recordId   the pending action's record, if it has one
 ** @param values     the stored values of the proposal
 ** @param userId     the confirming person (the session's)
 *******************************************************************************/
public record ConfirmedToolCall(QSession session, UiApiToolbox.Context context, String toolCallId, String toolName, String tableName, String recordId, Map<String, Object> values, String userId)
{
}
