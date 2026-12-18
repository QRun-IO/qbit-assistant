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


import java.net.URI;
import java.util.Locale;


/*******************************************************************************
 ** The origin of an address: its scheme, host and port, written one way
 ** ("https://files.example.com:443"), so that the origins a host allowed the
 ** assistant to fetch files from and the address of a file can be compared.
 *******************************************************************************/
public final class FileOrigins
{
   /*******************************************************************************
    ** Utility class.
    *******************************************************************************/
   private FileOrigins()
   {
   }



   /*******************************************************************************
    ** The origin of an address, or null when it has none the assistant would
    ** ever fetch from: it is not an address, it is not of the web (http or
    ** https), it has no host, or it carries a user name or password.
    *******************************************************************************/
   public static String of(String address)
   {
      URI uri = uri(address);
      if(uri == null || uri.getScheme() == null || uri.getHost() == null || uri.getUserInfo() != null)
      {
         return (null);
      }
      String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
      if(!"https".equals(scheme) && !"http".equals(scheme))
      {
         return (null);
      }
      int port = uri.getPort() >= 0 ? uri.getPort() : ("https".equals(scheme) ? 443 : 80);
      return (scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + port);
   }



   /*******************************************************************************
    ** Whether an address is an origin and nothing more: no path, no query, no
    ** fragment. What a host lists is origins, not addresses.
    *******************************************************************************/
   public static boolean isBare(String address)
   {
      URI uri = uri(address);
      return (uri != null && (uri.getRawPath() == null || uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath())) && uri.getRawQuery() == null && uri.getRawFragment() == null);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static URI uri(String address)
   {
      try
      {
         return (address == null ? null : URI.create(address.strip()));
      }
      catch(IllegalArgumentException e)
      {
         return (null);
      }
   }
}
