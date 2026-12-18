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


import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.kingsrook.qbits.assistant.metadata.AssistantMetaDataBuilder;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** The reference DDL (docs/schema-postgres.sql) gives every table the QBit
 ** declares the columns create_date and modify_date, for a database made from
 ** it (the creates, then the later additions, as the file says). The
 ** PostgreSQL-only parts are run by SchemaForeignKeyPostgresTest.
 *******************************************************************************/
class TableStandardSchemaTest extends BaseAssistantTest
{

   /*******************************************************************************
    ** Every declared table has both columns after the reference DDL ran.
    *******************************************************************************/
   @Test
   void everyDeclaredTableHasBothDateColumns() throws Exception
   {
      Set<String> declared = new HashSet<>();
      for(QTableMetaData table : new AssistantMetaDataBuilder(config).buildTables())
      {
         declared.add(table.getName());
      }

      try(Connection connection = DriverManager.getConnection("jdbc:h2:mem:tablestandard" + System.nanoTime() + ";MODE=PostgreSQL;DEFAULT_NULL_ORDERING=HIGH"))
      {
         String  ddl     = Files.readString(Path.of("..", "docs", "schema-postgres.sql"), StandardCharsets.UTF_8);
         Pattern pattern = Pattern.compile("^(CREATE TABLE|ALTER TABLE)( IF NOT EXISTS)? (assistant_[a-z_]+)\\b(.*)", Pattern.DOTALL);
         try(Statement statement = connection.createStatement())
         {
            for(String sql : AssistantDefaultsChangelogTest.statements(ddl))
            {
               Matcher m = pattern.matcher(sql);
               if(m.find() && (m.group(1).startsWith("CREATE") || m.group(4).strip().startsWith("ADD COLUMN")))
               {
                  statement.execute(sql.replace("TIMESTAMPTZ", "TIMESTAMP WITH TIME ZONE"));
               }
            }
         }

         for(String table : declared)
         {
            Set<String> columns = new HashSet<>();
            try(Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery("SELECT LOWER(column_name) FROM information_schema.columns WHERE LOWER(table_name) = '" + table + "'"))
            {
               while(rs.next())
               {
                  columns.add(rs.getString(1));
               }
            }
            assertThat(columns).as(table + " columns").contains("create_date", "modify_date");
         }
      }
   }

}
