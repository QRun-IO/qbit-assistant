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

package com.kingsrook.qbits.assistant.tools;


import java.io.ByteArrayOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.FileOrigins;
import com.kingsrook.qbits.assistant.attachments.AttachmentException;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** The bounds of reading a file that need no application to try: what a
 ** workbook may inflate to, how long taking the text out of a document may
 ** take, what an origin is, and which tables are attachment-style tables.
 *******************************************************************************/
class FileBoundsTest
{

   /*******************************************************************************
    ** A workbook is a zip. A small one that inflates to far more than it is
    ** (or has parts without end) is given up on before anything parses it.
    *******************************************************************************/
   @Test
   void aWorkbookThatInflatesPastTheBoundIsNotOpened() throws Exception
   {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try(ZipOutputStream zip = new ZipOutputStream(bytes))
      {
         zip.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
         byte[] zeros = new byte[1024 * 1024];
         for(int i = 0; i < 8; i++)
         {
            zip.write(zeros);
         }
         zip.closeEntry();
         for(int i = 0; i < 20; i++)
         {
            zip.putNextEntry(new ZipEntry("xl/part" + i + ".xml"));
            zip.closeEntry();
         }
      }
      byte[] small = bytes.toByteArray();
      assertThat(small.length).as("eight megabytes of nothing, in a few kilobytes").isLessThan(64 * 1024);
      assertThat(FileTools.inflatesWithin(small, 1024 * 1024, 100)).as("more inside than is opened").isFalse();
      assertThat(FileTools.inflatesWithin(small, 16L * 1024 * 1024, 100)).isTrue();
      assertThat(FileTools.inflatesWithin(small, 16L * 1024 * 1024, 10)).as("more parts than are opened").isFalse();
      assertThat(FileTools.MAX_INFLATED_BYTES).isEqualTo(64L * 1024 * 1024);
   }



   /*******************************************************************************
    ** Taking the text out of a document has a time limit: work that goes on
    ** past it is given up on, and the document is reported as not read.
    *******************************************************************************/
   @Test
   void takingTheTextOutOfADocumentHasATimeLimit() throws Exception
   {
      assertThat(FileTools.within(5_000, () -> "text")).isEqualTo("text");

      long started = System.currentTimeMillis();
      assertThatThrownBy(() -> FileTools.within(200, () ->
      {
         Thread.sleep(30_000);
         return ("never");
      })).isInstanceOf(AttachmentException.class).hasMessage("it took longer to open than the assistant waits for a document.");
      assertThat(System.currentTimeMillis() - started).isLessThan(10_000);

      assertThatThrownBy(() -> FileTools.within(5_000, () ->
      {
         throw (new AttachmentException("the workbook could not be read (it may be damaged)."));
      })).isInstanceOf(AttachmentException.class).hasMessage("the workbook could not be read (it may be damaged).");
      assertThatThrownBy(() -> FileTools.within(5_000, () ->
      {
         throw (new IllegalStateException("anything else"));
      })).isInstanceOf(AttachmentException.class).hasMessage("the document could not be read (it may be damaged).");
      assertThat(new AssistantQBitConfig().getFileParseSeconds()).isEqualTo(15);
      assertThat(new AssistantQBitConfig().getFileFetchSeconds()).isEqualTo(20);
   }



   /*******************************************************************************
    ** An origin is a scheme, a host and a port, written one way.
    *******************************************************************************/
   @Test
   void anOriginIsASchemeAHostAndAPort()
   {
      assertThat(FileOrigins.of("https://Files.Example.com/a/b?c=d")).isEqualTo("https://files.example.com:443");
      assertThat(FileOrigins.of("HTTPS://files.example.com:8443")).isEqualTo("https://files.example.com:8443");
      assertThat(FileOrigins.of(" http://localhost:9000/x ")).isEqualTo("http://localhost:9000");
      assertThat(FileOrigins.of("http://localhost")).isEqualTo("http://localhost:80");
      for(String none : new String[] { null, "", "files.example.com", "ftp://files.example.com", "file:///etc/hostname", "https://user:secret@files.example.com", "https:///nohost", "not an address", "//files.example.com/x" })
      {
         assertThat(FileOrigins.of(none)).as(String.valueOf(none)).isNull();
      }
      assertThat(FileOrigins.isBare("https://files.example.com")).isTrue();
      assertThat(FileOrigins.isBare("https://files.example.com/")).isTrue();
      assertThat(FileOrigins.isBare("https://files.example.com/bucket")).isFalse();
      assertThat(FileOrigins.isBare("https://files.example.com?x=1")).isFalse();
      assertThat(FileOrigins.isBare("not an address")).isFalse();
      assertThat(FileOrigins.isBare(null)).isFalse();
   }



   /*******************************************************************************
    ** A table whose rows name another record (a field for a table and a field
    ** for a record's id) is an attachment-style table.
    *******************************************************************************/
   @Test
   void aTableWhoseRowsNameAnotherRecordIsAnAttachmentTable()
   {
      assertThat(FileTools.namesAnotherRecord(table("tableName", "recordId", "fileName"))).containsExactly("tableName", "recordId");
      assertThat(FileTools.namesAnotherRecord(table("fileName", "parent_id", "parent_type"))).containsExactly("parent_type", "parent_id");
      assertThat(FileTools.namesAnotherRecord(table("entityType", "entityId"))).containsExactly("entityType", "entityId");
      assertThat(FileTools.namesAnotherRecord(table("fileName", "recordId"))).as("an id and no table").isNull();
      assertThat(FileTools.namesAnotherRecord(table("tableName", "fileName"))).as("a table and no id").isNull();
      assertThat(FileTools.namesAnotherRecord(table("fileName", "contents"))).isNull();
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static QTableMetaData table(String... fields)
   {
      QTableMetaData table = new QTableMetaData().withName("t").withPrimaryKeyField("id").withField(new QFieldMetaData("id", QFieldType.INTEGER));
      for(String field : fields)
      {
         table.withField(new QFieldMetaData(field, QFieldType.STRING));
      }
      return (table);
   }
}
