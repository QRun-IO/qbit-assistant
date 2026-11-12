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
import com.kingsrook.qqq.backend.core.actions.ai.DataClassification;


/*******************************************************************************
 ** What a tool call may know about where it runs (in chat: the turn). All of
 ** it is decided by the server; nothing here comes from the model.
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
    ** Whether the model that asked for the call is HIPAA eligible.
    *******************************************************************************/
   boolean hipaaRoute();



   /*******************************************************************************
    ** The client channel label the scope's calls are logged under: assistant,
    ** with the turn when there is one.
    *******************************************************************************/
   default String clientChannel()
   {
      return (turnId() == null ? "assistant" : "assistant/" + turnId());
   }



   /*******************************************************************************
    ** State a tool keeps for as long as the scope lives (in chat: one turn),
    ** created on first use and then shared by the scope's calls.
    *******************************************************************************/
   <T> T state(Class<T> type, Supplier<T> create);
}
