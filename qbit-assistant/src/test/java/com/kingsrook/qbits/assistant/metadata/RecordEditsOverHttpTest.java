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

package com.kingsrook.qbits.assistant.metadata;


import java.util.Map;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantProfile;
import com.kingsrook.qbits.assistant.model.AssistantSkill;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** The assistant's settings are records an administrator edits on record
 ** screens, which save only the fields that were changed (see RecordScreen).
 ** A save of one field is held to the rules on the stored row with the change
 ** applied, and leaves every other field as it is: a rule's default is for a
 ** value the row does not have, never for one the save did not send.
 **
 ** Budgets are in BudgetEditOverHttpTest; providers and models, knowledge
 ** sources and scheduled tasks are with their own tests.
 *******************************************************************************/
class RecordEditsOverHttpTest extends BaseAssistantTest
{
   private RecordScreen screen;



   /*******************************************************************************
    ** The administrator's screen.
    *******************************************************************************/
   @BeforeEach
   void administrator()
   {
      screen = new RecordScreen(UiApiTestServer.serve(qInstance, config), AssistantTestFixture.ADMIN);
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.ADMIN, config));
   }



   /*******************************************************************************
    ** A profile that is switched off and routes by heuristic stays so when
    ** only its display name is saved.
    *******************************************************************************/
   @Test
   void aProfileKeepsWhatASaveDidNotSend() throws Exception
   {
      AssistantProfile profile = store().insert(new AssistantProfile().withName("analyst").withDisplayName("Analyst").withRoutingMode("HEURISTIC")
         .withEnabled(false).withIsDefault(false).withPersonality("Brief."));
      Map<String, Object> expected = screen.read(AssistantProfile.TABLE_NAME, profile.getId());

      UiApiResult saved = screen.change(AssistantProfile.TABLE_NAME, profile.getId(), Map.of("displayName", "Data analyst"));
      assertThat(saved.status()).as(saved.body()).isEqualTo(200);
      Map<String, Object> after = screen.read(AssistantProfile.TABLE_NAME, profile.getId());
      expected.put("displayName", "Data analyst");
      expected.put("modifyDate", after.get("modifyDate"));
      assertThat(after).as("only the display name changed").isEqualTo(expected);
      assertThat(after.get("routingMode")).isEqualTo("HEURISTIC");
      assertThat(after.get("enabled")).isEqualTo(false);

      UiApiResult routing = screen.change(AssistantProfile.TABLE_NAME, profile.getId(), Map.of("routingMode", "SOMETIMES"));
      assertThat(routing.status()).isEqualTo(400);
      assertThat(routing.body()).contains("Routing mode must be OFF, HEURISTIC or CLASSIFIER.");
      UiApiResult app = screen.change(AssistantProfile.TABLE_NAME, profile.getId(), Map.of("appName", "no-such-app"));
      assertThat(app.status()).isEqualTo(400);
      assertThat(screen.read(AssistantProfile.TABLE_NAME, profile.getId())).as("nothing stored").isEqualTo(after);
   }



   /*******************************************************************************
    ** Marking a profile the default on its screen leaves it the default, and
    ** unmarks the one that was.
    *******************************************************************************/
   @Test
   void theProfileMarkedDefaultOnItsScreenIsTheOneDefault() throws Exception
   {
      AssistantProfile first  = store().insert(new AssistantProfile().withName("first").withDisplayName("First").withEnabled(true).withIsDefault(true));
      AssistantProfile second = store().insert(new AssistantProfile().withName("second").withDisplayName("Second").withEnabled(true).withIsDefault(false));

      UiApiResult saved = screen.change(AssistantProfile.TABLE_NAME, second.getId(), Map.of("isDefault", "true"));
      assertThat(saved.status()).as(saved.body()).isEqualTo(200);
      assertThat(store().query(AssistantProfile.TABLE_NAME, new QQueryFilter().withCriteria("isDefault", QCriteriaOperator.EQUALS, true), AssistantProfile.class))
         .extracting(AssistantProfile::getId).containsExactly(second.getId());
      assertThat(screen.read(AssistantProfile.TABLE_NAME, first.getId()).get("isDefault")).isEqualTo(false);
   }



   /*******************************************************************************
    ** A skill that is switched off stays off when only its description is
    ** saved, and its instructions stay bounded.
    *******************************************************************************/
   @Test
   void aSkillKeepsWhatASaveDidNotSend() throws Exception
   {
      AssistantSkill skill = store().insert(new AssistantSkill().withName("summaries").withInstructions("Summarize in three lines.").withEnabled(false));
      Map<String, Object> expected = screen.read(AssistantSkill.TABLE_NAME, skill.getId());

      UiApiResult saved = screen.change(AssistantSkill.TABLE_NAME, skill.getId(), Map.of("description", "Short summaries"));
      assertThat(saved.status()).as(saved.body()).isEqualTo(200);
      Map<String, Object> after = screen.read(AssistantSkill.TABLE_NAME, skill.getId());
      expected.put("description", "Short summaries");
      expected.put("modifyDate", after.get("modifyDate"));
      assertThat(after).as("only the description changed").isEqualTo(expected);
      assertThat(after.get("enabled")).isEqualTo(false);
   }



   /*******************************************************************************
    ** A data access row of a process stays a row of that process when only its
    ** mode is saved, and the mode is one of the three.
    *******************************************************************************/
   @Test
   void aDataAccessRowKeepsWhatASaveDidNotSend() throws Exception
   {
      String              process  = qInstance.getProcesses().keySet().stream().sorted().findFirst().orElseThrow();
      AssistantDataAccess row      = store().insert(new AssistantDataAccess().withObjectType(AssistantDataAccess.TYPE_PROCESS).withObjectName(process).withMode(DataAccessMode.READ_WRITE.name()));
      Map<String, Object> expected = screen.read(AssistantDataAccess.TABLE_NAME, row.getId());

      UiApiResult saved = screen.change(AssistantDataAccess.TABLE_NAME, row.getId(), Map.of("mode", "NONE"));
      assertThat(saved.status()).as(saved.body()).isEqualTo(200);
      Map<String, Object> after = screen.read(AssistantDataAccess.TABLE_NAME, row.getId());
      expected.put("mode", "NONE");
      expected.put("modifyDate", after.get("modifyDate"));
      assertThat(after).as("only the mode changed").isEqualTo(expected);
      assertThat(after.get("objectType")).isEqualTo(AssistantDataAccess.TYPE_PROCESS);
      assertThat(config.getRuntime().getDataAccessService().forProcess(process).mode()).as("and it is in force").isEqualTo(DataAccessMode.NONE);

      UiApiResult mode = screen.change(AssistantDataAccess.TABLE_NAME, row.getId(), Map.of("mode", "EVERYTHING"));
      assertThat(mode.status()).isEqualTo(400);
      assertThat(mode.body()).contains("Assistant access must be NONE, READ or READ_WRITE.");
      UiApiResult name = screen.change(AssistantDataAccess.TABLE_NAME, row.getId(), Map.of("objectName", "page"));
      assertThat(name.status()).as("a table's name on a row of a process").isEqualTo(400);
      assertThat(screen.read(AssistantDataAccess.TABLE_NAME, row.getId())).as("nothing stored").isEqualTo(after);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantStore store()
   {
      return (config.getRuntime().getStore());
   }
}
