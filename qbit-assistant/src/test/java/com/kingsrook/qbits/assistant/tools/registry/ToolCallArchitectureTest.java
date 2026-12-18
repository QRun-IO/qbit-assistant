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


import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.SignedInPerson;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.api.specs.AssistantSpecs;
import com.kingsrook.qbits.assistant.engine.StarterPrompts;
import com.kingsrook.qbits.assistant.engine.ToolCallService;
import com.kingsrook.qbits.assistant.engine.TurnEngine;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.rag.RagService;
import com.kingsrook.qbits.assistant.tools.FilterLinkBuilder;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.javalin.http.Context;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** Architecture rules of the tool registry, on the production classes (the
 ** rules of ArchitectureTest already bind the registry package: it is under
 ** the tools package, so it may touch neither the store, the kernel nor a QQQ
 ** action):
 ** - outside the tools package, only ToolCallService runs a tool;
 ** - only ToolCallService writes a tool-call log row;
 ** - only the turn engine runs a call and logs it in two steps.
 *******************************************************************************/
class ToolCallArchitectureTest
{
   private static final String BASE  = "com.kingsrook.qbits.assistant..";
   private static final String TOOLS = "com.kingsrook.qbits.assistant.tools..";

   private static final String TOOLS_PACKAGE    = "com.kingsrook.qbits.assistant.tools";
   private static final String REGISTRY_PACKAGE = "com.kingsrook.qbits.assistant.tools.registry";

   ///////////////////////////////////////////////////////////////////////////
   // what a class outside the tools packages may use of them, apart from    //
   // the registry: the value types a result is read from, and the link      //
   // builder (no tool is run through any of them)                           //
   ///////////////////////////////////////////////////////////////////////////
   private static final Set<String> VALUE_TYPES = Set.of(
      UiApiToolbox.Context.class.getName(), UiApiToolbox.Outcome.class.getName(), UiApiToolbox.ProposedWrite.class.getName(), UiApiToolbox.PendingActions.class.getName(),
      FilterLinkBuilder.class.getName());

   ///////////////////////////////////////////////////////////////////////////
   // the only class that makes a tool context: the service, for a tool call  //
   // and for a read the assistant makes for itself (and the context's own    //
   // factory and derivations)                                                //
   ///////////////////////////////////////////////////////////////////////////
   private static final Set<String> CONTEXT_MAKERS = Set.of(ToolCallService.class.getName(), UiApiToolbox.Context.class.getName());

   ///////////////////////////////////////////////////////////////////////////
   // the classes that derive a narrower context for a read from one the      //
   // service made: the service, the starter prompts and the knowledge index  //
   ///////////////////////////////////////////////////////////////////////////
   private static final Set<String> CONTEXT_NARROWERS = Set.of(ToolCallService.class.getName(), StarterPrompts.class.getName(), RagService.class.getName(), UiApiToolbox.Context.class.getName());

   private static JavaClasses classes;



   /*******************************************************************************
    **
    *******************************************************************************/
   @BeforeAll
   static void importClasses()
   {
      classes = new ClassFileImporter()
         .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
         .importPackages("com.kingsrook.qbits.assistant");
   }



   /*******************************************************************************
    ** The chat, the confirm route and any later caller reach a tool through the
    ** service, so none of them can skip a step of it.
    *******************************************************************************/
   @Test
   void onlyTheServiceRunsATool()
   {
      noClasses().that().resideInAPackage(BASE).and().resideOutsideOfPackage(TOOLS).and().doNotHaveFullyQualifiedName(ToolCallService.class.getName())
         .should().callMethod(AssistantTool.class, "execute", ToolCallRequest.class)
         .orShould().callMethod(AssistantTool.class, "executeConfirmed", ConfirmedToolCall.class)
         .because("one tool call is run, for every caller, by ToolCallService")
         .check(classes);
   }



   /*******************************************************************************
    ** Every tool-call log row is built in one place.
    *******************************************************************************/
   @Test
   void onlyTheServiceLogsAToolCall()
   {
      noClasses().that().resideInAPackage(BASE).and().doNotHaveFullyQualifiedName(ToolCallService.class.getName())
         .should().callConstructor(AssistantToolCall.class)
         .because("one tool call is logged, for every caller, by ToolCallService")
         .check(classes);
   }



   /*******************************************************************************
    ** A caller cannot forget the log row. Only the turn engine uses the two
    ** halves of a call (execute in its workers, log in call order afterwards);
    ** every other caller has executeAndLog, which does both.
    *******************************************************************************/
   @Test
   void onlyTheTurnEngineRunsACallAndLogsItInTwoSteps()
   {
      noClasses().that().resideInAPackage(BASE).and().doNotHaveFullyQualifiedName(ToolCallService.class.getName()).and().doNotHaveFullyQualifiedName(TurnEngine.class.getName())
         .should().callMethod(ToolCallService.class, "execute", ToolCall.class, ToolCallScope.class)
         .orShould().callMethod(ToolCallService.class, "log", ToolCall.class, ToolCallScope.class, ToolCallOutcome.class)
         .because("a tool call that is run is logged: callers other than the turn engine use ToolCallService.executeAndLog")
         .check(classes);
   }



   /*******************************************************************************
    ** What a tool is run with (the context, with its policy, gateway and
    ** credentials) and what a confirmed write is run with (the table, the
    ** record, the values) are made by the service, from what it found out
    ** itself. No caller can make one and hand it over.
    *******************************************************************************/
   @Test
   void onlyTheServiceMakesWhatAToolRunsWith()
   {
      ///////////////////////////////////////////////////////////////////////
      // the compiler holds this for code outside this repository: neither  //
      // type, nor a tool's context, has a public constructor               //
      ///////////////////////////////////////////////////////////////////////
      for(Class<?> type : List.of(ToolCallRequest.class, ConfirmedToolCall.class, UiApiToolbox.Context.class))
      {
         assertThat(type.getConstructors()).as(type.getSimpleName() + " has no public constructor").isEmpty();
         assertThat(Modifier.isFinal(type.getModifiers())).as(type.getSimpleName() + " is final").isTrue();
      }
      assertThat(ToolCallService.Permit.class.getDeclaredConstructors()).as("only the service makes its permit").allMatch(constructor -> Modifier.isPrivate(constructor.getModifiers()));

      ///////////////////////////////////////////////////////////////////////
      // and inside it, only the service uses the factories that take its  //
      // permit; the constructors are called by nothing but those factories //
      ///////////////////////////////////////////////////////////////////////
      noClasses().that().resideInAPackage(BASE).and().doNotHaveFullyQualifiedName(ToolCallService.class.getName())
         .should().callMethodWhere(target(owner(ToolCallRequest.class.getName()).or(owner(ConfirmedToolCall.class.getName())).or(owner(UiApiToolbox.Context.class.getName())))
            .and(new DescribedPredicate<JavaCall<?>>("the factory that takes the service's permit")
            {
               /*******************************************************************************
                **
                *******************************************************************************/
               @Override
               public boolean test(JavaCall<?> call)
               {
                  return ("of".equals(call.getTarget().getName()));
               }
            }))
         .because("a tool's request, its context and a confirmed write are built by ToolCallService, never by its caller")
         .check(classes);
      noClasses().that().resideInAPackage(BASE).and().doNotHaveFullyQualifiedName(ToolCallRequest.class.getName()).and().doNotHaveFullyQualifiedName(ConfirmedToolCall.class.getName())
         .should().callConstructorWhere(target(owner(ToolCallRequest.class.getName()).or(owner(ConfirmedToolCall.class.getName()))))
         .because("a tool's request and a confirmed write are built through the factories that take the service's permit")
         .check(classes);
   }



   /*******************************************************************************
    ** A confirmed write is run for the confirm route, by nothing else.
    *******************************************************************************/
   @Test
   void onlyTheAssistantApiConfirms()
   {
      noClasses().that().resideInAPackage(BASE).and().doNotHaveFullyQualifiedName(AssistantApi.class.getName())
         .should().callMethod(ToolCallService.class, "confirm", SignedInPerson.class, Integer.class)
         .orShould().callMethod(ToolCallService.class, "review", SignedInPerson.class, Integer.class, String.class)
         .because("only the authenticated action API may review or confirm a pending action")
         .check(classes);
   }



   /*******************************************************************************
    ** A request's session and its credentials are bound in one place: the
    ** assistant's route handler, where the session setup has just run.
    *******************************************************************************/
   @Test
   void onlyTheRouteBindsARequestsCredentialsToItsSession()
   {
      noClasses().that().resideInAPackage(BASE).and().haveNameNotMatching(Pattern.quote(AssistantSpecs.class.getName()) + "(\\$.*)?")
         .should().callMethod(SignedInPerson.class, "ofRequest", Context.class)
         .because("only the route's session setup knows that a session and a request's credentials are the same person's")
         .check(classes);
   }



   /*******************************************************************************
    ** The toolboxes cannot be called around the service. Outside the tools
    ** packages a tool is reached through the registry's interfaces and through
    ** nothing else: no class calls a method or constructor of a toolbox, a tool
    ** or a family, except
    ** - the runtime, which builds them and hands them to their families;
    ** - the value types a result or a proposed write is read from (a tool
    **   context is made only by the service; the starter prompts and the
    **   knowledge index only derive a narrower one for a read from it);
    ** - UiApiToolbox.read, the assistant's own reads (four read tools, never a
    **   change), for the starter prompts and the knowledge index, with a
    **   context the service made for a person it checked;
    ** - UiApiToolbox.notAWriteTool, a refusal the service builds.
    *******************************************************************************/
   @Test
   void nothingOutsideTheToolsCallsIntoThemExceptThroughTheRegistry()
   {
      noClasses().that().resideInAPackage(BASE).and().resideOutsideOfPackage(TOOLS)
         .should().callCodeUnitWhere(new DescribedPredicate<JavaCall<?>>("a member of the tools packages that is not the registry's and not allowed to that caller")
         {
            /*******************************************************************************
             **
             *******************************************************************************/
            @Override
            public boolean test(JavaCall<?> call)
            {
               String targetPackage = call.getTargetOwner().getPackageName();
               boolean inTools      = targetPackage.equals(TOOLS_PACKAGE) || targetPackage.startsWith(TOOLS_PACKAGE + ".");
               boolean inRegistry   = targetPackage.equals(REGISTRY_PACKAGE) || targetPackage.startsWith(REGISTRY_PACKAGE + ".");
               return (inTools && !inRegistry && !allowed(call));
            }
         })
         .because("a tool is run by ToolCallService through the registry; a toolbox called directly would skip its checks and its log row")
         .check(classes);
   }



   /*******************************************************************************
    ** The context of a read the assistant makes for itself is the service's
    ** too: only the starter prompts' caller (the assistant API) and the
    ** knowledge index ask the service for one, and nothing in the assistant
    ** calls a constructor of a context except the context itself.
    *******************************************************************************/
   @Test
   void onlyTheServiceMakesTheContextOfAnOwnRead()
   {
      noClasses().that().resideInAPackage(BASE).and().doNotHaveFullyQualifiedName(UiApiToolbox.Context.class.getName())
         .should().callConstructorWhere(target(owner(UiApiToolbox.Context.class.getName())))
         .because("a context is made through the factory that takes the service's permit, or derived from one that was")
         .check(classes);
      noClasses().that().resideInAPackage(BASE).and().doNotHaveFullyQualifiedName(AssistantApi.class.getName()).and().doNotHaveFullyQualifiedName(RagService.class.getName())
         .should().callMethod(ToolCallService.class, "readContext", SignedInPerson.class, Duration.class)
         .because("the assistant's own reads are the starter prompts' and the knowledge index's, and nobody else's")
         .check(classes);
   }



   /*******************************************************************************
    ** A knowledge hit is read again (get_record with the asking person's
    ** session, with no log row of its own) for the knowledge tool and the
    ** index, and for nothing else: it is not a way to read a record around the
    ** service.
    *******************************************************************************/
   @Test
   void onlyTheKnowledgeToolReadsAHitAgain()
   {
      noClasses().that().resideInAPackage(BASE).and().resideOutsideOfPackage(TOOLS).and().doNotHaveFullyQualifiedName(RagService.class.getName())
         .should().callMethod(RagService.class, "read", UiApiToolbox.Context.class, String.class, String.class)
         .because("RagService.read serves the knowledge tool, whose call the service checked and logs")
         .check(classes);
   }



   /*******************************************************************************
    ** Whether a call from outside the tools packages into them is one of the
    ** few that run no tool call of a model.
    *******************************************************************************/
   private static boolean allowed(JavaCall<?> call)
   {
      String owner  = call.getTargetOwner().getName();
      String name   = call.getTarget().getName();
      String origin = call.getOriginOwner().getName();
      if(owner.equals(UiApiToolbox.Context.class.getName()) && ("<init>".equals(name) || "of".equals(name)))
      {
         return (CONTEXT_MAKERS.stream().anyMatch(maker -> origin.equals(maker) || origin.startsWith(maker + "$")));
      }
      if(owner.equals(UiApiToolbox.Context.class.getName()) && name.startsWith("forRead"))
      {
         return (CONTEXT_NARROWERS.stream().anyMatch(narrower -> origin.equals(narrower) || origin.startsWith(narrower + "$")));
      }
      if(VALUE_TYPES.contains(owner))
      {
         return (true);
      }
      if(origin.equals(AssistantRuntime.class.getName()) || origin.startsWith(AssistantRuntime.class.getName() + "$"))
      {
         ///////////////////////////////////////////////////////////////////
         // the runtime builds the toolboxes and their families, and     //
         // hands the record tools the host's rules for widgets and for  //
         // reading files                                                //
         ///////////////////////////////////////////////////////////////////
         return ("<init>".equals(name) || "withScheduledDeliveryCheck".equals(name) || "withWidgetRules".equals(name) || "withFileSettings".equals(name));
      }
      if(owner.equals(UiApiToolbox.class.getName()))
      {
         return (switch(name)
         {
            case "read" -> origin.startsWith(StarterPrompts.class.getName()) || origin.startsWith(RagService.class.getName());
            case "<init>" -> origin.startsWith(RagService.class.getName());
            case "notAWriteTool" -> origin.equals(ToolCallService.class.getName());
            default -> false;
         });
      }
      return (false);
   }



   /*******************************************************************************
    ** A call's target, by the class that declares it.
    *******************************************************************************/
   private static DescribedPredicate<JavaCall<?>> target(DescribedPredicate<JavaClass> owner)
   {
      return (new DescribedPredicate<>("target owner " + owner.getDescription())
      {
         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         public boolean test(JavaCall<?> call)
         {
            return (owner.test(call.getTargetOwner()));
         }
      });
   }



   /*******************************************************************************
    ** A class by its name.
    *******************************************************************************/
   private static DescribedPredicate<JavaClass> owner(String className)
   {
      return (new DescribedPredicate<>(className)
      {
         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         public boolean test(JavaClass javaClass)
         {
            return (javaClass.getName().equals(className));
         }
      });
   }

}
