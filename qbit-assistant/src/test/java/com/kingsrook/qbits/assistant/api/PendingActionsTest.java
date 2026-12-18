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

package com.kingsrook.qbits.assistant.api;


import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.model.AssistantPendingAction;
import com.kingsrook.qbits.assistant.model.AssistantPendingActionClaim;
import com.kingsrook.qbits.assistant.model.AssistantToolCall;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.processes.AssistantRetentionStep;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.tools.UiApiToolbox;
import com.kingsrook.qbits.assistant.tools.registry.ActionKinds;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.tables.GetAction;
import com.kingsrook.qqq.backend.core.actions.tables.UpdateAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.model.actions.tables.get.GetInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ADMIN;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.ANALYST;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** Pending actions as the person's card needs them: what the record held
 ** before and what it will hold after, the kind of change, a list of the
 ** person's own, and their removal after the retention time. And the rule the
 ** card stands for: what was approved is what is written, so a record that
 ** changed after the proposal is left as it is.
 *******************************************************************************/
class PendingActionsTest extends BaseAssistantTest
{
   /*******************************************************************************
    ** An update's card shows each field with its value before and after, the
    ** record and the table; the stored action keeps its kind, what the card
    ** showed and a version of the record (a digest, not its values).
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void anUpdateShowsEachFieldBeforeAndAfter() throws Exception
   {
      writable("blog_post");
      String          titleNow = String.valueOf(post(1).getValue("title"));
      ToolCallOutcome proposed = propose(ADMIN, UiApiToolbox.UPDATE_RECORD, input("table", "blog_post", "id", "1", "values", Map.of("title", "A better title")));
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat(proposed.extras().getHttpStatus()).as("nothing was written").isNull();

      Map<String, Object> card = (Map<String, Object>) proposed.result().getRender();
      assertThat(card).containsEntry("type", "pending_action").containsEntry("toolName", UiApiToolbox.UPDATE_RECORD).containsEntry("actionKind", ActionKinds.RECORD_UPDATE)
         .containsEntry("tableName", "blog_post").containsEntry("recordId", "1").containsKeys("tableLabel", "recordLabel", "href");
      assertThat((List<Map<String, Object>>) card.get("changes")).singleElement().satisfies(change ->
         assertThat(change).containsEntry("field", "title").containsEntry("before", titleNow).containsEntry("value", "A better title").containsKey("label"));

      AssistantPendingAction stored = action(ADMIN, proposed.extras().getPendingActionId());
      assertThat(stored.getActionKind()).isEqualTo(ActionKinds.RECORD_UPDATE);
      assertThat(stored.getBeforeJson()).contains(titleNow);
      assertThat(stored.getRecordVersion()).as("a digest").matches("[0-9a-f]{64}").doesNotContain(titleNow);

      Map<String, Object> read = api(ADMIN).getAction(stored.getId());
      assertThat(read).containsEntry("status", "PENDING").containsEntry("actionKind", ActionKinds.RECORD_UPDATE).containsKeys("tableLabel", "recordHref", "expiresAt", "createdAt");
      assertThat((List<Map<String, Object>>) read.get("changes")).singleElement().satisfies(change ->
         assertThat(change).containsEntry("field", "title").containsEntry("before", titleNow).containsEntry("value", "A better title"));
   }



   /*******************************************************************************
    ** A delete's card shows what the record holds, by the exposure rules of
    ** get_record: a hidden field and a secret are not on it, nor stored.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void aDeleteShowsWhatGoesAndNeverAHiddenValue() throws Exception
   {
      writable("blog_post");
      ToolCallOutcome proposed = propose(ADMIN, UiApiToolbox.DELETE_RECORD, input("table", "blog_post", "id", "1"));
      assertThat(proposed.result().getOutcome()).as(proposed.result().getModelContent()).isEqualTo(AiToolOutcome.OK);

      Map<String, Object> card = (Map<String, Object>) proposed.result().getRender();
      assertThat(card).containsEntry("actionKind", ActionKinds.RECORD_DELETE);
      assertThat((List<Map<String, Object>>) card.get("before")).as("the record's visible fields").extracting(line -> line.get("field")).contains("title").doesNotContain("internalNotes", "apiSecret");

      AssistantPendingAction stored = action(ADMIN, proposed.extras().getPendingActionId());
      assertThat(stored.getBeforeJson()).contains("title").doesNotContain(AssistantTestFixture.HIDDEN_SENTINEL, AssistantTestFixture.PASSWORD_SENTINEL);
      assertThat(String.valueOf(card)).doesNotContain(AssistantTestFixture.HIDDEN_SENTINEL, AssistantTestFixture.PASSWORD_SENTINEL);
      assertThat((List<Map<String, Object>>) api(ADMIN).getAction(stored.getId()).get("before")).extracting(line -> line.get("field")).contains("title");
   }



   /*******************************************************************************
    ** What was approved is what is written. A record that changed after the
    ** change was proposed is not written: the update is refused with the
    ** reason and the later change stays; the delete is refused and the record
    ** stays. A record that did not change is updated.
    *******************************************************************************/
   @Test
   void aRecordThatChangedAfterTheProposalIsLeftAsItIs() throws Exception
   {
      writable("blog_post");
      Integer update = propose(ADMIN, UiApiToolbox.UPDATE_RECORD, input("table", "blog_post", "id", "1", "values", Map.of("title", "The assistant's title"))).extras().getPendingActionId();
      Integer delete = propose(ADMIN, UiApiToolbox.DELETE_RECORD, input("table", "blog_post", "id", "2")).extras().getPendingActionId();
      Integer clean  = propose(ADMIN, UiApiToolbox.UPDATE_RECORD, input("table", "blog_post", "id", "3", "values", Map.of("title", "Unchanged in between"))).extras().getPendingActionId();

      ///////////////////////////////////////////////////////////////////////
      // somebody else changes records 1 and 2 in the application          //
      ///////////////////////////////////////////////////////////////////////
      changeInTheApplication(1, "title", "Somebody else's title");
      changeInTheApplication(2, "excerpt", "Somebody else's excerpt");

      Map<String, Object> updated = api(ADMIN).confirmAction(update);
      assertThat(updated).containsEntry("status", AssistantPendingAction.STATUS_FAILED).containsEntry("outcome", AiToolOutcome.INVALID_INPUT.name());
      assertThat(String.valueOf(updated.get("message"))).startsWith(UiApiToolbox.STALE_MESSAGE);
      assertThat(updated.get("resultSummary")).isEqualTo(UiApiToolbox.STALE_MESSAGE);
      assertThat(post(1).getValue("title")).as("the later change was not overwritten").isEqualTo("Somebody else's title");

      Map<String, Object> deleted = api(ADMIN).confirmAction(delete);
      assertThat(deleted).containsEntry("status", AssistantPendingAction.STATUS_FAILED);
      assertThat(post(2)).as("the record is still there").isNotNull();

      assertThat(toolCalls(ADMIN)).filteredOn(row -> UiApiToolbox.CHECK_STALE.equals(row.getPermissionCheck())).as("each refusal has its row").hasSize(2);

      Map<String, Object> written = api(ADMIN).confirmAction(clean);
      assertThat(written).containsEntry("status", AssistantPendingAction.STATUS_EXECUTED);
      assertThat(post(3).getValue("title")).isEqualTo("Unchanged in between");
   }



   /*******************************************************************************
    ** An update or a delete is proposed for the record as the person can read
    ** it: for a record they cannot read (or that does not exist) the answer is
    ** the UI API's own, and no card is made.
    *******************************************************************************/
   @Test
   void aRecordThePersonCannotReadGetsNoCard() throws Exception
   {
      writable("blog_post");
      ToolCallOutcome gone = propose(ADMIN, UiApiToolbox.UPDATE_RECORD, input("table", "blog_post", "id", "987654", "values", Map.of("title", "x")));
      assertThat(gone.result().getOutcome()).isEqualTo(AiToolOutcome.NOT_FOUND);
      assertThat(gone.extras().getPendingActionId()).isNull();

      ///////////////////////////////////////////////////////////////////////
      // the author may change posts, pages and media, and may not read   //
      // the daily stats: the UI API's own refusal, and no card            //
      ///////////////////////////////////////////////////////////////////////
      ToolCallOutcome denied = propose(AssistantTestFixture.AUTHOR, UiApiToolbox.DELETE_RECORD, input("table", "analytics_daily_stat", "id", "1"));
      assertThat(denied.result().getOutcome()).isIn(AiToolOutcome.DENIED, AiToolOutcome.NOT_FOUND);
      assertThat(denied.result().getPermissionCheck()).startsWith("uiApi:");
      assertThat(denied.extras().getPendingActionId()).isNull();

      ///////////////////////////////////////////////////////////////////////
      // the analyst may change nothing: no write tool is offered to them, //
      // and the call is refused before the record is asked for            //
      ///////////////////////////////////////////////////////////////////////
      ToolCallOutcome notOffered = propose(ANALYST, UiApiToolbox.DELETE_RECORD, input("table", "blog_post", "id", "1"));
      assertThat(notOffered.result().getOutcome()).isEqualTo(AiToolOutcome.INVALID_INPUT);
      assertThat(notOffered.result().getSummary()).isEqualTo("Unknown tool");
      assertThat(notOffered.extras()).isNull();
      assertThat(actions(ADMIN)).as("no pending action of anybody's").isEmpty();
   }



   /*******************************************************************************
    ** The list is the person's own: newest first, of one status when asked, of
    ** one conversation when asked; an action past its time is reported as
    ** expired, not as waiting. Nobody sees another person's.
    *******************************************************************************/
   @Test
   @SuppressWarnings("unchecked")
   void aPersonListsTheirOwnPendingActions() throws Exception
   {
      writable("blog_post");
      Integer conversation = ((Number) api(ADMIN).createConversation(Map.of("title", "With a proposal")).get("id")).intValue();
      Integer first  = propose(ADMIN, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "First"))).extras().getPendingActionId();
      Integer second = config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, ADMIN, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "Second"))), conversation, false)
         .extras().getPendingActionId();
      Integer lapsed = propose(ADMIN, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "Lapsed"))).extras().getPendingActionId();
      asUser(ADMIN, () -> store().updateFields(AssistantPendingAction.TABLE_NAME, new QRecord().withValue("id", lapsed).withValue("expiresAt", Instant.now().minusSeconds(5))));
      api(ADMIN).rejectAction(first);

      List<Map<String, Object>> waiting = (List<Map<String, Object>>) api(ADMIN).listActions("pending", null).get("actions");
      assertThat(waiting).extracting(action -> action.get("id")).as("only what still waits for the person").containsExactly(second);
      assertThat(waiting.get(0)).containsEntry("actionKind", ActionKinds.RECORD_CREATE).containsEntry("conversationId", conversation).containsKey("changes");

      List<Map<String, Object>> all = (List<Map<String, Object>>) api(ADMIN).listActions(null, null).get("actions");
      assertThat(all).extracting(action -> action.get("id")).as("newest first").containsExactly(lapsed, second, first);
      assertThat(all).extracting(action -> action.get("status")).containsExactly("EXPIRED", "PENDING", "REJECTED");
      assertThat((List<Map<String, Object>>) api(ADMIN).listActions(null, conversation).get("actions")).extracting(action -> action.get("id")).containsExactly(second);

      assertThat((List<Map<String, Object>>) api(EDITOR).listActions(null, null).get("actions")).as("another person sees none of them").isEmpty();
      assertThatThrownBy(() -> api(EDITOR).getAction(second)).isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.getStatus()).isEqualTo(404));
      assertThatThrownBy(() -> api(ADMIN).listActions("NO_SUCH_STATUS", null)).isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.getStatus()).isEqualTo(400));
      assertThatThrownBy(() -> api(ADMIN).rejectAction(first)).as("one decision only").isInstanceOfSatisfying(AssistantApiException.class, e -> assertThat(e.getStatus()).isEqualTo(409));
   }



   /*******************************************************************************
    ** approvalRetentionDays is real: decided and lapsed pending actions older
    ** than it are removed with their claims, with or without a conversation.
    ** Younger ones stay, and one whose end was never recorded stays.
    *******************************************************************************/
   @Test
   void oldPendingActionsAreRemovedWithOrWithoutAConversation() throws Exception
   {
      config.setApprovalRetentionDays(30);
      writable("blog_post");
      Integer conversation = ((Number) api(ADMIN).createConversation(Map.of("title", "Kept")).get("id")).intValue();
      Integer cancelled = propose(ADMIN, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "Cancelled"))).extras().getPendingActionId();
      Integer lapsed    = propose(ADMIN, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "Never decided"))).extras().getPendingActionId();
      Integer inAThread = config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, ADMIN, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "In a conversation"))), conversation, false)
         .extras().getPendingActionId();
      Integer stuck     = propose(ADMIN, UiApiToolbox.CREATE_RECORD, input("table", "blog_post", "values", Map.of("title", "Stuck"))).extras().getPendingActionId();
      api(ADMIN).rejectAction(cancelled);
      api(ADMIN).confirmAction(inAThread);
      asUser(ADMIN, () -> store().updateFields(AssistantPendingAction.TABLE_NAME, new QRecord().withValue("id", stuck).withValue("status", AssistantPendingAction.STATUS_RUNNING)));
      assertThat(claims()).hasSize(2);

      AssistantRetentionStep.Result young = asUser(ADMIN, () -> AssistantRetentionStep.purge(config, store(), Instant.now().plus(Duration.ofDays(29))));
      assertThat(young.pendingActionsDeleted()).as("nothing is old enough").isZero();
      assertThat(actions(ADMIN)).hasSize(4);

      AssistantRetentionStep.Result old = asUser(ADMIN, () -> AssistantRetentionStep.purge(config, store(), Instant.now().plus(Duration.ofDays(31))));
      assertThat(old.pendingActionsDeleted()).as("the cancelled one, the lapsed one and the one in a conversation").isEqualTo(3);
      assertThat(old.conversationsDeleted()).as("the conversation itself is younger than its own retention").isZero();
      assertThat(actions(ADMIN)).extracting(AssistantPendingAction::getId).as("an action left RUNNING is kept for the operator").containsExactly(stuck);
      assertThat(claims()).as("the claims went with their actions").isEmpty();
      assertThat(lapsed).isNotNull();
   }



   /*******************************************************************************
    ** One tool call of a person's, with its row and no conversation.
    *******************************************************************************/
   private ToolCallOutcome propose(String user, String toolName, Map<String, Object> input) throws Exception
   {
      return (config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, user, toolName, input), null, false));
   }



   /*******************************************************************************
    ** The assistant API of a fixture person, as a process would bind it.
    *******************************************************************************/
   private AssistantApi api(String user)
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(user, config));
      return (new AssistantApi(config.getRuntime(), QContext.getQSession()));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantStore store()
   {
      return (config.getRuntime().getStore());
   }



   /*******************************************************************************
    ** Something done with a person's session as the thread's context.
    *******************************************************************************/
   private <T> T asUser(String user, Work<T> work) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(user, config));
      return (work.run());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private void asUser(String user, Change change) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(user, config));
      change.run();
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private interface Work<T>
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      T run() throws Exception;
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private interface Change
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      void run() throws Exception;
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private void writable(String tableName) throws Exception
   {
      asUser(ADMIN, () ->
      {
         store().insert(new AssistantDataAccess().withObjectType(AssistantDataAccess.TYPE_TABLE).withObjectName(tableName).withMode(DataAccessMode.READ_WRITE.name()));
         config.getRuntime().getDataAccessService().invalidate();
      });
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AssistantPendingAction action(String user, Integer id) throws Exception
   {
      return (asUser(user, () -> store().getPendingAction(user, id)));
   }



   /*******************************************************************************
    ** Every pending action the person may see, oldest first.
    *******************************************************************************/
   private List<AssistantPendingAction> actions(String user) throws Exception
   {
      return (asUser(user, () -> store().query(AssistantPendingAction.TABLE_NAME, new QQueryFilter(), AssistantPendingAction.class)));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private List<AssistantPendingActionClaim> claims() throws Exception
   {
      return (asUser(ADMIN, () -> store().query(AssistantPendingActionClaim.TABLE_NAME, new QQueryFilter(), AssistantPendingActionClaim.class)));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private List<AssistantToolCall> toolCalls(String user) throws Exception
   {
      return (asUser(user, () -> store().query(AssistantToolCall.TABLE_NAME, new QQueryFilter(), AssistantToolCall.class)));
   }



   /*******************************************************************************
    ** A blog post as the application stores it now.
    *******************************************************************************/
   private QRecord post(Integer id) throws Exception
   {
      return (asUser(ADMIN, () -> new GetAction().execute(new GetInput("blog_post").withPrimaryKey(id)).getRecord()));
   }



   /*******************************************************************************
    ** A change somebody makes in the application, not through the assistant.
    *******************************************************************************/
   private void changeInTheApplication(Integer id, String field, String value) throws Exception
   {
      asUser(ADMIN, () ->
      {
         new UpdateAction().execute(new UpdateInput("blog_post").withRecord(new QRecord().withValue("id", id).withValue(field, value)));
      });
   }
}
