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
 ** What a host says about the files of one table, where the application's
 ** metadata does not say it already.
 **
 ** The assistant finds a table's files by itself: a field of type BLOB, and a
 ** field with a file-download adornment (whose value is the address the
 ** person's screen downloads the file from). The adornment names the field
 ** that holds the file's name. A host adds a file source for a table only to
 ** say more:
 ** - which fields hold the file's name, media type and size, when the
 **   adornment does not name them;
 ** - which record the file is attached to (the fields of the file's row that
 **   hold that record's table and primary key), so that the link shown with
 **   the file opens the record the person sees it on. A table that has no
 **   screen of its own gets no link otherwise;
 ** - a field to read the file from that the metadata does not mark as one.
 **
 ** It grants nothing: a file is read as the signed-in person, through the
 ** application's own operations, and only where the assistant may read the
 ** table and see the values of the field.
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
    ** to: that record's table name and its primary key. The link shown with the
    ** file then opens that record.
    *******************************************************************************/
   public AssistantFileSource withAttachedTo(String tableField, String idField)
   {
      this.attachedToTableField = tableField;
      this.attachedToIdField = idField;
      return (this);
   }
}
