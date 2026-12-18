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


import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import com.kingsrook.qbits.assistant.AssistantAttachments;
import com.kingsrook.qqq.backend.core.processes.implementations.bulk.insert.filehandling.CsvFileToRows;
import com.kingsrook.qqq.backend.core.processes.implementations.bulk.insert.filehandling.FileToRowsInterface;
import com.kingsrook.qqq.backend.core.processes.implementations.bulk.insert.model.BulkLoadFileRow;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;


/*******************************************************************************
 ** Turns sniffed attachment bytes into bounded text for the model: decoded
 ** text and JSON (cut at the character cap), PDF page text, and for CSV, TSV
 ** and XLSX a preview - the header, the first rows and the total row count.
 ** CSV and XLSX use core's bulk-load file parsers (the same ones the bulk
 ** load tools use); TSV uses commons-csv, which core already ships.
 *******************************************************************************/
public final class AttachmentExtractor
{
   static final int  MAX_CELL_CHARS     = 200;
   static final long PDF_MEMORY_BYTES   = 128L * 1024 * 1024;
   static final int  MAX_COUNTED_ROWS   = 1_048_576;



   /*******************************************************************************
    ** Extracted text plus extra (safe) block attributes.
    *******************************************************************************/
   public record Extracted(String text, String details)
   {
   }



   /*******************************************************************************
    ** Utility class.
    *******************************************************************************/
   private AttachmentExtractor()
   {
   }



   /*******************************************************************************
    ** The text of a non-image attachment, at most maxChars characters.
    *******************************************************************************/
   public static Extracted extract(byte[] bytes, AttachmentSniffer.Sniffed sniffed, AssistantAttachments limits, int maxChars) throws AttachmentException
   {
      return (switch(sniffed.type())
      {
         case TEXT, JSON -> text(sniffed.text(), maxChars);
         case CSV -> table(csvRows(sniffed.text()), limits.getPreviewRows(), maxChars);
         case TSV -> table(tsvRows(sniffed.text()), limits.getPreviewRows(), maxChars);
         case XLSX -> xlsx(bytes, limits.getPreviewRows(), maxChars);
         case PDF -> pdf(bytes, limits.getMaxPdfPages(), maxChars);
         default -> throw (new AttachmentException("it is not a document type the assistant reads."));
      });
   }



   /*******************************************************************************
    ** The text of a PDF or a workbook that was not attached by a person to
    ** their question (a file read from a record): like {@link #extract}, with
    ** a bound on how much of a workbook is walked. A workbook's rows are
    ** counted only up to maxRows rows and maxCells cells; past that the count
    ** is "at least", and the text says so.
    *******************************************************************************/
   public static Extracted document(byte[] bytes, AttachmentSniffer.Sniffed sniffed, AssistantAttachments limits, int maxChars, int maxRows, long maxCells) throws AttachmentException
   {
      return (switch(sniffed.type())
      {
         case XLSX -> xlsx(bytes, limits.getPreviewRows(), maxChars, maxRows, maxCells);
         case PDF -> pdf(bytes, limits.getMaxPdfPages(), maxChars);
         default -> throw (new AttachmentException("it is not a document type the assistant reads."));
      });
   }



   /*******************************************************************************
    ** Text cut at maxChars.
    *******************************************************************************/
   static Extracted text(String text, int maxChars)
   {
      if(text.length() <= maxChars)
      {
         return (new Extracted(text, "chars=\"" + text.length() + "\""));
      }
      return (new Extracted(text.substring(0, maxChars), "chars=\"" + text.length() + "\" truncated=\"true\""));
   }



   /*******************************************************************************
    ** PDF page text.
    *******************************************************************************/
   static Extracted pdf(byte[] bytes, int maxPages, int maxChars) throws AttachmentException
   {
      PdfText.Extracted extracted = PdfText.extract(bytes, maxPages, maxChars, PDF_MEMORY_BYTES);
      String            text      = extracted.text().strip();
      String            details   = "pages=\"" + extracted.pages() + "\"" + (extracted.pagesRead() < extracted.pages() ? " pagesRead=\"" + extracted.pagesRead() + "\"" : "")
         + (extracted.truncated() ? " truncated=\"true\"" : "");
      if(text.isEmpty())
      {
         return (new Extracted("(This PDF has no extractable text; it may be a scanned image.)", details));
      }
      return (new Extracted(text, details));
   }



   /*******************************************************************************
    ** CSV rows through core's bulk-load CSV parser.
    *******************************************************************************/
   static Iterator<List<String>> csvRows(String text) throws AttachmentException
   {
      try
      {
         CsvFileToRows rows = CsvFileToRows.forString(text);
         return (mapped(rows));
      }
      catch(Exception e)
      {
         throw (new AttachmentException("the CSV could not be parsed.", e));
      }
   }



   /*******************************************************************************
    ** Tab-separated rows.
    *******************************************************************************/
   static Iterator<List<String>> tsvRows(String text) throws AttachmentException
   {
      try
      {
         Iterator<CSVRecord> records = CSVParser.parse(new StringReader(text), CSVFormat.TDF).iterator();
         return (new Iterator<>()
         {
            /*******************************************************************************
             **
             *******************************************************************************/
            @Override
            public boolean hasNext()
            {
               return (records.hasNext());
            }



            /*******************************************************************************
             **
             *******************************************************************************/
            @Override
            public List<String> next()
            {
               return (records.next().toList());
            }
         });
      }
      catch(Exception e)
      {
         throw (new AttachmentException("the TSV could not be parsed.", e));
      }
   }



   /*******************************************************************************
    ** The first sheet of a workbook through core's bulk-load XLSX parser.
    *******************************************************************************/
   static Extracted xlsx(byte[] bytes, int previewRows, int maxChars) throws AttachmentException
   {
      return (xlsx(bytes, previewRows, maxChars, MAX_COUNTED_ROWS, Long.MAX_VALUE));
   }



   /*******************************************************************************
    ** The same, walking at most maxRows rows and maxCells cells.
    *******************************************************************************/
   static Extracted xlsx(byte[] bytes, int previewRows, int maxChars, int maxRows, long maxCells) throws AttachmentException
   {
      try(FileToRowsInterface rows = FileToRowsInterface.forFile("attachment.xlsx", new ByteArrayInputStream(bytes)))
      {
         Extracted table = table(mapped(rows), previewRows, maxChars, maxRows, maxCells);
         return (new Extracted(table.text(), "sheet=\"first\" " + table.details()));
      }
      catch(AttachmentException e)
      {
         throw (e);
      }
      catch(Exception e)
      {
         throw (new AttachmentException("the workbook could not be read (it may be damaged).", e));
      }
   }



   /*******************************************************************************
    ** Core rows as lists of display strings.
    *******************************************************************************/
   private static Iterator<List<String>> mapped(Iterator<BulkLoadFileRow> rows)
   {
      return (new Iterator<>()
      {
         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         public boolean hasNext()
         {
            return (rows.hasNext());
         }



         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         public List<String> next()
         {
            BulkLoadFileRow row    = rows.next();
            List<String>    values = new ArrayList<>();
            for(int i = 0; i < row.size(); i++)
            {
               Object value = row.getValueElseNull(i);
               values.add(value == null ? "" : String.valueOf(value));
            }
            return (values);
         }
      });
   }



   /*******************************************************************************
    ** The header, the first previewRows data rows and the total row count.
    *******************************************************************************/
   static Extracted table(Iterator<List<String>> rows, int previewRows, int maxChars)
   {
      return (table(rows, previewRows, maxChars, MAX_COUNTED_ROWS, Long.MAX_VALUE));
   }



   /*******************************************************************************
    ** The same, walking at most maxRows data rows and maxCells cells: a file
    ** with more is not walked to its end, and its row count is "at least".
    *******************************************************************************/
   static Extracted table(Iterator<List<String>> rows, int previewRows, int maxChars, int maxRows, long maxCells)
   {
      StringBuilder text      = new StringBuilder();
      boolean       truncated = false;
      int           dataRows  = 0;
      int           columns   = 0;
      long          cells     = 0;
      boolean       capped    = false;
      boolean       header    = true;
      while(rows.hasNext())
      {
         if(dataRows >= maxRows || cells >= maxCells)
         {
            capped = true;
            break;
         }
         List<String> row = rows.next();
         cells += row.size();
         if(header)
         {
            columns = row.size();
            text.append("Columns (").append(columns).append("): ").append(line(row)).append('\n');
            header = false;
            continue;
         }
         dataRows++;
         if(dataRows <= previewRows && !truncated)
         {
            String line = "Row " + dataRows + ": " + line(row) + "\n";
            if(text.length() + line.length() > maxChars)
            {
               truncated = true;
            }
            else
            {
               text.append(line);
            }
         }
      }
      int shown = Math.min(dataRows, previewRows);
      text.append("(").append(capped ? "at least " + dataRows : dataRows).append(" data rows in total")
         .append(dataRows > shown || truncated || capped ? "; only the first rows are shown" : "").append(".)");
      String result = text.length() > maxChars ? text.substring(0, maxChars) : text.toString();
      return (new Extracted(result, "columns=\"" + columns + "\" rows=\"" + (capped ? "at least " : "") + dataRows + "\"" + (dataRows > shown || truncated || capped ? " truncated=\"true\"" : "")));
   }



   /*******************************************************************************
    ** One row as "a | b | c", cells cut and flattened.
    *******************************************************************************/
   private static String line(List<String> row)
   {
      List<String> cells = new ArrayList<>();
      for(String cell : row)
      {
         String value = cell == null ? "" : cell.replace("\r", " ").replace("\n", " ").replace("|", "\\|").strip();
         cells.add(value.length() > MAX_CELL_CHARS ? value.substring(0, MAX_CELL_CHARS) + "..." : value);
      }
      return (String.join(" | ", cells));
   }

}
