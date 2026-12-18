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
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import com.kingsrook.qbits.assistant.AssistantQBitConfig;
import com.kingsrook.qbits.assistant.model.AssistantDataAccess;
import com.kingsrook.qbits.assistant.persistence.AssistantStore;
import com.kingsrook.qqq.backend.core.actions.ai.AiExposure;
import com.kingsrook.qqq.backend.core.actions.ai.exposure.AiExposurePolicy;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.logging.QLogger;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;


/*******************************************************************************
 ** What the assistant may do with a table or a process: NONE, READ or
 ** READ_WRITE. READ_WRITE grants nothing. It means the assistant may propose
 ** what the signed-in person may do themselves: the person's own permissions,
 ** record locks and validation still decide, in the UI API, and every change
 ** waits for that person's confirmation.
 **
 ** The mode is declared in versioned code and can only be narrowed in the
 ** database. What decides, in this order (the first that applies ends it,
 ** except that an administrator's row narrows what the code says):
 ** 1. the assistant's own objects (every assistant_* table: its settings,
 **    budgets, policy, providers, conversations and logs; and its own
 **    processes) are NONE. Nothing changes that: no row, no host pin.
 ** 2. metadata: a table whose AI exposure is NONE is NONE.
 ** 3. code: the host's pin for the object
 **    ({@link AssistantQBitConfig#withTableAccess},
 **    {@link AssistantQBitConfig#withProcessAccess}), else the code default
 **    ({@link AssistantQBitConfig#withDefaultTableAccess},
 **    {@link AssistantQBitConfig#withDefaultProcessAccess}; READ_WRITE unless
 **    a host says otherwise).
 ** 4. the administrator's `assistant_data_access` row for the object, when it
 **    is more restrictive than 3. A row never raises a mode: a row that asks
 **    for more than the code allows changes nothing.
 **
 ** The rows are cached for policyCacheSeconds and dropped when one is saved.
 ** When they cannot be read, the last rows read stay in force; when none were
 ** ever read, every object is NONE until they can be (a restriction that
 ** cannot be read is not a restriction lifted).
 *******************************************************************************/
public class DataAccessService
{
   private static final QLogger LOG = QLogger.getLogger(DataAccessService.class);

   public static final String SOURCE_OWN        = "the assistant's own object (pinned in code; nothing can raise it)";
   public static final String SOURCE_SENSITIVE  = "sensitive table (AI exposure NONE)";
   public static final String SOURCE_PIN        = "pinned in code";
   public static final String SOURCE_DEFAULT    = "default";
   public static final String SOURCE_SETTING    = "administrator setting";
   public static final String SOURCE_UNREADABLE = "the administrator settings could not be read";
   public static final String CANNOT_RAISE      = " (the administrator setting cannot raise it)";

   ///////////////////////////////////////////////////////////////////////////
   // the fixed note the retired "Add rows for every table" action wrote on  //
   // its rows. The changeset assistant-data-access-follow-user removes the  //
   // READ rows that still carry it and were never edited (see UPGRADE.md)   //
   ///////////////////////////////////////////////////////////////////////////
   public static final String MATERIALISED_DEFAULT_NOTE = "Added by 'Add rows for every table': the assistant's default for this table. The user's own permissions still apply.";

   private final QInstance           qInstance;
   private final AssistantQBitConfig config;
   private final AssistantStore      store;
   private final AiExposurePolicy    exposurePolicy;
   private final Clock               clock;

   private volatile Map<String, AssistantDataAccess> rows;
   private volatile Map<String, AssistantDataAccess> lastRead;
   private volatile Instant                          loadedAt;



   /*******************************************************************************
    **
    *******************************************************************************/
   public DataAccessService(QInstance qInstance, AssistantQBitConfig config, AssistantStore store, AiExposurePolicy exposurePolicy, Clock clock)
   {
      this.qInstance = qInstance;
      this.config = config;
      this.store = store;
      this.exposurePolicy = exposurePolicy;
      this.clock = clock;
   }



   /*******************************************************************************
    ** A decision and what decided it ("default", "pinned in code",
    ** "administrator setting", "sensitive table ...").
    *******************************************************************************/
   public record Decision(DataAccessMode mode, String source)
   {
   }



   /*******************************************************************************
    ** Whether the assistant may never use a table, whoever asks and whatever a
    ** row or a host pin says: the assistant's own tables (assistant_*: its
    ** policy, providers, models, prices, budgets and overrides, data access
    ** settings, profiles, skills, knowledge sources, scheduled tasks,
    ** conversations, messages, turns, tool calls, pending actions, usage and
    ** audits). The prefix is the pin, so a table the QBit gains later is
    ** covered the day it is added.
    *******************************************************************************/
   public static boolean isOwnTable(String tableName)
   {
      return (tableName != null && tableName.startsWith(AssistantStore.OWN_TABLE_PREFIX));
   }



   /*******************************************************************************
    ** Whether a process is the assistant's own (produced by this QBit, or
    ** working on one of its tables): the assistant never runs or sees it.
    *******************************************************************************/
   private boolean isOwnProcess(QProcessMetaData process)
   {
      QTableMetaData ownTable  = qInstance.getTable(AssistantDataAccess.TABLE_NAME);
      String         ownSource = ownTable == null ? null : ownTable.getSourceQBitName();
      return ((ownSource != null && ownSource.equals(process.getSourceQBitName())) || isOwnTable(process.getTableName()));
   }



   /*******************************************************************************
    ** Whether the data access of any table allows writes at all. It says
    ** nothing about a person: which write tools a person is offered also
    ** depends on what that person may change (see tools.UiApiToolFamily).
    *******************************************************************************/
   public boolean anyWritableTable()
   {
      for(String tableName : qInstance.getTables().keySet())
      {
         if(forTable(tableName).mode().allowsWrite())
         {
            return (true);
         }
      }
      return (false);
   }



   /*******************************************************************************
    ** The mode for a table (unknown table: NONE).
    *******************************************************************************/
   public Decision forTable(String tableName)
   {
      QTableMetaData table = tableName == null ? null : qInstance.getTable(tableName);
      if(table == null)
      {
         return (new Decision(DataAccessMode.NONE, "unknown table"));
      }
      if(isOwnTable(tableName))
      {
         return (new Decision(DataAccessMode.NONE, SOURCE_OWN));
      }

      Map<String, AssistantDataAccess> settings = rows();
      AssistantDataAccess              row      = settings == null ? null : settings.get(key(AssistantDataAccess.TYPE_TABLE, tableName));
      DataAccessMode                   set      = row == null ? null : DataAccessMode.parse(row.getMode());

      ////////////////////////////////////////////////////////////////////
      // a table whose AI exposure is NONE stays NONE: its metadata says //
      // its values must never reach a model, whatever anything says    //
      ////////////////////////////////////////////////////////////////////
      if(exposurePolicy.getTableExposure(table) == AiExposure.NONE)
      {
         return (new Decision(DataAccessMode.NONE, SOURCE_SENSITIVE + (set != null && set != DataAccessMode.NONE ? CANNOT_RAISE : "")));
      }

      DataAccessMode pinned = config.getTableAccess() == null ? null : config.getTableAccess().get(tableName);
      return (decide(pinned, config.getDefaultTableAccess(), settings == null, row != null, set));
   }



   /*******************************************************************************
    ** Extensions proposing grouped inserts must honor the same table access and
    ** field exposure restrictions as the single-record tool.
    *******************************************************************************/
   public boolean allowsRecordCreation(String tableName, java.util.List<String> fields)
   {
      if(!forTable(tableName).mode().allowsWrite() || fields == null || fields.isEmpty())
      {
         return (false);
      }
      QTableMetaData table = qInstance.getTable(tableName);
      return (table != null && fields.stream().allMatch(name -> table.getFields().get(name) != null
         && exposurePolicy.getFieldExposure(table, table.getFields().get(name)) != AiExposure.NONE));
   }



   /*******************************************************************************
    ** The mode for a process (unknown process: NONE). READ_WRITE means "may be
    ** proposed to run"; there is nothing to read of a process, so READ allows
    ** no more than NONE does.
    *******************************************************************************/
   public Decision forProcess(String processName)
   {
      QProcessMetaData process = processName == null ? null : qInstance.getProcess(processName);
      if(process == null)
      {
         return (new Decision(DataAccessMode.NONE, "unknown process"));
      }
      if(isOwnProcess(process))
      {
         return (new Decision(DataAccessMode.NONE, SOURCE_OWN));
      }
      Map<String, AssistantDataAccess> settings = rows();
      AssistantDataAccess              row      = settings == null ? null : settings.get(key(AssistantDataAccess.TYPE_PROCESS, processName));
      DataAccessMode                   pinned   = config.getProcessAccess() == null ? null : config.getProcessAccess().get(processName);
      return (decide(pinned, config.getDefaultProcessAccess(), settings == null, row != null, row == null ? null : DataAccessMode.parse(row.getMode())));
   }



   /*******************************************************************************
    ** What versioned code alone allows for a process: the assistant's own
    ** processes NONE, then the pin, then the default, with no administrator's
    ** row read. A row can only narrow this, so it is the most the assistant may
    ** ever do with the process on this host: what a host reviews at build time
    ** (tools.process.RunnableProcessReview), where there is no database.
    *******************************************************************************/
   public Decision forProcessInCode(String processName)
   {
      QProcessMetaData process = processName == null ? null : qInstance.getProcess(processName);
      if(process == null)
      {
         return (new Decision(DataAccessMode.NONE, "unknown process"));
      }
      if(isOwnProcess(process))
      {
         return (new Decision(DataAccessMode.NONE, SOURCE_OWN));
      }
      return (decide(config.getProcessAccess() == null ? null : config.getProcessAccess().get(processName), config.getDefaultProcessAccess(), false, false, null));
   }



   /*******************************************************************************
    ** The processes the host reviewed for the assistant to run
    ** ({@link AssistantQBitConfig#withReviewedProcesses}), as versioned code
    ** names them now; null when the host registered no list. Nothing in the
    ** database adds to it.
    *******************************************************************************/
   public Set<String> reviewedProcesses()
   {
      return (config.getReviewedProcesses());
   }



   /*******************************************************************************
    ** What versioned code alone allows for a table (see
    ** {@link #forProcessInCode}): the assistant's own tables and a table whose
    ** AI exposure is NONE are NONE, then the pin, then the default.
    *******************************************************************************/
   public Decision forTableInCode(String tableName)
   {
      QTableMetaData table = tableName == null ? null : qInstance.getTable(tableName);
      if(table == null)
      {
         return (new Decision(DataAccessMode.NONE, "unknown table"));
      }
      if(isOwnTable(tableName))
      {
         return (new Decision(DataAccessMode.NONE, SOURCE_OWN));
      }
      if(exposurePolicy.getTableExposure(table) == AiExposure.NONE)
      {
         return (new Decision(DataAccessMode.NONE, SOURCE_SENSITIVE));
      }
      return (decide(config.getTableAccess() == null ? null : config.getTableAccess().get(tableName), config.getDefaultTableAccess(), false, false, null));
   }



   /*******************************************************************************
    ** What the code allows (the pin, else the default), narrowed by the
    ** administrator's row. The more restrictive of the two wins; a row never
    ** raises. A row whose mode cannot be read is NONE: a restriction that
    ** cannot be understood is the strictest one.
    *******************************************************************************/
   private static Decision decide(DataAccessMode pinned, DataAccessMode codeDefault, boolean unreadable, boolean hasRow, DataAccessMode set)
   {
      if(unreadable)
      {
         return (new Decision(DataAccessMode.NONE, SOURCE_UNREADABLE));
      }
      DataAccessMode code   = pinned != null ? pinned : (codeDefault == null ? DataAccessMode.NONE : codeDefault);
      String         source = pinned != null ? SOURCE_PIN : SOURCE_DEFAULT;
      if(!hasRow)
      {
         return (new Decision(code, source));
      }
      DataAccessMode restricted = set == null ? DataAccessMode.NONE : set;
      if(restricted.ordinal() < code.ordinal())
      {
         return (new Decision(restricted, SOURCE_SETTING));
      }
      return (new Decision(code, restricted.ordinal() > code.ordinal() ? source + CANNOT_RAISE : source));
   }



   /*******************************************************************************
    ** Drop the cache (after a change to the table).
    *******************************************************************************/
   public void invalidate()
   {
      rows = null;
   }



   /*******************************************************************************
    ** The rows, cached for policyCacheSeconds. A read failure keeps the last
    ** rows read; with none ever read it answers null, and every object is NONE
    ** until the rows can be read.
    *******************************************************************************/
   private Map<String, AssistantDataAccess> rows()
   {
      Map<String, AssistantDataAccess> current = rows;
      long                             ttl     = config.getPolicyCacheSeconds() == null ? 30 : config.getPolicyCacheSeconds();
      if(current != null && loadedAt != null && loadedAt.plusSeconds(ttl).isAfter(clock.instant()))
      {
         return (current);
      }
      try
      {
         Map<String, AssistantDataAccess> loaded = new HashMap<>();
         for(AssistantDataAccess row : store.query(AssistantDataAccess.TABLE_NAME, new QQueryFilter().withLimit(10_000), AssistantDataAccess.class))
         {
            loaded.put(key(row.getObjectType(), row.getObjectName()), row);
         }
         rows = loaded;
         lastRead = loaded;
         loadedAt = clock.instant();
         return (loaded);
      }
      catch(QException | RuntimeException e)
      {
         LOG.warn("Could not read the assistant data access settings; keeping the last ones read, or allowing nothing when there are none (fail closed)", e);
         return (lastRead);
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static String key(String type, String name)
   {
      return ((type == null ? AssistantDataAccess.TYPE_TABLE : type) + ":" + name);
   }

}
