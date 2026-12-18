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

package com.example.assistanthost;


import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.SignedInPerson;
import com.kingsrook.qbits.assistant.engine.ToolCallService;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.spi.ModelToolDefinition;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.AssistantTool;
import com.kingsrook.qbits.assistant.tools.registry.ConfirmedToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallRequest;
import com.kingsrook.qbits.assistant.tools.registry.ToolCheck;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.tools.registry.ToolKind;
import com.kingsrook.qbits.assistant.tools.registry.ToolOffer;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** The module as a host application sees it: from a package that is not the
 ** assistant's, with nothing but its public surface.
 **
 ** A host registers its own tool family and its tools run through the
 ** tool-call service, with every check and a log row. What a host cannot do
 ** is run a tool, or a change, around the service: the ways that used to
 ** exist do not compile any more from outside the assistant's packages (this
 ** test compiles each of them and expects the compiler to refuse), and the
 ** one thing that still compiles (a factory called without the service's
 ** permit) is refused when it runs.
 *******************************************************************************/
class HostToolFamilyTest extends BaseAssistantTest
{
   private static final String HOST_READ    = "host_lookup";
   private static final String HOST_PROPOSE = "host_change";

   private static final AtomicInteger CONFIRMED = new AtomicInteger();

   private static final String IMPORTS = """
      package com.example.assistanthost;
      import java.util.Map;
      import com.kingsrook.qbits.assistant.AssistantRuntime;
      import com.kingsrook.qbits.assistant.SignedInPerson;
      import com.kingsrook.qbits.assistant.engine.ToolCallService;
      import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
      import com.kingsrook.qbits.assistant.tools.registry.*;
      import com.kingsrook.qqq.backend.core.model.session.QSession;
      """;



   /*******************************************************************************
    ** The host's family, registered the one way there is.
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.withToolFamily(new HostFamily());
   }



   /*******************************************************************************
    ** A host's tools run through the service like the assistant's own: the
    ** read tool answers and has its row; the proposing tool only proposes, and
    ** its change runs once the person confirms it.
    *******************************************************************************/
   @Test
   void aHostsOwnToolFamilyRunsThroughTheService() throws Exception
   {
      CONFIRMED.set(0);
      AssistantRuntime runtime = config.getRuntime();
      SignedInPerson   editor  = SignedInPerson.ofSession(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.EDITOR, config));

      assertThat(runtime.getToolCalls().offers(editor, HOST_READ)).isTrue();
      ToolCallOutcome read = runtime.getToolCalls().executeAndLog(new ToolCall(editor, "host-1", HOST_READ, Map.of("question", "anything")), null, false);
      assertThat(read.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(read.result().getModelContent()).isEqualTo("Looked it up as " + AssistantTestFixture.EDITOR);

      ToolCallOutcome proposed = runtime.getToolCalls().executeAndLog(new ToolCall(editor, "host-2", HOST_PROPOSE, Map.of()), null, false);
      assertThat(proposed.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(CONFIRMED.get()).as("nothing ran yet").isZero();

      ToolCallService.Confirmation confirmation = runtime.getToolCalls().confirm(editor, proposed.extras().getPendingActionId());
      assertThat(confirmation.action().getStatus()).isEqualTo(AssistantPendingAction.STATUS_EXECUTED);
      assertThat(CONFIRMED.get()).as("the host's change ran once, after the confirmation").isEqualTo(1);
      assertThatThrownBy(() -> runtime.getToolCalls().confirm(editor, proposed.extras().getPendingActionId())).isInstanceOf(ToolCallService.ConfirmationRefused.class);
      assertThat(CONFIRMED.get()).isEqualTo(1);

      QContext.init(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.EDITOR, config));
      assertThat(runtime.getStore().query(AssistantToolCall.TABLE_NAME, new QQueryFilter(), AssistantToolCall.class)).as("every call has its row: the read, the proposal, the confirmed change")
         .extracting(AssistantToolCall::getToolName).containsExactlyInAnyOrder(HOST_READ, HOST_PROPOSE, HOST_PROPOSE);
   }



   /*******************************************************************************
    ** What a host is given compiles from its own package: implementing a tool
    ** and a family, registering it, and the service's entry points.
    *******************************************************************************/
   @Test
   void whatAHostMayUseCompilesFromItsOwnPackage() throws Exception
   {
      assertThat(compile("""
         class Allowed
         {
            Object use(AssistantRuntime runtime, SignedInPerson person, AssistantTool tool, ToolCallRequest request, ConfirmedToolCall confirmed) throws Exception
            {
               runtime.getToolCalls().offers(person, "host_lookup");
               runtime.getToolCalls().executeAndLog(new ToolCall(person, "id", "host_lookup", Map.of()), null, false);
               runtime.getToolCalls().confirm(person, 1);
               runtime.getToolCalls().cancel(person, 1);
               request.context().gateway();
               request.context().pendingActions();
               request.session();
               confirmed.values();
               confirmed.recordVersion();
               return (SignedInPerson.ofSession(runtime.getQInstance(), person.session()));
            }
         }
         """)).as("the control: the compiler and its classpath work").isEmpty();
   }



   /*******************************************************************************
    ** Every way around the service is refused by the compiler from outside the
    ** assistant's packages: the registry and the gateway cannot be asked for,
    ** a call cannot be run without its row or a row written without a call, a
    ** person cannot be made from an unchecked session, and nothing a tool is
    ** run with can be constructed.
    *******************************************************************************/
   @Test
   void theWaysAroundTheServiceDoNotCompile() throws Exception
   {
      Map<String, String> bypasses = Map.ofEntries(
         Map.entry("the runtime's tool registry", "Object o = runtime.getToolRegistry();"),
         Map.entry("the runtime's tool registry, by its new name", "Object o = runtime.toolRegistry();"),
         Map.entry("the runtime's tool families", "Object o = runtime.ownToolFamilies();"),
         Map.entry("the runtime's UI API gateway", "Object o = runtime.getUiApiGateway();"),
         Map.entry("the runtime's UI API gateway, by its new name", "Object o = runtime.uiApiGateway();"),
         Map.entry("the service's registry", "Object o = runtime.getToolCalls().getRegistry();"),
         Map.entry("running a call without its row", "Object o = runtime.getToolCalls().execute(new ToolCall(person, \"id\", \"list_tables\", Map.of()), scope);"),
         Map.entry("writing a row without a call", "Object o = runtime.getToolCalls().log(new ToolCall(person, \"id\", \"list_tables\", Map.of()), scope, null);"),
         Map.entry("withdrawing somebody's proposal", "runtime.getToolCalls().withdraw(new ToolCall(person, \"id\", \"list_tables\", Map.of()), scope);"),
         Map.entry("a tool call request", "Object o = new ToolCallRequest(session, context, \"id\", \"create_record\", Map.of(), scope);"),
         Map.entry("a confirmed tool call", "Object o = new ConfirmedToolCall(session, context, \"id\", \"create_record\", \"t\", null, Map.of(), \"u\");"),
         Map.entry("a confirmed tool call with a version", "Object o = new ConfirmedToolCall(session, context, \"id\", \"create_record\", \"t\", null, Map.of(), \"u\", null);"),
         Map.entry("a tool context", "Object o = new UiApiToolbox.Context(\"uuid\", null, null, null, null, null, null);"),
         Map.entry("a tool context, the short way", "Object o = new UiApiToolbox.Context(\"uuid\", null, null, null, null);"),
         Map.entry("the service's permit", "Object o = new ToolCallService.Permit();"),
         Map.entry("a person from an unchecked session", "Object o = SignedInPerson.ofSession(session);"));

      for(Map.Entry<String, String> bypass : bypasses.entrySet())
      {
         List<String> errors = compile("""
            class Bypass
            {
               void use(AssistantRuntime runtime, SignedInPerson person, QSession session, UiApiToolbox.Context context, ToolCallScope scope) throws Exception
               {
                  %s
               }
            }
            """.formatted(bypass.getValue()));
         assertThat(errors).as(bypass.getKey() + " must not compile from a host's package: " + bypass.getValue()).isNotEmpty();
      }
   }



   /*******************************************************************************
    ** The factories that take the service's permit are public (the service is
    ** in another package than what it makes), and nobody but the service has a
    ** permit: without one they refuse. The service's public entry points are
    ** these and no others.
    *******************************************************************************/
   @Test
   void withoutTheServicesPermitNothingAToolRunsWithIsMade()
   {
      assertThatThrownBy(() -> ToolCallRequest.of(null, null, null, "id", "create_record", Map.of(), null)).isInstanceOf(NullPointerException.class).hasMessageContaining("Only the tool-call service");
      assertThatThrownBy(() -> ConfirmedToolCall.of(null, null, null, "id", "create_record", "t", null, Map.of(), "u", null)).isInstanceOf(NullPointerException.class).hasMessageContaining("Only the tool-call service");
      assertThatThrownBy(() -> UiApiToolbox.Context.of(null, "uuid", null, null, null, null, null, null)).isInstanceOf(NullPointerException.class).hasMessageContaining("Only the tool-call service");

      assertThat(ToolCallService.Permit.class.getDeclaredConstructors()).allMatch(constructor -> Modifier.isPrivate(constructor.getModifiers()));
      assertThat(Arrays.stream(ToolCallService.class.getDeclaredFields()).filter(field -> field.getType() == ToolCallService.Permit.class)).as("the permit is the service's own")
         .allMatch(field -> Modifier.isPrivate(field.getModifiers()));
      assertThat(Arrays.stream(ToolCallService.class.getDeclaredMethods()).filter(method -> Modifier.isPublic(method.getModifiers()))).as("no public method hands the permit out")
         .noneMatch(method -> method.getReturnType() == ToolCallService.Permit.class);
      assertThat(Arrays.stream(ToolCallService.class.getDeclaredMethods()).filter(method -> Modifier.isPublic(method.getModifiers())).map(Method::getName).distinct().sorted())
         .as("the service's public entry points").containsExactly("cancel", "confirm", "executeAndLog", "expiredIfDue", "failAbandonedActions", "offers", "offersAny", "outcomeName", "readContext", "review", "summary");
      assertThat(Arrays.stream(AssistantRuntime.class.getDeclaredMethods()).filter(method -> Modifier.isPublic(method.getModifiers())).map(method -> method.getReturnType().getSimpleName()))
         .as("the runtime hands out no registry, gateway, toolbox or tool family").doesNotContain("ToolRegistry", "UiApiGateway", "UiApiToolbox", "KnowledgeTool", "BulkLoadTools").noneMatch(type -> type.contains("ToolFamily"));
   }



   /*******************************************************************************
    ** Compile one class of a host's package against this test's classpath; the
    ** compiler's errors (none when it compiles). Nothing is kept.
    *******************************************************************************/
   private static List<String> compile(String body) throws Exception
   {
      JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
      assertThat(compiler).as("the tests run on a JDK").isNotNull();
      String name   = body.contains("class Allowed") ? "Allowed" : "Bypass";
      String source = IMPORTS + body;
      JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///com/example/assistanthost/" + name + ".java"), JavaFileObject.Kind.SOURCE)
      {
         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         public CharSequence getCharContent(boolean ignoreEncodingErrors)
         {
            return (source);
         }
      };
      Path out = Files.createTempDirectory("assistant-host-compile");
      try
      {
         DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
         String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
         compiler.getTask(null, null, diagnostics, List.of("-proc:none", "-classpath", classpath, "-d", out.toString()), null, List.of(file)).call();
         List<String> errors = new ArrayList<>();
         for(Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics())
         {
            if(diagnostic.getKind() == Diagnostic.Kind.ERROR)
            {
               errors.add(diagnostic.getMessage(Locale.ROOT));
            }
         }
         return (errors);
      }
      finally
      {
         try(var files = Files.walk(out))
         {
            files.sorted((a, b) -> b.compareTo(a)).forEach(path -> path.toFile().delete());
         }
      }
   }



   /*******************************************************************************
    ** A host's family: one tool that reads, one that proposes a change.
    *******************************************************************************/
   private static final class HostFamily implements ToolFamily
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<AssistantTool> tools(AssistantRuntime runtime)
      {
         return (List.of(new HostTool(HOST_READ), new HostTool(HOST_PROPOSE)));
      }
   }



   /*******************************************************************************
    ** One of the host's tools.
    *******************************************************************************/
   private static final class HostTool implements AssistantTool
   {
      private final String name;



      /*******************************************************************************
       **
       *******************************************************************************/
      private HostTool(String name)
      {
         this.name = name;
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public String name()
      {
         return (name);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ToolKind kind()
      {
         return (HOST_PROPOSE.equals(name) ? ToolKind.PROPOSE : ToolKind.READ);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public List<ToolCheck> checks()
      {
         return (HOST_PROPOSE.equals(name) ? List.of(ToolCheck.TOOL_SWITCH, ToolCheck.CONFIRMATION) : List.of(ToolCheck.TOOL_SWITCH));
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public ModelToolDefinition definition(ToolOffer offer)
      {
         return (offer.allows(name) ? new ModelToolDefinition().withName(name).withDescription("A host's tool.").withStrict(false).withInputSchema(Map.of("type", "object")) : null);
      }



      /*******************************************************************************
       ** The read answers as the person of the request; the other proposes.
       *******************************************************************************/
      @Override
      public ToolCallOutcome execute(ToolCallRequest request)
      {
         AiToolResult result = new AiToolResult().withToolCallId(request.toolCallId()).withToolName(name).withOutcome(AiToolOutcome.OK);
         if(HOST_READ.equals(name))
         {
            return (ToolCallOutcome.of(result.withSummary("Looked it up").withModelContent("Looked it up as " + request.context().sessionUUID())));
         }
         try
         {
            Integer actionId = request.context().pendingActions().propose(new UiApiToolbox.ProposedWrite(request.toolCallId(), name, "POST /host", "host_thing", null, Map.of("name", "x"), "Change a thing of the host's"));
            return (ToolCallOutcome.of(UiApiToolbox.Outcome.of(result.withSummary("Proposed").withModelContent("Proposed."), "POST /host", null, actionId)));
         }
         catch(QException e)
         {
            throw (new IllegalStateException(e));
         }
      }



      /*******************************************************************************
       ** The host's change, once the person confirmed it.
       *******************************************************************************/
      @Override
      public UiApiToolbox.Outcome executeConfirmed(ConfirmedToolCall call)
      {
         CONFIRMED.incrementAndGet();
         AiToolResult result = new AiToolResult().withToolCallId(call.toolCallId()).withToolName(name).withOutcome(AiToolOutcome.OK).withSummary("Changed").withModelContent("Changed.");
         result.setDurationMs(0L);
         return (UiApiToolbox.Outcome.of(result, "POST /host", 200, null));
      }
   }
}
