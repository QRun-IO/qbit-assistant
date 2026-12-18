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

package com.kingsrook.qbits.assistant.tools;


import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qbits.assistant.testing.ToolCalls;
import com.kingsrook.qbits.assistant.tools.registry.ToolCallOutcome;
import com.kingsrook.qqq.backend.core.actions.ai.AiToolOutcome;
import com.kingsrook.qqq.backend.core.actions.dashboard.widgets.AbstractWidgetRenderer;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.widgets.RenderWidgetInput;
import com.kingsrook.qqq.backend.core.model.actions.widgets.RenderWidgetOutput;
import com.kingsrook.qqq.backend.core.model.dashboard.widgets.RawHTML;
import com.kingsrook.qqq.backend.core.model.dashboard.widgets.WidgetType;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.backend.core.model.metadata.dashboard.QWidgetMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.PermissionLevel;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.QPermissionRules;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static com.kingsrook.qbits.assistant.testing.AssistantTestFixture.EDITOR;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** render_widget follows the assistant's own rules, not only the person's
 ** permission to see the widget. A widget is code of the application that
 ** can show rows of any table, so a table the assistant may not read could be
 ** read through one: the widget is rendered only when the host allowed it by
 ** name, and only while the assistant may read every table the host said it
 ** reads.
 **
 ** The application has one widget, which anybody may see on a screen and
 ** which shows a row of the blog posts.
 *******************************************************************************/
class RenderWidgetAccessTest extends BaseAssistantTest
{
   private static final String WIDGET = "latestPosts";
   private static final String ROW    = "ROW_OF_A_TABLE_8c41";

   private static final AtomicInteger RENDERED = new AtomicInteger();



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   protected AssistantTestFixture.InstanceCustomizer instanceCustomizer()
   {
      return (RenderWidgetAccessTest::customize);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void customize(QInstance qInstance)
   {
      qInstance.addWidget(new QWidgetMetaData().withName(WIDGET).withLabel("Latest Posts").withType(WidgetType.HTML.getType()).withCodeReference(new QCodeReference(Renderer.class))
         .withPermissionRules(new QPermissionRules().withLevel(PermissionLevel.NOT_PROTECTED)));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @BeforeEach
   void reset()
   {
      RENDERED.set(0);
   }



   /*******************************************************************************
    ** No widget is renderable until the host names one and declares the
    ** tables it reads: the default is closed, and a name alone opens nothing.
    ** The refusal is the assistant's own, before the application is asked to
    ** render, and is the same for a widget that does not exist.
    *******************************************************************************/
   @Test
   void noWidgetIsRenderedUntilTheHostAllowsIt() throws Exception
   {
      ToolCallOutcome refused = call(WIDGET);
      assertThat(refused.result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(refused.result().getPermissionCheck()).isEqualTo("widget:notAllowed");
      assertThat(refused.result().getModelContent()).isEqualTo("The widget \"" + WIDGET + "\" is not available to the assistant.").doesNotContain(ROW);
      assertThat(refused.result().getRender()).isNull();
      assertThat(RENDERED.get()).as("the application was not asked to render it").isZero();
      assertThat(call("noSuchWidget").result().getModelContent()).as("and it does not say whether a widget exists").isEqualTo("The widget \"noSuchWidget\" is not available to the assistant.");

      config.withAllowedWidgetNames(new LinkedHashSet<>(List.of(WIDGET)));
      ToolCallOutcome undeclared = call(WIDGET);
      assertThat(undeclared.result().getOutcome()).as("allowed by name, but nothing says which tables it reads").isEqualTo(AiToolOutcome.DENIED);
      assertThat(undeclared.result().getPermissionCheck()).isEqualTo("widget:tablesNotDeclared");
      assertThat(undeclared.result().getModelContent()).doesNotContain(ROW);
      assertThat(RENDERED.get()).as("the application was not asked to render it").isZero();

      config.withWidgetTables(WIDGET, Set.of("blog_post"));
      ToolCallOutcome rendered = call(WIDGET);
      assertThat(rendered.result().getOutcome()).as(rendered.result().getModelContent()).isEqualTo(AiToolOutcome.OK);
      assertThat(rendered.result().getModelContent()).contains(ROW);
      assertThat(RENDERED.get()).isEqualTo(1);

      config.withHiddenWidgetNames(new LinkedHashSet<>(List.of(WIDGET)));
      assertThat(call(WIDGET).result().getPermissionCheck()).as("a widget the host hid is refused also when it is allowed").isEqualTo("widget:hidden");
      assertThat(RENDERED.get()).isEqualTo(1);
   }



   /*******************************************************************************
    ** A widget the host allowed and said reads a table is rendered only while
    ** the assistant may read that table: a pin in code, a table the host named
    ** that does not exist, and an administrator's row each close it, and the
    ** rows of the table do not reach the model through the widget.
    *******************************************************************************/
   @Test
   void aWidgetIsNotRenderedWhenTheAssistantMayNotReadATableItReads() throws Exception
   {
      config.withAllowedWidgetNames(new LinkedHashSet<>(List.of(WIDGET))).withWidgetTables(WIDGET, Set.of("blog_post", "page"));
      assertThat(call(WIDGET).result().getOutcome()).as("both tables may be read").isEqualTo(AiToolOutcome.OK);
      assertThat(RENDERED.get()).isEqualTo(1);

      config.withTableAccess("blog_post", DataAccessMode.NONE);
      config.getRuntime().getDataAccessService().invalidate();
      ToolCallOutcome closed = call(WIDGET);
      assertThat(closed.result().getOutcome()).isEqualTo(AiToolOutcome.DENIED);
      assertThat(closed.result().getPermissionCheck()).isEqualTo("dataAccess:table:NONE");
      assertThat(closed.result().getModelContent()).isEqualTo("The widget \"" + WIDGET + "\" is not available to the assistant.").doesNotContain(ROW);
      assertThat(RENDERED.get()).as("the application was not asked to render it").isEqualTo(1);

      config.withTableAccess("blog_post", DataAccessMode.READ);
      config.getRuntime().getDataAccessService().invalidate();
      assertThat(call(WIDGET).result().getOutcome()).as("a table the assistant may only read is read").isEqualTo(AiToolOutcome.OK);

      config.withWidgetTables(WIDGET, Set.of("page", "noSuchTable"));
      assertThat(call(WIDGET).result().getOutcome()).as("a table that is not there is not readable").isEqualTo(AiToolOutcome.DENIED);
   }



   /*******************************************************************************
    ** A widget that reads a table is not rendered for a person who may not
    ** read that table, although they may see the widget on a screen and the
    ** assistant may read the table: the person is the boundary.
    *******************************************************************************/
   @Test
   void aWidgetIsNotRenderedForAPersonWhoMayNotReadATableItReads() throws Exception
   {
      config.withAllowedWidgetNames(new LinkedHashSet<>(List.of(WIDGET))).withWidgetTables(WIDGET, Set.of("blog_post"));
      assertThat(call(WIDGET).result().getOutcome()).as("the editor may read posts").isEqualTo(AiToolOutcome.OK);
      assertThat(RENDERED.get()).isEqualTo(1);

      ToolCallOutcome refused = call(AssistantTestFixture.ANALYST, WIDGET);
      assertThat(refused.result().getOutcome()).as("the analyst may not").isEqualTo(AiToolOutcome.DENIED);
      assertThat(refused.result().getPermissionCheck()).isEqualTo("uiApi:GET /metaData/table/{tableName}:readPermission");
      assertThat(refused.result().getModelContent()).isEqualTo("The widget \"" + WIDGET + "\" is not available to the assistant.").doesNotContain(ROW);
      assertThat(RENDERED.get()).as("the application was not asked to render it").isEqualTo(1);

      config.withWidgetTables(WIDGET, Set.of());
      assertThat(call(AssistantTestFixture.ANALYST, WIDGET).result().getOutcome()).as("a widget the host declared as reading no table").isEqualTo(AiToolOutcome.OK);
   }



   /*******************************************************************************
    ** One render_widget call of the fixture's editor, logged.
    *******************************************************************************/
   private ToolCallOutcome call(String widget) throws Exception
   {
      return (call(EDITOR, widget));
   }



   /*******************************************************************************
    ** One render_widget call of a person, logged.
    *******************************************************************************/
   private ToolCallOutcome call(String person, String widget) throws Exception
   {
      return (config.getRuntime().getToolCalls().executeAndLog(ToolCalls.call(config, person, UiApiToolbox.RENDER_WIDGET, Map.of("name", widget)), null, false));
   }



   /*******************************************************************************
    ** The widget: it shows a row of a table.
    *******************************************************************************/
   public static class Renderer extends AbstractWidgetRenderer
   {
      /*******************************************************************************
       **
       *******************************************************************************/
      @Override
      public RenderWidgetOutput render(RenderWidgetInput input) throws QException
      {
         RENDERED.incrementAndGet();
         return (new RenderWidgetOutput(new RawHTML("Latest Posts", "<p>" + ROW + "</p>")));
      }
   }
}
