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
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.api.extension.ExtensionHost;
import com.kingsrook.qbits.assistant.api.extension.ExtensionHost.Response;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.uiapi.UiApiCall;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.exceptions.QPermissionDeniedException;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import static com.kingsrook.qbits.assistant.tools.registry.ToolCheck.*;


/*******************************************************************************
 ** Bind application tools to the same registry and confirmation service as built-in tools.
 *******************************************************************************/
public final class ExtensionToolFamily implements ToolFamily
{
   private final ExtensionHost.Family family;
   private volatile Set<String> writes = Set.of();
   private volatile Set<String> publications = Set.of();
   private volatile Set<String> names = Set.of();
   private volatile Map<String, String> previews = Map.of();


   /*******************************************************************************
    ** Whether the name belongs to this family and the family has a preview flow.
    *******************************************************************************/
   public boolean guards(String name)
   {
      return (!previews.isEmpty() && names.contains(name));
   }



   /*******************************************************************************
    ** A publication must be a registered write requiring confirmation.
    *******************************************************************************/
   public boolean proposesPublication(String name)
   {
      return (publications.contains(name));
   }


   /*******************************************************************************
    ** Only a registered preview may identify the proposal that follows it.
    *******************************************************************************/
   public String proposalFor(String name)
   {
      return (previews.get(name));
   }



   /*******************************************************************************
    ** A separate binding is required for each configuration.
    *******************************************************************************/
   public ExtensionToolFamily(ExtensionHost.Family family)
   {
      this.family = java.util.Objects.requireNonNull(family);
   }


   /*******************************************************************************
    ** Only allow reviews belonging to a write registered by this family.
    *******************************************************************************/
   public boolean ownsWrite(String name)
   {
      return (writes.contains(name));
   }


   /*******************************************************************************
    ** Only the registered owner can render its own proposal. The family reopens
    ** the action under the current session without receiving stored parameters.
    *******************************************************************************/
   public String review(String tool, int id) throws QException
   {
      return (ownsWrite(tool) ? family.review(id) : null);
   }


   /*******************************************************************************
    ** Never let an extension change another tool's conversation history.
    *******************************************************************************/
   public boolean requiresLiveReview(String name)
   {
      return (ownsWrite(name) && family.requiresLiveReview(name));
   }


   /*******************************************************************************
    ** Resolve the application's tools when the real runtime constructs its registry.
    *******************************************************************************/
   @Override
   public List<AssistantTool> tools(AssistantRuntime runtime)
   {
      var extensions = List.copyOf(family.tools(runtime == null ? null : runtime.getQInstance()));
      writes = extensions.stream().filter(ExtensionHost.Tool::write).map(ExtensionHost.Tool::name).collect(Collectors.toUnmodifiableSet());
      names = extensions.stream().map(ExtensionHost.Tool::name).collect(Collectors.toUnmodifiableSet());
      publications = extensions.stream().filter(tool -> tool.write() && tool.publication())
         .map(ExtensionHost.Tool::name).collect(Collectors.toUnmodifiableSet());
      previews = extensions.stream().filter(tool -> !tool.write() && tool.proposalTool() != null && writes.contains(tool.proposalTool()))
         .collect(Collectors.toUnmodifiableMap(ExtensionHost.Tool::name, ExtensionHost.Tool::proposalTool));
      return (extensions.stream().<AssistantTool>map(Binding::new).toList());
   }


   /*******************************************************************************
    ** The binding owns all Assistant-specific context and suppresses parameters in logs.
    *******************************************************************************/
   private record Binding(ExtensionHost.Tool tool) implements AssistantTool
   {
      /*******************************************************************************
       ** Registry key.
       *******************************************************************************/
      @Override
      public String name()
      {
         return (tool.name());
      }


      /*******************************************************************************
       ** Writes are proposals.
       *******************************************************************************/
      @Override
      public ToolKind kind()
      {
         return (tool.write() ? ToolKind.PROPOSE : ToolKind.READ);
      }


      /*******************************************************************************
       ** Declare the checks enforced by this binding.
       *******************************************************************************/
      @Override
      public List<ToolCheck> checks()
      {
         return (tool.write() ? List.of(TOOL_SWITCH, SPECD_OPERATION, PERSON_PERMISSIONS, CONFIRMATION)
            : List.of(TOOL_SWITCH, SPECD_OPERATION, PERSON_PERMISSIONS));
      }


      /*******************************************************************************
       ** Apply policy before requesting the user's operation-specific schema.
       *******************************************************************************/
      @Override
      public ModelToolDefinition definition(ToolOffer offer)
      {
         if(!offer.allows(name()) || offer.session() == null)
         {
            return (null);
         }
         var spec = tool.definition(offer.session());
         return (spec == null ? null : new ModelToolDefinition().withName(name()).withDescription(spec.description())
            .withInputSchema(spec.schema()).withStrict(false));
      }


      /*******************************************************************************
       ** Do not persist tool arguments in the invocation log.
       *******************************************************************************/
      @Override
      public Map<String, Object> inputForLog(Map<String, Object> input, AiToolResult result)
      {
         return (Map.of("tool", name()));
      }


      /*******************************************************************************
       ** Results can contain source or private application data.
       *******************************************************************************/
      @Override
      public String forLog(String json)
      {
         return ("{}");
      }


      /*******************************************************************************
       ** Start a read or a proposal from the Assistant's verified request.
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         var call = new Invocation(request.session(), request.context(), request.toolCallId(), request.input(), request.scope(), false);
         return (ToolCallOutcome.of(call.run(request.toolName())));
      }


      /*******************************************************************************
       ** An approval cannot execute a read or change the tool identity.
       *******************************************************************************/
      @Override
      public UiApiToolbox.Outcome executeConfirmed(ConfirmedToolCall call)
      {
         if(!tool.write() || !name().equals(call.toolName()))
         {
            return (AssistantTool.super.executeConfirmed(call));
         }
         return (new Invocation(call.session(), call.context(), call.toolCallId(), call.values(), null, true).run(call.toolName()));
      }


      /*******************************************************************************
       ** A capability valid only during this one synchronous tool call.
       *******************************************************************************/
      private final class Invocation implements ExtensionHost.Call
      {
         private final QSession             session;
         private final UiApiToolbox.Context context;
         private final String               id;
         private final Map<String, Object>  input;
         private final ToolCallScope        scope;
         private final boolean              confirmed;
         private Integer                    pending;
         private Thread                     active;


         /*******************************************************************************
          ** The engine supplies identity and verified arguments for each invocation.
          *******************************************************************************/
         private Invocation(QSession session, UiApiToolbox.Context context, String id, Map<String, Object> input, ToolCallScope scope, boolean confirmed)
         {
            this.session = session;
            this.context = context;
            this.id = id;
            this.input = input;
            this.scope = scope;
            this.confirmed = confirmed;
         }


         /*******************************************************************************
          ** Recheck policy before entering the application. Discard access immediately afterwards.
          *******************************************************************************/
         private UiApiToolbox.Outcome run(String requested)
         {
            if(session == null || !name().equals(requested) || (context.policy() != null && !context.policy().allows(name()))
               || (tool.write() && !confirmed && context.pendingActions() == null))
            {
               var result = new AiToolResult().withToolName(name()).withToolCallId(id).withOutcome(AiToolOutcome.DENIED)
                  .withSummary("Tool unavailable").withModelContent("Tool unavailable.");
               return (UiApiToolbox.Outcome.of(result, null, null, null));
            }
            active = Thread.currentThread();
            try
            {
               var result = tool.execute(this);
               return (UiApiToolbox.Outcome.of(result.reply(), result.operation(), result.status(), pending));
            }
            finally
            {
               active = null;
            }
         }


         /*******************************************************************************
          ** Prevent asynchronous reuse of a request or its authority.
          *******************************************************************************/
         private void checkActive()
         {
            if(active != Thread.currentThread())
            {
               throw (new IllegalStateException("This Assistant call has ended."));
            }
         }


         /*******************************************************************************
          ** The person making the call.
          *******************************************************************************/
         @Override
         public QSession session()
         {
            checkActive();
            return (session);
         }


         /*******************************************************************************
          ** Opaque call identifier.
          *******************************************************************************/
         @Override
         public String id()
         {
            return (id);
         }


         /*******************************************************************************
          ** Model input or the approved proposal.
          *******************************************************************************/
         @Override
         public Map<String, Object> input()
         {
            checkActive();
            return (input);
         }


         /*******************************************************************************
          ** Supplied exclusively by the confirmation service.
          *******************************************************************************/
         @Override
         public boolean confirmed()
         {
            return (confirmed);
         }


         /*******************************************************************************
          ** Some host calls occur outside a conversation.
          *******************************************************************************/
         @Override
         public boolean inTurn()
         {
            return (context.turnId() != null);
         }


         /*******************************************************************************
          ** Confirmations have no access to the proposing turn's state.
          *******************************************************************************/
         @Override
         public <T> T state(Class<T> type, Supplier<T> create)
         {
            checkActive();
            if(scope == null)
            {
               throw (new IllegalStateException("No turn state is available."));
            }
            return (scope.state(type, create));
         }


         /*******************************************************************************
          ** Use the restricted gateway and never let an extension choose credentials or headers.
          *******************************************************************************/
         @Override
         public Response invoke(String method, String path, Map<String, ?> parameters, Object body) throws QException
         {
            checkActive();
            if(!context.gateway().isInvocable(method, path))
            {
               return (new Response(403, null, null));
            }
            var call = new UiApiCall(method, path).withJsonBody(body);
            parameters.forEach(call::withPathParam);
            var result = context.gateway().invoke(context.prepare(call).withInvokedBy("assistant"));
            return (new Response(result.status(), result.isSuccess() ? result.json() : null, result.isSuccess() ? null : result.errorMessage()));
         }


         /*******************************************************************************
          ** Only one proposal, and never during a read or confirmation.
          *******************************************************************************/
         @Override
         public Integer propose(String operation, Map<String, Object> values, String title) throws QException
         {
            checkActive();
            if(!tool.write() || confirmed || pending != null || context.pendingActions() == null)
            {
               throw (new QPermissionDeniedException("This call cannot propose a write."));
            }
            pending = context.pendingActions().propose(new UiApiToolbox.ProposedWrite(id, name(), operation, null, null, values, title, name(), null, null));
            return (pending);
         }
      }
   }
}
