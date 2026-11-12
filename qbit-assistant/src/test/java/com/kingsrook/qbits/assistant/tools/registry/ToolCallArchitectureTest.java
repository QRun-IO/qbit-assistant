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


import com.kingsrook.qbits.assistant.engine.ToolCallService;
import com.kingsrook.qbits.assistant.engine.TurnEngine;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;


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
         .should().callMethod(ToolCallService.class, "execute", ToolCallRequest.class)
         .orShould().callMethod(ToolCallService.class, "log", ToolCallRequest.class, ToolCallOutcome.class)
         .because("a tool call that is run is logged: callers other than the turn engine use ToolCallService.executeAndLog")
         .check(classes);
   }

}
