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

package com.kingsrook.qbits.assistant.model;


import java.time.Instant;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.data.QField;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.data.QRecordEntity;


/*******************************************************************************
 ** The one decision of a pending action: whoever inserts this row decides the
 ** action (confirms it or cancels it), and nobody else can. pendingActionId is
 ** unique, so of two requests that decide the same action at the same moment,
 ** on one server or on two, exactly one inserts its row and the other is told
 ** the action is already handled.
 *******************************************************************************/
public class AssistantPendingActionClaim extends QRecordEntity
{
   public static final String TABLE_NAME = "assistant_pending_action_claim";

   @QField(isEditable = false, isPrimaryKey = true)
   private Integer id;

   @QField(isEditable = false, isRequired = true)
   private Integer pendingActionId;

   @QField(isEditable = false, maxLength = 255)
   private String userId;

   @QField(isEditable = false, maxLength = 16)
   private String decision;

   @QField(isEditable = false)
   private Instant createDate;

   @QField(isEditable = false)
   private Instant modifyDate;



   /*******************************************************************************
    ** Default constructor.
    *******************************************************************************/
   public AssistantPendingActionClaim()
   {
   }



   /*******************************************************************************
    ** Constructor that populates from a QRecord.
    *******************************************************************************/
   public AssistantPendingActionClaim(QRecord record) throws QException
   {
      populateFromQRecord(record);
   }



   /*******************************************************************************
    ** Getter for id
    *******************************************************************************/
   public Integer getId()
   {
      return (this.id);
   }



   /*******************************************************************************
    ** Setter for id
    *******************************************************************************/
   public void setId(Integer id)
   {
      this.id = id;
   }



   /*******************************************************************************
    ** Fluent setter for id
    *******************************************************************************/
   public AssistantPendingActionClaim withId(Integer id)
   {
      this.id = id;
      return (this);
   }



   /*******************************************************************************
    ** Getter for pendingActionId
    *******************************************************************************/
   public Integer getPendingActionId()
   {
      return (this.pendingActionId);
   }



   /*******************************************************************************
    ** Setter for pendingActionId
    *******************************************************************************/
   public void setPendingActionId(Integer pendingActionId)
   {
      this.pendingActionId = pendingActionId;
   }



   /*******************************************************************************
    ** Fluent setter for pendingActionId
    *******************************************************************************/
   public AssistantPendingActionClaim withPendingActionId(Integer pendingActionId)
   {
      this.pendingActionId = pendingActionId;
      return (this);
   }



   /*******************************************************************************
    ** Getter for userId
    *******************************************************************************/
   public String getUserId()
   {
      return (this.userId);
   }



   /*******************************************************************************
    ** Setter for userId
    *******************************************************************************/
   public void setUserId(String userId)
   {
      this.userId = userId;
   }



   /*******************************************************************************
    ** Fluent setter for userId
    *******************************************************************************/
   public AssistantPendingActionClaim withUserId(String userId)
   {
      this.userId = userId;
      return (this);
   }



   /*******************************************************************************
    ** Getter for decision
    *******************************************************************************/
   public String getDecision()
   {
      return (this.decision);
   }



   /*******************************************************************************
    ** Setter for decision
    *******************************************************************************/
   public void setDecision(String decision)
   {
      this.decision = decision;
   }



   /*******************************************************************************
    ** Fluent setter for decision
    *******************************************************************************/
   public AssistantPendingActionClaim withDecision(String decision)
   {
      this.decision = decision;
      return (this);
   }



   /*******************************************************************************
    ** Getter for createDate
    *******************************************************************************/
   public Instant getCreateDate()
   {
      return (this.createDate);
   }



   /*******************************************************************************
    ** Setter for createDate
    *******************************************************************************/
   public void setCreateDate(Instant createDate)
   {
      this.createDate = createDate;
   }



   /*******************************************************************************
    ** Fluent setter for createDate
    *******************************************************************************/
   public AssistantPendingActionClaim withCreateDate(Instant createDate)
   {
      this.createDate = createDate;
      return (this);
   }



   /*******************************************************************************
    ** Getter for modifyDate
    *******************************************************************************/
   public Instant getModifyDate()
   {
      return (this.modifyDate);
   }



   /*******************************************************************************
    ** Setter for modifyDate
    *******************************************************************************/
   public void setModifyDate(Instant modifyDate)
   {
      this.modifyDate = modifyDate;
   }



   /*******************************************************************************
    ** Fluent setter for modifyDate
    *******************************************************************************/
   public AssistantPendingActionClaim withModifyDate(Instant modifyDate)
   {
      this.modifyDate = modifyDate;
      return (this);
   }

}
