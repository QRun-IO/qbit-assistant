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


/*******************************************************************************
 ** The checks a tool call can go through. A tool lists the ones it runs, in
 ** the order each first applies ({@link AssistantTool#checks()}). Every one of
 ** them only narrows what the signed-in person may already do; none can turn
 ** a refusal of another into success.
 *******************************************************************************/
public enum ToolCheck
{
   /////////////////////////////////////////////////////////////////////////
   // the policy's allowed tools (logged as "policy:tool"); also decides  //
   // whether the tool is offered at all                                  //
   /////////////////////////////////////////////////////////////////////////
   TOOL_SWITCH,

   /////////////////////////////////////////////////////////////////////////
   // the operation behind the tool is a spec'd UI API operation that the //
   // gateway may invoke (logged as "uiApi:notSpecd")                     //
   /////////////////////////////////////////////////////////////////////////
   SPECD_OPERATION,

   /////////////////////////////////////////////////////////////////////////
   // the assistant's data access for the table (logged as                //
   // "dataAccess:<mode>"): NONE refuses reads, READ refuses writes       //
   /////////////////////////////////////////////////////////////////////////
   DATA_ACCESS,

   /////////////////////////////////////////////////////////////////////////
   // fields whose values the assistant may not see are refused in        //
   // filters and inputs, and masked or left out of results               //
   /////////////////////////////////////////////////////////////////////////
   FIELD_EXPOSURE,

   /////////////////////////////////////////////////////////////////////////
   // the turn's data classification decides which model may be sent the  //
   // text                                                                //
   /////////////////////////////////////////////////////////////////////////
   CLASSIFICATION,

   /////////////////////////////////////////////////////////////////////////
   // the write waits as a pending action for the person's confirmation   //
   // in the panel (logged as "pending:<id>")                             //
   /////////////////////////////////////////////////////////////////////////
   CONFIRMATION,

   /////////////////////////////////////////////////////////////////////////
   // the /qqq/v1 operation runs with the person's own session: core      //
   // applies their permissions, record locks and the channel wall, and   //
   // the tool result carries the operation's own status (logged as       //
   // "uiApi:<operation>:<status>")                                       //
   /////////////////////////////////////////////////////////////////////////
   PERSON_PERMISSIONS,

   /////////////////////////////////////////////////////////////////////////
   // the core AI tool kernel's own checks, with the person's session     //
   // (navigate and search_help only: no records are read)                //
   /////////////////////////////////////////////////////////////////////////
   KERNEL
}
