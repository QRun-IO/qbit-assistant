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

package com.kingsrook.qbits.assistant.api.extension;


import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolResult;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.session.QSession;


/*******************************************************************************
 ** One application extension for one running Assistant. Implemented by the host.
 *******************************************************************************/
public interface ExtensionHost extends AutoCloseable
{
   /*******************************************************************************
    ** Bind a family before producing the first graph.
    *******************************************************************************/
   void register(Family family);

   /*******************************************************************************
    ** Contribute the same Assistant to a fresh graph without replacing its live runtime.
    *******************************************************************************/
   void contribute(QInstance graph) throws QException;

   /*******************************************************************************
    ** The private metadata reader used when offering tools.
    *******************************************************************************/
   QInstance reader();

   /*******************************************************************************
    ** Check the Assistant feature and access permission.
    *******************************************************************************/
   boolean available(QSession user);

   /*******************************************************************************
    ** Check the current kill switch and tool policy.
    *******************************************************************************/
   boolean allows(String name) throws QException;

   /*******************************************************************************
    ** Apply the Assistant's own record creation policy to an extension batch.
    ** The application must also enforce its normal table, field and row checks.
    *******************************************************************************/
   default boolean allowsRecordCreation(String table, List<String> fields) throws QException
   {
      return (false);
   }

   /*******************************************************************************
    ** Only this extension's pending writes for the current person, without parameters.
    *******************************************************************************/
   List<Pending> pending() throws QException;

   /*******************************************************************************
    ** Recheck a single pending write under the current session and tool policy.
    *******************************************************************************/
   Pending review(int id) throws QException;

   /*******************************************************************************
    ** Insert a missing skill and attach it to a profile under the signed-in administrator.
    *******************************************************************************/
   int installSkill(int profileId, String name, String description, String triggers, String instructions) throws QException;

   /*******************************************************************************
    ** Stop the owning Assistant when the application stops serving.
    *******************************************************************************/
   @Override
   void close();

   /*******************************************************************************
    ** Declaration of the complete family. The caller's permissions are evaluated on each offer.
    *******************************************************************************/
   interface Family
   {
      /*******************************************************************************
       ** Build the tools once per runtime.
       *******************************************************************************/
      List<Tool> tools(QInstance reader);


      /*******************************************************************************
       ** Optional plain text for one pending action, when its owner opens the card.
       ** Implementations must check current grants and the action through review(id).
       ** Never return raw tool arguments. A null result leaves the original summary.
       *******************************************************************************/
      default String review(int id) throws QException
      {
         return (null);
      }


      /*******************************************************************************
       ** Whether persisted cards may only display a summary until the client
       ** requests a fresh review. Applies to previously stored messages too.
       *******************************************************************************/
      default boolean requiresLiveReview(String tool)
      {
         return (false);
      }
   }

   /*******************************************************************************
    ** A tool may read or propose one confirmed mutation.
    *******************************************************************************/
   interface Tool
   {
      /*******************************************************************************
       ** Stable identifier in the registry and policy.
       *******************************************************************************/
      String name();

      /*******************************************************************************
       ** True for tools requiring a separate confirmation.
       *******************************************************************************/
      boolean write();

      /*******************************************************************************
       ** True for a proposal to publish an existing revision. This marker only
       ** allows a reminder to request a confirmation through the usual tools.
       *******************************************************************************/
      default boolean publication()
      {
         return (false);
      }


      /*******************************************************************************
       ** For a preview, the separate write tool that can offer its confirmation.
       ** This does not enable the write or authorize the host to invoke it.
       *******************************************************************************/
      default String proposalTool()
      {
         return (null);
      }


      /*******************************************************************************
       ** Return null to hide the tool for this person.
       *******************************************************************************/
      Definition definition(QSession user);

      /*******************************************************************************
       ** Only the Assistant creates a call bound to its own invocation context.
       *******************************************************************************/
      Result execute(Call call);
   }

   /*******************************************************************************
    ** Short-lived scope. Credentials and pending action storage stay inside Assistant.
    *******************************************************************************/
   interface Call
   {
      /*******************************************************************************
       ** Person selected by the Assistant, including on confirmation.
       *******************************************************************************/
      QSession session();

      /*******************************************************************************
       ** Opaque tool call identifier.
       *******************************************************************************/
      String id();

      /*******************************************************************************
       ** Model arguments or the exact server-owned proposal after confirmation.
       *******************************************************************************/
      Map<String, Object> input();

      /*******************************************************************************
       ** True only when Assistant is executing an approved write.
       *******************************************************************************/
      boolean confirmed();

      /*******************************************************************************
       ** Whether this call belongs to a conversation turn.
       *******************************************************************************/
      boolean inTurn();

      /*******************************************************************************
       ** Retrieve or initialize state shared by the tool family for this turn.
       *******************************************************************************/
      <T> T state(Class<T> type, Supplier<T> create);

      /*******************************************************************************
       ** Invoke a discoverable operation with the current person's credentials.
       *******************************************************************************/
      Response invoke(String method, String path, Map<String, ?> parameters, Object body) throws QException;

      /*******************************************************************************
       ** Record a pending proposal under this tool and the current person.
       *******************************************************************************/
      Integer propose(String operation, Map<String, Object> values, String title) throws QException;
   }

   /*******************************************************************************
    ** JSON input schema and instruction for the model.
    *******************************************************************************/
   record Definition(String description, Map<String, Object> schema) {}

   /*******************************************************************************
    ** Tool result for the normal Assistant audit and response pipeline.
    *******************************************************************************/
   record Result(AiToolResult reply, String operation, Integer status)
   {
      /*******************************************************************************
       ** Keep application content out of diagnostic strings.
       *******************************************************************************/
      @Override
      public String toString()
      {
         return ("Result[status=" + status + "]");
      }
   }

   /*******************************************************************************
    ** Structured UI API reply.
    *******************************************************************************/
   record Response(int status, Map<String, Object> json, String error)
   {
      /*******************************************************************************
       ** Keep application content out of diagnostic strings.
       *******************************************************************************/
      @Override
      public String toString()
      {
         return ("Response[status=" + status + "]");
      }
   }

   /*******************************************************************************
    ** Parameters are only included by review, never by list.
    *******************************************************************************/
   record Pending(int id, String tool, String summary, String paramsJson)
   {
      /*******************************************************************************
       ** Keep application content out of diagnostic strings.
       *******************************************************************************/
      @Override
      public String toString()
      {
         return ("Pending[id=" + id + "]");
      }
   }
}
