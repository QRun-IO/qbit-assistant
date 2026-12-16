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


import java.util.LinkedHashMap;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.tools.registry.ExtensionToolFamily;
import com.kingsrook.qqq.backend.core.actions.ai.output.AiDataEnvelope;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;


/*******************************************************************************
 ** Keep a previous tool decision distinct from text the model should produce.
 ** Never include a proposal's arguments, script source or credentials here.
 *******************************************************************************/
final class ExtensionHistory
{
   /*******************************************************************************
    ** Only the owning Assistant's registered write tools have this history format.
    *******************************************************************************/
   static boolean owns(AssistantQBitConfig config, String name)
   {
      return (name != null && config != null && config.getToolFamilies().stream()
         .anyMatch(family -> family instanceof ExtensionToolFamily extension && extension.ownsWrite(name)));
   }



   /*******************************************************************************
    ** Both display labels and completion summaries may contain application data.
    ** The turn engine supplies the effective status, including overdue actions.
    *******************************************************************************/
   static String decision(AssistantPendingAction action, String status)
   {
      var data = new LinkedHashMap<String, Object>();
      data.put("earlierActionId", action.getId());
      data.put("pastDecision", status);
      data.put("summary", action.getSummary());
      if(AssistantPendingAction.STATUS_EXECUTED.equals(status) || AssistantPendingAction.STATUS_FAILED.equals(status))
      {
         data.put("result", action.getResultSummary());
      }
      return (AiDataEnvelope.wrap(action.getToolName(), null, JsonUtils.toJson(data)));
   }
}
