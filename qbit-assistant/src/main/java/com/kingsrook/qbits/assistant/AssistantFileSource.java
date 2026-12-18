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

package com.kingsrook.qbits.assistant;


/*******************************************************************************
 ** A host's decision that the assistant may read the files of one table, and
 ** what the host says about them.
 **
 ** Reading the content of files is off until a host turns it on: for one
 ** table, by declaring a file source for it, or for every table
 ** (AssistantQBitConfig.withFileReading). Which field of the table is the
 ** file is found from the metadata (a field of type BLOB; a field with a
 ** file-download adornment, whose value is the address the person's screen
 ** downloads the file from). A file source says what the metadata does not:
 ** - what a row is attached to. Rows of an attachment table belong to
 **   records of other tables, and a person who may read the row is not
 **   thereby someone who may read that record. So the host says which fields
 **   of the row name that record ({@link #withAttachedTo}, or
 **   {@link #withAttachedToRecordOf} when it is always the same table): the
 **   file is then read only when the assistant may read that table and the
 **   person may read that record, and the link shown with the file opens it.
 **   A table whose rows name another record and that has no such declaration
 **   is not read at all; a host whose rows stand for themselves says so
 **   ({@link #withStandsAlone});
 ** - which fields hold the file's name, media type and size, when the
 **   adornment does not name them;
 ** - a field to read the file from that the metadata does not mark as one.
 **
 ** It widens nothing else: a file is read as the signed-in person, through
 ** the application's own operations, and only where the assistant may read
 ** the table and see the values of the field.
 *******************************************************************************/
public class AssistantFileSource
{
   private final String tableName;

   private String fieldName;
   private String fileNameField;
   private String mediaTypeField;
   private String sizeField;
   private String attachedToTableField;
   private String attachedToIdField;
   private String attachedToTable;
   private boolean standsAlone;



   /*******************************************************************************
    ** @param tableName the table whose rows carry a file
    *******************************************************************************/
   public AssistantFileSource(String tableName)
   {
      this.tableName = tableName;
   }



   /*******************************************************************************
    ** Getter for tableName
    *******************************************************************************/
   public String getTableName()
   {
      return (this.tableName);
   }



   /*******************************************************************************
    ** Getter for fieldName: the field the file is read from (a BLOB, or a field
    ** whose value is the file's download address); null to find it from the
    ** table's metadata.
    *******************************************************************************/
   public String getFieldName()
   {
      return (this.fieldName);
   }



   /*******************************************************************************
    ** Fluent setter for fieldName
    *******************************************************************************/
   public AssistantFileSource withFieldName(String fieldName)
   {
      this.fieldName = fieldName;
      return (this);
   }



   /*******************************************************************************
    ** Getter for fileNameField
    *******************************************************************************/
   public String getFileNameField()
   {
      return (this.fileNameField);
   }



   /*******************************************************************************
    ** Fluent setter for fileNameField: the field that holds the file's name.
    *******************************************************************************/
   public AssistantFileSource withFileNameField(String fileNameField)
   {
      this.fileNameField = fileNameField;
      return (this);
   }



   /*******************************************************************************
    ** Getter for mediaTypeField
    *******************************************************************************/
   public String getMediaTypeField()
   {
      return (this.mediaTypeField);
   }



   /*******************************************************************************
    ** Fluent setter for mediaTypeField: the field that holds the file's media
    ** type (for example text/plain). The content is sniffed whatever it says.
    *******************************************************************************/
   public AssistantFileSource withMediaTypeField(String mediaTypeField)
   {
      this.mediaTypeField = mediaTypeField;
      return (this);
   }



   /*******************************************************************************
    ** Getter for sizeField
    *******************************************************************************/
   public String getSizeField()
   {
      return (this.sizeField);
   }



   /*******************************************************************************
    ** Fluent setter for sizeField: the field that holds the file's size in bytes.
    *******************************************************************************/
   public AssistantFileSource withSizeField(String sizeField)
   {
      this.sizeField = sizeField;
      return (this);
   }



   /*******************************************************************************
    ** Getter for attachedToTableField
    *******************************************************************************/
   public String getAttachedToTableField()
   {
      return (this.attachedToTableField);
   }



   /*******************************************************************************
    ** Getter for attachedToIdField
    *******************************************************************************/
   public String getAttachedToIdField()
   {
      return (this.attachedToIdField);
   }



   /*******************************************************************************
    ** The fields of the file's row that say which record the file is attached
    ** to: that record's table name and its primary key. The file is read only
    ** when the assistant may read that table and the signed-in person may read
    ** that record, and the link shown with the file opens that record.
    *******************************************************************************/
   public AssistantFileSource withAttachedTo(String tableField, String idField)
   {
      this.attachedToTableField = tableField;
      this.attachedToIdField = idField;
      this.attachedToTable = null;
      return (this);
   }



   /*******************************************************************************
    ** The same, for rows that are always attached to a record of one table:
    ** that table's name, and the field of the row that holds the record's
    ** primary key.
    *******************************************************************************/
   public AssistantFileSource withAttachedToRecordOf(String tableName, String idField)
   {
      this.attachedToTable = tableName;
      this.attachedToTableField = null;
      this.attachedToIdField = idField;
      return (this);
   }



   /*******************************************************************************
    ** Getter for attachedToTable: the one table every row is attached to a
    ** record of; null when a field of the row names the table.
    *******************************************************************************/
   public String getAttachedToTable()
   {
      return (this.attachedToTable);
   }



   /*******************************************************************************
    ** Whether the host declared what a row is attached to.
    *******************************************************************************/
   public boolean isAttached()
   {
      return (attachedToIdField != null && (attachedToTable != null || attachedToTableField != null));
   }



   /*******************************************************************************
    ** The host's statement that a row of this table is not attached to a record
    ** of another table, although it has fields that look as if it were: who may
    ** read the row may read its file.
    *******************************************************************************/
   public AssistantFileSource withStandsAlone()
   {
      this.standsAlone = true;
      return (this);
   }



   /*******************************************************************************
    ** Getter for standsAlone
    *******************************************************************************/
   public boolean getStandsAlone()
   {
      return (this.standsAlone);
   }
}
