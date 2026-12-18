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


import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import com.kingsrook.qbits.assistant.engine.PolicyService;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.middleware.javalin.specs.invoke.UiApiCredentials;


/*******************************************************************************
 ** One question "which tools is this person offered now": the policy in
 ** force, the person's own session (with the credential of their request,
 ** when there is one, so a UI API request made to answer the question is made
 ** as that person), and the turn the question belongs to (so that request is
 ** attributed to the turn).
 **
 ** An offer lives for one such question. A family whose tools share one
 ** answer (one list of definitions, one look at the data access) works it out
 ** once per offer with {@link #once(Object, Supplier)}.
 *******************************************************************************/
public final class ToolOffer
{
   private final PolicyService.ToolPolicy policy;
   private final QSession                 session;
   private final String                   turnId;
   private final UiApiCredentials         credentials;
   private final Map<Object, Object>      answers = new HashMap<>();



   /*******************************************************************************
    ** @param policy  the policy's tool settings; null narrows nothing
    ** @param session the person's own session; null when there is none
    ** @param turnId  the turn the offer is made for; null outside a turn
    *******************************************************************************/
   public ToolOffer(PolicyService.ToolPolicy policy, QSession session, String turnId)
   {
      this(policy, session, turnId, null);
   }



   /*******************************************************************************
    ** @param policy      the policy's tool settings; null narrows nothing
    ** @param session     the person's own session; null when there is none
    ** @param turnId      the turn the offer is made for; null outside a turn
    ** @param credentials the credential of the person's request; null when the
    **                    session's own id is the credential
    *******************************************************************************/
   public ToolOffer(PolicyService.ToolPolicy policy, QSession session, String turnId, UiApiCredentials credentials)
   {
      this.policy = policy;
      this.session = session;
      this.turnId = turnId;
      this.credentials = credentials;
   }



   /*******************************************************************************
    ** Whether the policy allows a tool by name (no policy allows every tool).
    *******************************************************************************/
   public boolean allows(String toolName)
   {
      return (policy == null || policy.allows(toolName));
   }



   /*******************************************************************************
    ** An answer worked out at most once for this offer, by key.
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   public <T> T once(Object key, Supplier<T> answer)
   {
      if(!answers.containsKey(key))
      {
         answers.put(key, answer.get());
      }
      return ((T) answers.get(key));
   }



   /*******************************************************************************
    ** Getter for policy
    *******************************************************************************/
   public PolicyService.ToolPolicy policy()
   {
      return (policy);
   }



   /*******************************************************************************
    ** Getter for session
    *******************************************************************************/
   public QSession session()
   {
      return (session);
   }



   /*******************************************************************************
    ** Getter for turnId
    *******************************************************************************/
   public String turnId()
   {
      return (turnId);
   }



   /*******************************************************************************
    ** The credential of the person's request; null when the session's own id
    ** is the credential. Never log it.
    *******************************************************************************/
   public UiApiCredentials credentials()
   {
      return (credentials);
   }
}
