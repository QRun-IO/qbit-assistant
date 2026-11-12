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


import java.util.HashSet;
import java.util.List;
import java.util.Set;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ConfirmedToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolRegistry;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.actions.ai.output.AiRedactor;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;


/*******************************************************************************
 ** "Run one tool call for this person under this policy, and log it", for
 ** every caller: the chat's turn engine and the confirm route today.
 **
 ** The steps, which a caller takes in this order:
 ** 1. {@link #refusal}: a tool the person is not offered is refused before
 **    anything runs.
 ** 2. {@link #execute} (or {@link #executeConfirmed} for a write the person
 **    confirmed): the registry's tool runs the call with the person's own
 **    session, and applies its own checks (the policy's tool switch, the data
 **    access, what the person may do in the UI API).
 ** 3. {@link #log} (or {@link #logConfirmed}): one assistant_tool_call row,
 **    for a refused call as for one that ran.
 **
 ** A call never runs as the assistant: the session is always the request's.
 ** The log row is written through the store, as the same person.
 *******************************************************************************/
public class ToolCallService
{
   private final ToolRegistry   registry;
   private final AssistantStore store;



   /*******************************************************************************
    **
    *******************************************************************************/
   public ToolCallService(ToolRegistry registry, AssistantStore store)
   {
      this.registry = registry;
      this.store = store;
   }



   /*******************************************************************************
    ** One finished tool call, as the tool-call log keeps it.
    **
    ** @param turnId         the turn the call was made in
    ** @param conversationId the turn's conversation
    ** @param userId         the person the call ran as
    ** @param toolCallId     the model's id of the call
    ** @param toolName       the tool called (as the model named it)
    ** @param clientChannel  the channel label the call's requests carried
    ** @param inputJson      the input, already redacted
    ** @param outcome        the outcome's name
    ** @param summary        the one-line summary shown in the panel
    ** @param result         the tool's result
    ** @param extras         the UI API operation's detail; null when the call
    **                       had none (also when it was refused or timed out)
    *******************************************************************************/
   public record Finished(Integer turnId, Integer conversationId, String userId, String toolCallId, String toolName, String clientChannel, String inputJson, String outcome,
      String summary, AiToolResult result, UiApiToolbox.Outcome extras)
   {
   }



   /*******************************************************************************
    ** The refusal of a call to a tool the person is not offered (a name the
    ** model made up, or a tool the policy or the host switched off), or null
    ** when the call may run.
    *******************************************************************************/
   public AiToolResult refusal(String toolCallId, String toolName, Set<String> offeredTools)
   {
      if(offeredTools.contains(toolName))
      {
         return (null);
      }
      return (new AiToolResult().withToolCallId(toolCallId).withToolName(toolName).withOutcome(AiToolOutcome.INVALID_INPUT)
         .withSummary("Unknown tool").withModelContent("Unknown tool \"" + toolName + "\". Use only the tools provided."));
   }



   /*******************************************************************************
    ** Run one call with the request's session. A name the registry does not
    ** have is refused like one that is not offered.
    *******************************************************************************/
   public ToolCallOutcome execute(ToolCallRequest request)
   {
      AssistantTool tool = registry.find(request.toolName());
      if(tool == null)
      {
         return (ToolCallOutcome.of(refusal(request.toolCallId(), request.toolName(), Set.of())));
      }
      return (tool.execute(request));
   }



   /*******************************************************************************
    ** Run a write the person confirmed, with the confirming request's session.
    ** A name that proposes no write is refused.
    *******************************************************************************/
   public UiApiToolbox.Outcome executeConfirmed(ConfirmedToolCall call)
   {
      AssistantTool tool = registry.find(call.toolName());
      if(tool == null)
      {
         return (UiApiToolbox.notAWriteTool(call.toolCallId(), call.toolName(), call.tableName()));
      }
      return (tool.executeConfirmed(call));
   }



   /*******************************************************************************
    ** The tool-call log row of a call made in a turn.
    *******************************************************************************/
   public void log(Finished call) throws QException
   {
      AssistantTool        tool   = registry.find(call.toolName());
      AiToolResult         result = call.result();
      UiApiToolbox.Outcome extras = call.extras();
      store.insert(new AssistantToolCall()
         .withTurnId(call.turnId())
         .withConversationId(call.conversationId())
         .withUserId(call.userId())
         .withToolCallId(call.toolCallId())
         .withToolName(call.toolName())
         .withClientChannel(call.clientChannel())
         .withInputJson(tool == null ? call.inputJson() : tool.forLog(call.inputJson()))
         .withOutcome(call.outcome())
         .withPermissionCheck(result.getPermissionCheck())
         .withTableName(result.getTableName())
         .withProcessName(result.getProcessName())
         .withWidgetName(result.getWidgetName())
         .withRowCount(result.getRowCount())
         .withDurationMs(result.getDurationMs())
         .withResultSummary(call.summary())
         .withResultJson(tool == null ? result.getModelContent() : tool.forLog(result.getModelContent()))
         .withRedactionsJson(result.getRedactions() == null || result.getRedactions().isEmpty() ? null : JsonUtils.toJson(result.getRedactions()))
         .withUiApiOperation(extras == null ? (tool == null ? null : tool.operationWithoutDetail()) : extras.getOperation())
         .withHttpStatus(extras == null ? null : extras.getHttpStatus())
         .withAuditHref(extras == null ? null : extras.getAuditHref())
         .withPendingActionId(extras == null ? null : extras.getPendingActionId()));
   }



   /*******************************************************************************
    ** The tool-call log row of a confirmed write: the pending action's call,
    ** run by the person who confirmed it.
    *******************************************************************************/
   public void logConfirmed(AssistantPendingAction action, String userId, UiApiToolbox.Outcome outcome) throws QException
   {
      AiToolResult result = outcome.getResult();
      store.insert(new AssistantToolCall()
         .withTurnId(action.getTurnId())
         .withClientChannel("assistant" + (action.getTurnId() == null ? "" : "/" + action.getTurnId()))
         .withConversationId(action.getConversationId())
         .withUserId(userId)
         .withToolCallId(action.getToolCallId())
         .withToolName(action.getToolName())
         .withInputJson(truncate(new AiRedactor(List.of()).redact(action.getParamsJson() == null ? "{}" : action.getParamsJson(), new HashSet<>()), 4000))
         .withOutcome(result.getOutcome() == null ? AiToolOutcome.ERROR.name() : result.getOutcome().name())
         .withPermissionCheck(result.getPermissionCheck())
         .withTableName(action.getTableName())
         .withRowCount(result.getRowCount())
         .withDurationMs(result.getDurationMs())
         .withResultSummary(truncate("Confirmed: " + result.getSummary(), 500))
         .withResultJson(result.getModelContent())
         .withUiApiOperation(outcome.getOperation())
         .withHttpStatus(outcome.getHttpStatus())
         .withAuditHref(outcome.getAuditHref())
         .withPendingActionId(action.getId()));
   }



   /*******************************************************************************
    ** Getter for registry
    *******************************************************************************/
   public ToolRegistry getRegistry()
   {
      return (registry);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static String truncate(String value, int max)
   {
      return (value == null || value.length() <= max ? value : value.substring(0, max));
   }
}
