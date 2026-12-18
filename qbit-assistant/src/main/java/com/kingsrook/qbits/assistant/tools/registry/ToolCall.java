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
import com.kingsrook.qbits.assistant.SignedInPerson;


/*******************************************************************************
 ** One tool call as a caller hands it to engine.ToolCallService: who it is
 ** for, and what the model (or another client) asked for. It carries nothing
 ** the service decides for itself: no policy, no gateway, no credentials apart
 ** from the person's own, no place to keep a proposed write. The service makes
 ** those, and the {@link ToolCallRequest} a tool is run with.
 **
 ** @param person     the signed-in person the call runs as
 ** @param toolCallId the caller's id of the call
 ** @param toolName   the tool called
 ** @param input      the call's input
 *******************************************************************************/
public record ToolCall(SignedInPerson person, String toolCallId, String toolName, Map<String, Object> input)
{
}
