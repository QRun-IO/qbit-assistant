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

package com.kingsrook.qbits.assistant.engine;


import com.kingsrook.qbits.assistant.tools.registry.ToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallScope;


/*******************************************************************************
 ** The halves of a tool call that only the turn engine may use, for tests.
 ** Main code outside the engine's package cannot run a call without writing
 ** its row (execute, log and withdraw are package-private); a test that checks
 ** one half on its own gets it here.
 *******************************************************************************/
public final class ToolCallServiceInternals
{
   /*******************************************************************************
    ** Utility class.
    *******************************************************************************/
   private ToolCallServiceInternals()
   {
   }



   /*******************************************************************************
    ** Run one call after the service's checks, without its row.
    *******************************************************************************/
   public static ToolCallOutcome execute(ToolCallService service, ToolCall call, ToolCallScope scope)
   {
      return (service.execute(call, scope));
   }



   /*******************************************************************************
    ** Write the row of a call.
    *******************************************************************************/
   public static boolean log(ToolCallService service, ToolCall call, ToolCallScope scope, ToolCallOutcome outcome)
   {
      return (service.log(call, scope, outcome));
   }



   /*******************************************************************************
    ** Withdraw what a call proposed.
    *******************************************************************************/
   public static void withdraw(ToolCallService service, ToolCall call, ToolCallScope scope)
   {
      service.withdraw(call, scope);
   }
}
