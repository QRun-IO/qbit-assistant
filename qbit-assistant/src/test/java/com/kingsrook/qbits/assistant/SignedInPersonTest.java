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


import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.api.AssistantApiException;
import com.kingsrook.qbits.assistant.engine.ToolCallService;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.ToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.backend.core.model.session.QUser;
import com.kingsrook.qqq.middleware.javalin.specs.invoke.UiApiCredentials;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ADMIN;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.NO_ACCESS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** A signed-in person is one person: the user the assistant checks and the
 ** credential the UI API then acts with cannot name two.
 *******************************************************************************/
class SignedInPersonTest extends BaseAssistantTest
{
   private static final String USER_ZONE = "America/Chicago";


   /*******************************************************************************
    ** A session put together by hand, naming one user and carrying the session
    ** id of another, is not a person: the id is resolved by the authentication
    ** module, as the UI API will resolve it, and it is somebody else's. (It
    ** used to be accepted: the assistant then checked the first user's access
    ** while the data was read and written as the second.)
    *******************************************************************************/
   @Test
   void aSessionNamingOneUserWithAnothersIdIsNotAPerson()
   {
      QSession forged = new QSession().withUser(new QUser().withIdReference(ADMIN).withFullName("Not really the administrator"));
      forged.setUuid(EDITOR);
      forged.setPermissions(AssistantTestFixture.permissionsFor(ADMIN));

      assertThatThrownBy(() -> SignedInPerson.ofSession(qInstance, forged)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("does not resolve to the user");

      QSession nameless = new QSession().withUser(new QUser().withIdReference(ADMIN));
      nameless.setUuid(null);
      assertThatThrownBy(() -> SignedInPerson.ofSession(qInstance, nameless)).isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> SignedInPerson.ofSession(null, forged)).isInstanceOf(IllegalArgumentException.class);

      SignedInPerson real = SignedInPerson.ofSession(qInstance, AssistantTestFixture.sessionFor(EDITOR));
      assertThat(real.userId()).isEqualTo(EDITOR);
      assertThat(real.credentials()).as("the session's own id is the credential").isNull();
   }



   /*******************************************************************************
    ** A person is the session the authentication module resolved, not the
    ** object the caller passed: a session made by hand for a real user, with a
    ** permission that user does not hold added to it, gives the person
    ** nothing. Somebody without assistant access does not get it this way, and
    ** an administrator's permission cannot be put on.
    *******************************************************************************/
   @Test
   void aPermissionAddedToASessionByHandGivesThePersonNothing() throws Exception
   {
      QSession handMade = AssistantTestFixture.sessionFor(NO_ACCESS);
      handMade.getPermissions().add(AssistantQBitConfig.ACCESS_PERMISSION);
      handMade.getPermissions().add(AssistantQBitConfig.ADMIN_PERMISSION);
      handMade.getPermissions().add("blog_post.read");
      assertThat(handMade.hasPermission(AssistantQBitConfig.ACCESS_PERMISSION)).as("the object passed in says so").isTrue();

      SignedInPerson person = SignedInPerson.ofSession(qInstance, handMade);
      assertThat(person.session()).isNotSameAs(handMade);
      assertThat(person.userId()).isEqualTo(NO_ACCESS);
      assertThat(person.session().getUuid()).isEqualTo(NO_ACCESS);
      assertThat(person.session().hasPermission(AssistantQBitConfig.ACCESS_PERMISSION)).as("what the authentication module says").isFalse();
      assertThat(person.session().hasPermission(AssistantQBitConfig.ADMIN_PERMISSION)).isFalse();

      ToolCallOutcome refused = config.getRuntime().getToolCalls().executeAndLog(new ToolCall(person, "call-1", UiApiToolbox.LIST_TABLES, Map.of()), null, false);
      assertThat(refused.result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(refused.result().getPermissionCheck()).isEqualTo(ToolCallService.CHECK_ACCESS);
      assertThatThrownBy(() -> config.getRuntime().getToolCalls().readContext(person, null)).hasMessageContaining("do not have access");

      /////////////////////////////////////////////////////////////////////
      // the same through the assistant API bound to that session: what  //
      // acts as the person is refused                                   //
      /////////////////////////////////////////////////////////////////////
      QContext.init(qInstance, handMade);
      AssistantApi api = new AssistantApi(config.getRuntime(), handMade);
      assertThatThrownBy(() -> api.confirmAction(1)).isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.getStatus()).isEqualTo(403));
   }



   /*******************************************************************************
    ** A session somebody kept does not keep what an administrator has since
    ** taken away: the next person made from it has the permissions of now. The
    ** revoked assistant access is seen on the next call, and so is a revoked
    ** permission to change a table.
    *******************************************************************************/
   @Test
   void aRevokedPermissionIsSeenOnTheNextCall() throws Exception
   {
      QSession kept = AssistantTestFixture.ownerSession(EDITOR, config);
      ToolCallService service = config.getRuntime().getToolCalls();
      assertThat(service.executeAndLog(new ToolCall(SignedInPerson.ofSession(qInstance, kept), "call-1", UiApiToolbox.LIST_TABLES, Map.of()), null, false).result().getOutcome())
         .isEqualTo(AiToolOutcome.OK);

      AssistantTestFixture.revoke(EDITOR, AssistantQBitConfig.ACCESS_PERMISSION);
      assertThat(kept.hasPermission(AssistantQBitConfig.ACCESS_PERMISSION)).as("the kept object still says yes").isTrue();
      SignedInPerson now = SignedInPerson.ofSession(qInstance, kept);
      assertThat(now.session().hasPermission(AssistantQBitConfig.ACCESS_PERMISSION)).isFalse();
      ToolCallOutcome refused = service.executeAndLog(new ToolCall(now, "call-2", UiApiToolbox.LIST_TABLES, Map.of()), null, false);
      assertThat(refused.result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(refused.result().getPermissionCheck()).isEqualTo(ToolCallService.CHECK_ACCESS);

      QSession author = AssistantTestFixture.ownerSession(AssistantTestFixture.AUTHOR, config);
      assertThat(service.offers(SignedInPerson.ofSession(qInstance, author), UiApiToolbox.UPDATE_RECORD)).isTrue();
      for(String table : List.of("blog_post", "page", "media"))
      {
         for(String permission : List.of("insert", "edit", "delete"))
         {
            AssistantTestFixture.revoke(AssistantTestFixture.AUTHOR, table + "." + permission);
         }
      }
      assertThat(service.offers(SignedInPerson.ofSession(qInstance, author), UiApiToolbox.UPDATE_RECORD)).as("no longer may change anything").isFalse();
   }



   /*******************************************************************************
    ** The person's time zone, a display preference that decides nothing, is the
    ** one thing carried over from the session passed in.
    *******************************************************************************/
   @Test
   void onlyTheTimeZoneIsCarriedOverFromTheSessionPassedIn()
   {
      QSession session = AssistantTestFixture.sessionFor(EDITOR);
      session.setValue(QSession.VALUE_KEY_USER_TIMEZONE, USER_ZONE);
      session.setValue("somethingElse", "not carried over");
      session.withSecurityKeyValue("anyKey", "any value");

      SignedInPerson person = SignedInPerson.ofSession(qInstance, session);
      assertThat(person.session().getValue(QSession.VALUE_KEY_USER_TIMEZONE)).isEqualTo(USER_ZONE);
      assertThat(person.session().getValue("somethingElse")).isNull();
      assertThat(person.session().getSecurityKeyValues("anyKey")).isNullOrEmpty();
   }



   /*******************************************************************************
    ** The assistant API bound to such a session acts for nobody: it starts no
    ** turn, confirms and cancels no action and explains no access.
    *******************************************************************************/
   @Test
   void anApiOfAForgedSessionActsForNobody() throws Exception
   {
      QSession forged = new QSession().withUser(new QUser().withIdReference(ADMIN).withFullName("Not really the administrator"));
      forged.setUuid(EDITOR);
      forged.setPermissions(AssistantTestFixture.permissionsFor(ADMIN));
      QContext.init(qInstance, forged);
      AssistantApi api = new AssistantApi(config.getRuntime(), forged);

      assertThatThrownBy(() -> api.confirmAction(1)).isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.getStatus()).isEqualTo(403));
      assertThatThrownBy(() -> api.rejectAction(1)).isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.getStatus()).isEqualTo(403));
      assertThatThrownBy(() -> api.access("blog_post", null)).isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.getStatus()).isEqualTo(403));
      Integer conversationId = ((Number) api.createConversation(Map.of("title", "Of a forged session")).get("id")).intValue();
      assertThatThrownBy(() -> api.startTurn(conversationId, Map.of("text", "list the tables"))).isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.getStatus()).isEqualTo(403));
   }



   /*******************************************************************************
    ** Of the credentials a request carries, only the one its session was
    ** resolved from is forwarded: session setup takes the sessionId cookie
    ** before the sessionUUID cookie, that before the API key, and that before
    ** the Authorization header. A second credential on the request (which may
    ** be another person's) goes nowhere.
    *******************************************************************************/
   @Test
   void onlyTheCredentialTheSessionWasResolvedFromIsForwarded()
   {
      UiApiCredentials all = SignedInPerson.resolvedFrom(new UiApiCredentials("uuid-cookie", "id-cookie", "Bearer header", "api-key"));
      assertThat(all).isEqualTo(new UiApiCredentials(null, "id-cookie", null, null));

      assertThat(SignedInPerson.resolvedFrom(new UiApiCredentials("uuid-cookie", null, "Bearer header", "api-key"))).isEqualTo(new UiApiCredentials("uuid-cookie", null, null, null));
      assertThat(SignedInPerson.resolvedFrom(new UiApiCredentials(null, " ", "Bearer header", "api-key"))).isEqualTo(new UiApiCredentials(null, null, null, "api-key"));
      assertThat(SignedInPerson.resolvedFrom(new UiApiCredentials(null, null, "Bearer header", null))).isEqualTo(new UiApiCredentials(null, null, "Bearer header", null));
      assertThat(SignedInPerson.resolvedFrom(new UiApiCredentials("uuid-cookie", "id-cookie", "Bearer header", "api-key", "in-process"))).isEqualTo(new UiApiCredentials(null, null, null, null, "in-process"));
      assertThat(SignedInPerson.resolvedFrom(new UiApiCredentials(null, null, null, null)).isPresent()).as("no credential: the session's own id is used").isFalse();
      assertThat(SignedInPerson.resolvedFrom(null)).isNull();
   }
}
