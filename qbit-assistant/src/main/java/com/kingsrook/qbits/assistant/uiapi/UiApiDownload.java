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

package com.kingsrook.qbits.assistant.uiapi;


/*******************************************************************************
 ** What a UI API operation answered with when its answer is a file and not
 ** JSON: the status, and (for a success) at most as many bytes of the file as
 ** were asked for.
 **
 ** @param status        the HTTP status, as the person's browser would get it
 ** @param contentType   the Content-Type the application sent; may be null
 ** @param bytes         the first bytes of the body: at most the limit asked
 **                      for; empty when the status is not a success
 ** @param truncated     whether the body had more bytes than were read
 ** @param contentLength the Content-Length the application sent; null when it
 **                      sent none
 ** @param location      for a redirect, where the application redirects to
 ** @param errorMessage  for a refusal, the application's own message, if any
 *******************************************************************************/
public record UiApiDownload(int status, String contentType, byte[] bytes, boolean truncated, Long contentLength, String location, String errorMessage)
{
   /*******************************************************************************
    ** Whether the status is 2xx.
    *******************************************************************************/
   public boolean isSuccess()
   {
      return (status >= 200 && status < 300);
   }
}
