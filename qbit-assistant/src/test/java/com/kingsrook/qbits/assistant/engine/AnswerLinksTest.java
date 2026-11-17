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


import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** An address of the application stays in an answer only when the application
 ** gave it, however the model wrote it, and text that is still being written
 ** is held back while it may become a link.
 *******************************************************************************/
class AnswerLinksTest
{

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   void anAddressTheApplicationGaveStaysAndAComposedOneGoes()
   {
      AnswerLinks links = new AnswerLinks();
      links.given("{\"openHref\":\"/app/order/30\",\"list\":\"/app/order?filter=%7B%22criteria%22%3A%5B%5D%7D\",\"download\":\"/qqq/v1/table/order/30/label/label.zpl\"}");
      links.given(null);
      links.given("no path here");

      assertThat(links.clean("See [order 30](/app/order/30), the [list](/app/order?filter=%7B%22criteria%22%3A%5B%5D%7D) and the [file](/qqq/v1/table/order/30/label/label.zpl \"download\")."))
         .as("given links are left exactly as they are").isEqualTo("See [order 30](/app/order/30), the [list](/app/order?filter=%7B%22criteria%22%3A%5B%5D%7D) and the [file](/qqq/v1/table/order/30/label/label.zpl \"download\").");
      assertThat(links.clean("Open /app/order/30. Then /app/order/30, or (/app/order/30)!")).as("as plain text too, whatever follows").isEqualTo("Open /app/order/30. Then /app/order/30, or (/app/order/30)!");
      assertThat(links.clean("All of them: [orders](/app/order), /app/order.")).as("a list given with a filter, written without it, is the same screen").isEqualTo("All of them: [orders](/app/order), /app/order.");
      assertThat(links.removed()).isZero();

      assertThat(links.clean("It is at /app/attachment/30.")).isEqualTo("It is at (link removed).");
      assertThat(links.clean("See [the attachment](/app/attachment/30) or [/app/attachment/30](/app/attachment/30) or [](app/attachment/30).")).as("the words of a link stay, unless they are the address")
         .isEqualTo("See the attachment or (link removed) or (link removed).");
      assertThat(links.clean("Download it [here](/qqq/v1/table/order/31/label/x.zpl), or see `/app/order/30/edit` and /app/order/31?tab=files"))
         .as("another record, another screen, another operation: each one composed").isEqualTo("Download it here, or see `(link removed)` and (link removed)");
      assertThat(links.removed()).isEqualTo(7);

      ///////////////////////////////////////////////////////////////////////
      // what is not an address of the application is not judged           //
      ///////////////////////////////////////////////////////////////////////
      String other = "Read [the guide](https://example.com/app/x), mail [us](mailto:a@example.com), see [1], section [a](#top), 11/06/2026, a/app/b, https://example.com/app/y and /app/{table}/{id}; /app/ alone.";
      assertThat(links.clean(other)).isEqualTo(other);
      assertThat(links.clean(null)).isNull();
      assertThat(links.clean("no slash")).isEqualTo("no slash");
   }



   /*******************************************************************************
    ** Text arrives in pieces: what may still become a link waits.
    *******************************************************************************/
   @Test
   void textThatMayBecomeALinkIsHeldBackUntilItIsWhole()
   {
      assertThat(AnswerLinks.safeLength("Nothing here to wait for.")).isEqualTo(25);
      assertThat(AnswerLinks.safeLength("Open it at /")).as("a path may begin").isEqualTo(11);
      assertThat(AnswerLinks.safeLength("Open it at /ap")).isEqualTo(11);
      assertThat(AnswerLinks.safeLength("Open it at /app/attachm")).as("a path is being written").isEqualTo(11);
      assertThat(AnswerLinks.safeLength("Open it at /app/attachment/30 ")).as("it ended").isEqualTo(30);
      assertThat(AnswerLinks.safeLength("Open it at /tmp/x")).as("not a screen's path").isEqualTo(17);
      assertThat(AnswerLinks.safeLength("See [the att")).as("a link may begin").isEqualTo(4);
      assertThat(AnswerLinks.safeLength("See [the attachment]")).isEqualTo(4);
      assertThat(AnswerLinks.safeLength("See [the attachment](/app/att")).isEqualTo(4);
      assertThat(AnswerLinks.safeLength("See [the attachment](/app/attachment/30)")).as("the link is whole").isEqualTo(40);
      assertThat(AnswerLinks.safeLength("See [1] for")).as("brackets that are no link").isEqualTo(11);
      assertThat(AnswerLinks.safeLength("See [a\nnew line")).isEqualTo(15);
      assertThat(AnswerLinks.safeLength("[" + "x".repeat(3000))).as("never more than a screenful is held").isEqualTo(3001);

      ///////////////////////////////////////////////////////////////////////
      // piece by piece, the address never shows                           //
      ///////////////////////////////////////////////////////////////////////
      AnswerLinks   links   = new AnswerLinks();
      String        written = "The file is [here](/app/attachment/30) and at /app/attachment/30, see [1].";
      StringBuilder buffer  = new StringBuilder();
      StringBuilder shown   = new StringBuilder();
      for(int i = 0; i < written.length(); i += 5)
      {
         buffer.append(written, i, Math.min(written.length(), i + 5));
         int judged = AnswerLinks.safeLength(buffer.toString());
         shown.append(links.clean(buffer.substring(0, judged)));
         buffer.delete(0, judged);
         assertThat(shown.toString()).doesNotContain("/app");
      }
      shown.append(links.clean(buffer.toString()));
      assertThat(shown.toString()).isEqualTo("The file is here and at (link removed), see [1].");
   }
}
