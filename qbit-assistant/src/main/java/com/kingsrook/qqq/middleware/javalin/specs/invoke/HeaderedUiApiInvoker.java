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

package com.kingsrook.qqq.middleware.javalin.specs.invoke;


import java.net.http.HttpRequest;
import java.util.function.Supplier;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.middleware.javalin.specs.AbstractMiddlewareVersion;


/*******************************************************************************
 ** Preserve scheduled-task attribution in the client channel. Core handles
 ** request headers, credentials and operation validation.
 *******************************************************************************/
public class HeaderedUiApiInvoker extends UiApiInvoker
{
   /*******************************************************************************
    ** @param baseUrlSupplier the server's own root URL
    ** @param middlewareVersion the version whose operations can be invoked
    *******************************************************************************/
   public HeaderedUiApiInvoker(Supplier<String> baseUrlSupplier, AbstractMiddlewareVersion middlewareVersion)
   {
      super(baseUrlSupplier, middlewareVersion);
   }



   /*******************************************************************************
    ** Keep the channel chosen by Core while preserving nested scheduled/taskId details.
    *******************************************************************************/
   @Override
   HttpRequest buildHttpRequest(UiApiOperation operation, UiApiRequest request) throws QException
   {
      HttpRequest built = super.buildHttpRequest(operation, request);
      if(request.getClientDetail() == null || !request.getClientDetail().contains("/"))
      {
         return (built);
      }
      String channel = built.headers().firstValue(CLIENT_CHANNEL_HEADER).orElseThrow().split("/", 2)[0];
      String detail = request.getClientDetail().replaceAll("[^A-Za-z0-9._:/-]", "");
      return (HttpRequest.newBuilder(built, (name, value) -> true)
         .setHeader(CLIENT_CHANNEL_HEADER, channel + "/" + detail).build());
   }



   /*******************************************************************************
    ** Keep the original fluent return type and null handling for existing callers.
    *******************************************************************************/
   public static class HeaderedRequest extends UiApiRequest
   {
      @Override
      public HeaderedRequest withHeader(String name, String value)
      {
         if(name != null && value != null)
         {
            super.withHeader(name, value);
         }
         return (this);
      }
   }
}
