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

package com.kingsrook.qbits.assistant.engine;


import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.spi.ModelRequest;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** What every model is told about ambiguity: ask one short question instead of
 ** guessing (which table, which field, which time zone), and the one fact it
 ** needs to not ask needlessly: the user's own time zone, when the browser
 ** sent it. The behaviour itself is exercised by the golden task
 ** "clarify-ambiguous-field" (scripted in every build, a real model in the
 ** live evals).
 *******************************************************************************/
class ClarifyingRulesTest extends BaseAssistantTest
{
   private static final String USER_ZONE = "America/Chicago";



   /*******************************************************************************
    ** The rule is part of the static, cached rules block of every request.
    *******************************************************************************/
   @Test
   void everyRequestCarriesTheRule() throws Exception
   {
      assertThat(SystemPrompt.SAFETY_RULES).contains("14. Ask before you guess.").contains("ask ONE short question that names the options you found, then stop and wait")
         .contains("more than one table").contains("more than one field").contains("a clock time with no time zone")
         .contains("never ask about something a tool can tell you").contains("Never propose a change (create_record, update_record, delete_record, save_analysis, save_dashboard) while such a question is open");

      ModelRequest request = request(AssistantTestFixture.sessionFor(AssistantTestFixture.EDITOR));
      assertThat(request.getSystem().get(0).getText()).contains("14. Ask before you guess.");
   }



   /*******************************************************************************
    ** A clock time the user gives is in their own time zone unless they say
    ** otherwise: the request names it when the browser sent one, and says
    ** nothing (so the model must ask) when it did not.
    *******************************************************************************/
   @Test
   void theUsersTimeZoneIsStatedOnlyWhenKnown() throws Exception
   {
      QSession known = AssistantTestFixture.sessionFor(AssistantTestFixture.EDITOR);
      known.setValue(QSession.VALUE_KEY_USER_TIMEZONE, USER_ZONE);
      assertThat(request(known).getSystem().get(1).getText()).contains("The user's time zone (from their browser): " + USER_ZONE);

      assertThat(request(AssistantTestFixture.sessionFor(AssistantTestFixture.EDITOR)).getSystem().get(1).getText()).doesNotContain("time zone");

      QSession invalid = AssistantTestFixture.sessionFor(AssistantTestFixture.EDITOR);
      invalid.setValue(QSession.VALUE_KEY_USER_TIMEZONE, "Not/AZone");
      assertThat(request(invalid).getSystem().get(1).getText()).doesNotContain("time zone");
   }



   /*******************************************************************************
    ** The first request of a turn for this session.
    *******************************************************************************/
   private ModelRequest request(QSession session)
   {
      QContext.init(qInstance, session);
      try
      {
         return (config.getRuntime().getContextBuilder().build(session, "model", null, List.of(), "question", Map.of()));
      }
      finally
      {
         QContext.clear();
      }
   }

}
