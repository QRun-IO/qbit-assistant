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

package com.kingsrook.qbits.assistant.testing;


import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.SignedInPerson;
import com.kingsrook.qbits.assistant.tools.registry.ToolCall;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallScope;
import com.kingsrook.qqq.backend.core.model.metadata.security.DataClassification;


/*******************************************************************************
 ** Tool calls as a caller hands them to the tool-call service, for tests that
 ** call the service directly with nothing of the turn engine in between.
 *******************************************************************************/
public final class ToolCalls
{
   /*******************************************************************************
    ** Utility class.
    *******************************************************************************/
   private ToolCalls()
   {
   }



   /*******************************************************************************
    ** A call ("call-1") of a fixture person, with a session of their own.
    *******************************************************************************/
   public static ToolCall call(AssistantQBitConfig config, String person, String toolName, Map<String, Object> input)
   {
      return (new ToolCall(SignedInPerson.ofSession(config.getRuntime().getQInstance(), AssistantTestFixture.ownerSession(person, config)), "call-1", toolName, input));
   }



   /*******************************************************************************
    ** A scope that names no conversation and no turn.
    *******************************************************************************/
   public static ToolCallScope scope()
   {
      return (new Scope(null, null));
   }



   /*******************************************************************************
    ** A scope that names a conversation and a turn (either may be null), as a
    ** caller would claim them: the service checks whose they are.
    *******************************************************************************/
   public static ToolCallScope scope(Integer conversationId, Integer turnId)
   {
      return (new Scope(conversationId, turnId));
   }



   /*******************************************************************************
    ** A scope a caller made.
    *******************************************************************************/
   private static final class Scope implements ToolCallScope
   {
      private final Integer               conversationId;
      private final Integer               turnId;
      private final Map<Class<?>, Object> state = new ConcurrentHashMap<>();



      /*******************************************************************************
       **
       *******************************************************************************/
      private Scope(Integer conversationId, Integer turnId)
      {
         this.conversationId = conversationId;
         this.turnId = turnId;
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public DataClassification classification()
      {
         return (DataClassification.PUBLIC);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public Integer conversationId()
      {
         return (conversationId);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public Integer turnId()
      {
         return (turnId);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public boolean hipaaRoute()
      {
         return (false);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public <T> T state(Class<T> type, Supplier<T> create)
      {
         return (type.cast(state.computeIfAbsent(type, key -> create.get())));
      }
   }
}
