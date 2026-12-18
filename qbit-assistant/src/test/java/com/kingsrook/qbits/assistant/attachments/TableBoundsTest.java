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


import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** The rows of a table are walked only so far: a sheet with rows or cells
 ** without end is not counted to its end.
 *******************************************************************************/
class TableBoundsTest
{

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   void aTableIsWalkedOnlyUpToItsBoundOfRowsAndCells()
   {
      AttachmentExtractor.Extracted byRows = AttachmentExtractor.table(endless(3), 2, 10_000, 1_000, Long.MAX_VALUE);
      assertThat(byRows.details()).isEqualTo("columns=\"3\" rows=\"at least 1000\" truncated=\"true\"");
      assertThat(byRows.text()).contains("Row 1: ").contains("Row 2: ").doesNotContain("Row 3: ").endsWith("(at least 1000 data rows in total; only the first rows are shown.)");

      AttachmentExtractor.Extracted byCells = AttachmentExtractor.table(endless(50), 2, 10_000, 1_000_000, 5_000);
      assertThat(byCells.details()).as("fifty cells a row: a hundred rows, the header among them").isEqualTo("columns=\"50\" rows=\"at least 99\" truncated=\"true\"");

      AttachmentExtractor.Extracted whole = AttachmentExtractor.table(List.of(List.of("a", "b"), List.of("1", "2"), List.of("3", "4")).iterator(), 20, 10_000, 1_000, 1_000);
      assertThat(whole.details()).as("a table within its bounds is as it was").isEqualTo("columns=\"2\" rows=\"2\"");
      assertThat(AttachmentExtractor.table(List.of(List.of("a", "b"), List.of("1", "2"), List.of("3", "4")).iterator(), 20, 10_000).details()).isEqualTo("columns=\"2\" rows=\"2\"");
   }



   /*******************************************************************************
    ** Rows without end.
    *******************************************************************************/
   private static Iterator<List<String>> endless(int columns)
   {
      List<String> row = java.util.Collections.nCopies(columns, "x");
      return (new Iterator<>()
      {
         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         public boolean hasNext()
         {
            return (true);
         }



         /*******************************************************************************
          **
          *******************************************************************************/
         @Override
         public List<String> next()
         {
            return (row);
         }
      });
   }
}
