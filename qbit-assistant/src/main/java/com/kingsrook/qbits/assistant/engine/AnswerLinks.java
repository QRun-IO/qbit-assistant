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
 ** the person is not shown, a record that is not there). So every address a model was
 ** given in a turn is noted (the results of its tools, the conversation so
 ** far, the page the person is on), and the text of the answer is read before
 ** it is shown and stored: a markdown link whose target is a path of the
 ** application that was not given keeps its words and loses its target, and
 ** such a path written as plain text is taken out. Addresses that were given
 ** are left exactly as they are; a list that was given with a filter may be
 ** written without it (the same screen), and nothing else may be changed.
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
   // what an answer may not compose: a markdown link (its target is judged //
   // when it is a path of the application), and a screen's path as text    //
   ///////////////////////////////////////////////////////////////////////////
   private static final Pattern WRITTEN = Pattern.compile("\\[([^\\]\\n]*)\\]\\(\\s*([^)\\s]+)(?:\\s+\"[^\"\\n]*\")?\\s*\\)|(?<![\\w/.:=-])/app/" + PATH_CHARS + "+");

   private static final Pattern GROWING  = Pattern.compile("(?<![\\w/.:=-])/" + PATH_CHARS + "*$");
   private static final int     MAX_HELD = 2000;
   private static final int     MAX_KEPT = 50_000;

   private final Set<String>   given   = ConcurrentHashMap.newKeySet();
   private final AtomicInteger removed = new AtomicInteger();



   /*******************************************************************************
    ** Note every path in a text the model was given.
    *******************************************************************************/
   void given(String text)
   {
      if(text == null || text.indexOf('/') < 0)
      {
         return;
      }
      Matcher matcher = GIVEN.matcher(text);
      while(matcher.find() && given.size() < MAX_KEPT)
      {
         String path  = bare(matcher.group());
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
         String whole  = matcher.group();
         String target = matcher.group(2);
         String put    = whole;
         if(target == null)
         {
            String path = bare(whole);
            if(!given.contains(path))
            {
               put = REMOVED + whole.substring(path.length());
               removed.incrementAndGet();
            }
         }
         else if((target.startsWith("/") || target.startsWith("app/")) && !given.contains(bare(target)) && !given.contains(bare("/" + target)))
         {
            ////////////////////////////////////////////////////////////////////
            // the words of the link stay; when the words are the address      //
            // itself, they go too                                             //
            ////////////////////////////////////////////////////////////////////
            String words = matcher.group(1).strip();
            put = words.isEmpty() || words.startsWith("/") || words.startsWith("app/") ? REMOVED : words;
            removed.incrementAndGet();
         }
         matcher.appendReplacement(out, Matcher.quoteReplacement(put));
      }
      matcher.appendTail(out);
      return (out.toString());
   }



   /*******************************************************************************
    ** How much of a text that is still being written can be judged now: up to
    ** where something that may become a link begins (an open markdown link, a
    ** path at the very end). Never holds back more than a screenful: text that
    ** only looks like the start of a link is let through.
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
