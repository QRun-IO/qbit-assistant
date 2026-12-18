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

package com.kingsrook.qbits.assistant.access;


import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.AssistantRuntime;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qbits.assistant.testing.AssistantTestFixture;
import com.kingsrook.qbits.assistant.testing.BaseAssistantTest;
import com.kingsrook.qqq.backend.core.actions.ai.AiExposure;
import com.kingsrook.qqq.backend.core.actions.ai.exposure.AiExposurePolicy;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.data.QRecordEntity;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import static com.kingsrook.qbits.assistant.access.DataAccessMode.NONE;
import static com.kingsrook.qbits.assistant.access.DataAccessMode.READ;
import static com.kingsrook.qbits.assistant.access.DataAccessMode.READ_WRITE;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** What decides the assistant's access to a table or a process, and in which
 ** order: the assistant's own objects and sensitive tables are NONE whatever
 ** anything says; then the code (the host's pin, else the code default); then
 ** the administrator's row, which can only narrow what the code says.
 *******************************************************************************/
class DataAccessPrecedenceTest extends BaseAssistantTest
{
   private static final String PIN     = DataAccessService.SOURCE_PIN;
   private static final String DEFAULT = DataAccessService.SOURCE_DEFAULT;
   private static final String SETTING = DataAccessService.SOURCE_SETTING;
   private static final String RAISE   = DataAccessService.CANNOT_RAISE;



   /*******************************************************************************
    ** Every combination of the code default, a pin and an administrator's row:
    ** the mode and what decided it. null means "none declared".
    *******************************************************************************/
   static Stream<Arguments> precedence()
   {
      return (Stream.of(
         ///////////////////////////////////////////////////////////////////
         // nothing but the default                                       //
         ///////////////////////////////////////////////////////////////////
         Arguments.of(READ_WRITE, null, null, READ_WRITE, DEFAULT),
         Arguments.of(READ, null, null, READ, DEFAULT),
         Arguments.of(NONE, null, null, NONE, DEFAULT),

         ///////////////////////////////////////////////////////////////////
         // a row narrows the default, and never raises it                //
         ///////////////////////////////////////////////////////////////////
         Arguments.of(READ_WRITE, null, READ, READ, SETTING),
         Arguments.of(READ_WRITE, null, NONE, NONE, SETTING),
         Arguments.of(READ_WRITE, null, READ_WRITE, READ_WRITE, DEFAULT),
         Arguments.of(READ, null, READ_WRITE, READ, DEFAULT + RAISE),
         Arguments.of(READ, null, NONE, NONE, SETTING),
         Arguments.of(READ, null, READ, READ, DEFAULT),
         Arguments.of(NONE, null, READ_WRITE, NONE, DEFAULT + RAISE),
         Arguments.of(NONE, null, READ, NONE, DEFAULT + RAISE),

         ///////////////////////////////////////////////////////////////////
         // a pin replaces the default for its object                     //
         ///////////////////////////////////////////////////////////////////
         Arguments.of(READ_WRITE, READ, null, READ, PIN),
         Arguments.of(READ_WRITE, NONE, null, NONE, PIN),
         Arguments.of(READ, READ_WRITE, null, READ_WRITE, PIN),
         Arguments.of(NONE, READ, null, READ, PIN),

         ///////////////////////////////////////////////////////////////////
         // a row narrows a pin, and never raises it                      //
         ///////////////////////////////////////////////////////////////////
         Arguments.of(READ_WRITE, READ, READ_WRITE, READ, PIN + RAISE),
         Arguments.of(READ_WRITE, NONE, READ_WRITE, NONE, PIN + RAISE),
         Arguments.of(READ_WRITE, NONE, READ, NONE, PIN + RAISE),
         Arguments.of(READ_WRITE, READ, NONE, NONE, SETTING),
         Arguments.of(READ, READ_WRITE, READ, READ, SETTING),
         Arguments.of(READ, READ_WRITE, NONE, NONE, SETTING),
         Arguments.of(READ, READ_WRITE, READ_WRITE, READ_WRITE, PIN)));
   }



   /*******************************************************************************
    ** A table that is not sensitive and not the assistant's own.
    *******************************************************************************/
   @ParameterizedTest(name = "table: default {0}, pin {1}, row {2} -> {3} ({4})")
   @MethodSource("precedence")
   void aTableIsWhatTheCodeSaysNarrowedByTheRow(DataAccessMode codeDefault, DataAccessMode pin, DataAccessMode row, DataAccessMode expected, String source) throws Exception
   {
      config.setDefaultTableAccess(codeDefault);
      if(pin != null)
      {
         config.withTableAccess("media", pin);
      }
      if(row != null)
      {
         row(AssistantDataAccess.TYPE_TABLE, "media", row.name());
      }

      DataAccessService.Decision decision = access().forTable("media");
      assertThat(decision.mode()).isEqualTo(expected);
      assertThat(decision.source()).isEqualTo(source);
      assertThat(access().forTable("page").mode()).as("a table with no pin and no row has the default").isEqualTo(codeDefault);
   }



   /*******************************************************************************
    ** A process of the application, by the same rules.
    *******************************************************************************/
   @ParameterizedTest(name = "process: default {0}, pin {1}, row {2} -> {3} ({4})")
   @MethodSource("precedence")
   void aProcessIsWhatTheCodeSaysNarrowedByTheRow(DataAccessMode codeDefault, DataAccessMode pin, DataAccessMode row, DataAccessMode expected, String source) throws Exception
   {
      qInstance.addProcess(new QProcessMetaData().withName("monthEndClose").withLabel("Month-end close"));
      config.setDefaultProcessAccess(codeDefault);
      if(pin != null)
      {
         config.withProcessAccess("monthEndClose", pin);
      }
      if(row != null)
      {
         row(AssistantDataAccess.TYPE_PROCESS, "monthEndClose", row.name());
      }

      DataAccessService.Decision decision = access().forProcess("monthEndClose");
      assertThat(decision.mode()).isEqualTo(expected);
      assertThat(decision.source()).isEqualTo(source);
   }



   /*******************************************************************************
    ** With no pin and no row, the assistant follows the person: a table and a
    ** process are READ_WRITE, declared in code.
    *******************************************************************************/
   @Test
   void extensionBatchesUseTablePolicyAndFieldExposure()
   {
      assertThat(access().allowsRecordCreation("blog_post", List.of("title", "slug"))).isTrue();
      assertThat(access().allowsRecordCreation("blog_post", List.of("apiSecret"))).isFalse();
      assertThat(access().allowsRecordCreation("blog_post", List.of("unknown"))).isFalse();
      assertThat(access().allowsRecordCreation("blog_post", List.of())).isFalse();
      assertThat(access().allowsRecordCreation("missing", List.of("title"))).isFalse();
      config.withTableAccess("blog_post", READ);
      assertThat(access().allowsRecordCreation("blog_post", List.of("title"))).isFalse();
   }



   /*******************************************************************************
    ** Default access follows the person's native permissions.
    *******************************************************************************/
   @Test
   void theCodeDefaultsFollowThePerson()
   {
      AssistantQBitConfig fresh = new AssistantQBitConfig();
      assertThat(fresh.getDefaultTableAccess()).isEqualTo(READ_WRITE);
      assertThat(fresh.getDefaultProcessAccess()).isEqualTo(READ_WRITE);
      assertThat(fresh.getTableAccess()).isEmpty();
      assertThat(fresh.getProcessAccess()).isEmpty();
      assertThat(access().forTable("blog_post")).isEqualTo(new DataAccessService.Decision(READ_WRITE, DEFAULT));

      List<String> errors = new ArrayList<>();
      new AssistantQBitConfig().withDefaultTableAccess(null).validate(null, errors);
      assertThat(errors).anyMatch(error -> error.contains("defaultTableAccess"));
      errors.clear();
      new AssistantQBitConfig().withTableAccess("orders", null).validate(null, errors);
      assertThat(errors).anyMatch(error -> error.contains("tableAccess"));
   }



   /*******************************************************************************
    ** The code pin nobody can lift: every table of the assistant itself (its
    ** policy, providers, models, prices, budgets and overrides, data access
    ** settings, profiles, skills, knowledge sources, scheduled tasks,
    ** conversations, tool calls, pending actions, usage) is NONE for the
    ** assistant, whoever asks, with a READ_WRITE row and a READ_WRITE pin on
    ** it; so is every process of the assistant. A table whose metadata says it
    ** is not exposed to AI is NONE the same way.
    *******************************************************************************/
   @Test
   void theAssistantsOwnObjectsAndSensitiveTablesAreNeverRaised() throws Exception
   {
      List<String> own = qInstance.getTables().keySet().stream().filter(name -> name.startsWith("assistant_")).sorted().toList();
      assertThat(own).as("the settings, budgets, policy and provider tables are among the pinned ones").contains(
         "assistant_policy", "assistant_provider", "assistant_model", "assistant_model_price", "assistant_budget", "assistant_budget_override", "assistant_data_access",
         "assistant_profile", "assistant_skill", "assistant_rag_source", "assistant_scheduled_task", "assistant_conversation", "assistant_tool_call", "assistant_pending_action",
         "assistant_pending_action_claim", "assistant_usage");
      String assistantQBit = qInstance.getTable(AssistantDataAccess.TABLE_NAME).getSourceQBitName();
      for(QTableMetaData table : qInstance.getTables().values())
      {
         if(assistantQBit.equals(table.getSourceQBitName()))
         {
            assertThat(DataAccessService.isOwnTable(table.getName())).as("every table this QBit produces is covered by the pin: " + table.getName()).isTrue();
         }
      }

      for(String tableName : own)
      {
         config.withTableAccess(tableName, READ_WRITE);
         row(AssistantDataAccess.TYPE_TABLE, tableName, READ_WRITE.name());
      }
      List<String> ownProcesses = qInstance.getProcesses().values().stream().filter(process -> assistantQBit.equals(process.getSourceQBitName())).map(QProcessMetaData::getName).sorted().toList();
      assertThat(ownProcesses).isNotEmpty();
      for(String processName : ownProcesses)
      {
         config.withProcessAccess(processName, READ_WRITE);
         row(AssistantDataAccess.TYPE_PROCESS, processName, READ_WRITE.name());
      }

      for(String tableName : own)
      {
         assertThat(access().forTable(tableName)).as(tableName).isEqualTo(new DataAccessService.Decision(NONE, DataAccessService.SOURCE_OWN));
      }
      for(String processName : ownProcesses)
      {
         assertThat(access().forProcess(processName)).as(processName).isEqualTo(new DataAccessService.Decision(NONE, DataAccessService.SOURCE_OWN));
      }

      ///////////////////////////////////////////////////////////////////////
      // a table the metadata keeps from AI (here by its name, as core's   //
      // exposure policy reads an OAuth table): NONE with nothing said, and //
      // a READ_WRITE pin and a READ_WRITE row change nothing              //
      ///////////////////////////////////////////////////////////////////////
      QTableMetaData sensitive = AssistantTestFixture.table("oauth_client_token", "OAuth Client Token", "id");
      qInstance.addTable(sensitive);
      assertThat(exposure().getTableExposure(sensitive)).isEqualTo(AiExposure.NONE);
      assertThat(access().forTable(sensitive.getName())).isEqualTo(new DataAccessService.Decision(NONE, DataAccessService.SOURCE_SENSITIVE));
      config.withTableAccess(sensitive.getName(), READ_WRITE);
      row(AssistantDataAccess.TYPE_TABLE, sensitive.getName(), READ_WRITE.name());
      assertThat(access().forTable(sensitive.getName())).isEqualTo(new DataAccessService.Decision(NONE, DataAccessService.SOURCE_SENSITIVE + RAISE));

      assertThat(access().forTable("no_such_table").mode()).isEqualTo(NONE);
      assertThat(access().forProcess("noSuchProcess").mode()).isEqualTo(NONE);
      assertThat(access().forTable(null).mode()).isEqualTo(NONE);
   }



   /*******************************************************************************
    ** A restriction that cannot be read is not a restriction lifted: when the
    ** administrator's rows were never read, every object is NONE; when they
    ** were, the last rows read stay in force. A row whose mode cannot be
    ** understood is the strictest one.
    *******************************************************************************/
   @Test
   void settingsThatCannotBeReadAllowNothing() throws Exception
   {
      AssistantRuntime runtime = config.getRuntime();
      boolean[]        broken  = {true};
      AssistantStore   failing = new AssistantStore(config)
      {
         /*******************************************************************************
          ** The rows, with one more whose mode no release ever wrote (the record
          ** screen refuses such a mode; a database can still hold one).
          *******************************************************************************/
         @Override
         public <T extends QRecordEntity> List<T> query(String tableName, QQueryFilter filter, Class<T> entityClass) throws QException
         {
            if(!AssistantDataAccess.TABLE_NAME.equals(tableName))
            {
               return (super.query(tableName, filter, entityClass));
            }
            if(broken[0])
            {
               throw (new QException("The database went away."));
            }
            List<T> rows = new ArrayList<>(super.query(tableName, filter, entityClass));
            rows.add(entityClass.cast(new AssistantDataAccess().withObjectType(AssistantDataAccess.TYPE_TABLE).withObjectName("page").withMode("WRITE_EVERYTHING")));
            return (rows);
         }
      };
      config.setPolicyCacheSeconds(0);
      DataAccessService service = new DataAccessService(qInstance, config, failing, exposure(), Clock.systemUTC());

      QContext.init(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.ADMIN, config));
      assertThat(service.forTable("blog_post")).isEqualTo(new DataAccessService.Decision(NONE, DataAccessService.SOURCE_UNREADABLE));
      assertThat(service.forProcess(qInstance.getProcesses().keySet().iterator().next()).mode()).isEqualTo(NONE);
      assertThat(service.anyWritableTable()).isFalse();

      runtime.getStore().insert(new AssistantDataAccess().withObjectType(AssistantDataAccess.TYPE_TABLE).withObjectName("blog_post").withMode(READ.name()));
      broken[0] = false;
      assertThat(service.forTable("blog_post")).isEqualTo(new DataAccessService.Decision(READ, SETTING));
      assertThat(service.forTable("media")).isEqualTo(new DataAccessService.Decision(READ_WRITE, DEFAULT));
      assertThat(service.forTable("page")).as("a mode that cannot be understood").isEqualTo(new DataAccessService.Decision(NONE, SETTING));
      assertThat(service.anyWritableTable()).isTrue();

      broken[0] = true;
      assertThat(service.forTable("blog_post")).as("the last rows read stay in force").isEqualTo(new DataAccessService.Decision(READ, SETTING));
      service.invalidate();
      assertThat(service.forTable("blog_post")).isEqualTo(new DataAccessService.Decision(READ, SETTING));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private DataAccessService access()
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.ADMIN, config));
      config.getRuntime().getDataAccessService().invalidate();
      return (config.getRuntime().getDataAccessService());
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private AiExposurePolicy exposure()
   {
      return (new AiExposurePolicy(AssistantRuntime.kernelSettings(config)));
   }



   /*******************************************************************************
    ** An administrator's row, written straight to the store (the record screen
    ** refuses a mode it does not know; a database can still hold one).
    *******************************************************************************/
   private void row(String type, String name, String mode) throws Exception
   {
      QContext.init(qInstance, AssistantTestFixture.ownerSession(AssistantTestFixture.ADMIN, config));
      config.getRuntime().getStore().insert(new AssistantDataAccess().withObjectType(type).withObjectName(name).withMode(mode));
      config.getRuntime().getDataAccessService().invalidate();
   }

}
