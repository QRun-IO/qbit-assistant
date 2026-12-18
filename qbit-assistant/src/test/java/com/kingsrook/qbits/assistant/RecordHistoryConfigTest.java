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


import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.ClientChannelsMetaData;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** Verify the channel rules the producer installs on a host.
 *******************************************************************************/
public class RecordHistoryConfigTest
{
   /*******************************************************************************
    ** Record history requires explicit opt-in.
    *******************************************************************************/
   @Test
   void defaultDeniesAuditReadsAndWrites() throws Exception
   {
      QInstance instance = AssistantTestFixture.build(new AssistantQBitConfig());
      ClientChannelsMetaData channels = ClientChannelsMetaData.ofOrWithNew(instance);
      assertThat(channels.isDenied("assistant", "audit", null)).isTrue();
      assertThat(channels.isWriteDenied("assistant", "audit", null)).isTrue();
   }



   /*******************************************************************************
    ** Opting in opens reads while retaining the write restriction.
    *******************************************************************************/
   @Test
   void recordHistoryAllowsOnlyReads() throws Exception
   {
      QInstance instance = AssistantTestFixture.build(new AssistantQBitConfig().withRecordHistory(true));
      ClientChannelsMetaData channels = ClientChannelsMetaData.ofOrWithNew(instance);
      assertThat(channels.isDenied("assistant", "audit", null)).isFalse();
      assertThat(channels.isWriteDenied("assistant", "audit", null)).isTrue();
   }



   /*******************************************************************************
    ** Existing host restrictions and unrelated default rules remain in force.
    *******************************************************************************/
   @Test
   void recordHistoryPreservesOtherRules() throws Exception
   {
      QInstance instance = AssistantTestFixture.build(new AssistantQBitConfig().withRecordHistory(true), host ->
         ClientChannelsMetaData.ofOrWithNew(host)
            .withDeniedPattern("assistant", "audit_private*")
            .withDeniedPattern("next-ui", "audit*")
            .withDeniedObject("assistant", "auditDetail"));
      ClientChannelsMetaData channels = ClientChannelsMetaData.ofOrWithNew(instance);
      assertThat(channels.isDenied("assistant", "audit_private_log", null)).isTrue();
      assertThat(channels.isDenied("assistant", "auditDetail", null)).isTrue();
      assertThat(channels.isDenied("next-ui", "audit", null)).isTrue();
      assertThat(channels.isDenied("assistant", "worm_audit_chain", null)).isTrue();
      assertThat(channels.isDenied("assistant", "assistant_conversation", null)).isTrue();
   }
}
