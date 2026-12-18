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


import java.util.function.Supplier;
import com.kingsrook.qqq.backend.core.model.metadata.security.DataClassification;


/*******************************************************************************
 ** What a tool call may know about where it runs (in chat: the turn). All of
 ** it is decided by the server; nothing here comes from the model.
 **
 ** engine.ToolCallService does not take a scope's word for whose it is: it
 ** checks that the conversation and the turn belong to the call's person
 ** before a tool runs, and works out the client channel of the log row
 ** itself. Whether the route is HIPAA eligible stays the scope's to say (see
 ** {@link #hipaaRoute()}).
 *******************************************************************************/
public interface ToolCallScope
{
   /*******************************************************************************
    ** The data classification reached so far.
    *******************************************************************************/
   DataClassification classification();



   /*******************************************************************************
    ** The conversation the call belongs to.
    *******************************************************************************/
   Integer conversationId();



   /*******************************************************************************
    ** The turn the call belongs to.
    *******************************************************************************/
   Integer turnId();



   /*******************************************************************************
    ** Whether the model that asked for the call is HIPAA eligible. This is the
    ** one value the service cannot check: only the caller knows which model (or
    ** which client outside the chat) will receive the result. A caller that
    ** cannot vouch for its route answers false.
    *******************************************************************************/
   boolean hipaaRoute();



   /*******************************************************************************
    ** State a tool keeps for as long as the scope lives (in chat: one turn),
    ** created on first use and then shared by the scope's calls.
    *******************************************************************************/
   <T> T state(Class<T> type, Supplier<T> create);
}
