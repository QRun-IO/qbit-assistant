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


import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.spi.ModelPart;
import com.kingsrook.qbits.assistant.spi.ModelRequest;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.TurnRunner;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.AUTHOR;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** An answer stays compact however many records the model looks at: it shows
 ** a record once, at most a few record cards and record links, and the model
 ** is told when the answer is full. A card that asks for a confirmation is
 ** never left out. The caps are configuration, and the model's instructions
 ** say the same.
 *******************************************************************************/
class CompactOutputTest extends BaseAssistantTest
{
   private static final Map<String, Object> ALL = Map.of("booleanOperator", "AND", "criteria", List.of());



   /*******************************************************************************
    ** The model opens twelve records one by one (six of them twice) and lists
    ** two tables. The answer shows three record cards and eight record links,
    ** each record once; every step is still listed; and the model is told,
    ** once, that the answer is full.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void anAnswerShowsARecordOnceAndOnlySoManyOfThem() throws Exception
   {
      List<Object[]> opens = new ArrayList<>();
      for(int round = 0; round < 2; round++)
      {
         for(int id = 1; id <= 6; id++)
         {
            opens.add(new Object[] { "get_record", Map.of("table", "blog_post", "id", String.valueOf(id)) });
         }
      }
      provider.thenToolUses(null, opens);
      provider.thenToolUses(null, List.of(new Object[] { "query_records", Map.of("table", "page", "filter", ALL) }, new Object[] { "query_records", Map.of("table", "blog_post", "filter", ALL) }));
      provider.thenText("There are several posts and pages.");

      TurnRunner.Outcome outcome = runner.run(AUTHOR, "Look at every post and page");
      assertThat(outcome.end()).containsEntry("status", "COMPLETE");
      assertThat(outcome.toolCalls()).as("every step ran and has its row").hasSize(14);

      List<Map<String, Object>> results = outcome.events(TurnEvent.TOOL_RESULT);
      assertThat(results).as("every step is listed").hasSize(14);
      List<Map<String, Object>> cards = results.stream().filter(result -> result.get("render") instanceof Map<?, ?> render && "record".equals(render.get("type")))
         .map(result -> (Map<String, Object>) result.get("render")).toList();
      assertThat(cards).as("three record cards, each of another record").hasSize(3).extracting(card -> card.get("id")).doesNotHaveDuplicates();
      List<String> chips = new ArrayList<>();
      for(Map<String, Object> result : results)
      {
         for(Map<String, Object> ref : result.get("recordRefs") instanceof List<?> refs ? (List<Map<String, Object>>) refs : List.<Map<String, Object>>of())
         {
            chips.add(ref.get("tableName") + "/" + ref.get("id"));
         }
      }
      assertThat(chips).as("eight record links, each record once").hasSize(8).doesNotHaveDuplicates();
      assertThat(results.stream().filter(result -> result.get("render") instanceof Map<?, ?> render && "records".equals(render.get("type"))).toList())
         .as("a list of records is one table, and is not a record card").hasSize(2);

      String told = toolResults(provider.getRequests().get(1)) + toolResults(provider.getRequests().get(2));
      assertThat(told.split(java.util.regex.Pattern.quote(TurnEngine.ANSWER_FULL_NOTE), -1)).as("the model is told once that the answer is full").hasSize(2);
   }



   /*******************************************************************************
    ** The caps are the host's configuration. And a card that asks the person
    ** to confirm a change is not a record card: it is always shown.
    *******************************************************************************/
   @Test
   void theCapsAreConfigurationAndAConfirmationCardIsNeverLeftOut() throws Exception
   {
      assertThat(config.getMaxRecordCardsPerTurn()).isEqualTo(3);
      assertThat(config.getMaxRecordChipsPerTurn()).isEqualTo(8);
      config.setMaxRecordCardsPerTurn(0);
      config.setMaxRecordChipsPerTurn(1);

      provider.thenToolUses(null, List.of(new Object[] { "get_record", Map.of("table", "blog_post", "id", "1") }, new Object[] { "get_record", Map.of("table", "blog_post", "id", "2") }));
      provider.thenToolUse("update_record", Map.of("table", "blog_post", "id", "1", "values", Map.of("title", "A new title")));
      provider.thenText("Please confirm the change.");

      TurnRunner.Outcome        outcome = runner.run(AUTHOR, "Rename the first post");
      List<Map<String, Object>> results = outcome.events(TurnEvent.TOOL_RESULT);
      assertThat(results.stream().filter(result -> result.get("render") instanceof Map<?, ?> render && "record".equals(render.get("type"))).toList()).as("no record card").isEmpty();
      assertThat(results.stream().mapToInt(result -> result.get("recordRefs") instanceof List<?> refs ? refs.size() : 0).sum()).as("one record link").isEqualTo(1);
      assertThat(results.stream().filter(result -> result.get("render") instanceof Map<?, ?> render && "pending_action".equals(render.get("type"))).toList())
         .as("the confirmation card is shown").hasSize(1);
   }



   /*******************************************************************************
    ** The model's instructions say the same, so it does not narrate every
    ** record, and makes one proposal for a set.
    *******************************************************************************/
   @Test
   void theInstructionsAskForCompactAnswersAndOneCardForASet()
   {
      assertThat(SystemPrompt.SAFETY_RULES).contains("name at most five of them by their label").contains("Never list every record").contains("Do not write record ids unless the user asked for ids")
         .contains("make ONE proposal for the whole set").contains("tell them so plainly in one sentence").contains("was cut off at the output limit");
   }



   /*******************************************************************************
    ** The tool results a request hands the model.
    *******************************************************************************/
   private static String toolResults(ModelRequest request)
   {
      StringBuilder text = new StringBuilder();
      for(ModelPart part : request.getMessages().get(request.getMessages().size() - 1).getParts())
      {
         text.append(part.getText() == null ? "" : part.getText()).append("\n");
      }
      return (text.toString());
   }
}
