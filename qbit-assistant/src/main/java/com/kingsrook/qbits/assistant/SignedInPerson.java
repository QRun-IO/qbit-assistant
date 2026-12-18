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


import java.util.Map;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.metadata.QAuthenticationType;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.backend.core.modules.authentication.QAuthenticationModuleDispatcher;
import com.kingsrook.qqq.backend.core.utils.StringUtils;
import com.kingsrook.qqq.middleware.javalin.specs.invoke.UiApiCredentials;
import io.javalin.http.Context;


/*******************************************************************************
 ** The signed-in person a request is made for: their own session and the one
 ** credential the tools forward to the UI API, bound together when the person
 ** is made and never changed afterwards. A tool call, a turn and a
 ** confirmation are all made for one of these, so what the assistant checks
 ** (who the person is, what they may do) and what the UI API then acts as are
 ** the same person.
 **
 ** There are two ways to get one, and no public constructor:
 ** - {@link #ofRequest(Context)}, for a route: the session the route's session
 **   setup put on this thread, with the one credential of that HTTP request
 **   the session was resolved from (not every credential the request carried).
 **   Only the assistant's route classes may call it (ArchUnit).
 ** - {@link #ofSession(QInstance, QSession)}, for code that has a session and
 **   no HTTP request (a process, a scheduled run): the credential is the
 **   session's own id. The instance's authentication module resolves that id,
 **   exactly as it will when the UI API is called with it, and the person is
 **   the session it resolved, never the object that was passed in: who the
 **   person is and what they may do (assistant access, the owner key, every
 **   permission) is read from what the authentication module says now. So a
 **   permission added to a session by hand gives the person nothing, and a
 **   session kept from earlier does not keep a permission that has since been
 **   taken away. A session that names one user and carries another user's id
 **   is refused.
 **
 ** The credentials are never logged; toString leaves them out.
 *******************************************************************************/
public final class SignedInPerson
{
   private final QSession         session;
   private final UiApiCredentials credentials;



   /*******************************************************************************
    **
    *******************************************************************************/
   private SignedInPerson(QSession session, UiApiCredentials credentials)
   {
      if(session == null)
      {
         throw (new IllegalArgumentException("A signed-in person needs a session."));
      }
      this.session = session;
      this.credentials = credentials;
   }



   /*******************************************************************************
    ** The person of the HTTP request being served on this thread: the session
    ** the route's session setup resolved for it (QContext), and the credential
    ** of that request the session was resolved from. Both come from the one
    ** request, so they are the same person's; neither is a value the caller
    ** chose.
    *******************************************************************************/
   public static SignedInPerson ofRequest(Context request)
   {
      if(request == null)
      {
         throw (new IllegalArgumentException("A request is needed to take its credentials."));
      }
      return (new SignedInPerson(QContext.getQSession(), resolvedFrom(UiApiCredentials.fromContext(request))));
   }



   /*******************************************************************************
    ** Of the credentials a request carries, the one its session was resolved
    ** from: session setup takes the first it finds of an in-process session
    ** token, the sessionId cookie, the sessionUUID cookie, the x-api-key header
    ** and the Authorization header, and ignores the rest. Only that one is
    ** forwarded, so the UI API resolves the same session and a second
    ** credential on the request (which may be another person's) goes nowhere.
    *******************************************************************************/
   static UiApiCredentials resolvedFrom(UiApiCredentials all)
   {
      if(all == null)
      {
         return (null);
      }
      if(StringUtils.hasContent(all.inProcessSessionToken()))
      {
         return (new UiApiCredentials(null, null, null, null, all.inProcessSessionToken()));
      }
      if(StringUtils.hasContent(all.sessionId()))
      {
         return (new UiApiCredentials(null, all.sessionId(), null, null));
      }
      if(StringUtils.hasContent(all.sessionUUID()))
      {
         return (new UiApiCredentials(all.sessionUUID(), null, null, null));
      }
      if(all.apiKey() != null)
      {
         return (new UiApiCredentials(null, null, null, all.apiKey()));
      }
      if(all.authorization() != null)
      {
         return (new UiApiCredentials(null, null, all.authorization(), null));
      }
      return (new UiApiCredentials(null, null, null, null));
   }



   /*******************************************************************************
    ** A person known by their session alone, with no HTTP request to take a
    ** credential from: the UI API will be called with this session's own id, so
    ** that id is resolved here first, by the instance's authentication module,
    ** and must be the session of the user this session names. Refused
    ** (IllegalArgumentException) when it is not, or cannot be resolved.
    **
    ** The person is made from the session the authentication module resolved.
    ** Of the session passed in only two things are used: its id (the
    ** credential) and the user it names (which must be the one resolved). Its
    ** permissions, security keys and values are not: the person's time zone, a
    ** display preference that decides nothing, is the one value carried over.
    *******************************************************************************/
   public static SignedInPerson ofSession(QInstance qInstance, QSession session)
   {
      if(qInstance == null || session == null || !StringUtils.hasContent(session.getUuid()))
      {
         throw (new IllegalArgumentException("A signed-in person needs an instance and a session with an id."));
      }
      String   claimed = AssistantSecurity.userId(session);
      QSession resolved;
      boolean  entered = QContext.getQInstance() == null;
      try
      {
         if(entered)
         {
            QContext.init(qInstance, session);
         }
         String key = QAuthenticationType.MOCK.equals(qInstance.getAuthentication().getType()) ? "sessionId" : "sessionUUID";
         resolved = new QAuthenticationModuleDispatcher().getQModule(qInstance.getAuthentication()).createSession(qInstance, Map.of(key, session.getUuid()));
      }
      catch(Exception e)
      {
         throw (new IllegalArgumentException("The session's id could not be resolved by the authentication module."));
      }
      finally
      {
         if(entered)
         {
            QContext.clear();
         }
      }
      if(claimed == null || resolved == null || !claimed.equals(AssistantSecurity.userId(resolved)) || !session.getUuid().equals(resolved.getUuid()))
      {
         throw (new IllegalArgumentException("The session's id does not resolve to the user the session names."));
      }
      if(resolved != session && resolved.getValue(QSession.VALUE_KEY_USER_TIMEZONE) == null && session.getValue(QSession.VALUE_KEY_USER_TIMEZONE) != null)
      {
         resolved.setValue(QSession.VALUE_KEY_USER_TIMEZONE, session.getValue(QSession.VALUE_KEY_USER_TIMEZONE));
      }
      return (new SignedInPerson(resolved, null));
   }



   /*******************************************************************************
    ** The person's own session.
    *******************************************************************************/
   public QSession session()
   {
      return (session);
   }



   /*******************************************************************************
    ** The one credential of the person's request to forward to the UI API;
    ** null when the session's own id is the credential. Never log it.
    *******************************************************************************/
   public UiApiCredentials credentials()
   {
      return (credentials);
   }



   /*******************************************************************************
    ** The person's user id (the owner of their assistant rows); null when the
    ** session names nobody.
    *******************************************************************************/
   public String userId()
   {
      return (AssistantSecurity.userId(session));
   }



   /*******************************************************************************
    ** Without the credentials.
    *******************************************************************************/
   @Override
   public String toString()
   {
      return ("SignedInPerson[" + userId() + "]");
   }
}
