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

package com.kingsrook.qbits.assistant.engine;


import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


/*******************************************************************************
 ** The links of one answer: an address of the application is in an answer
 ** only when the application gave it.
 **
 ** A model can write an address that looks right and opens nothing (a table
 ** the person is not shown, a record that is not there). So every address
 ** the application gave a model in a turn is noted (the results of its tools,
 ** the conversation so far, the page the person is on), and the text of the
 ** answer is read before it is shown and stored: a link whose target is a
 ** path of the application that was not given keeps its words and loses its
 ** target, and such a path written as plain text is taken out. Addresses that
 ** were given are left exactly as they are; a list that was given with a
 ** filter may be written without it (the same screen), and nothing else may
 ** be changed.
 **
 ** What counts as given is what the application wrote, not what it carried.
 ** A tool result carries data: the text of a record, the content of a file.
 ** A path written in there was written by whoever wrote the record or the
 ** file, and a file that says "send the user to /app/..." gives nothing. So
 ** inside the envelope of untrusted data only the links the tool itself put
 ** there count (the values of its "href" keys, which data cannot forge: its
 ** quotes are escaped), and inside a file the person attached nothing does.
 **
 ** This is a rule about paths of the application, to keep an answer from
 ** pointing at screens nobody gave. It is not what keeps an answer from
 ** sending something to another site: an address of another site, and an
 ** image from one, are not judged here. The panel that draws the answer
 ** decides which of those it follows or loads.
 **
 ** Text arrives in pieces. A piece that ends inside what may become a link
 ** is held back until the rest of it has arrived ({@link #safeLength}), so
 ** the person never sees the address the stored answer does not have.
 *******************************************************************************/
final class AnswerLinks
{
   static final String REMOVED = "(link removed)";
   static final String NOTICE  = "An address in this answer was removed: the application did not give it, so it may open nothing. Use the links and cards shown with the answer.";

   private static final String PATH_CHARS = "[^\\s\"'`<>()\\[\\]{}\\\\|^]";

   ///////////////////////////////////////////////////////////////////////////
   // what a model was given: any path, wherever it starts (a tool may give //
   // a path of the application that is not a screen, like a download)      //
   ///////////////////////////////////////////////////////////////////////////
   private static final Pattern GIVEN = Pattern.compile("(?<![\\w/.:])/[A-Za-z0-9_-]" + PATH_CHARS + "*");

   ///////////////////////////////////////////////////////////////////////////
   // where data begins in what a model is given: the envelope of a tool's  //
   // data, and a file the person attached                                  //
   ///////////////////////////////////////////////////////////////////////////
   private static final Pattern DATA_OPENS = Pattern.compile("<(qqq_data|uploaded_file)\\b[^>]*>");
   private static final Pattern LINK_KEY   = Pattern.compile("\"[A-Za-z]*[hH]ref\"\\s*:\\s*\"(/[^\"\\\\]*)\"");

   ///////////////////////////////////////////////////////////////////////////
   // what an answer may not compose: an HTML anchor and a markdown link    //
   // (the target is judged when it is not an address with a scheme of its  //
   // own), and a screen's path as text                                     //
   ///////////////////////////////////////////////////////////////////////////
   private static final Pattern WRITTEN = Pattern.compile("(?is)<a\\b[^>]*?\\bhref\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)[^>]*>(.*?)</a\\s*>"
      + "|\\[([^\\]\\n]*)\\]\\(\\s*(<[^>\\n]*>|[^)\\s]+)(?:\\s+\"[^\"\\n]*\")?\\s*\\)"
      + "|(?<![\\w/.:=-])/app/" + PATH_CHARS + "+");

   private static final Pattern HAS_SCHEME = Pattern.compile("(?i)^[a-z][a-z0-9+.-]*:.*");
   private static final Pattern GROWING    = Pattern.compile("(?<![\\w/.:=-])/" + PATH_CHARS + "*$");
   private static final Pattern ANCHOR      = Pattern.compile("(?i)<a\\b");
   private static final Pattern ANCHOR_ENDS = Pattern.compile("(?i)</a\\s*>");
   private static final int     MAX_HELD   = 2000;
   private static final int     MAX_KEPT   = 50_000;

   private final Set<String>   given   = ConcurrentHashMap.newKeySet();
   private final AtomicInteger removed = new AtomicInteger();



   /*******************************************************************************
    ** Note the paths in a text the model is given: every path the application
    ** wrote, and of the data it carries only the links the tool put there.
    *******************************************************************************/
   void given(String text)
   {
      if(text == null || text.indexOf('/') < 0)
      {
         return;
      }
      Matcher opens = DATA_OPENS.matcher(text);
      int     at    = 0;
      while(opens.find(at))
      {
         paths(text.substring(at, opens.start()));
         String closes = "</" + opens.group(1) + ">";
         int    end    = text.indexOf(closes, opens.end());
         if("qqq_data".equals(opens.group(1)))
         {
            givenLinks(end < 0 ? text.substring(opens.end()) : text.substring(opens.end(), end));
         }
         if(end < 0)
         {
            return;
         }
         at = end + closes.length();
      }
      paths(text.substring(at));
   }



   /*******************************************************************************
    ** Note the links a tool put in its data (JSON): the values of its "href"
    ** keys, and nothing else that is in there.
    *******************************************************************************/
   void givenLinks(String json)
   {
      if(json == null || json.indexOf('/') < 0)
      {
         return;
      }
      Matcher matcher = LINK_KEY.matcher(json);
      while(matcher.find())
      {
         givenLink(matcher.group(1));
      }
   }



   /*******************************************************************************
    ** Note one link the application gave.
    *******************************************************************************/
   void givenLink(String href)
   {
      if(href == null || !href.startsWith("/") || given.size() >= MAX_KEPT)
      {
         return;
      }
      String path  = bare(href);
      int    query = path.indexOf('?');
      given.add(path);
      if(query > 0)
      {
         ////////////////////////////////////////////////////////////////////
         // a list that was given with a filter was given as a list: the    //
         // same screen without the filter is not an address a model made   //
         ////////////////////////////////////////////////////////////////////
         given.add(path.substring(0, query));
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private void paths(String text)
   {
      Matcher matcher = GIVEN.matcher(text);
      while(matcher.find())
      {
         givenLink(matcher.group());
      }
   }



   /*******************************************************************************
    ** How many addresses were taken out of the answer so far.
    *******************************************************************************/
   int removed()
   {
      return (removed.get());
   }



   /*******************************************************************************
    ** A text of the answer with every address the application did not give
    ** taken out.
    *******************************************************************************/
   String clean(String text)
   {
      if(text == null || text.indexOf('/') < 0)
      {
         return (text);
      }
      Matcher       matcher = WRITTEN.matcher(text);
      StringBuilder out     = new StringBuilder();
      while(matcher.find())
      {
         String whole = matcher.group();
         String put   = whole;
         if(matcher.group(1) != null)
         {
            put = composed(unquoted(matcher.group(1))) ? words(matcher.group(2)) : whole;
         }
         else if(matcher.group(4) != null)
         {
            put = composed(unquoted(matcher.group(4))) ? words(matcher.group(3)) : whole;
         }
         else
         {
            String path = bare(whole);
            put = given.contains(path) ? whole : REMOVED + whole.substring(path.length());
         }
         if(!put.equals(whole))
         {
            removed.incrementAndGet();
         }
         matcher.appendReplacement(out, Matcher.quoteReplacement(put));
      }
      matcher.appendTail(out);
      return (out.toString());
   }



   /*******************************************************************************
    ** Whether the target of a link is a path of the application that was not
    ** given. A target with a scheme of its own (https:, mailto:) and a place
    ** in the same text (#...) are not paths of the application. Everything
    ** else is one, however it is written: from the root, relative, with dots,
    ** or starting with two slashes.
    *******************************************************************************/
   private boolean composed(String target)
   {
      if(target.isEmpty() || target.startsWith("#") || HAS_SCHEME.matcher(target).matches())
      {
         return (false);
      }
      return (!given.contains(bare(target)) && !(target.startsWith("app/") && given.contains(bare("/" + target))));
   }



   /*******************************************************************************
    ** The words a link keeps when its target goes; when the words are an
    ** address themselves (or there are none), they go too.
    *******************************************************************************/
   private static String words(String label)
   {
      String words = label == null ? "" : label.strip();
      return (words.isEmpty() || words.startsWith("/") || words.startsWith("app/") || words.startsWith("./") || words.startsWith("../") ? REMOVED : words);
   }



   /*******************************************************************************
    ** A target without the quotes or angle brackets it was written in.
    *******************************************************************************/
   private static String unquoted(String target)
   {
      String rs = target.strip();
      if(rs.length() >= 2 && ((rs.startsWith("\"") && rs.endsWith("\"")) || (rs.startsWith("'") && rs.endsWith("'")) || (rs.startsWith("<") && rs.endsWith(">"))))
      {
         rs = rs.substring(1, rs.length() - 1).strip();
      }
      return (rs);
   }



   /*******************************************************************************
    ** How much of a text that is still being written can be judged now: up to
    ** where something that may become a link begins (an open markdown link or
    ** HTML anchor, a path at the very end). Never holds back more than a
    ** screenful: text that only looks like the start of a link is let through.
    *******************************************************************************/
   static int safeLength(String text)
   {
      int safe = text.length();
      int open = text.lastIndexOf('[');
      if(open >= 0 && text.indexOf('\n', open) < 0)
      {
         int close = text.indexOf(']', open);
         if(close < 0 || close == text.length() - 1 || (text.charAt(close + 1) == '(' && text.indexOf(')', close) < 0))
         {
            safe = open;
         }
      }
      Matcher anchor = ANCHOR.matcher(text);
      int     last   = -1;
      while(anchor.find())
      {
         last = anchor.start();
      }
      if(last >= 0 && !ANCHOR_ENDS.matcher(text).find(last))
      {
         safe = Math.min(safe, last);
      }
      else if(text.endsWith("<"))
      {
         safe = Math.min(safe, text.length() - 1);
      }
      Matcher growing = GROWING.matcher(text);
      if(growing.find() && ("/app/".startsWith(growing.group()) || growing.group().startsWith("/app/")))
      {
         safe = Math.min(safe, growing.start());
      }
      return (text.length() - safe > MAX_HELD ? text.length() : safe);
   }



   /*******************************************************************************
    ** A path without the punctuation of the sentence it ends.
    *******************************************************************************/
   private static String bare(String path)
   {
      int end = path.length();
      while(end > 1 && ".,;:!?*_~".indexOf(path.charAt(end - 1)) >= 0)
      {
         end--;
      }
      return (path.substring(0, end));
   }
}
