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


import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import com.kingsrook.qbits.assistant.access.DataAccessService;
import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** The shipped migration of the data access settings
 ** (db/liquibase/qbit-assistant/assistant-data-access-follow-user.changelog.sql):
 ** it removes the READ rows the retired "Add rows for every table" action
 ** wrote and nobody changed, and no other row; it runs once; and a host
 ** without the table skips it.
 *******************************************************************************/
class DataAccessFollowUserChangelogTest
{
   static final String CHANGELOG = "/db/liquibase/qbit-assistant/assistant-data-access-follow-user.changelog.sql";

   private static final String NOTE = DataAccessService.MATERIALISED_DEFAULT_NOTE;

   private static final Instant WRITTEN = Instant.parse("2026-10-20T09:15:30.123456Z");



   /*******************************************************************************
    ** A fresh schema: nothing to remove, twice, and the changeset ran once.
    *******************************************************************************/
   @Test
   void freshSchemaTwice() throws Exception
   {
      try(Connection connection = schema(true))
      {
         runChangelog(connection);
         runChangelog(connection);
         assertThat(AssistantDefaultsChangelogTest.ranChangesets(connection)).hasSize(1).containsEntry("data-access-follow-user-1", "EXECUTED");
         assertThat(names(connection)).isEmpty();
      }
   }



   /*******************************************************************************
    ** Written-out and hand-written rows: only the unedited READ rows of the
    ** retired action go. A second run changes nothing, and a row like them
    ** written after the migration stays (the changeset runs once).
    *******************************************************************************/
   @Test
   void removesOnlyTheUneditedRowsTheRetiredActionWrote() throws Exception
   {
      try(Connection connection = schema(true))
      {
         /////////////////////////////////////////////////////////////////////
         // written by the action and never touched: removed. The dates of  //
         // one are equal, of the other a few microseconds apart, which is  //
         // how the application writes a row's two dates in one insert      //
         /////////////////////////////////////////////////////////////////////
         row(connection, "TABLE", "written_same_instant", "READ", NOTE, WRITTEN, WRITTEN);
         row(connection, "TABLE", "written_microseconds_apart", "READ", NOTE, WRITTEN, WRITTEN.plusNanos(41_000));

         /////////////////////////////////////////////////////////////////////
         // written by the action, kept: it changes nothing (NONE), or an   //
         // administrator changed it afterwards                             //
         /////////////////////////////////////////////////////////////////////
         row(connection, "TABLE", "written_none_for_a_sensitive_table", "NONE", NOTE, WRITTEN, WRITTEN);
         row(connection, "TABLE", "written_then_saved_again", "READ", NOTE, WRITTEN, WRITTEN.plusSeconds(90));
         row(connection, "TABLE", "written_then_raised", "READ_WRITE", NOTE, WRITTEN, WRITTEN.plusSeconds(3600));
         row(connection, "TABLE", "written_then_lowered", "NONE", NOTE, WRITTEN, WRITTEN.plusSeconds(3600));
         row(connection, "TABLE", "written_then_annotated", "READ", NOTE + " Reviewed by the data owner.", WRITTEN, WRITTEN.plusSeconds(7200));

         /////////////////////////////////////////////////////////////////////
         // an administrator's own rows: kept, whatever they say            //
         /////////////////////////////////////////////////////////////////////
         row(connection, "TABLE", "by_hand_read", "READ", null, WRITTEN, WRITTEN);
         row(connection, "TABLE", "by_hand_read_with_a_note", "READ", "Finance asked for read-only.", WRITTEN, WRITTEN);
         row(connection, "TABLE", "by_hand_none", "NONE", "Never show this to the assistant.", WRITTEN, WRITTEN);
         row(connection, "TABLE", "by_hand_read_write", "READ_WRITE", null, WRITTEN, WRITTEN);
         row(connection, "PROCESS", "a_process_with_the_same_note", "READ", NOTE, WRITTEN, WRITTEN);
         row(connection, "TABLE", "no_dates_at_all", "READ", NOTE, null, null);

         runChangelog(connection);
         List<String> kept = List.of("a_process_with_the_same_note", "by_hand_none", "by_hand_read", "by_hand_read_with_a_note", "by_hand_read_write", "no_dates_at_all",
            "written_none_for_a_sensitive_table", "written_then_annotated", "written_then_lowered", "written_then_raised", "written_then_saved_again");
         assertThat(names(connection)).containsExactlyInAnyOrderElementsOf(kept);

         row(connection, "TABLE", "written_after_the_migration", "READ", NOTE, WRITTEN, WRITTEN);
         runChangelog(connection);
         List<String> after = new ArrayList<>(kept);
         after.add("written_after_the_migration");
         assertThat(names(connection)).as("the changeset ran once").containsExactlyInAnyOrderElementsOf(after);
         assertThat(AssistantDefaultsChangelogTest.ranChangesets(connection)).hasSize(1).containsEntry("data-access-follow-user-1", "EXECUTED");
      }
   }



   /*******************************************************************************
    ** UPGRADE.md tells an administrator to look, before the upgrade, at the
    ** rows the changeset will remove (a table left read-only with the retired
    ** action becomes writable through the assistant when its row goes). The
    ** query it gives has the changeset's own predicate, and finds exactly the
    ** rows the changeset then removes.
    *******************************************************************************/
   @Test
   void theQueryInTheUpgradeNotesFindsExactlyTheRowsTheChangesetRemoves() throws Exception
   {
      String notes = Files.readString(Path.of("..", "UPGRADE.md"), StandardCharsets.UTF_8).replace("\r\n", "\n");
      int    start = notes.indexOf("SELECT object_name");
      assertThat(start).as("UPGRADE.md gives the query").isPositive();
      String select = notes.substring(start, notes.indexOf("```", start)).strip();
      assertThat(notes.substring(0, start)).as("under a bold warning to run it before upgrading").contains("**Before upgrading");

      String changelog;
      try(InputStream stream = DataAccessFollowUserChangelogTest.class.getResourceAsStream(CHANGELOG))
      {
         changelog = new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
      }
      String delete = changelog.substring(changelog.indexOf("DELETE FROM assistant_data_access"));
      String predicate = delete.substring(delete.indexOf("WHERE"), delete.indexOf(";")).replaceAll("\\s+", " ").strip();
      assertThat(select.replaceAll("\\s+", " ")).as("the same predicate as the changeset").contains(predicate);

      try(Connection connection = schema(true))
      {
         row(connection, "TABLE", "written_same_instant", "READ", NOTE, WRITTEN, WRITTEN);
         row(connection, "TABLE", "written_microseconds_apart", "READ", NOTE, WRITTEN, WRITTEN.plusNanos(41_000));
         row(connection, "TABLE", "written_none_for_a_sensitive_table", "NONE", NOTE, WRITTEN, WRITTEN);
         row(connection, "TABLE", "written_then_saved_again", "READ", NOTE, WRITTEN, WRITTEN.plusSeconds(90));
         row(connection, "TABLE", "written_then_annotated", "READ", NOTE + " Reviewed by the data owner.", WRITTEN, WRITTEN.plusSeconds(7200));
         row(connection, "TABLE", "by_hand_read", "READ", null, WRITTEN, WRITTEN);
         row(connection, "PROCESS", "a_process_with_the_same_note", "READ", NOTE, WRITTEN, WRITTEN);
         row(connection, "TABLE", "no_dates_at_all", "READ", NOTE, null, null);

         List<String> shown = new ArrayList<>();
         try(Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(select.replaceAll(";\\s*$", "")))
         {
            while(result.next())
            {
               shown.add(result.getString("object_name"));
            }
         }
         List<String> before = names(connection);
         runChangelog(connection);
         List<String> removed = new ArrayList<>(before);
         removed.removeAll(names(connection));
         assertThat(removed).as("the changeset removed something").containsExactly("written_microseconds_apart", "written_same_instant");
         assertThat(shown).as("the query showed exactly those rows, before").containsExactlyElementsOf(removed);
      }
   }



   /*******************************************************************************
    ** A host that has not created the table yet: marked ran, nothing fails.
    *******************************************************************************/
   @Test
   void hostWithoutTheTableSkipsIt() throws Exception
   {
      try(Connection connection = schema(false))
      {
         runChangelog(connection);
         assertThat(AssistantDefaultsChangelogTest.ranChangesets(connection)).containsEntry("data-access-follow-user-1", "MARK_RAN");
      }
   }



   /*******************************************************************************
    ** The note in the changeset is the note the retired action wrote, letter
    ** for letter, and the changeset is guarded like the starter defaults.
    *******************************************************************************/
   @Test
   void theNoteIsTheRetiredActionsNote() throws Exception
   {
      String text;
      try(InputStream stream = DataAccessFollowUserChangelogTest.class.getResourceAsStream(CHANGELOG))
      {
         assertThat(stream).as(CHANGELOG + " is on the classpath").isNotNull();
         text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
      List<String> changesets = AssistantDefaultsChangelogTest.changesets(text);
      assertThat(changesets).hasSize(1);
      assertThat(changesets.get(0)).contains("notes = '" + NOTE.replace("'", "''") + "'")
         .contains("object_type = 'TABLE'").contains("mode = 'READ'")
         .contains("-- preconditions onFail:MARK_RAN onError:MARK_RAN").contains("-- rollback empty");
      assertThat(NOTE).as("the note the action stamped on its rows, unchanged since the release that added the action")
         .isEqualTo("Added by 'Add rows for every table': the assistant's default for this table. The user's own permissions still apply.");
   }



   /*******************************************************************************
    ** A fresh H2 (PostgreSQL mode), with the data access table from the
    ** reference DDL when asked.
    *******************************************************************************/
   private static Connection schema(boolean withTable) throws Exception
   {
      Connection connection = DriverManager.getConnection("jdbc:h2:mem:followuser" + System.nanoTime() + ";MODE=PostgreSQL;DEFAULT_NULL_ORDERING=HIGH");
      if(withTable)
      {
         String ddl = Files.readString(Path.of("..", "docs", "schema-postgres.sql"), StandardCharsets.UTF_8);
         try(Statement statement = connection.createStatement())
         {
            List<String> created = AssistantDefaultsChangelogTest.statements(ddl).stream().filter(sql -> sql.startsWith("CREATE TABLE assistant_data_access")).toList();
            assertThat(created).as("the reference DDL creates assistant_data_access").hasSize(1);
            statement.execute(created.get(0).replace("TIMESTAMPTZ", "TIMESTAMP WITH TIME ZONE"));
         }
      }
      return (connection);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void runChangelog(Connection connection) throws Exception
   {
      Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
      new Liquibase(CHANGELOG.substring(1), new ClassLoaderResourceAccessor(), database).update(new Contexts());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void row(Connection connection, String type, String name, String mode, String notes, Instant created, Instant modified) throws Exception
   {
      try(PreparedStatement insert = connection.prepareStatement("INSERT INTO assistant_data_access (object_type, object_name, mode, notes, create_date, modify_date) VALUES (?, ?, ?, ?, ?, ?)"))
      {
         insert.setString(1, type);
         insert.setString(2, name);
         insert.setString(3, mode);
         insert.setString(4, notes);
         insert.setTimestamp(5, created == null ? null : Timestamp.from(created));
         insert.setTimestamp(6, modified == null ? null : Timestamp.from(modified));
         insert.executeUpdate();
      }
   }



   /*******************************************************************************
    ** The object names of the rows that are there, sorted.
    *******************************************************************************/
   private static List<String> names(Connection connection) throws Exception
   {
      List<String> rs = new ArrayList<>();
      try(Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery("SELECT object_name FROM assistant_data_access ORDER BY object_name"))
      {
         while(result.next())
         {
            rs.add(result.getString(1));
         }
      }
      return (rs);
   }

}
