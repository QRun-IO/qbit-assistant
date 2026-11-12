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


import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.middleware.javalin.specs.invoke.UiApiCredentials;
import io.javalin.http.Context;


/*******************************************************************************
 ** The signed-in person a request is made for: their own session and the
 ** credentials the tools forward to the UI API, bound together when the
 ** request's session is set up and never changed afterwards. A tool call, a
 ** turn and a confirmation are all made for one of these, so none of them can
 ** be handed one person's session with another person's credentials.
 **
 ** There are two ways to get one, and no public constructor:
 ** - {@link #ofRequest(Context)}, for a route: the session the route's session
 **   setup put on this thread, with the credentials of that same HTTP request.
 **   Only the assistant's route classes may call it (ArchUnit).
 ** - {@link #ofSession(QSession)}, for code that has a session and no HTTP
 **   request (a process, a scheduled run): no forwarded credentials at all, so
 **   the UI API is called with that session's own id and nothing else.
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
    ** the route's session setup resolved for it (QContext), and that request's
    ** own credentials exactly as they came in. Both come from the one request,
    ** so they are the same person's; neither is a value the caller chose.
    *******************************************************************************/
   public static SignedInPerson ofRequest(Context request)
   {
      if(request == null)
      {
         throw (new IllegalArgumentException("A request is needed to take its credentials."));
      }
      return (new SignedInPerson(QContext.getQSession(), UiApiCredentials.fromContext(request)));
   }



   /*******************************************************************************
    ** A person known by their session alone, with no HTTP request to take
    ** credentials from: the UI API is called with this session's own id.
    *******************************************************************************/
   public static SignedInPerson ofSession(QSession session)
   {
      return (new SignedInPerson(session, null));
   }



   /*******************************************************************************
    ** The person's own session.
    *******************************************************************************/
   public QSession session()
   {
      return (session);
   }



   /*******************************************************************************
    ** The credentials of the person's request, to forward to the UI API; null
    ** when the session's own id is the credential. Never log them.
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
