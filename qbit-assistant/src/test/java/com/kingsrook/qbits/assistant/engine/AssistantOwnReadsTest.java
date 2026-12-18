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


import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.SignedInPerson;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.model.AssistantPolicy;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.UiApiTestServer;
import com.kingsrook.qbits.assistant.tools.Toolboxes;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.uiapi.UiApiGateway;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.middleware.javalin.specs.invoke.UiApiCredentials;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ADMIN;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.NO_ACCESS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** The reads the assistant makes for itself (list_tables, describe_table,
 ** count_records and get_record: for the starter prompts and the knowledge
 ** index) run with a context, and a context is only ever made by the
 ** tool-call service, for a person it checked. There is no way to make one
 ** from a session id, a gateway and a policy of the caller's choosing.
 *******************************************************************************/
class AssistantOwnReadsTest extends BaseAssistantTest
{

   /*******************************************************************************
    ** The compiler's side of it: the only public static way to a context takes
    ** the service's permit, and no public method of a context takes a session
    ** id, a gateway, a policy or credentials.
    *******************************************************************************/
   @Test
   void thereIsNoPublicWayToMakeAContextFromASessionIdAGatewayAndAPolicy()
   {
      assertThat(UiApiToolbox.Context.class.getConstructors()).as("no public constructor").isEmpty();
      List<Method> publicStatics = Arrays.stream(UiApiToolbox.Context.class.getDeclaredMethods()).filter(method -> Modifier.isPublic(method.getModifiers()) && Modifier.isStatic(method.getModifiers())).toList();
      assertThat(publicStatics).as("the one public factory").singleElement().satisfies(factory ->
      {
         assertThat(factory.getName()).isEqualTo("of");
         assertThat(factory.getParameterTypes()[0]).as("it takes the service's permit, which only the service has").isEqualTo(ToolCallService.Permit.class);
      });
      assertThatThrownBy(() -> UiApiToolbox.Context.of(null, EDITOR, null, null, PolicyService.ToolPolicy.defaults(), null, null, null)).isInstanceOf(NullPointerException.class)
         .hasMessageContaining("Only the tool-call service");

      assertThat(Arrays.stream(UiApiToolbox.Context.class.getDeclaredMethods()).filter(method -> Modifier.isPublic(method.getModifiers()) && !Modifier.isStatic(method.getModifiers())))
         .as("what a context can be asked to derive takes nothing that says who, through what, or under which policy").allSatisfy(method ->
            assertThat(method.getParameterTypes()).as(method.getName()).doesNotContain(String.class, UiApiGateway.class, PolicyService.ToolPolicy.class,
               UiApiCredentials.class, QSession.class));
   }



   /*******************************************************************************
    ** The service makes the context only for a person who is signed in and
    ** holds assistant access, and only while the kill switch is off; it reads
    ** the policy itself.
    *******************************************************************************/
   @Test
   void theServiceChecksThePersonAndTheKillSwitchBeforeItMakesAContext() throws Exception
   {
      ToolCallService service = config.getRuntime().getToolCalls();
      assertThatThrownBy(() -> service.readContext(null, null)).isInstanceOf(QException.class).hasMessageContaining("no signed-in person");
      assertThatThrownBy(() -> service.readContext(person(NO_ACCESS), null)).isInstanceOf(QException.class).hasMessage("You do not have access to the assistant.");

      UiApiToolbox.Context context = service.readContext(person(EDITOR), Duration.ofSeconds(5));
      assertThat(context.sessionUUID()).isEqualTo(EDITOR);
      assertThat(context.pendingActions()).as("nowhere to keep a proposed change").isNull();
      assertThat(context.policy()).isEqualTo(PolicyService.ToolPolicy.defaults());

      ///////////////////////////////////////////////////////////////////////
      // the reads run in the person's request, as the starter prompts do  //
      ///////////////////////////////////////////////////////////////////////
      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      UiApiToolbox.Outcome listed = Toolboxes.data(config.getRuntime()).read(context, "own-read", UiApiToolbox.LIST_TABLES, Map.of());
      assertThat(listed.getResult().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(listed.getResult().getModelContent()).contains("\"blog_post\"").doesNotContain("analytics_daily_stat");
      for(String notARead : List.of(UiApiToolbox.CREATE_RECORD, UiApiToolbox.UPDATE_RECORD, UiApiToolbox.DELETE_RECORD, UiApiToolbox.QUERY_RECORDS, UiApiToolbox.SEARCH_RECORDS))
      {
         UiApiToolbox.Outcome refused = Toolboxes.data(config.getRuntime()).read(context, "own-read", notARead, Map.of("table", "blog_post", "id", "1", "values", Map.of("title", "x")));
         assertThat(refused.getResult().getOutcome()).as(notARead).isEqualTo(AiToolOutcome.INVALID_INPUT);
         assertThat(refused.getResult().getModelContent()).startsWith("Not one of the assistant's own reads");
      }
      assertThat(asAdmin(() -> config.getRuntime().getStore().query(AssistantToolCall.TABLE_NAME, new QQueryFilter(), AssistantToolCall.class))).as("these reads have no tool-call log row").isEmpty();

      ///////////////////////////////////////////////////////////////////////
      // the policy is the administrator's row as it is now, not a caller's //
      ///////////////////////////////////////////////////////////////////////
      asAdmin(() -> config.getRuntime().getStore().insert(new AssistantPolicy().withName("default").withAllowedTools(UiApiToolbox.COUNT_RECORDS).withMaxRowsPerCall(7)));
      UiApiToolbox.Context narrowed = service.readContext(person(EDITOR), null);
      QContext.init(qInstance, AssistantTestFixture.ownerSession(EDITOR, config));
      assertThat(narrowed.policy().allows(UiApiToolbox.LIST_TABLES)).isFalse();
      assertThat(Toolboxes.data(config.getRuntime()).read(narrowed, "own-read", UiApiToolbox.LIST_TABLES, Map.of()).getResult().getOutcome()).as("switched off for everybody").isEqualTo(AiToolOutcome.DENIED);
      UiApiToolbox.Context partOfACall = narrowed.forReadWhateverTheToolSwitches();
      assertThat(partOfACall.policy().allows(UiApiToolbox.GET_RECORD)).isTrue();
      assertThat(partOfACall.policy().maxRowsPerCall()).as("the row cap stays").isEqualTo(7);
      assertThat(partOfACall.policy().redactPii()).isTrue();
      assertThat(partOfACall.pendingActions()).isNull();
      assertThat(partOfACall.sessionUUID()).isEqualTo(EDITOR);

      asAdmin(() ->
      {
         config.getRuntime().getStore().delete(AssistantPolicy.TABLE_NAME, new QQueryFilter());
         return (config.getRuntime().getStore().insert(new AssistantPolicy().withName("default").withKillSwitch(true)));
      });
      assertThatThrownBy(() -> service.readContext(person(EDITOR), null)).isInstanceOf(QException.class).hasMessage("The assistant has been turned off by an administrator.");
   }



   /*******************************************************************************
    ** The starter prompts of GET /config are made with such a context: a
    ** person gets prompts for the tables they may read, and with the kill
    ** switch on nobody is read for.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void theStarterPromptsAreReadThroughTheService() throws Exception
   {
      UiApiTestServer.SCHEDULED_REQUESTS.clear();
      Map<String, Object> profile = (Map<String, Object>) api(EDITOR).config().get("profile");
      assertThat((List<String>) profile.get("starterPrompts")).isNotEmpty();
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("read as the person").isNotEmpty().allSatisfy(request -> assertThat(request.get("session")).isEqualTo(EDITOR));

      asAdmin(() -> config.getRuntime().getStore().insert(new AssistantPolicy().withName("default").withKillSwitch(true)));
      config.getRuntime().getPolicyService().invalidate();
      UiApiTestServer.SCHEDULED_REQUESTS.clear();
      Map<String, Object> off = (Map<String, Object>) api(EDITOR).config().get("profile");
      assertThat((List<String>) off.get("starterPrompts")).isEmpty();
      assertThat(UiApiTestServer.SCHEDULED_REQUESTS).as("nothing is read with the assistant switched off").isEmpty();
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantApi api(String person)
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor(person));
      return (new AssistantApi(config.getRuntime(), QContext.getQSession()));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private SignedInPerson person(String user)
   {
      return (SignedInPerson.ofSession(qInstance, AssistantTestFixture.ownerSession(user, config)));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private <T> T asAdmin(Work<T> work) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(ADMIN, config));
      try
      {
         return (work.run());
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private interface Work<T>
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      T run() throws Exception;
   }

}
