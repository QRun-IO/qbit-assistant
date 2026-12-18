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

package com.kingsrook.qbits.assistant.testing;


import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import com.kingsrook.qbits.dataanalysis.DataAnalysisQBitConfig;
import com.kingsrook.qbits.dataanalysis.DataAnalysisQBitProducer;
import com.kingsrook.qqq.backend.core.actions.tables.InsertAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.scheduleing.simple.SimpleSchedulerMetaData;


/*******************************************************************************
 ** The fixture app with the released data-analysis qbit and a print_job table
 ** (format PDF or ZPL, a real date-time, a hidden note), for the analysis
 ** tools. Users (AssistantTestFixture.permissionsFor):
 ** - reporter-*: read and analyze print_job, and their own saved analyses;
 ** - grouper-*: read and analyze print_job, but no saved analyses;
 ** - viewer-*: read print_job, without the analyze permission.
 *******************************************************************************/
public final class AnalysisTestFixture
{
   public static final String TABLE    = "print_job";
   public static final String REPORTER = "reporter-1";
   public static final String VIEWER   = "viewer-1";
   public static final String GROUPER  = "grouper-1";

   public static final String SCHEDULER = "fixtureScheduler";

   public static final String NOTE_SENTINEL = "OPERATOR_NOTE_SENTINEL_5d1e";

   public static final int PDF_LAST_DAY = 3;
   public static final int ZPL_LAST_DAY = 5;
   public static final int PDF_OLDER    = 2;



   /*******************************************************************************
    ** Utility class - no instances.
    *******************************************************************************/
   private AnalysisTestFixture()
   {
   }



   /*******************************************************************************
    ** Add print_job and the data-analysis qbit (memory backend, no scheduler).
    *******************************************************************************/
   public static void customize(QInstance qInstance) throws Exception
   {
      customize(qInstance, new DataAnalysisQBitConfig());
   }



   /*******************************************************************************
    ** Add print_job and the data-analysis qbit with its schedules run by a
    ** scheduler (as a host that delivers scheduled analyses would).
    *******************************************************************************/
   public static void customizeScheduled(QInstance qInstance) throws Exception
   {
      qInstance.addScheduler(new SimpleSchedulerMetaData().withName(SCHEDULER));
      customize(qInstance, new DataAnalysisQBitConfig().withSchedulerName(SCHEDULER));
   }



   /*******************************************************************************
    ** The same, with a given data-analysis configuration (e.g. a scheduler).
    *******************************************************************************/
   public static void customize(QInstance qInstance, DataAnalysisQBitConfig analysis) throws Exception
   {
      qInstance.addTable(AssistantTestFixture.table(TABLE, "Print Job", "title")
         .withField(new QFieldMetaData("title", QFieldType.STRING).withLabel("Title"))
         .withField(new QFieldMetaData("format", QFieldType.STRING).withLabel("Format"))
         .withField(new QFieldMetaData("status", QFieldType.STRING).withLabel("Status"))
         .withField(new QFieldMetaData("pages", QFieldType.INTEGER).withLabel("Pages"))
         .withField(new QFieldMetaData("printedAt", QFieldType.DATE_TIME).withLabel("Printed At"))
         .withField(new QFieldMetaData("operatorNote", QFieldType.STRING).withLabel("Operator Note").withIsHidden(true)));
      new DataAnalysisQBitProducer().withQBitConfig(analysis.withBackendName(AssistantTestFixture.BACKEND)).produce(qInstance);
   }



   /*******************************************************************************
    ** Seed the print jobs: 3 PDF and 5 ZPL in the last day, 2 PDF ten days ago.
    *******************************************************************************/
   public static void seed(QInstance qInstance) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.sessionFor("seeder-0"));
      try
      {
         Instant       now  = Instant.now();
         List<QRecord> jobs = new ArrayList<>();
         for(int i = 0; i < PDF_LAST_DAY; i++)
         {
            jobs.add(job("Packing slip " + i, "PDF", now.minus(1 + i, ChronoUnit.HOURS), 2));
         }
         for(int i = 0; i < ZPL_LAST_DAY; i++)
         {
            jobs.add(job("Shipping label " + i, "ZPL", now.minus(2 + i, ChronoUnit.HOURS), 1));
         }
         for(int i = 0; i < PDF_OLDER; i++)
         {
            jobs.add(job("Old invoice " + i, "PDF", now.minus(10, ChronoUnit.DAYS), 4));
         }
         new InsertAction().execute(new InsertInput(TABLE).withRecords(jobs));
      }
      finally
      {
         QContext.clear();
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static QRecord job(String title, String format, Instant printedAt, int pages)
   {
      return (new QRecord().withValue("title", title).withValue("format", format).withValue("status", "SPOOLED").withValue("pages", pages)
         .withValue("printedAt", printedAt).withValue("operatorNote", NOTE_SENTINEL));
   }

}
