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
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.AssistantAttachments;
import com.kingsrook.qbits.assistant.AssistantFileSource;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.attachments.AttachmentExtractor;
import com.kingsrook.qbits.assistant.attachments.AttachmentSniffer;
import com.kingsrook.qbits.assistant.attachments.PdfText;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.tables.InsertAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.fields.AdornmentType;
import com.kingsrook.qqq.backend.core.model.metadata.fields.FieldAdornment;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.AUTHOR;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** A small PDF can hold a great many glyphs: repeated text packs about a
 ** thousand to one, so a one-page file of 17 KB can show six million. The
 ** library that reads a page keeps the position of every glyph of the page
 ** until the page ends, so neither the cap on pages nor the cap on the
 ** characters kept bounds what reading it takes. Such a file used to exhaust
 ** a heap of 1 GB, through read_file and through a file a person attaches to
 ** a question alike (proved by an independent review).
 **
 ** The glyphs taken of one PDF are counted and bounded: reading stops at the
 ** bound, what was read is kept, and the result says it is a part. Both
 ** routes are tried here with that file. Neither may take long, allocate
 ** much or fail, and neither may hand back more than its cap of text.
 *******************************************************************************/
class PdfGlyphBoundTest extends BaseAssistantTest
{
   private static final int  GLYPHS = 6_000_000;
   private static final long MB     = 1024L * 1024;



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   protected AssistantTestFixture.InstanceCustomizer instanceCustomizer()
   {
      return (PdfGlyphBoundTest::customize);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void customize(QInstance qInstance)
   {
      qInstance.addTable(AssistantTestFixture.table("document", "Document", "fileName")
         .withField(new QFieldMetaData("fileName", QFieldType.STRING).withLabel("File Name"))
         .withField(new QFieldMetaData("contents", QFieldType.BLOB).withLabel("Contents")
            .withFieldAdornment(new FieldAdornment(AdornmentType.FILE_DOWNLOAD).withValue(AdornmentType.FileDownloadValues.FILE_NAME_FIELD, "fileName"))));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   protected void customizeConfig(AssistantQBitConfig config)
   {
      config.withFileSource(new AssistantFileSource("document"));
   }



   /*******************************************************************************
    ** A PDF of one page that shows a number of glyphs (the same letter, so the
    ** file stays small).
    *******************************************************************************/
   static byte[] pdfOfGlyphs(int glyphs) throws Exception
   {
      String chunk = "A".repeat(1000);
      try(PDDocument document = new PDDocument())
      {
         PDPage page = new PDPage();
         document.addPage(page);
         try(PDPageContentStream content = new PDPageContentStream(document, page))
         {
            content.beginText();
            content.setFont(PDType1Font.HELVETICA, 1);
            content.newLineAtOffset(1, 700);
            for(int i = 0; i < glyphs / 1000; i++)
            {
               content.showText(chunk);
            }
            content.endText();
         }
         ByteArrayOutputStream out = new ByteArrayOutputStream();
         document.save(out);
         return (out.toByteArray());
      }
   }



   /*******************************************************************************
    ** Through read_file, with the defaults a host gets: the call comes back
    ** soon, with the part of the text that was read and the word that it is a
    ** part, and with no more text than a document may hand over.
    *******************************************************************************/
   @Test
   void aSmallPdfOfMillionsOfGlyphsIsReadInPartThroughReadFile() throws Exception
   {
      byte[] pdf = pdfOfGlyphs(GLYPHS);
      assertThat(pdf.length).as("six million glyphs in a few kilobytes").isLessThan(64 * 1024);
      AssistantTestFixture.grant(AUTHOR, "document.read");
      QContext.init(qInstance, AssistantTestFixture.sessionFor("seeder-0"));
      try
      {
         new InsertAction().execute(new InsertInput("document").withRecords(List.of(new QRecord().withValue("fileName", "report.pdf").withValue("contents", pdf))));
      }
      finally
      {
         QContext.clear();
      }

      long            started = System.currentTimeMillis();
      ToolCallOutcome read    = config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, AUTHOR, FileTools.READ_FILE, Map.of("table", "document", "id", "1")), null, false);
      long            elapsed = System.currentTimeMillis() - started;
      String          told    = read.result().getModelContent();

      assertThat(read.result().getOutcome()).isEqualTo(AiToolOutcome.OK);
      assertThat(told).as("read, in part, and it says so: no error").contains("\"kind\":\"PDF\"").contains("\"readable\":true").contains("\"truncated\":true")
         .contains("of the part of the document that was read: pages=1 truncated=true").contains("AAAAAAAAAA").doesNotContain("Not read");
      int total = Integer.parseInt(told.replaceAll("(?s).*\"totalChars\":(\\d+).*", "$1"));
      assertThat(total).as("no more text than a document may hand over, and no more than was taken of the page").isPositive().isLessThanOrEqualTo(FileTools.MAX_DOCUMENT_CHARS)
         .isLessThanOrEqualTo(PdfText.MAX_GLYPHS * 2);
      assertThat(elapsed).as("soon: the page is not read to its end (" + elapsed + " ms)").isLessThan(20_000);
   }



   /*******************************************************************************
    ** Through the extraction a file gets that a person attaches to a question
    ** (AttachmentService): the same bound, measured by what the reading thread
    ** allocates, which does not depend on how much memory the machine has.
    *******************************************************************************/
   @Test
   void aSmallPdfOfMillionsOfGlyphsIsReadInPartAsAnAttachment() throws Exception
   {
      byte[]               pdf    = pdfOfGlyphs(GLYPHS);
      AssistantAttachments limits = new AssistantAttachments();

      com.sun.management.ThreadMXBean threads   = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
      long                            thread    = Thread.currentThread().getId();
      long                            before    = threads.getThreadAllocatedBytes(thread);
      long                            started   = System.currentTimeMillis();
      AttachmentExtractor.Extracted   extracted = AttachmentExtractor.extract(pdf, AttachmentSniffer.sniff(pdf, "report.pdf"), limits, limits.getMaxFileChars());
      long                            elapsed   = System.currentTimeMillis() - started;
      long                            allocated = threads.getThreadAllocatedBytes(thread) - before;

      assertThat(extracted.details()).as("read in part, and it says so").isEqualTo("pages=\"1\" truncated=\"true\"");
      assertThat(extracted.text()).startsWith("AAAAAAAAAA").hasSizeLessThanOrEqualTo(limits.getMaxFileChars());
      assertThat(allocated / MB).as("megabytes allocated to read it: the glyphs of the page are not all taken").isLessThan(600);
      assertThat(elapsed).as("soon (" + elapsed + " ms)").isLessThan(20_000);

      ///////////////////////////////////////////////////////////////////////
      // the bound itself: glyphs are counted, and what was read is kept   //
      ///////////////////////////////////////////////////////////////////////
      PdfText.Extracted bounded = PdfText.extract(pdf, 50, Integer.MAX_VALUE, 128 * MB);
      assertThat(bounded.truncated()).isTrue();
      assertThat(bounded.text().replaceAll("\\s", "")).as("with no cap on characters, the cap on glyphs still holds").hasSize(PdfText.MAX_GLYPHS);

      ///////////////////////////////////////////////////////////////////////
      // and an ordinary long document is read whole                       //
      ///////////////////////////////////////////////////////////////////////
      PdfText.Extracted ordinary = PdfText.extract(pdfOfGlyphs(40_000), 50, limits.getMaxFileChars(), 128 * MB);
      assertThat(ordinary.truncated()).isFalse();
      assertThat(ordinary.text().replaceAll("\\s", "")).hasSize(40_000);
   }
}
