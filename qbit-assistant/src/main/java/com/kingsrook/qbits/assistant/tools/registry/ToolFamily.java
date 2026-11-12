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
 ** {@link ToolRegistry}: a public top-level class under
 ** {@link ToolRegistry#FAMILY_PACKAGE} that implements this interface and has
 ** a public no-argument constructor is found when the runtime starts. Adding
 ** a tool family is therefore adding files; no existing class names it.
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
