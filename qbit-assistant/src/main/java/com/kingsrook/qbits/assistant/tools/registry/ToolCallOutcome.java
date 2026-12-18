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


import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;


/*******************************************************************************
 ** What one tool call gave back: the result for the model and the panel, and,
 ** for a tool that works through a UI API operation, that operation's detail
 ** for the tool-call log (null for a tool that has none).
 *******************************************************************************/
public record ToolCallOutcome(AiToolResult result, UiApiToolbox.Outcome extras)
{
   /*******************************************************************************
    ** A result with no UI API operation detail.
    *******************************************************************************/
   public static ToolCallOutcome of(AiToolResult result)
   {
      return (new ToolCallOutcome(result, null));
   }



   /*******************************************************************************
    ** The outcome of a UI API tool: its result and the operation's detail.
    *******************************************************************************/
   public static ToolCallOutcome of(UiApiToolbox.Outcome outcome)
   {
      return (new ToolCallOutcome(outcome.getResult(), outcome));
   }
}
