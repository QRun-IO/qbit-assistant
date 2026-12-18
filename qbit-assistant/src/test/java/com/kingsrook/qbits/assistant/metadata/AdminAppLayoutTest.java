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

package com.kingsrook.qbits.assistant.metadata;


import java.util.List;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.model.AssistantConversation;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantModelPrice;
import com.kingsrook.qbits.assistant.model.AssistantPolicy;
import com.kingsrook.qbits.assistant.model.AssistantProvider;
import com.kingsrook.qqq.backend.core.model.metadata.layout.QAppMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** The admin app layout: plural labels that do not repeat the app name, and a
 ** nav that starts with Conversations and keeps prices and policies under Settings.
 *******************************************************************************/
class AdminAppLayoutTest
{
   /*******************************************************************************
    ** Labels are plural and unprefixed, and the nav is in three sections.
    *******************************************************************************/
   @Test
   void labelsAreUnprefixedAndTheNavIsSectioned() throws Exception
   {
      AssistantMetaDataBuilder builder = new AssistantMetaDataBuilder(new AssistantQBitConfig());
      List<QTableMetaData>     tables  = builder.buildTables();

      assertThat(tables).extracting(QTableMetaData::getLabel).noneMatch(label -> label.startsWith("Assistant "));
      assertThat(label(tables, AssistantConversation.TABLE_NAME)).isEqualTo("Conversations");
      assertThat(label(tables, AssistantProvider.TABLE_NAME)).isEqualTo("Providers");
      assertThat(label(tables, AssistantModelPrice.TABLE_NAME)).isEqualTo("Model Prices");
      assertThat(label(tables, AssistantPolicy.TABLE_NAME)).isEqualTo("Policies");
      assertThat(label(tables, AssistantDataAccess.TABLE_NAME)).isEqualTo("Data Access");

      QAppMetaData app = builder.buildAdminApp(tables);
      assertThat(app.getSections()).extracting(section -> section.getLabel()).containsExactly("Assistant", "Setup", "Settings");
      assertThat(app.getSections().get(0).getTables().get(0)).as("Conversations comes first").isEqualTo(AssistantConversation.TABLE_NAME);
      assertThat(app.getSections().get(2).getTables()).containsExactly(AssistantModelPrice.TABLE_NAME, AssistantPolicy.TABLE_NAME);
      assertThat(AssistantMetaDataBuilder.NAV_TABLES.get(0)).isEqualTo(AssistantConversation.TABLE_NAME);
   }



   /*******************************************************************************
    ** The label of a table.
    *******************************************************************************/
   private static String label(List<QTableMetaData> tables, String name)
   {
      return (tables.stream().filter(table -> table.getName().equals(name)).findFirst().orElseThrow().getLabel());
   }
}
