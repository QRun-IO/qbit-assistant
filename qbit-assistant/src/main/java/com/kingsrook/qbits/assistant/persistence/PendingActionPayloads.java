/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

/*
 * QQQ - Low-code Application Framework for Engineers.
 * Copyright (C) 2026.  Kingsrook, LLC
 * 651 N Broad St Ste 205 # 6917 | Middletown DE 19709 | United States
 * contact@kingsrook.com
 * https://github.com/Kingsrook/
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

package com.kingsrook.qbits.assistant.persistence;


import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;


/*******************************************************************************
 ** Ephemeral in-memory store for unredacted pending-action parameter payloads.
 ** When a proposed write touches classified (PII/PHI) fields, the persisted
 ** assistant_pending_action row stores only redacted tokens so raw classified
 ** values never reach assistant database tables or logs. The real values stay
 ** here in JVM memory only until the user confirms, rejects, the action expires,
 ** or the runtime shuts down.
 *******************************************************************************/
public class PendingActionPayloads
{
   private static final int MAX_ENTRIES = 1000;
   private final Map<Integer, Entry> entries = new ConcurrentHashMap<>();

   /*******************************************************************************
    ** Keep the proposed parameters in memory until expiry or eviction.
    *******************************************************************************/
   private record Entry(String userId, Instant expiresAt, String paramsJson, Instant storedAt) {}



   /*******************************************************************************
    ** Retain an unredacted payload in memory until expiry, decision, or shutdown.
    *******************************************************************************/
   public void put(Integer actionId, String userId, Instant expiresAt, String paramsJson, Instant now)
   {
      if(actionId == null || userId == null || paramsJson == null)
      {
         return;
      }
      evictExpired(now);
      if(entries.size() >= MAX_ENTRIES && !entries.containsKey(actionId))
      {
         evictOldest();
      }
      entries.put(actionId, new Entry(userId, expiresAt, paramsJson, now == null ? Instant.now() : now));
   }



   /*******************************************************************************
    ** Whether an unexpired payload is held for this action and user.
    *******************************************************************************/
   public boolean has(Integer actionId, String userId, Instant now)
   {
      if(actionId == null || userId == null)
      {
         return (false);
      }
      Entry entry = entries.get(actionId);
      if(entry == null)
      {
         return (false);
      }
      if(isExpired(entry, now))
      {
         entries.remove(actionId, entry);
         return (false);
      }
      return (userId.equals(entry.userId()));
   }



   /*******************************************************************************
    ** Consume and return the unredacted payload once for its owning user.
    *******************************************************************************/
   public String take(Integer actionId, String userId, Instant now)
   {
      if(actionId == null || userId == null)
      {
         return (null);
      }
      Entry entry = entries.get(actionId);
      if(entry == null || !userId.equals(entry.userId()))
      {
         return (null);
      }
      entries.remove(actionId, entry);
      return (isExpired(entry, now) ? null : entry.paramsJson());
   }



   /*******************************************************************************
    ** Drop one payload immediately (on reject, expiry, or failure).
    *******************************************************************************/
   public void remove(Integer actionId)
   {
      if(actionId != null)
      {
         entries.remove(actionId);
      }
   }



   /*******************************************************************************
    ** Drop all retained payloads (on shutdown or test reset).
    *******************************************************************************/
   public void clear()
   {
      entries.clear();
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private boolean isExpired(Entry entry, Instant now)
   {
      return (entry.expiresAt() != null && now != null && entry.expiresAt().isBefore(now));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private void evictExpired(Instant now)
   {
      if(now == null)
      {
         return;
      }
      Iterator<Map.Entry<Integer, Entry>> it = entries.entrySet().iterator();
      while(it.hasNext())
      {
         if(isExpired(it.next().getValue(), now))
         {
            it.remove();
         }
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private void evictOldest()
   {
      Integer oldestKey = null;
      Instant oldestTime = null;
      for(var e : entries.entrySet())
      {
         if(oldestTime == null || e.getValue().storedAt().isBefore(oldestTime))
         {
            oldestTime = e.getValue().storedAt();
            oldestKey = e.getKey();
         }
      }
      if(oldestKey != null)
      {
         entries.remove(oldestKey);
      }
   }
}
