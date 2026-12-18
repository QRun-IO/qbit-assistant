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

package com.kingsrook.qbits.assistant;


import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.kingsrook.qbits.assistant.engine.ToolCallServiceInternals;
import com.kingsrook.qbits.assistant.tools.Toolboxes;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** What this module publishes as its test-jar: the fixture application and
 ** the eval harness of the testing package, for the provider modules' own
 ** tests, and nothing else.
 **
 ** This module's tests have helpers that reach behind the tool-call service
 ** on purpose (RuntimeInternals: the registry, the gateway and the tool
 ** families; ToolCallServiceInternals: a call without its log row;
 ** Toolboxes: a tool run with no service in front of it, and a context made
 ** by hand). Published, they would hand any project that depends on the
 ** test-jar a public way around the service. They are not published, and the
 ** published package does not need them.
 *******************************************************************************/
class TestJarContentsTest
{
   private static final String PUBLISHED = "com/kingsrook/qbits/assistant/testing/**";



   /*******************************************************************************
    ** Only the testing package and the two required notices are included.
    *******************************************************************************/
   @Test
   void theTestJarHoldsOnlyTestingClassesAndNotices() throws Exception
   {
      String  pom       = Files.readString(Path.of("pom.xml"), StandardCharsets.UTF_8);
      Matcher execution = Pattern.compile("<goal>test-jar</goal>\\s*</goals>\\s*<configuration>(.*?)</configuration>", Pattern.DOTALL).matcher(pom);
      assertThat(execution.find()).as("the test-jar execution says what it includes").isTrue();
      assertThat(execution.find()).as("there is one test-jar execution").isFalse();
      execution.reset();
      execution.find();

      List<String> includes = new ArrayList<>();
      Matcher      include  = Pattern.compile("<include>([^<]+)</include>").matcher(execution.group(1));
      while(include.find())
      {
         includes.add(include.group(1).strip());
      }
      assertThat(includes).as("what is published").containsExactly(PUBLISHED, "META-INF/LICENSE", "META-INF/NOTICE");
      assertThat(execution.group(1)).as("an include list, not an exclude list: a new helper is unpublished unless it is put in the testing package").doesNotContain("<exclude>");

      for(Class<?> helper : List.of(RuntimeInternals.class, ToolCallServiceInternals.class, Toolboxes.class))
      {
         assertThat(helper.getPackageName()).as(helper.getSimpleName() + " is not in the published package").doesNotStartWith("com.kingsrook.qbits.assistant.testing");
      }
   }



   /*******************************************************************************
    ** The published package stands on its own: it uses no test class outside
    ** itself (so the test-jar works without the rest of this module's tests),
    ** and in particular none of the helpers that reach behind the service.
    *******************************************************************************/
   @Test
   void thePublishedPackageNeedsNoTestClassOutsideItself()
   {
      JavaClasses testing = new ClassFileImporter().importPackages("com.kingsrook.qbits.assistant.testing");
      assertThat(testing).as("the testing package was found").isNotEmpty();
      noClasses().should().dependOnClassesThat(new DescribedPredicate<JavaClass>("a test class of this module outside the testing package")
      {
         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         public boolean test(JavaClass type)
         {
            boolean testClass = type.getSource().map(source -> source.getUri().toString().contains("/test-classes/")).orElse(false);
            return (testClass && !type.getPackageName().startsWith("com.kingsrook.qbits.assistant.testing"));
         }
      }).because("only the testing package is published in the test-jar").check(testing);
   }

}
