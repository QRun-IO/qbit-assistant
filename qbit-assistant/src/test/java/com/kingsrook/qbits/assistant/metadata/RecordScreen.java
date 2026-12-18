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

package com.kingsrook.qbits.assistant.metadata;


import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import com.kingsrook.qbits.assistant.uiapi.UiApiResult;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** What a record screen of the application sends when a person reads and
 ** saves a record, over the real UI API routes of the test server:
 **
 ** - a read is `GET /qqq/v1/table/{tableName}/{primaryKey}`;
 ** - a save is `PATCH /qqq/v1/table/{tableName}/{primaryKey}` with a
 **   multipart body of ONLY the fields that were changed (an empty field
 **   clears a value) and the version that was read as `expectedVersion`;
 ** - a new record is `POST /qqq/v1/table/{tableName}` with a multipart body.
 **
 ** So the record's key reaches the application as text (it is part of the
 ** path), and so does every value (a multipart field is text).
 *******************************************************************************/
public final class RecordScreen
{
   private final String base;
   private final String userId;



   /*******************************************************************************
    ** The screen of one signed-in person, against a served application.
    *******************************************************************************/
   public RecordScreen(String base, String userId)
   {
      this.base = base;
      this.userId = userId;
   }



   /*******************************************************************************
    ** The values of a record as the screen reads them.
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   public Map<String, Object> read(String tableName, Object id) throws Exception
   {
      UiApiResult result = send("GET", "/table/" + tableName + "/" + id, null, null);
      assertThat(result.status()).as(result.body()).isEqualTo(200);
      return (new LinkedHashMap<>((Map<String, Object>) ((Map<String, Object>) result.json().get("record")).get("values")));
   }



   /*******************************************************************************
    ** The version the screen sends back with a save: the modify date as read.
    *******************************************************************************/
   public static String version(Map<String, Object> values)
   {
      return (String.valueOf(values.get("modifyDate")));
   }



   /*******************************************************************************
    ** Read the record, then save only these fields from the version read.
    *******************************************************************************/
   public UiApiResult change(String tableName, Object id, Map<String, String> changed) throws Exception
   {
      return (save(tableName, id, changed, version(read(tableName, id))));
   }



   /*******************************************************************************
    ** Save only these fields, from this version.
    *******************************************************************************/
   public UiApiResult save(String tableName, Object id, Map<String, String> changed, String expectedVersion) throws Exception
   {
      String query = expectedVersion == null ? "" : "?expectedVersion=" + URLEncoder.encode(expectedVersion, StandardCharsets.UTF_8);
      return (multipart("PATCH", "/table/" + tableName + "/" + id + query, changed));
   }



   /*******************************************************************************
    ** Create a record from these fields.
    *******************************************************************************/
   public UiApiResult create(String tableName, Map<String, String> values) throws Exception
   {
      return (multipart("POST", "/table/" + tableName, values));
   }



   /*******************************************************************************
    ** Save with a JSON body, as a client other than the record screen may
    ** ("{}" is an update that changes nothing).
    *******************************************************************************/
   public UiApiResult saveJson(String tableName, Object id, String json) throws Exception
   {
      return (send("PATCH", "/table/" + tableName + "/" + id, "application/json", json));
   }



   /*******************************************************************************
    ** Create a record from a JSON body.
    *******************************************************************************/
   public UiApiResult createJson(String tableName, String json) throws Exception
   {
      return (send("POST", "/table/" + tableName, "application/json", json));
   }



   /*******************************************************************************
    ** Delete a record.
    *******************************************************************************/
   public UiApiResult delete(String tableName, Object id) throws Exception
   {
      return (send("DELETE", "/table/" + tableName + "/" + id, null, null));
   }



   /*******************************************************************************
    ** What the application tells a screen about a table: the capabilities are
    ** what the screen offers buttons for.
    *******************************************************************************/
   public UiApiResult tableMetaData(String tableName) throws Exception
   {
      return (send("GET", "/metaData/table/" + tableName, null, null));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private UiApiResult multipart(String method, String path, Map<String, String> fields) throws Exception
   {
      String        boundary = "----record-screen-" + System.nanoTime();
      StringBuilder body     = new StringBuilder();
      for(Map.Entry<String, String> field : fields.entrySet())
      {
         body.append("--").append(boundary).append("\r\n")
            .append("Content-Disposition: form-data; name=\"").append(field.getKey()).append("\"\r\n\r\n")
            .append(field.getValue()).append("\r\n");
      }
      body.append("--").append(boundary).append("--\r\n");
      return (send(method, path, "multipart/form-data; boundary=" + boundary, body.toString()));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private UiApiResult send(String method, String path, String contentType, String body) throws Exception
   {
      HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + "/qqq/v1" + path)).header("Cookie", "sessionId=" + userId).header("X-QQQ-Client", "next-ui");
      if(contentType != null)
      {
         request.header("Content-Type", contentType);
      }
      request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
      HttpResponse<String> response = HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
      return (new UiApiResult(response.statusCode(), response.body()));
   }
}
