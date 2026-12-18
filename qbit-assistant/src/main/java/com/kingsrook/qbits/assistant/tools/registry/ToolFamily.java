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


import java.util.List;
import com.kingsrook.qbits.assistant.AssistantRuntime;


/*******************************************************************************
 ** A group of tools that share their code (the UI API data tools, the
 ** bulk-load tools, ...). A family is how tools get into the
 ** {@link ToolRegistry}, and only a registered family does: the QBit's own
 ** are named by the runtime (AssistantRuntime.ownToolFamilies), and a host or
 ** another QBit registers one with AssistantQBitConfig.withToolFamily before
 ** the QBit is produced. A family class that is only on the classpath
 ** registers nothing.
 **
 ** A registered family's tools run inside the assistant with the signed-in
 ** person's session, so registering one is trusting its code: every call
 ** still goes through the checks of engine.ToolCallService first, and the
 ** tool applies its own checks after them (see {@link ToolCheck}).
 **
 ** tools() runs while the runtime is still being constructed: keep the
 ** runtime and ask it for collaborators when a tool is offered or called,
 ** not here.
 *******************************************************************************/
public interface ToolFamily
{
   /*******************************************************************************
    ** Every tool of this family, whether or not a given host or person is
    ** offered it (that is decided per request, by
    ** {@link AssistantTool#definition(ToolOffer)}).
    *******************************************************************************/
   List<AssistantTool> tools(AssistantRuntime runtime);
}
