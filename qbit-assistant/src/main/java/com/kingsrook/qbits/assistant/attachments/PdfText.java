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

package com.kingsrook.qbits.assistant.attachments;


import java.io.IOException;
import java.io.Writer;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;


/*******************************************************************************
 ** Text extraction from an uploaded PDF with Apache PDFBox (Apache-2.0, already
 ** on the classpath through qqq-backend-core). Only the page text is read:
 ** nothing is rendered, no JavaScript or form action runs (PDFBox has no
 ** script engine), embedded files and external references are never opened,
 ** and document scratch storage is memory-only and capped. This is not a
 ** whole-process heap limit. The host's configured font mapper is preserved.
 **
 ** The glyphs taken of one PDF are bounded. PDFBox keeps the position of
 ** every glyph of a page until the page ends, and a small file can hold a
 ** great many (repeated text packs about a thousand to one: six million
 ** glyphs on one page in 17 KB), so neither the cap on pages nor the cap on
 ** the characters kept bounds the memory reading takes. Glyphs are counted as
 ** they are taken: at most twice the characters asked for (a glyph can be
 ** drawn twice for one character), and never more than {@link #MAX_GLYPHS}.
 ** At the bound reading stops, what was taken of the page is written, and
 ** the text is reported as truncated.
 *******************************************************************************/
public final class PdfText
{
   ///////////////////////////////////////////////////////////////////////////
   // the most glyphs taken of one PDF, whatever is asked for. A position   //
   // costs a few hundred bytes while its page is read, so this is some     //
   // tens of megabytes; an ordinary page has a few thousand glyphs         //
   ///////////////////////////////////////////////////////////////////////////
   public static final int MAX_GLYPHS = 200_000;

   /*******************************************************************************
    ** The text of the first pages and whether anything was cut.
    *******************************************************************************/
   public record Extracted(String text, Integer pages, Integer pagesRead, Boolean truncated)
   {
   }



   /*******************************************************************************
    ** Utility class.
    *******************************************************************************/
   private PdfText()
   {
   }



   /*******************************************************************************
    ** Extract at most maxChars characters from at most maxPages pages.
    *******************************************************************************/
   public static Extracted extract(byte[] bytes, int maxPages, int maxChars, long maxMemoryBytes) throws AttachmentException
   {
      try(PDDocument document = PDDocument.load(bytes, "", null, null, MemoryUsageSetting.setupMainMemoryOnly(maxMemoryBytes)))
      {
         if(document.isEncrypted())
         {
            throw (new AttachmentException("the PDF is encrypted. Save an unprotected copy and attach it again."));
         }
         int pages     = document.getNumberOfPages();
         int pagesRead = Math.min(pages, maxPages);

         BoundedStripper stripper = new BoundedStripper((int) Math.min(MAX_GLYPHS, Math.max(1L, maxChars) * 2));
         stripper.setStartPage(1);
         stripper.setEndPage(pagesRead);
         CappedWriter writer = new CappedWriter(maxChars);
         try
         {
            stripper.writeText(document, writer);
         }
         catch(CappedWriter.Full | BoundedStripper.Enough enough)
         {
            ///////////////////////////////////////////////////////////////////
            // enough text, or enough glyphs: stop reading, keep what was read //
            ///////////////////////////////////////////////////////////////////
         }
         return (new Extracted(writer.text(), pages, pagesRead, writer.isFull() || stripper.isBounded() || pagesRead < pages));
      }
      catch(InvalidPasswordException e)
      {
         throw (new AttachmentException("the PDF is password-protected. Save an unprotected copy and attach it again.", e));
      }
      catch(IOException | RuntimeException e)
      {
         throw (new AttachmentException("the PDF could not be parsed (it may be damaged or too complex).", e));
      }
   }



   /*******************************************************************************
    ** A text stripper that takes at most a number of glyphs of a document. Past
    ** it, the page being read is not read on: what was taken of it is written
    ** (so the text of a part is still text), and no further page is read.
    *******************************************************************************/
   static class BoundedStripper extends PDFTextStripper
   {
      private final int max;
      private int       taken;
      private boolean   bounded;



      /*******************************************************************************
       ** Thrown to stop reading once the bound is reached.
       *******************************************************************************/
      static class Enough extends RuntimeException
      {
         /*******************************************************************************
          ** No stack trace: it is a way out, not a failure.
          *******************************************************************************/
         Enough()
         {
            super("enough glyphs", null, false, false);
         }
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      BoundedStripper(int max) throws IOException
      {
         this.max = max;
      }



      /*******************************************************************************
       ** Whether reading stopped at the bound.
       *******************************************************************************/
      boolean isBounded()
      {
         return (bounded);
      }



      /*******************************************************************************
       ** Count each glyph as it is taken; stop past the bound.
       *******************************************************************************/
      @Override
      protected void processTextPosition(TextPosition text)
      {
         if(taken >= max)
         {
            bounded = true;
            throw (new Enough());
         }
         taken++;
         super.processTextPosition(text);
      }



      /*******************************************************************************
       ** Read a page; when the bound stops it midway, write what was taken of it
       ** before the stop is passed on.
       *******************************************************************************/
      @Override
      public void processPage(PDPage page) throws IOException
      {
         try
         {
            super.processPage(page);
         }
         catch(Enough enough)
         {
            writePage();
            endPage(page);
            throw (enough);
         }
      }
   }



   /*******************************************************************************
    ** A writer that keeps at most `max` characters and then stops the stripper.
    *******************************************************************************/
   static class CappedWriter extends Writer
   {
      private final StringBuilder text = new StringBuilder();
      private final int           max;
      private boolean             full = false;



      /*******************************************************************************
       ** Thrown to stop extraction once the cap is reached.
       *******************************************************************************/
      static class Full extends IOException
      {
         /*******************************************************************************
          **
          *******************************************************************************/
         Full()
         {
            super("full");
         }
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      CappedWriter(int max)
      {
         this.max = max;
      }



      /*******************************************************************************
       ** Append up to the cap; then throw Full.
       *******************************************************************************/
      @Override
      public void write(char[] buffer, int offset, int length) throws IOException
      {
         int room = max - text.length();
         if(length > room)
         {
            text.append(buffer, offset, Math.max(room, 0));
            full = true;
            throw (new Full());
         }
         text.append(buffer, offset, length);
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void flush()
      {
      }



      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void close()
      {
      }



      /*******************************************************************************
       ** The text so far.
       *******************************************************************************/
      String text()
      {
         return (text.toString());
      }



      /*******************************************************************************
       ** Whether the cap was reached.
       *******************************************************************************/
      boolean isFull()
      {
         return (full);
      }
   }

}
