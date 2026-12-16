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
import com.kingsrook.qbits.assistant.AssistantExtensions;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.SignedInPerson;
import com.kingsrook.qbits.assistant.api.extension.ExtensionHost;
import com.kingsrook.qbits.assistant.engine.ToolCallService;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.exceptions.QPermissionDeniedException;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** Exercise the public contract through the authenticated tool service.
 *******************************************************************************/
class ExtensionToolFamilyTest extends BaseAssistantTest
{
   private static final String READ  = "extension_read";
   private static final String WRITE = "extension_save";
   private ExtensionHost.Call retained;
   private int                changes;


   /*******************************************************************************
    ** Register as a host before the fixture builds its Assistant.
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.withToolFamily(new ExtensionToolFamily(reader -> List.of(new ExampleTool(READ), new ExampleTool(WRITE))));
   }


   /*******************************************************************************
    ** A read cannot create a pending action or retain its authenticated gateway.
    *******************************************************************************/
   @Test
   void readHasOnlyTheCurrentCall() throws Exception
   {
      var actor = SignedInPerson.ofSession(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.EDITOR, config));
      var calls = config.getRuntime().getToolCalls();
      var read = calls.executeAndLog(new ToolCall(actor, "read", READ, Map.of()), null, false);
      assertThat(read.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(changes).isZero();
      assertThatThrownBy(() -> retained.session()).isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() -> retained.invoke("GET", "/metaData", Map.of(), null)).isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() -> retained.propose("POST /save", Map.of(), "Save")).isInstanceOf(IllegalStateException.class);
   }


   /*******************************************************************************
    ** Only one proposal is accepted per call. The confirmation uses the stored arguments.
    *******************************************************************************/
   @Test
   void writeRequiresItsOwnApproval() throws Exception
   {
      var actor = SignedInPerson.ofSession(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.EDITOR, config));
      var calls = config.getRuntime().getToolCalls();
      var proposal = calls.executeAndLog(new ToolCall(actor, "write", WRITE, Map.of("value", "requested")), null, false);
      assertThat(proposal.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(changes).isZero();
      Integer pending = proposal.extras().getPendingActionId();
      assertThat(pending).isNotNull();
      assertThat(calls.confirm(actor, pending).action().getStatus()).isEqualTo("EXECUTED");
      assertThat(changes).isEqualTo(1);
      assertThatThrownBy(() -> calls.confirm(actor, pending)).isInstanceOf(ToolCallService.ConfirmationRefused.class);
      assertThat(changes).isEqualTo(1);
   }


   /*******************************************************************************
    ** Listing and reviewing a proposal must never put its payload into diagnostic strings.
    *******************************************************************************/
   @Test
   void diagnosticsExcludePrivateData()
   {
      String privateValue = "private source text";
      var pending = new ExtensionHost.Pending(1, WRITE, privateValue, privateValue);
      var response = new ExtensionHost.Response(400, Map.of("data", privateValue), privateValue);
      var result = new ExtensionHost.Result(new AiToolResult().withModelContent(privateValue), privateValue, 200);
      assertThat(pending.toString()).doesNotContain(privateValue);
      assertThat(response.toString()).doesNotContain(privateValue);
      assertThat(result.toString()).doesNotContain(privateValue);
   }


   /*******************************************************************************
    ** A host must explicitly own the runtime it acts on.
    *******************************************************************************/
   @Test
   void cannotAttachToSomeoneElsesRuntime()
   {
      try(var late = new AssistantExtensions(config))
      {
         assertThatThrownBy(() -> late.register(reader -> List.of())).isInstanceOf(IllegalStateException.class);
         assertThatThrownBy(() -> late.contribute(qInstance)).isInstanceOf(IllegalStateException.class);
         assertThat(late.reader()).isNull();
         assertThat(late.available(AssistantTestFixture.ownerSession(AssistantTestFixture.EDITOR, config))).isFalse();
         assertThatThrownBy(late::pending).isInstanceOf(QPermissionDeniedException.class);
      }
   }


   /*******************************************************************************
    ** Example of an application tool that requests a change without receiving credentials.
    *******************************************************************************/
   private final class ExampleTool implements ExtensionHost.Tool
   {
      private final String name;


      /*******************************************************************************
       ** The two tools share the same minimal schema.
       *******************************************************************************/
      private ExampleTool(String name)
      {
         this.name = name;
      }


      /*******************************************************************************
       ** Registry key.
       *******************************************************************************/
      @Override
      public String name()
      {
         return (name);
      }


      /*******************************************************************************
       ** Only the save tool accepts a confirmation.
       *******************************************************************************/
      @Override
      public boolean write()
      {
         return (WRITE.equals(name));
      }


      /*******************************************************************************
       ** Offer the tool when the Assistant user has access.
       *******************************************************************************/
      @Override
      public ExtensionHost.Definition definition(QSession user)
      {
         return (new ExtensionHost.Definition("Example tool", Map.of("type", "object")));
      }


      /*******************************************************************************
       ** Never accept two proposals or let the model choose the reviewed parameters.
       *******************************************************************************/
      @Override
      public ExtensionHost.Result execute(ExtensionHost.Call call)
      {
         retained = call;
         var result = new AiToolResult().withToolName(name).withToolCallId(call.id())
            .withOutcome(AiToolOutcome.OK).withSummary("Example").withModelContent("Example");
         if(write() && !call.confirmed())
         {
            try
            {
               Integer id = call.propose("POST /save", Map.of("value", "reviewed"), "Save");
               result.withPermissionCheck("pending:" + id);
            }
            catch(QException e)
            {
               throw (new AssertionError(e));
            }
         }
         else if(write())
         {
            assertThat(call.input()).containsEntry("value", "reviewed");
            changes++;
         }
         assertThatThrownBy(() -> call.propose("POST /save", Map.of(), "Save")).isInstanceOf(QPermissionDeniedException.class);
         return (new ExtensionHost.Result(result, write() ? "POST /save" : "GET /read", 200));
      }
   }
}
