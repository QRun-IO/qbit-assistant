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

package com.kingsrook.qbits.assistant.tools.process;


import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qqq.backend.core.actions.processes.BackendStep;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.exceptions.QUserFacingException;
import com.kingsrook.qqq.backend.core.model.actions.processes.ProcessSummaryLine;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunBackendStepInput;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunBackendStepOutput;
import com.kingsrook.qqq.backend.core.model.actions.processes.Status;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.PermissionLevel;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.QPermissionRules;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QBackendStepMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QComponentType;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QFrontendComponentMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QFrontendStepMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QFunctionInputMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QRecordListMetaData;


/*******************************************************************************
 ** Processes for the process tools' tests, added to the fixture instance, and
 ** a record of every backend step that ran: which step, as whom, with which
 ** values and over how many records.
 **
 ** - sendDigest: a form first (note required; copies, sendOn, urgent), then
 **   work, then a result screen.
 ** - publishPosts: over blog posts (at least one): work, then a result screen.
 ** - archivePosts: a preview, a review screen, the storing step, a result.
 ** - askLater: a step, then a form with a required field, then a step.
 ** - slowSync: one step that takes a while.
 ** - closeMonth: one step that fails with a message for the user.
 ** - importFile: a form that needs a file upload (cannot be presented).
 ** - secretOps: anybody may run it on a screen; denied to the assistant.
 ** - adminOnly: needs a permission the tests' person does not hold.
 ** - hiddenTask: hidden.
 ** - serviceCall: in no app and on no table (no screen offers it).
 **
 ** One process per kind of screen a run can reach after its first card:
 ** - confirmClose: a step, then a screen with a text ("are you sure"), a step.
 ** - adjustTotals: a step that computes a value, then a form that shows it
 **   for the person to keep or change, then a step.
 ** - readTotals: a step that computes a value, then a screen that shows it to
 **   read, then a step.
 ** - listChanges: a step that loads records, then a screen that lists them
 **   (one of its columns is a field the assistant may not see), then a step.
 ** - passThrough: a step, a screen that shows nothing, a step.
 ** - noticeFirst: starts at a screen with a text and a field with a default,
 **   then a step.
 **
 ** The media table gets an editable field named sourceTable: a name its bulk
 ** edit process keeps for its own working.
 **
 ** REVIEWED is the list a test host registers: every process above, also the
 ** ones a rule keeps the assistant from (the list names, it grants nothing).
 *******************************************************************************/
public final class ProcessFixture
{
   public static final List<Map<String, Object>> RAN = new CopyOnWriteArrayList<>();

   public static final List<String> GRANTED = List.of("sendDigest", "publishPosts", "archivePosts", "askLater", "slowSync", "closeMonth", "importFile", "hiddenTask", "backgroundSync", "serviceCall",
      "confirmClose", "adjustTotals", "readTotals", "listChanges", "passThrough", "noticeFirst");

   public static final List<String> REVIEWED = List.of("sendDigest", "publishPosts", "archivePosts", "askLater", "slowSync", "closeMonth", "importFile", "hiddenTask", "backgroundSync", "serviceCall",
      "confirmClose", "adjustTotals", "readTotals", "listChanges", "passThrough", "noticeFirst", "secretOps", "adminOnly");

   public static final String SURE_TEXT   = "This closes the year for good. It cannot be reopened.";
   public static final String NOTICE_TEXT = "The digest goes to every subscriber.";
   public static final String SECRET      = "LISTED_SECRET_5d1e";

   public static final long SLOW_MILLIS = 1200;



   /*******************************************************************************
    ** Utility class.
    *******************************************************************************/
   private ProcessFixture()
   {
   }



   /*******************************************************************************
    ** Add the processes to an instance.
    *******************************************************************************/
   public static void customize(QInstance qInstance)
   {
      RAN.clear();
      qInstance.addProcess(process("sendDigest", "Send Digest")
         .withStep(new QFrontendStepMetaData().withName("options").withLabel("Options")
            .withComponent(new QFrontendComponentMetaData().withType(QComponentType.EDIT_FORM))
            .withFormField(new QFieldMetaData("note", QFieldType.STRING).withLabel("Note").withIsRequired(true))
            .withFormField(new QFieldMetaData("copies", QFieldType.INTEGER).withLabel("Copies"))
            .withFormField(new QFieldMetaData("sendOn", QFieldType.DATE).withLabel("Send On"))
            .withFormField(new QFieldMetaData("urgent", QFieldType.BOOLEAN).withLabel("Urgent")))
         .withStep(step("send", Work.class))
         .withStep(result()));

      qInstance.addProcess(process("publishPosts", "Publish Posts").withTableName("blog_post").withMinInputRecords(1)
         .withStep(step("publish", Work.class).withInputData(new QFunctionInputMetaData().withRecordListMetaData(new QRecordListMetaData().withTableName("blog_post"))))
         .withStep(result()));

      qInstance.addProcess(process("archivePosts", "Archive Posts")
         .withStep(step("preview", Preview.class))
         .withStep(new QFrontendStepMetaData().withName("review").withLabel("Review").withComponent(new QFrontendComponentMetaData().withType(QComponentType.VALIDATION_REVIEW_SCREEN)))
         .withStep(step("store", Work.class))
         .withStep(result()));

      qInstance.addProcess(process("askLater", "Ask Later")
         .withStep(step("prepare", Work.class))
         .withStep(new QFrontendStepMetaData().withName("details").withLabel("Details")
            .withComponent(new QFrontendComponentMetaData().withType(QComponentType.EDIT_FORM))
            .withFormField(new QFieldMetaData("reason", QFieldType.STRING).withLabel("Reason").withIsRequired(true)))
         .withStep(step("apply", Work.class)));

      qInstance.addProcess(process("slowSync", "Slow Sync").withStep(step("sync", Slow.class)));
      qInstance.addProcess(process("backgroundSync", "Background Sync").withTableName("blog_post").withMinInputRecords(1)
         .withStep(step("sync", Work.class).withInputData(new QFunctionInputMetaData().withRecordListMetaData(new QRecordListMetaData().withTableName("blog_post")))));
      qInstance.addProcess(process("closeMonth", "Close Month").withStep(step("close", Fail.class)));

      qInstance.addProcess(process("importFile", "Import File")
         .withStep(new QFrontendStepMetaData().withName("upload").withLabel("Upload")
            .withComponent(new QFrontendComponentMetaData().withType(QComponentType.EDIT_FORM))
            .withFormField(new QFieldMetaData("file", QFieldType.BLOB).withLabel("File")))
         .withStep(step("load", Work.class)));

      qInstance.addProcess(new QProcessMetaData().withName("secretOps").withLabel("Secret Ops")
         .withPermissionRules(new QPermissionRules().withLevel(PermissionLevel.NOT_PROTECTED).withDeniedClients(Set.of("assistant")))
         .withStep(step("run", Work.class)));
      qInstance.addProcess(process("adminOnly", "Admin Only").withStep(step("run", Work.class)));
      qInstance.addProcess(process("hiddenTask", "Hidden Task").withIsHidden(true).withStep(step("run", Work.class)));
      qInstance.addProcess(process("serviceCall", "Service Call").withStep(step("run", Work.class)));

      qInstance.addProcess(process("confirmClose", "Confirm Close")
         .withStep(step("prepare", Work.class))
         .withStep(new QFrontendStepMetaData().withName("sure").withLabel("Are You Sure")
            .withComponent(new QFrontendComponentMetaData().withType(QComponentType.HELP_TEXT).withValue("text", SURE_TEXT)))
         .withStep(step("apply", Work.class)));

      qInstance.addProcess(process("adjustTotals", "Adjust Totals")
         .withStep(step("compute", Compute.class))
         .withStep(new QFrontendStepMetaData().withName("adjust").withLabel("Adjust")
            .withComponent(new QFrontendComponentMetaData().withType(QComponentType.EDIT_FORM))
            .withFormField(new QFieldMetaData("amount", QFieldType.INTEGER).withLabel("Amount")))
         .withStep(step("apply", Work.class)));

      qInstance.addProcess(process("readTotals", "Read Totals")
         .withStep(step("compute", Compute.class))
         .withStep(new QFrontendStepMetaData().withName("totals").withLabel("Totals")
            .withComponent(new QFrontendComponentMetaData().withType(QComponentType.VIEW_FORM))
            .withViewField(new QFieldMetaData("total", QFieldType.STRING).withLabel("Total")))
         .withStep(step("apply", Work.class)));

      qInstance.addProcess(process("listChanges", "List Changes")
         .withStep(step("load", Load.class))
         .withStep(new QFrontendStepMetaData().withName("changes").withLabel("Changes")
            .withComponent(new QFrontendComponentMetaData().withType(QComponentType.RECORD_LIST))
            .withRecordListField(new QFieldMetaData("title", QFieldType.STRING).withLabel("Title"))
            .withRecordListField(new QFieldMetaData("status", QFieldType.STRING).withLabel("Status"))
            .withRecordListField(new QFieldMetaData("apiSecret", QFieldType.STRING).withLabel("API Secret")))
         .withStep(step("apply", Work.class)));

      qInstance.addProcess(process("passThrough", "Pass Through")
         .withStep(step("prepare", Work.class))
         .withStep(new QFrontendStepMetaData().withName("blank").withLabel("Blank").withComponent(new QFrontendComponentMetaData().withType(QComponentType.EDIT_FORM)))
         .withStep(step("apply", Work.class)));

      qInstance.addProcess(process("noticeFirst", "Notice First")
         .withStep(new QFrontendStepMetaData().withName("notice").withLabel("Notice")
            .withComponent(new QFrontendComponentMetaData().withType(QComponentType.HELP_TEXT).withValue("text", NOTICE_TEXT))
            .withComponent(new QFrontendComponentMetaData().withType(QComponentType.EDIT_FORM))
            .withFormField(new QFieldMetaData("copies", QFieldType.INTEGER).withLabel("Copies").withDefaultValue(2)))
         .withStep(step("send", Work.class)));

      ///////////////////////////////////////////////////////////////////////
      // an editable field whose name the table's bulk edit keeps for its  //
      // own working                                                       //
      ///////////////////////////////////////////////////////////////////////
      qInstance.getTable("media").withField(new QFieldMetaData("sourceTable", QFieldType.STRING).withLabel("Source Table"));

      ///////////////////////////////////////////////////////////////////////
      // every process but serviceCall is offered by a screen: it is in    //
      // the app (or it is a table's action)                               //
      ///////////////////////////////////////////////////////////////////////
      for(String name : List.of("sendDigest", "archivePosts", "askLater", "slowSync", "closeMonth", "importFile", "secretOps", "adminOnly", "hiddenTask",
         "confirmClose", "adjustTotals", "readTotals", "listChanges", "passThrough", "noticeFirst"))
      {
         qInstance.getApp("content").withChild(qInstance.getProcess(name));
      }
   }



   /*******************************************************************************
    ** Give a person the permission for every process of the fixture but
    ** adminOnly.
    *******************************************************************************/
   public static void grant(String userId)
   {
      for(String name : GRANTED)
      {
         AssistantTestFixture.grant(userId, name + ".hasAccess");
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static QProcessMetaData process(String name, String label)
   {
      return (new QProcessMetaData().withName(name).withLabel(label).withPermissionRules(new QPermissionRules().withLevel(PermissionLevel.HAS_ACCESS_PERMISSION)));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static QBackendStepMetaData step(String name, Class<? extends BackendStep> code)
   {
      return (new QBackendStepMetaData().withName(name).withCode(new QCodeReference(code)));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static QFrontendStepMetaData result()
   {
      return (new QFrontendStepMetaData().withName("result").withLabel("Result").withComponent(new QFrontendComponentMetaData().withType(QComponentType.PROCESS_SUMMARY_RESULTS)));
   }



   /*******************************************************************************
    ** Note that a step ran, as whom and with what.
    *******************************************************************************/
   private static int ran(RunBackendStepInput input)
   {
      int records;
      try
      {
         records = input.getRecords() == null ? 0 : input.getRecords().size();
      }
      catch(RuntimeException e)
      {
         records = -1;
      }
      Map<String, Object> ran = new LinkedHashMap<>();
      ran.put("process", input.getProcessName());
      ran.put("step", input.getStepName());
      ran.put("user", QContext.getQSession().getUser().getIdReference());
      ran.put("values", new LinkedHashMap<>(input.getValues()));
      ran.put("records", records);
      RAN.add(ran);
      return (records);
   }



   /*******************************************************************************
    ** A step that works and says so.
    *******************************************************************************/
   public static class Work implements BackendStep
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         int records = ran(input);
         output.addValue("processResults", new ArrayList<>(List.of(new ProcessSummaryLine(Status.OK, records, records + " records were handled by " + input.getStepName() + "."))));
      }
   }



   /*******************************************************************************
    ** The preview before a review.
    *******************************************************************************/
   public static class Preview implements BackendStep
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         ran(input);
         output.addValue("recordCount", 3);
         output.addValue("previewMessage", "This is a preview of the posts that will be archived.");
         output.addValue("supportsFullValidation", false);
      }
   }



   /*******************************************************************************
    ** A step that computes values a later screen shows.
    *******************************************************************************/
   public static class Compute implements BackendStep
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         ran(input);
         output.addValue("amount", 42);
         output.addValue("total", "1,234.00");
      }
   }



   /*******************************************************************************
    ** A step that loads the records a later screen lists.
    *******************************************************************************/
   public static class Load implements BackendStep
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         ran(input);
         List<QRecord> records = new ArrayList<>();
         for(int i = 1; i <= 12; i++)
         {
            records.add(new QRecord().withTableName("blog_post").withValue("id", i).withValue("title", "Post " + i).withValue("status", "DRAFT").withValue("apiSecret", SECRET));
         }
         output.setRecords(records);
      }
   }



   /*******************************************************************************
    ** A step that takes a while.
    *******************************************************************************/
   public static class Slow implements BackendStep
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         try
         {
            Thread.sleep(SLOW_MILLIS);
         }
         catch(InterruptedException e)
         {
            Thread.currentThread().interrupt();
         }
         ran(input);
         output.addValue("processResults", new ArrayList<>(List.of(new ProcessSummaryLine(Status.OK, 1, "The sync is done."))));
      }
   }



   /*******************************************************************************
    ** A step that fails, with a message for the user.
    *******************************************************************************/
   public static class Fail implements BackendStep
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         ran(input);
         throw (new QUserFacingException("The month is already closed."));
      }
   }
}
