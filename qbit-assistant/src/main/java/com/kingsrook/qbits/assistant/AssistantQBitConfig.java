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


import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.kingsrook.qbits.assistant.access.DataAccessMode;
import com.kingsrook.qbits.assistant.classification.ClassificationSource;
import com.kingsrook.qbits.assistant.classification.ConfiguredClassificationSource;
import com.kingsrook.qbits.assistant.rag.VectorStore;
import com.kingsrook.qbits.assistant.spi.AssistantModelProvider;
import com.kingsrook.qbits.assistant.spi.AssistantProviderType;
import com.kingsrook.qbits.assistant.spi.ModelPricing;
import com.kingsrook.qbits.assistant.spi.TrustedCaBundle;
import com.kingsrook.qbits.assistant.tools.registry.ToolFamily;
import com.kingsrook.qbits.assistant.uiapi.UiApiGateway;
import com.kingsrook.qqq.backend.core.actions.ai.AiExposure;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.producers.MetaDataCustomizerInterface;
import com.kingsrook.qqq.backend.core.model.metadata.qbits.QBitConfig;
import com.kingsrook.qqq.backend.core.model.metadata.security.DataClassification;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.utils.StringUtils;


/*******************************************************************************
 ** Configuration of the Assistant QBit (spec 2.3).
 **
 ** Required: backendName (where the assistant_* tables live) and at least one
 ** model provider (withModelProvider), named by providerName. API keys never
 ** go here: a provider reads its key from the environment or from a value the
 ** host passes in from its secret store.
 **
 ** validate() is list-based, null-safe and never throws; the producer fails
 ** production if it reports errors.
 *******************************************************************************/
public class AssistantQBitConfig implements QBitConfig
{
   private VectorStore vectorStore;

   public static final String ACCESS_PERMISSION        = "assistant.hasAccess";
   public static final String ADMIN_PERMISSION         = "assistant.admin";
   public static final String DEFAULT_OWNER_KEY_TYPE   = "assistant_user_id";
   public static final String ENABLED_ENV_VAR          = "QQQ_ASSISTANT_ENABLED";
   public static final String DEFAULT_SHORTCUT         = "mod+j";
   public static final String DEFAULT_PROVIDER_NAME    = "anthropic";

   /*******************************************************************************
    ** What an API key reference must look like: an environment variable name.
    *******************************************************************************/
   public static final Pattern ENV_NAME = Pattern.compile("^[A-Z_][A-Z0-9_]{0,99}$");

   /*******************************************************************************
    ** The owner key type used before 0.1.0-RC.3 (camelCase). See UPGRADE.md.
    *******************************************************************************/
   @Deprecated(since = "0.1.0-RC.3")
   public static final String LEGACY_DEFAULT_OWNER_KEY_TYPE = "assistantUserId";

   @JsonIgnore
   private final transient Map<String, SSLContext> trustedCaBundles = new LinkedHashMap<>();

   private final ConfiguredClassificationSource configuredClassifications = new ConfiguredClassificationSource();
   private transient ClassificationSource classificationSource;
   private Boolean hipaaMode = false;
   private Integer hipaaRetentionDays = 2190;
   private String conversationEncryptionKeyEnvName;

   private Boolean               enabled                    = true;
   private Boolean               recordHistory              = false;
   private String                backendName;
   private String                providerName               = DEFAULT_PROVIDER_NAME;
   private AssistantModelRouting models                     = new AssistantModelRouting();
   private AiExposure            defaultExposure            = AiExposure.VALUES;
   private Integer               maxToolCallsPerTurn        = 25;
   private Integer               maxRecordCardsPerTurn      = 3;
   private Integer               maxRecordChipsPerTurn      = 8;
   private Integer               maxOutputContinuations     = 2;
   private Integer               minOutputTokensPerRequest  = 4096;
   private Integer               maxParallelToolCalls       = 4;
   private Integer               maxRowsToModel             = 50;
   private Integer               maxCellChars               = 500;
   private Integer turnHeartbeatSeconds = 5;
   private Integer turnLeaseSeconds = 45;
   private Integer turnForceFinalizeGraceSeconds = 20;
   private Integer shutdownGraceSeconds = 8;
   private String defaultConcurrencyMode = "SUPERSEDE";
   private Boolean registerShutdownHook = true;

   private Integer               maxTurnSeconds             = 300;
   private Integer               toolCallTimeoutSeconds     = 60;
   private Integer               clientErrorsPerUserPerMinute = 30;
   private Integer               clientErrorWarnPerHour     = 20;
   private Integer               maxUserMessageChars        = 8000;
   private Integer               historyMessageLimit        = 40;
   private AssistantBudgets      budgets                    = new AssistantBudgets();
   private AssistantAttachments  attachments                = new AssistantAttachments();
   private Integer               maxTurnsPerUserPerMinute   = 10;
   private Integer               maxConcurrentTurnsPerUser  = 3;
   private Integer               conversationRetentionDays  = 90;
   private Integer               toolResultRetentionDays    = 30;
   private Integer               approvalRetentionDays      = 365;
   private Integer               policyCacheSeconds         = 30;
   private BigDecimal            budgetCostLimitCeilingUsd  = new BigDecimal("1000000");

   //////////////////////////////////////////////////////////////////////////
   // what the assistant may do with a table or a process when nothing    //
   // narrows it: declared here, in versioned code. READ_WRITE grants     //
   // nothing: it lets the assistant propose what the signed-in person    //
   // may do themselves. A pin replaces the default for one object; an    //
   // administrator's assistant_data_access row can only narrow the two.  //
   //////////////////////////////////////////////////////////////////////////
   private DataAccessMode              defaultTableAccess   = DataAccessMode.READ_WRITE;
   private DataAccessMode              defaultProcessAccess = DataAccessMode.READ_WRITE;
   private Map<String, DataAccessMode> tableAccess          = new LinkedHashMap<>();
   private Map<String, DataAccessMode> processAccess        = new LinkedHashMap<>();

   //////////////////////////////////////////////////////////////////////////
   // the processes this host reviewed for the assistant to run, by name.  //
   // null: no list was registered, and the assistant runs only a table's  //
   // own bulk edit and bulk delete. A listed process is still subject to  //
   // every rule of tools.process.ProcessRunnability and to the person's   //
   // own permission: the list names, it grants nothing                    //
   //////////////////////////////////////////////////////////////////////////
   private Set<String> reviewedProcesses;
   private String                ownerSecurityKeyType       = DEFAULT_OWNER_KEY_TYPE;
   private String                shortcut                   = DEFAULT_SHORTCUT;
   private Set<String> allowedScheduledCredentialEnvNames = new LinkedHashSet<>();
   private String scheduledTasksSchedulerName;

   private String                retentionSchedulerName;
   private Boolean               registerRoutes             = true;
   private Map<String, ModelPricing> pricing                = ModelPricing.defaults();

   private Set<String>               hiddenWidgetNames        = new LinkedHashSet<>();
   private Set<String>               allowedWidgetNames       = new LinkedHashSet<>();
   private Map<String, Set<String>>  widgetTables             = new LinkedHashMap<>();

   private Boolean                          fileReading      = false;
   private Map<String, AssistantFileSource> fileSources      = new LinkedHashMap<>();
   private Set<String>                      fileOrigins      = new LinkedHashSet<>();
   private Integer                          fileReadMaxBytes = 2 * 1024 * 1024;
   private Integer                          fileReadMaxChars = 20_000;
   private Integer                          fileFetchSeconds = 20;
   private Integer                          fileParseSeconds = 15;

   ////////////////////////////////////////////////////////////////////////////
   // tools sent with strict: true. Empty by default: Anthropic compiles all //
   // strict schemas of a request into one grammar and refuses the request  //
   // (400 "compiled grammar is too large") with all ten read tools strict. //
   // The kernel validates every input anyway (INVALID_INPUT results).      //
   ////////////////////////////////////////////////////////////////////////////
   private Set<String>               strictToolNames          = new LinkedHashSet<>();

   //////////////////////////////////////////////////////////////////////////
   // UI API: the data tools call /qqq/v1 on this server with the user's   //
   // session. The base URL defaults to 127.0.0.1 and the port the first   //
   // assistant request arrived on. A gateway can be injected (core's      //
   // UiApiInvoker adapter, tests).                                        //
   //////////////////////////////////////////////////////////////////////////
   private String                    uiApiBaseUrl;
   private UiApiGateway              uiApiGateway;
   private com.kingsrook.qbits.assistant.tools.bulkload.BulkLoadRunner bulkLoadRunner;
   @JsonIgnore
   private transient java.util.function.Supplier<List<String>> scheduledDeliveryCheck;
   private Integer                   pendingActionTtlSeconds  = 900;
   private List<String>              customRedactionPatterns  = new ArrayList<>();
   private Integer                   killSwitchPollMillis     = 2000;
   private Set<String>               allowedApiKeyEnvNames    = new LinkedHashSet<>();
   private Set<String>               allowedBaseUrls          = new LinkedHashSet<>();
   private Integer                   providerTestTimeoutSeconds = 30;
   private Integer                   homeMaxRows              = 20000;
   private String                    tablePathPrefix          = "/app";
   private Boolean                   emailExternalApproved    = false;

   private transient MetaDataCustomizerInterface<QTableMetaData> tableMetaDataCustomizer;
   private transient Map<String, AssistantModelProvider>        modelProviders = new LinkedHashMap<>();
   private transient Map<String, AssistantProviderType>         providerTypes  = new LinkedHashMap<>();
   private transient List<ToolFamily>                           toolFamilies   = new ArrayList<>();
   private transient Function<String, String>                   secretResolver = System::getenv;
   private transient Function<String, String>                   emailRecipientResolver;
   private transient AssistantRuntime                           runtime;



   /*******************************************************************************
    ** Collect configuration errors. Never throws; null-safe for a partially
    ** built QInstance.
    *******************************************************************************/
   @Override
   public void validate(QInstance qInstance, List<String> errors)
   {
      if(!StringUtils.hasContent(backendName))
      {
         errors.add("backendName is required for the Assistant QBit");
      }
      else if(qInstance != null && qInstance.getBackends() != null && qInstance.getBackend(backendName) == null)
      {
         errors.add("Backend not found: " + backendName);
      }

      if(!StringUtils.hasContent(providerName))
      {
         errors.add("providerName is required");
      }
      if(!StringUtils.hasContent(ownerSecurityKeyType))
      {
         errors.add("ownerSecurityKeyType is required");
      }

      if(models == null)
      {
         errors.add("models is required");
      }
      else
      {
         models.validate(errors);
      }

      if(budgets != null)
      {
         budgets.validate(errors);
      }
      if(attachments == null)
      {
         errors.add("attachments must not be null.");
      }
      else
      {
         attachments.validate(errors);
      }

      if(defaultExposure == null)
      {
         errors.add("defaultExposure is required");
      }

      requirePositive(errors, "maxToolCallsPerTurn", maxToolCallsPerTurn);
      requireNotNegative(errors, "maxRecordCardsPerTurn", maxRecordCardsPerTurn);
      requireNotNegative(errors, "maxRecordChipsPerTurn", maxRecordChipsPerTurn);
      requireNotNegative(errors, "maxOutputContinuations", maxOutputContinuations);
      requireNotNegative(errors, "minOutputTokensPerRequest", minOutputTokensPerRequest);
      requirePositive(errors, "fileReadMaxBytes", fileReadMaxBytes);
      requirePositive(errors, "fileReadMaxChars", fileReadMaxChars);
      requirePositive(errors, "fileFetchSeconds", fileFetchSeconds);
      requirePositive(errors, "fileParseSeconds", fileParseSeconds);
      for(String origin : fileOrigins == null ? Set.<String>of() : fileOrigins)
      {
         if(FileOrigins.of(origin) == null || !FileOrigins.isBare(origin))
         {
            errors.add("fileOrigins: \"" + origin + "\" is not an origin (https://host or https://host:port, with nothing after it)");
         }
      }
      requirePositive(errors, "maxParallelToolCalls", maxParallelToolCalls);
      requirePositive(errors, "maxRowsToModel", maxRowsToModel);
      requirePositive(errors, "maxCellChars", maxCellChars);
      requirePositive(errors, "maxTurnSeconds", maxTurnSeconds);
      requirePositive(errors, "turnHeartbeatSeconds", turnHeartbeatSeconds);
      requirePositive(errors, "turnLeaseSeconds", turnLeaseSeconds);
      requirePositive(errors, "turnForceFinalizeGraceSeconds", turnForceFinalizeGraceSeconds);
      requirePositive(errors, "shutdownGraceSeconds", shutdownGraceSeconds);
      if(turnHeartbeatSeconds != null && turnLeaseSeconds != null && turnLeaseSeconds < 2 * turnHeartbeatSeconds)
      {
         errors.add("turnLeaseSeconds must be at least twice turnHeartbeatSeconds.");
      }
      if(!"SUPERSEDE".equals(defaultConcurrencyMode) && !"CONCURRENT".equals(defaultConcurrencyMode))
      {
         errors.add("defaultConcurrencyMode must be SUPERSEDE or CONCURRENT.");
      }
      if(turnHeartbeatSeconds != null && turnLeaseSeconds != null && turnHeartbeatSeconds >= turnLeaseSeconds)
      {
         errors.add("turnHeartbeatSeconds must be less than turnLeaseSeconds.");
      }

      requirePositive(errors, "toolCallTimeoutSeconds", toolCallTimeoutSeconds);
      requirePositive(errors, "clientErrorsPerUserPerMinute", clientErrorsPerUserPerMinute);
      requirePositive(errors, "clientErrorWarnPerHour", clientErrorWarnPerHour);
      requirePositive(errors, "maxUserMessageChars", maxUserMessageChars);
      requirePositive(errors, "historyMessageLimit", historyMessageLimit);
      requirePositive(errors, "maxTurnsPerUserPerMinute", maxTurnsPerUserPerMinute);
      requirePositive(errors, "maxConcurrentTurnsPerUser", maxConcurrentTurnsPerUser);
      requirePositive(errors, "conversationRetentionDays", conversationRetentionDays);
      if(hipaaRetentionDays != null)
      {
         requirePositive(errors, "hipaaRetentionDays", hipaaRetentionDays);
      }
      requirePositive(errors, "toolResultRetentionDays", toolResultRetentionDays);
      requirePositive(errors, "approvalRetentionDays", approvalRetentionDays);
      requirePositive(errors, "killSwitchPollMillis", killSwitchPollMillis);
      requirePositive(errors, "providerTestTimeoutSeconds", providerTestTimeoutSeconds);
      requirePositive(errors, "homeMaxRows", homeMaxRows);
      for(String name : allowedScheduledCredentialEnvNames == null ? Set.<String>of() : allowedScheduledCredentialEnvNames)
      {
         if(name == null || !ENV_NAME.matcher(name).matches())
         {
            errors.add("allowedScheduledCredentialEnvNames contains an invalid environment variable name.");
         }
      }
      for(String name : allowedApiKeyEnvNames == null ? Set.<String>of() : allowedApiKeyEnvNames)
      {
         if(name == null || !ENV_NAME.matcher(name).matches())
         {
            errors.add("allowedApiKeyEnvNames: not an environment variable name: " + name);
         }
      }
      for(String pattern : customRedactionPatterns == null ? List.<String>of() : customRedactionPatterns)
      {
         try
         {
            Pattern.compile(pattern);
         }
         catch(RuntimeException e)
         {
            errors.add("customRedactionPatterns: not a valid regular expression: " + pattern);
         }
      }
      if(budgetCostLimitCeilingUsd != null && budgetCostLimitCeilingUsd.signum() <= 0)
      {
         errors.add("budgetCostLimitCeilingUsd must be positive, or null for no ceiling");
      }
      if(policyCacheSeconds == null || policyCacheSeconds < 0)
      {
         errors.add("policyCacheSeconds must not be negative");
      }
      if(defaultTableAccess == null || defaultProcessAccess == null)
      {
         errors.add("defaultTableAccess and defaultProcessAccess are required (NONE, READ or READ_WRITE)");
      }
      if(tableAccess == null || processAccess == null || tableAccess.containsValue(null) || processAccess.containsValue(null))
      {
         errors.add("tableAccess and processAccess must name a mode (NONE, READ or READ_WRITE) for every object they pin");
      }
      if(reviewedProcesses != null && reviewedProcesses.stream().anyMatch(name -> name == null || name.isBlank()))
      {
         errors.add("reviewedProcesses must name a process on every entry");
      }

      if(maxRowsToModel != null && maxRowsToModel > 500)
      {
         errors.add("maxRowsToModel must not exceed 500");
      }
      if(maxParallelToolCalls != null && maxParallelToolCalls > 16)
      {
         errors.add("maxParallelToolCalls must not exceed 16");
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void requirePositive(List<String> errors, String name, Integer value)
   {
      if(value == null || value <= 0)
      {
         errors.add(name + " must be a positive number");
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void requireNotNegative(List<String> errors, String name, Integer value)
   {
      if(value == null || value < 0)
      {
         errors.add(name + " must be zero or a positive number");
      }
   }



   /*******************************************************************************
    ** Enabled by config and not switched off by the QQQ_ASSISTANT_ENABLED
    ** environment variable ("false" disables; anything else leaves config).
    *******************************************************************************/
   @JsonIgnore
   public boolean isEffectivelyEnabled()
   {
      if(!Boolean.TRUE.equals(enabled))
      {
         return (false);
      }
      String env = System.getenv(ENABLED_ENV_VAR);
      return (env == null || !"false".equalsIgnoreCase(env.trim()));
   }



   /*******************************************************************************
    ** Register a model provider under its own name.
    *******************************************************************************/
   public AssistantQBitConfig withModelProvider(AssistantModelProvider provider)
   {
      if(provider != null)
      {
         modelProviders.put(provider.getName(), provider);
      }
      return (this);
   }



   /*******************************************************************************
    ** The provider named by providerName, or null.
    *******************************************************************************/
   @JsonIgnore
   public AssistantModelProvider getActiveModelProvider()
   {
      return (modelProviders == null || providerName == null ? null : modelProviders.get(providerName));
   }



   /*******************************************************************************
    ** All registered providers (read-only view not needed: hosts may add).
    *******************************************************************************/
   @JsonIgnore
   public Map<String, AssistantModelProvider> getModelProviders()
   {
      return (modelProviders);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   public String getDefaultBackendNameForTables()
   {
      return (backendName);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @Override
   @JsonIgnore
   public MetaDataCustomizerInterface<QTableMetaData> getTableMetaDataCustomizer()
   {
      return (tableMetaDataCustomizer);
   }



   /*******************************************************************************
    ** Setter for tableMetaDataCustomizer (e.g. snake_case backend names).
    *******************************************************************************/
   public void setTableMetaDataCustomizer(MetaDataCustomizerInterface<QTableMetaData> tableMetaDataCustomizer)
   {
      this.tableMetaDataCustomizer = tableMetaDataCustomizer;
   }



   /*******************************************************************************
    ** Fluent setter for tableMetaDataCustomizer
    *******************************************************************************/
   public AssistantQBitConfig withTableMetaDataCustomizer(MetaDataCustomizerInterface<QTableMetaData> tableMetaDataCustomizer)
   {
      this.tableMetaDataCustomizer = tableMetaDataCustomizer;
      return (this);
   }



   /*******************************************************************************
    ** The runtime built by the producer (null before production).
    *******************************************************************************/
   @JsonIgnore
   public AssistantRuntime getRuntime()
   {
      return (runtime);
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   public void setRuntime(AssistantRuntime runtime)
   {
      this.runtime = runtime;
   }



   /*******************************************************************************
    ** No secrets live here, but keep logs short.
    *******************************************************************************/
   @Override
   public String toString()
   {
      List<String> parts = new ArrayList<>();
      parts.add("enabled=" + enabled);
      parts.add("backendName=" + backendName);
      parts.add("providerName=" + providerName);
      parts.add("mainModel=" + (models == null ? null : models.getMainModel()));
      parts.add("providers=" + (modelProviders == null ? "[]" : modelProviders.keySet()));
      return ("AssistantQBitConfig{" + String.join(", ", parts) + "}");
   }



   /*******************************************************************************
    ** Getter for enabled
    *******************************************************************************/
   public Boolean getEnabled()
   {
      return (this.enabled);
   }



   /*******************************************************************************
    ** Setter for enabled
    *******************************************************************************/
   public void setEnabled(Boolean enabled)
   {
      this.enabled = enabled;
   }



   /*******************************************************************************
    ** Fluent setter for enabled
    *******************************************************************************/
   public AssistantQBitConfig withEnabled(Boolean enabled)
   {
      this.enabled = enabled;
      return (this);
   }



   /*******************************************************************************
    ** Getter for backendName
    *******************************************************************************/
   public String getBackendName()
   {
      return (this.backendName);
   }



   /*******************************************************************************
    ** Setter for backendName
    *******************************************************************************/
   public void setBackendName(String backendName)
   {
      this.backendName = backendName;
   }



   /*******************************************************************************
    ** Fluent setter for backendName
    *******************************************************************************/
   public AssistantQBitConfig withBackendName(String backendName)
   {
      this.backendName = backendName;
      return (this);
   }



   /*******************************************************************************
    ** Getter for providerName
    *******************************************************************************/
   public String getProviderName()
   {
      return (this.providerName);
   }



   /*******************************************************************************
    ** Setter for providerName
    *******************************************************************************/
   public void setProviderName(String providerName)
   {
      this.providerName = providerName;
   }



   /*******************************************************************************
    ** Fluent setter for providerName
    *******************************************************************************/
   public AssistantQBitConfig withProviderName(String providerName)
   {
      this.providerName = providerName;
      return (this);
   }



   /*******************************************************************************
    ** Getter for models
    *******************************************************************************/
   public AssistantModelRouting getModels()
   {
      return (this.models);
   }



   /*******************************************************************************
    ** Setter for models
    *******************************************************************************/
   public void setModels(AssistantModelRouting models)
   {
      this.models = models;
   }



   /*******************************************************************************
    ** Fluent setter for models
    *******************************************************************************/
   public AssistantQBitConfig withModels(AssistantModelRouting models)
   {
      this.models = models;
      return (this);
   }



   /*******************************************************************************
    ** Getter for defaultExposure
    *******************************************************************************/
   public AiExposure getDefaultExposure()
   {
      return (this.defaultExposure);
   }



   /*******************************************************************************
    ** Setter for defaultExposure
    *******************************************************************************/
   public void setDefaultExposure(AiExposure defaultExposure)
   {
      this.defaultExposure = defaultExposure;
   }



   /*******************************************************************************
    ** Fluent setter for defaultExposure
    *******************************************************************************/
   public AssistantQBitConfig withDefaultExposure(AiExposure defaultExposure)
   {
      this.defaultExposure = defaultExposure;
      return (this);
   }



   /*******************************************************************************
    ** Getter for maxRecordCardsPerTurn: how many cards of single records (the
    ** render of get_record) one answer shows, each record once. Further ones
    ** are left out; the step is still listed. A confirmation card is never
    ** left out. 0 shows none.
    *******************************************************************************/
   public Integer getMaxRecordCardsPerTurn()
   {
      return (this.maxRecordCardsPerTurn);
   }



   /*******************************************************************************
    ** Setter for maxRecordCardsPerTurn
    *******************************************************************************/
   public void setMaxRecordCardsPerTurn(Integer maxRecordCardsPerTurn)
   {
      this.maxRecordCardsPerTurn = maxRecordCardsPerTurn;
   }



   /*******************************************************************************
    ** Fluent setter for maxRecordCardsPerTurn
    *******************************************************************************/
   public AssistantQBitConfig withMaxRecordCardsPerTurn(Integer maxRecordCardsPerTurn)
   {
      this.maxRecordCardsPerTurn = maxRecordCardsPerTurn;
      return (this);
   }



   /*******************************************************************************
    ** Getter for maxRecordChipsPerTurn: how many record links (chips) one
    ** answer shows, each record once. Further ones are left out.
    *******************************************************************************/
   public Integer getMaxRecordChipsPerTurn()
   {
      return (this.maxRecordChipsPerTurn);
   }



   /*******************************************************************************
    ** Setter for maxRecordChipsPerTurn
    *******************************************************************************/
   public void setMaxRecordChipsPerTurn(Integer maxRecordChipsPerTurn)
   {
      this.maxRecordChipsPerTurn = maxRecordChipsPerTurn;
   }



   /*******************************************************************************
    ** Fluent setter for maxRecordChipsPerTurn
    *******************************************************************************/
   public AssistantQBitConfig withMaxRecordChipsPerTurn(Integer maxRecordChipsPerTurn)
   {
      this.maxRecordChipsPerTurn = maxRecordChipsPerTurn;
      return (this);
   }



   /*******************************************************************************
    ** Getter for maxOutputContinuations: how many times in one answer the
    ** assistant goes on by itself after a reply stopped at the output ceiling
    ** (each is a model call like any other: the spending limit, the kill
    ** switch and the time limit of the answer all apply). After that the
    ** answer ends as INCOMPLETE and the person says "continue". 0: never by
    ** itself.
    *******************************************************************************/
   public Integer getMaxOutputContinuations()
   {
      return (this.maxOutputContinuations);
   }



   /*******************************************************************************
    ** Setter for maxOutputContinuations
    *******************************************************************************/
   public void setMaxOutputContinuations(Integer maxOutputContinuations)
   {
      this.maxOutputContinuations = maxOutputContinuations;
   }



   /*******************************************************************************
    ** Fluent setter for maxOutputContinuations
    *******************************************************************************/
   public AssistantQBitConfig withMaxOutputContinuations(Integer maxOutputContinuations)
   {
      this.maxOutputContinuations = maxOutputContinuations;
      return (this);
   }



   /*******************************************************************************
    ** Getter for minOutputTokensPerRequest: the floor under what a provider's
    ** row may lower the output ceiling of one reply to (the row's "max output
    ** tokens per request"). A row below it is read as this floor, or as the
    ** configured ceiling (models.mainMaxOutputTokens) when that is lower. 0:
    ** no floor.
    *******************************************************************************/
   public Integer getMinOutputTokensPerRequest()
   {
      return (this.minOutputTokensPerRequest);
   }



   /*******************************************************************************
    ** Setter for minOutputTokensPerRequest
    *******************************************************************************/
   public void setMinOutputTokensPerRequest(Integer minOutputTokensPerRequest)
   {
      this.minOutputTokensPerRequest = minOutputTokensPerRequest;
   }



   /*******************************************************************************
    ** Fluent setter for minOutputTokensPerRequest
    *******************************************************************************/
   public AssistantQBitConfig withMinOutputTokensPerRequest(Integer minOutputTokensPerRequest)
   {
      this.minOutputTokensPerRequest = minOutputTokensPerRequest;
      return (this);
   }



   /*******************************************************************************
    ** Getter for maxToolCallsPerTurn
    *******************************************************************************/
   public Integer getMaxToolCallsPerTurn()
   {
      return (this.maxToolCallsPerTurn);
   }



   /*******************************************************************************
    ** Setter for maxToolCallsPerTurn
    *******************************************************************************/
   public void setMaxToolCallsPerTurn(Integer maxToolCallsPerTurn)
   {
      this.maxToolCallsPerTurn = maxToolCallsPerTurn;
   }



   /*******************************************************************************
    ** Fluent setter for maxToolCallsPerTurn
    *******************************************************************************/
   public AssistantQBitConfig withMaxToolCallsPerTurn(Integer maxToolCallsPerTurn)
   {
      this.maxToolCallsPerTurn = maxToolCallsPerTurn;
      return (this);
   }



   /*******************************************************************************
    ** Getter for maxParallelToolCalls
    *******************************************************************************/
   public Integer getMaxParallelToolCalls()
   {
      return (this.maxParallelToolCalls);
   }



   /*******************************************************************************
    ** Setter for maxParallelToolCalls
    *******************************************************************************/
   public void setMaxParallelToolCalls(Integer maxParallelToolCalls)
   {
      this.maxParallelToolCalls = maxParallelToolCalls;
   }



   /*******************************************************************************
    ** Fluent setter for maxParallelToolCalls
    *******************************************************************************/
   public AssistantQBitConfig withMaxParallelToolCalls(Integer maxParallelToolCalls)
   {
      this.maxParallelToolCalls = maxParallelToolCalls;
      return (this);
   }



   /*******************************************************************************
    ** Getter for maxRowsToModel
    *******************************************************************************/
   public Integer getMaxRowsToModel()
   {
      return (this.maxRowsToModel);
   }



   /*******************************************************************************
    ** Setter for maxRowsToModel
    *******************************************************************************/
   public void setMaxRowsToModel(Integer maxRowsToModel)
   {
      this.maxRowsToModel = maxRowsToModel;
   }



   /*******************************************************************************
    ** Fluent setter for maxRowsToModel
    *******************************************************************************/
   public AssistantQBitConfig withMaxRowsToModel(Integer maxRowsToModel)
   {
      this.maxRowsToModel = maxRowsToModel;
      return (this);
   }



   /*******************************************************************************
    ** Getter for maxCellChars
    *******************************************************************************/
   public Integer getMaxCellChars()
   {
      return (this.maxCellChars);
   }



   /*******************************************************************************
    ** Setter for maxCellChars
    *******************************************************************************/
   public void setMaxCellChars(Integer maxCellChars)
   {
      this.maxCellChars = maxCellChars;
   }



   /*******************************************************************************
    ** Fluent setter for maxCellChars
    *******************************************************************************/
   public AssistantQBitConfig withMaxCellChars(Integer maxCellChars)
   {
      this.maxCellChars = maxCellChars;
      return (this);
   }



   /*******************************************************************************
    ** Getter for maxTurnSeconds
    *******************************************************************************/
   public Integer getMaxTurnSeconds()
   {
      return (this.maxTurnSeconds);
   }



   /*******************************************************************************
    ** Setter for maxTurnSeconds
    *******************************************************************************/
   public void setMaxTurnSeconds(Integer maxTurnSeconds)
   {
      this.maxTurnSeconds = maxTurnSeconds;
   }



   /*******************************************************************************
    ** Fluent setter for maxTurnSeconds
    *******************************************************************************/
   public AssistantQBitConfig withMaxTurnSeconds(Integer maxTurnSeconds)
   {
      this.maxTurnSeconds = maxTurnSeconds;
      return (this);
   }



   /*******************************************************************************
    ** Getter for toolCallTimeoutSeconds (how long one tool call may run before it gets an error result; default 60)
    *******************************************************************************/
   public Integer getToolCallTimeoutSeconds()
   {
      return (this.toolCallTimeoutSeconds);
   }



   /*******************************************************************************
    ** Setter for toolCallTimeoutSeconds
    *******************************************************************************/
   public void setToolCallTimeoutSeconds(Integer toolCallTimeoutSeconds)
   {
      this.toolCallTimeoutSeconds = toolCallTimeoutSeconds;
   }



   /*******************************************************************************
    ** Fluent setter for toolCallTimeoutSeconds
    *******************************************************************************/
   public AssistantQBitConfig withToolCallTimeoutSeconds(Integer toolCallTimeoutSeconds)
   {
      this.toolCallTimeoutSeconds = toolCallTimeoutSeconds;
      return (this);
   }



   /*******************************************************************************
    ** Getter for clientErrorsPerUserPerMinute (client error reports accepted per user and minute; more are acknowledged but dropped; default 30)
    *******************************************************************************/
   public Integer getClientErrorsPerUserPerMinute()
   {
      return (this.clientErrorsPerUserPerMinute);
   }



   /*******************************************************************************
    ** Setter for clientErrorsPerUserPerMinute
    *******************************************************************************/
   public void setClientErrorsPerUserPerMinute(Integer clientErrorsPerUserPerMinute)
   {
      this.clientErrorsPerUserPerMinute = clientErrorsPerUserPerMinute;
   }



   /*******************************************************************************
    ** Fluent setter for clientErrorsPerUserPerMinute
    *******************************************************************************/
   public AssistantQBitConfig withClientErrorsPerUserPerMinute(Integer clientErrorsPerUserPerMinute)
   {
      this.clientErrorsPerUserPerMinute = clientErrorsPerUserPerMinute;
      return (this);
   }



   /*******************************************************************************
    ** Getter for clientErrorWarnPerHour (client error reports in the last hour at which the health check warns; default 20)
    *******************************************************************************/
   public Integer getClientErrorWarnPerHour()
   {
      return (this.clientErrorWarnPerHour);
   }



   /*******************************************************************************
    ** Setter for clientErrorWarnPerHour
    *******************************************************************************/
   public void setClientErrorWarnPerHour(Integer clientErrorWarnPerHour)
   {
      this.clientErrorWarnPerHour = clientErrorWarnPerHour;
   }



   /*******************************************************************************
    ** Fluent setter for clientErrorWarnPerHour
    *******************************************************************************/
   public AssistantQBitConfig withClientErrorWarnPerHour(Integer clientErrorWarnPerHour)
   {
      this.clientErrorWarnPerHour = clientErrorWarnPerHour;
      return (this);
   }



   /*******************************************************************************
    ** Getter for maxUserMessageChars
    *******************************************************************************/
   public Integer getMaxUserMessageChars()
   {
      return (this.maxUserMessageChars);
   }



   /*******************************************************************************
    ** Setter for maxUserMessageChars
    *******************************************************************************/
   public void setMaxUserMessageChars(Integer maxUserMessageChars)
   {
      this.maxUserMessageChars = maxUserMessageChars;
   }



   /*******************************************************************************
    ** Fluent setter for maxUserMessageChars
    *******************************************************************************/
   public AssistantQBitConfig withMaxUserMessageChars(Integer maxUserMessageChars)
   {
      this.maxUserMessageChars = maxUserMessageChars;
      return (this);
   }



   /*******************************************************************************
    ** Getter for historyMessageLimit
    *******************************************************************************/
   public Integer getHistoryMessageLimit()
   {
      return (this.historyMessageLimit);
   }



   /*******************************************************************************
    ** Setter for historyMessageLimit
    *******************************************************************************/
   public void setHistoryMessageLimit(Integer historyMessageLimit)
   {
      this.historyMessageLimit = historyMessageLimit;
   }



   /*******************************************************************************
    ** Fluent setter for historyMessageLimit
    *******************************************************************************/
   public AssistantQBitConfig withHistoryMessageLimit(Integer historyMessageLimit)
   {
      this.historyMessageLimit = historyMessageLimit;
      return (this);
   }



   /*******************************************************************************
    ** Getter for attachments (limits for files attached in the panel).
    *******************************************************************************/
   public AssistantAttachments getAttachments()
   {
      return (this.attachments);
   }



   /*******************************************************************************
    ** Setter for attachments
    *******************************************************************************/
   public void setAttachments(AssistantAttachments attachments)
   {
      this.attachments = attachments;
   }



   /*******************************************************************************
    ** Fluent setter for attachments
    *******************************************************************************/
   public AssistantQBitConfig withAttachments(AssistantAttachments attachments)
   {
      this.attachments = attachments;
      return (this);
   }



   /*******************************************************************************
    ** Getter for budgets
    *******************************************************************************/
   public AssistantBudgets getBudgets()
   {
      return (this.budgets);
   }



   /*******************************************************************************
    ** Setter for budgets
    *******************************************************************************/
   public void setBudgets(AssistantBudgets budgets)
   {
      this.budgets = budgets;
   }



   /*******************************************************************************
    ** Fluent setter for budgets
    *******************************************************************************/
   public AssistantQBitConfig withBudgets(AssistantBudgets budgets)
   {
      this.budgets = budgets;
      return (this);
   }



   /*******************************************************************************
    ** Getter for maxTurnsPerUserPerMinute
    *******************************************************************************/
   public Integer getMaxTurnsPerUserPerMinute()
   {
      return (this.maxTurnsPerUserPerMinute);
   }



   /*******************************************************************************
    ** Setter for maxTurnsPerUserPerMinute
    *******************************************************************************/
   public void setMaxTurnsPerUserPerMinute(Integer maxTurnsPerUserPerMinute)
   {
      this.maxTurnsPerUserPerMinute = maxTurnsPerUserPerMinute;
   }



   /*******************************************************************************
    ** Fluent setter for maxTurnsPerUserPerMinute
    *******************************************************************************/
   public AssistantQBitConfig withMaxTurnsPerUserPerMinute(Integer maxTurnsPerUserPerMinute)
   {
      this.maxTurnsPerUserPerMinute = maxTurnsPerUserPerMinute;
      return (this);
   }



   /*******************************************************************************
    ** Getter for maxConcurrentTurnsPerUser
    *******************************************************************************/
   public Integer getMaxConcurrentTurnsPerUser()
   {
      return (this.maxConcurrentTurnsPerUser);
   }



   /*******************************************************************************
    ** Setter for maxConcurrentTurnsPerUser
    *******************************************************************************/
   public void setMaxConcurrentTurnsPerUser(Integer maxConcurrentTurnsPerUser)
   {
      this.maxConcurrentTurnsPerUser = maxConcurrentTurnsPerUser;
   }



   /*******************************************************************************
    ** Fluent setter for maxConcurrentTurnsPerUser
    *******************************************************************************/
   public AssistantQBitConfig withMaxConcurrentTurnsPerUser(Integer maxConcurrentTurnsPerUser)
   {
      this.maxConcurrentTurnsPerUser = maxConcurrentTurnsPerUser;
      return (this);
   }



   /*******************************************************************************
    ** Getter for conversationRetentionDays
    *******************************************************************************/
   public Integer getConversationRetentionDays()
   {
      return (this.conversationRetentionDays);
   }



   /*******************************************************************************
    ** Setter for conversationRetentionDays
    *******************************************************************************/
   public void setConversationRetentionDays(Integer conversationRetentionDays)
   {
      this.conversationRetentionDays = conversationRetentionDays;
   }



   /*******************************************************************************
    ** Fluent setter for conversationRetentionDays
    *******************************************************************************/
   public AssistantQBitConfig withConversationRetentionDays(Integer conversationRetentionDays)
   {
      this.conversationRetentionDays = conversationRetentionDays;
      return (this);
   }



   /*******************************************************************************
    ** Getter for toolResultRetentionDays
    *******************************************************************************/
   public Integer getToolResultRetentionDays()
   {
      return (this.toolResultRetentionDays);
   }



   /*******************************************************************************
    ** Setter for toolResultRetentionDays
    *******************************************************************************/
   public void setToolResultRetentionDays(Integer toolResultRetentionDays)
   {
      this.toolResultRetentionDays = toolResultRetentionDays;
   }



   /*******************************************************************************
    ** Fluent setter for toolResultRetentionDays
    *******************************************************************************/
   public AssistantQBitConfig withToolResultRetentionDays(Integer toolResultRetentionDays)
   {
      this.toolResultRetentionDays = toolResultRetentionDays;
      return (this);
   }



   /*******************************************************************************
    ** Getter for approvalRetentionDays
    *******************************************************************************/
   public Integer getApprovalRetentionDays()
   {
      return (this.approvalRetentionDays);
   }



   /*******************************************************************************
    ** Setter for approvalRetentionDays
    *******************************************************************************/
   public void setApprovalRetentionDays(Integer approvalRetentionDays)
   {
      this.approvalRetentionDays = approvalRetentionDays;
   }



   /*******************************************************************************
    ** Fluent setter for approvalRetentionDays
    *******************************************************************************/
   public AssistantQBitConfig withApprovalRetentionDays(Integer approvalRetentionDays)
   {
      this.approvalRetentionDays = approvalRetentionDays;
      return (this);
   }



   /*******************************************************************************
    ** Getter for budgetCostLimitCeilingUsd
    *******************************************************************************/
   public BigDecimal getBudgetCostLimitCeilingUsd()
   {
      return (this.budgetCostLimitCeilingUsd);
   }



   /*******************************************************************************
    ** Setter for budgetCostLimitCeilingUsd
    *******************************************************************************/
   public void setBudgetCostLimitCeilingUsd(BigDecimal budgetCostLimitCeilingUsd)
   {
      this.budgetCostLimitCeilingUsd = budgetCostLimitCeilingUsd;
   }



   /*******************************************************************************
    ** The most US dollars an administrator may save as the limit of one cost
    ** budget (Assistant > Budgets), for one period. A larger number is refused
    ** when the budget is saved, so a slip of the keyboard cannot remove the
    ** limit in effect. Default 1,000,000; null removes the ceiling.
    *******************************************************************************/
   public AssistantQBitConfig withBudgetCostLimitCeilingUsd(BigDecimal budgetCostLimitCeilingUsd)
   {
      this.budgetCostLimitCeilingUsd = budgetCostLimitCeilingUsd;
      return (this);
   }



   /*******************************************************************************
    ** Getter for policyCacheSeconds
    *******************************************************************************/
   public Integer getPolicyCacheSeconds()
   {
      return (this.policyCacheSeconds);
   }



   /*******************************************************************************
    ** Setter for policyCacheSeconds
    *******************************************************************************/
   public void setPolicyCacheSeconds(Integer policyCacheSeconds)
   {
      this.policyCacheSeconds = policyCacheSeconds;
   }



   /*******************************************************************************
    ** Fluent setter for policyCacheSeconds
    *******************************************************************************/
   public AssistantQBitConfig withPolicyCacheSeconds(Integer policyCacheSeconds)
   {
      this.policyCacheSeconds = policyCacheSeconds;
      return (this);
   }



   /*******************************************************************************
    ** Getter for ownerSecurityKeyType
    *******************************************************************************/
   public String getOwnerSecurityKeyType()
   {
      return (this.ownerSecurityKeyType);
   }



   /*******************************************************************************
    ** Setter for ownerSecurityKeyType
    *******************************************************************************/
   public void setOwnerSecurityKeyType(String ownerSecurityKeyType)
   {
      this.ownerSecurityKeyType = ownerSecurityKeyType;
   }



   /*******************************************************************************
    ** Fluent setter for ownerSecurityKeyType
    *******************************************************************************/
   public AssistantQBitConfig withOwnerSecurityKeyType(String ownerSecurityKeyType)
   {
      this.ownerSecurityKeyType = ownerSecurityKeyType;
      return (this);
   }



   /*******************************************************************************
    ** Getter for shortcut
    *******************************************************************************/
   public String getShortcut()
   {
      return (this.shortcut);
   }



   /*******************************************************************************
    ** Setter for shortcut
    *******************************************************************************/
   public void setShortcut(String shortcut)
   {
      this.shortcut = shortcut;
   }



   /*******************************************************************************
    ** Fluent setter for shortcut
    *******************************************************************************/
   public AssistantQBitConfig withShortcut(String shortcut)
   {
      this.shortcut = shortcut;
      return (this);
   }



   /*******************************************************************************
    ** Getter for retentionSchedulerName
    *******************************************************************************/
   public String getRetentionSchedulerName()
   {
      return (this.retentionSchedulerName);
   }



   /*******************************************************************************
    ** Setter for retentionSchedulerName
    *******************************************************************************/
   public void setRetentionSchedulerName(String retentionSchedulerName)
   {
      this.retentionSchedulerName = retentionSchedulerName;
   }



   /*******************************************************************************
    ** Fluent setter for retentionSchedulerName
    *******************************************************************************/
   public AssistantQBitConfig withRetentionSchedulerName(String retentionSchedulerName)
   {
      this.retentionSchedulerName = retentionSchedulerName;
      return (this);
   }



   /*******************************************************************************
    ** Getter for registerRoutes
    *******************************************************************************/
   public Boolean getRegisterRoutes()
   {
      return (this.registerRoutes);
   }



   /*******************************************************************************
    ** Setter for registerRoutes
    *******************************************************************************/
   public void setRegisterRoutes(Boolean registerRoutes)
   {
      this.registerRoutes = registerRoutes;
   }



   /*******************************************************************************
    ** Fluent setter for registerRoutes
    *******************************************************************************/
   public AssistantQBitConfig withRegisterRoutes(Boolean registerRoutes)
   {
      this.registerRoutes = registerRoutes;
      return (this);
   }



   /*******************************************************************************
    ** Getter for pricing
    *******************************************************************************/
   public Map<String, ModelPricing> getPricing()
   {
      return (this.pricing);
   }



   /*******************************************************************************
    ** Setter for pricing
    *******************************************************************************/
   public void setPricing(Map<String, ModelPricing> pricing)
   {
      this.pricing = pricing;
   }



   /*******************************************************************************
    ** Fluent setter for pricing
    *******************************************************************************/
   public AssistantQBitConfig withPricing(Map<String, ModelPricing> pricing)
   {
      this.pricing = pricing;
      return (this);
   }



   /*******************************************************************************
    ** Getter for hiddenWidgetNames
    *******************************************************************************/
   public Set<String> getHiddenWidgetNames()
   {
      return (this.hiddenWidgetNames);
   }



   /*******************************************************************************
    ** Setter for hiddenWidgetNames
    *******************************************************************************/
   public void setHiddenWidgetNames(Set<String> hiddenWidgetNames)
   {
      this.hiddenWidgetNames = hiddenWidgetNames;
   }



   /*******************************************************************************
    ** Fluent setter for hiddenWidgetNames
    *******************************************************************************/
   public AssistantQBitConfig withHiddenWidgetNames(Set<String> hiddenWidgetNames)
   {
      this.hiddenWidgetNames = hiddenWidgetNames;
      return (this);
   }



   /*******************************************************************************
    ** Getter for uiApiBaseUrl (this server's root URL for loopback UI API calls)
    *******************************************************************************/
   public String getUiApiBaseUrl()
   {
      return (this.uiApiBaseUrl);
   }



   /*******************************************************************************
    ** Setter for uiApiBaseUrl
    *******************************************************************************/
   public void setUiApiBaseUrl(String uiApiBaseUrl)
   {
      this.uiApiBaseUrl = uiApiBaseUrl;
   }



   /*******************************************************************************
    ** Fluent setter for uiApiBaseUrl
    *******************************************************************************/
   public AssistantQBitConfig withUiApiBaseUrl(String uiApiBaseUrl)
   {
      this.uiApiBaseUrl = uiApiBaseUrl;
      return (this);
   }



   /*******************************************************************************
    ** Getter for scheduledDeliveryCheck: the host's answer to "could a scheduled
    ** analysis run and be emailed here?", as the list of what is missing, in
    ** words a user can read (empty: nothing is missing). The assistant refuses
    ** to propose a schedule while the list is not empty, and says why. Null: only
    ** what the instance itself shows is checked (a schedule table and a
    ** scheduler that runs the schedules).
    *******************************************************************************/
   @JsonIgnore
   public java.util.function.Supplier<List<String>> getScheduledDeliveryCheck()
   {
      return (this.scheduledDeliveryCheck);
   }



   /*******************************************************************************
    ** Setter for scheduledDeliveryCheck
    *******************************************************************************/
   public void setScheduledDeliveryCheck(java.util.function.Supplier<List<String>> scheduledDeliveryCheck)
   {
      this.scheduledDeliveryCheck = scheduledDeliveryCheck;
   }



   /*******************************************************************************
    ** Fluent setter for scheduledDeliveryCheck
    *******************************************************************************/
   public AssistantQBitConfig withScheduledDeliveryCheck(java.util.function.Supplier<List<String>> scheduledDeliveryCheck)
   {
      this.scheduledDeliveryCheck = scheduledDeliveryCheck;
      return (this);
   }



   /*******************************************************************************
    ** Getter for bulkLoadRunner (null: the durable jobs launch,
    ** JobsLaunchBulkLoadRunner) - how bulk_load_run starts a load.
    *******************************************************************************/
   public com.kingsrook.qbits.assistant.tools.bulkload.BulkLoadRunner getBulkLoadRunner()
   {
      return (this.bulkLoadRunner);
   }



   /*******************************************************************************
    ** Setter for bulkLoadRunner
    *******************************************************************************/
   public void setBulkLoadRunner(com.kingsrook.qbits.assistant.tools.bulkload.BulkLoadRunner bulkLoadRunner)
   {
      this.bulkLoadRunner = bulkLoadRunner;
   }



   /*******************************************************************************
    ** Fluent setter for bulkLoadRunner
    *******************************************************************************/
   public AssistantQBitConfig withBulkLoadRunner(com.kingsrook.qbits.assistant.tools.bulkload.BulkLoadRunner bulkLoadRunner)
   {
      this.bulkLoadRunner = bulkLoadRunner;
      return (this);
   }



   /*******************************************************************************
    ** Getter for uiApiGateway (null: the loopback stand-in)
    *******************************************************************************/
   public UiApiGateway getUiApiGateway()
   {
      return (this.uiApiGateway);
   }



   /*******************************************************************************
    ** Setter for uiApiGateway
    *******************************************************************************/
   public void setUiApiGateway(UiApiGateway uiApiGateway)
   {
      this.uiApiGateway = uiApiGateway;
   }



   /*******************************************************************************
    ** Fluent setter for uiApiGateway
    *******************************************************************************/
   public AssistantQBitConfig withUiApiGateway(UiApiGateway uiApiGateway)
   {
      this.uiApiGateway = uiApiGateway;
      return (this);
   }



   /*******************************************************************************
    ** Getter for pendingActionTtlSeconds (how long a proposed write waits for confirmation)
    *******************************************************************************/
   public Integer getPendingActionTtlSeconds()
   {
      return (this.pendingActionTtlSeconds);
   }



   /*******************************************************************************
    ** Setter for pendingActionTtlSeconds
    *******************************************************************************/
   public void setPendingActionTtlSeconds(Integer pendingActionTtlSeconds)
   {
      this.pendingActionTtlSeconds = pendingActionTtlSeconds;
   }



   /*******************************************************************************
    ** Fluent setter for pendingActionTtlSeconds
    *******************************************************************************/
   public AssistantQBitConfig withPendingActionTtlSeconds(Integer pendingActionTtlSeconds)
   {
      this.pendingActionTtlSeconds = pendingActionTtlSeconds;
      return (this);
   }



   /*******************************************************************************
    ** Getter for strictToolNames: the tools sent with strict schema adherence
    ** (empty by default; see the field comment).
    *******************************************************************************/
   public Set<String> getStrictToolNames()
   {
      return (this.strictToolNames);
   }



   /*******************************************************************************
    ** Setter for strictToolNames
    *******************************************************************************/
   public void setStrictToolNames(Set<String> strictToolNames)
   {
      this.strictToolNames = strictToolNames;
   }



   /*******************************************************************************
    ** Fluent setter for strictToolNames
    *******************************************************************************/
   public AssistantQBitConfig withStrictToolNames(Set<String> strictToolNames)
   {
      this.strictToolNames = strictToolNames;
      return (this);
   }



   /*******************************************************************************
    ** Getter for allowedWidgetNames
    *******************************************************************************/
   public Set<String> getAllowedWidgetNames()
   {
      return (this.allowedWidgetNames);
   }



   /*******************************************************************************
    ** Setter for allowedWidgetNames
    *******************************************************************************/
   public void setAllowedWidgetNames(Set<String> allowedWidgetNames)
   {
      this.allowedWidgetNames = allowedWidgetNames;
   }



   /*******************************************************************************
    ** Fluent setter for allowedWidgetNames: the dashboard widgets render_widget
    ** may render. A widget that is not named here is refused, whoever asks
    ** (the list is empty by default, so no widget is renderable until a host
    ** names one). Naming a widget here is not enough: it is rendered only once
    ** the tables it reads are declared too ({@link #withWidgetTables}).
    *******************************************************************************/
   public AssistantQBitConfig withAllowedWidgetNames(Set<String> allowedWidgetNames)
   {
      this.allowedWidgetNames = allowedWidgetNames;
      return (this);
   }



   /*******************************************************************************
    ** Getter for widgetTables
    *******************************************************************************/
   public Map<String, Set<String>> getWidgetTables()
   {
      return (this.widgetTables);
   }



   /*******************************************************************************
    ** Setter for widgetTables
    *******************************************************************************/
   public void setWidgetTables(Map<String, Set<String>> widgetTables)
   {
      this.widgetTables = widgetTables;
   }



   /*******************************************************************************
    ** Declare the tables an allowed widget reads. The renderer of a widget is
    ** code of the application: the assistant cannot see which tables it reads,
    ** so the host says so here, for every widget it allows. An allowed widget
    ** with no declaration is not rendered. A declared one is rendered through
    ** the assistant only while every one of its tables may be read by the
    ** assistant (data access not NONE: the code default, a pin, a row of an
    ** administrator, a table kept from AI by its metadata, the tables of the
    ** assistant itself) and by the signed-in person (the application is asked
    ** as them). A widget that shows nothing of any table is declared with an
    ** empty set, which is the host saying exactly that.
    *******************************************************************************/
   public AssistantQBitConfig withWidgetTables(String widgetName, Set<String> tableNames)
   {
      if(this.widgetTables == null)
      {
         this.widgetTables = new LinkedHashMap<>();
      }
      this.widgetTables.put(widgetName, tableNames == null ? Set.of() : new LinkedHashSet<>(tableNames));
      return (this);
   }



   /*******************************************************************************
    ** Getter for fileReading: whether the assistant may read the files of every
    ** table it may read (see {@link #withFileReading}).
    *******************************************************************************/
   public Boolean getFileReading()
   {
      return (this.fileReading);
   }



   /*******************************************************************************
    ** Setter for fileReading
    *******************************************************************************/
   public void setFileReading(Boolean fileReading)
   {
      this.fileReading = fileReading;
   }



   /*******************************************************************************
    ** Turn reading the content of files on for every table the assistant may
    ** read (false by default). Until a host turns it on, here or for single
    ** tables ({@link #withFileSource}), the assistant reads no file: the tool
    ** is not offered, and an upgrade changes nothing a model can see. With it
    ** on, a file a record holds (a BLOB field, a field with a file-download
    ** adornment) is read for a person who may read the record, within the
    ** assistant's data access and field exposure. A table whose rows name
    ** another record (an attachment table) is still read only when the host
    ** declared what its rows are attached to.
    *******************************************************************************/
   public AssistantQBitConfig withFileReading(Boolean fileReading)
   {
      this.fileReading = fileReading;
      return (this);
   }



   /*******************************************************************************
    ** Getter for fileSources: the tables whose files the host let the assistant
    ** read, with what the host said of them, by table name (see
    ** {@link #withFileSource}).
    *******************************************************************************/
   public Map<String, AssistantFileSource> getFileSources()
   {
      return (this.fileSources);
   }



   /*******************************************************************************
    ** Setter for fileSources
    *******************************************************************************/
   public void setFileSources(Map<String, AssistantFileSource> fileSources)
   {
      this.fileSources = fileSources;
   }



   /*******************************************************************************
    ** Let the assistant read the files of one table, and say what the table's
    ** metadata does not: what a row is attached to (for an attachment table
    ** this is required: see {@link AssistantFileSource}), the fields that hold
    ** the file's name, media type and size, and which field is the file when
    ** it has no file-download adornment and is not a BLOB.
    *******************************************************************************/
   public AssistantQBitConfig withFileSource(AssistantFileSource fileSource)
   {
      if(this.fileSources == null)
      {
         this.fileSources = new LinkedHashMap<>();
      }
      this.fileSources.put(fileSource.getTableName(), fileSource);
      return (this);
   }



   /*******************************************************************************
    ** Getter for fileOrigins: where the assistant may fetch a file from when
    ** the application keeps it outside itself (see {@link #withFileOrigins}).
    *******************************************************************************/
   public Set<String> getFileOrigins()
   {
      return (this.fileOrigins);
   }



   /*******************************************************************************
    ** Setter for fileOrigins
    *******************************************************************************/
   public void setFileOrigins(Set<String> fileOrigins)
   {
      this.fileOrigins = fileOrigins;
   }



   /*******************************************************************************
    ** Allow the assistant to fetch files from these origins. An origin is a
    ** scheme, a host and a port, with nothing after it:
    ** "https://files.example.com" (port 443), "https://files.example.com:8443".
    ** A file the application keeps in its own database is read through the
    ** application and needs nothing here. A file it keeps elsewhere (an object
    ** store) reaches the person as an address in the record; that address is a
    ** value of a record, so the assistant's server fetches it only from an
    ** origin named here, with no credentials, no redirect and one deadline for
    ** the whole fetch. None by default: such a file is then not read. Only
    ** https, unless an http origin is listed on purpose (local development).
    *******************************************************************************/
   public AssistantQBitConfig withFileOrigins(String... origins)
   {
      if(this.fileOrigins == null)
      {
         this.fileOrigins = new LinkedHashSet<>();
      }
      for(String origin : origins)
      {
         this.fileOrigins.add(origin.strip());
      }
      return (this);
   }



   /*******************************************************************************
    ** Getter for fileFetchSeconds: the deadline of fetching one file from
    ** outside the application, for all of it (connecting, the answer and its
    ** body); 20 by default.
    *******************************************************************************/
   public Integer getFileFetchSeconds()
   {
      return (this.fileFetchSeconds);
   }



   /*******************************************************************************
    ** Setter for fileFetchSeconds
    *******************************************************************************/
   public void setFileFetchSeconds(Integer fileFetchSeconds)
   {
      this.fileFetchSeconds = fileFetchSeconds;
   }



   /*******************************************************************************
    ** Fluent setter for fileFetchSeconds
    *******************************************************************************/
   public AssistantQBitConfig withFileFetchSeconds(Integer fileFetchSeconds)
   {
      this.fileFetchSeconds = fileFetchSeconds;
      return (this);
   }



   /*******************************************************************************
    ** Getter for fileParseSeconds: how long taking the text out of a PDF or a
    ** workbook may take before the file is reported as not read; 15 by default.
    *******************************************************************************/
   public Integer getFileParseSeconds()
   {
      return (this.fileParseSeconds);
   }



   /*******************************************************************************
    ** Setter for fileParseSeconds
    *******************************************************************************/
   public void setFileParseSeconds(Integer fileParseSeconds)
   {
      this.fileParseSeconds = fileParseSeconds;
   }



   /*******************************************************************************
    ** Fluent setter for fileParseSeconds
    *******************************************************************************/
   public AssistantQBitConfig withFileParseSeconds(Integer fileParseSeconds)
   {
      this.fileParseSeconds = fileParseSeconds;
      return (this);
   }



   /*******************************************************************************
    ** Getter for fileReadMaxBytes: the most bytes of a file the assistant
    ** fetches to read it (2 MB by default). A text file larger than this is
    ** read up to here and the answer says so; a PDF or a workbook larger than
    ** this is not read.
    *******************************************************************************/
   public Integer getFileReadMaxBytes()
   {
      return (this.fileReadMaxBytes);
   }



   /*******************************************************************************
    ** Setter for fileReadMaxBytes
    *******************************************************************************/
   public void setFileReadMaxBytes(Integer fileReadMaxBytes)
   {
      this.fileReadMaxBytes = fileReadMaxBytes;
   }



   /*******************************************************************************
    ** Fluent setter for fileReadMaxBytes
    *******************************************************************************/
   public AssistantQBitConfig withFileReadMaxBytes(Integer fileReadMaxBytes)
   {
      this.fileReadMaxBytes = fileReadMaxBytes;
      return (this);
   }



   /*******************************************************************************
    ** Getter for fileReadMaxChars: the most characters of a file one tool
    ** result carries (20,000 by default). A longer file is read in parts.
    *******************************************************************************/
   public Integer getFileReadMaxChars()
   {
      return (this.fileReadMaxChars);
   }



   /*******************************************************************************
    ** Setter for fileReadMaxChars
    *******************************************************************************/
   public void setFileReadMaxChars(Integer fileReadMaxChars)
   {
      this.fileReadMaxChars = fileReadMaxChars;
   }



   /*******************************************************************************
    ** Fluent setter for fileReadMaxChars
    *******************************************************************************/
   public AssistantQBitConfig withFileReadMaxChars(Integer fileReadMaxChars)
   {
      this.fileReadMaxChars = fileReadMaxChars;
      return (this);
   }



   /*******************************************************************************
    ** Getter for customRedactionPatterns
    *******************************************************************************/
   public List<String> getCustomRedactionPatterns()
   {
      return (this.customRedactionPatterns);
   }



   /*******************************************************************************
    ** Setter for customRedactionPatterns
    *******************************************************************************/
   public void setCustomRedactionPatterns(List<String> customRedactionPatterns)
   {
      this.customRedactionPatterns = customRedactionPatterns;
   }



   /*******************************************************************************
    ** Fluent setter for customRedactionPatterns
    *******************************************************************************/
   public AssistantQBitConfig withCustomRedactionPatterns(List<String> customRedactionPatterns)
   {
      this.customRedactionPatterns = customRedactionPatterns;
      return (this);
   }



   /*******************************************************************************
    ** Getter for killSwitchPollMillis
    *******************************************************************************/
   public Integer getKillSwitchPollMillis()
   {
      return (this.killSwitchPollMillis);
   }



   /*******************************************************************************
    ** Setter for killSwitchPollMillis
    *******************************************************************************/
   public void setKillSwitchPollMillis(Integer killSwitchPollMillis)
   {
      this.killSwitchPollMillis = killSwitchPollMillis;
   }



   /*******************************************************************************
    ** Fluent setter for killSwitchPollMillis
    *******************************************************************************/
   public AssistantQBitConfig withKillSwitchPollMillis(Integer killSwitchPollMillis)
   {
      this.killSwitchPollMillis = killSwitchPollMillis;
      return (this);
   }



   /*******************************************************************************
    ** Register a provider type for the provider settings table.
    *******************************************************************************/
   public AssistantQBitConfig withProviderType(AssistantProviderType providerType)
   {
      if(providerType != null)
      {
         providerTypes.put(providerType.getType(), providerType);
      }
      return (this);
   }



   /*******************************************************************************
    ** Getter for defaultTableAccess: what the assistant may do with a table that
    ** has no pin (READ_WRITE unless a host says otherwise).
    *******************************************************************************/
   public DataAccessMode getDefaultTableAccess()
   {
      return (this.defaultTableAccess);
   }



   /*******************************************************************************
    ** Setter for defaultTableAccess
    *******************************************************************************/
   public void setDefaultTableAccess(DataAccessMode defaultTableAccess)
   {
      this.defaultTableAccess = defaultTableAccess;
   }



   /*******************************************************************************
    ** What the assistant may do with a table when nothing narrows it. The
    ** default, READ_WRITE, lets it propose any change the signed-in person may
    ** make themselves; it grants nothing, and every change still waits for
    ** that person's confirmation. READ keeps the assistant read-only except for
    ** the tables pinned READ_WRITE with {@link #withTableAccess}.
    *******************************************************************************/
   public AssistantQBitConfig withDefaultTableAccess(DataAccessMode defaultTableAccess)
   {
      this.defaultTableAccess = defaultTableAccess;
      return (this);
   }



   /*******************************************************************************
    ** Getter for defaultProcessAccess: what the assistant may do with a process
    ** that has no pin (READ_WRITE, "may run", unless a host says otherwise).
    *******************************************************************************/
   public DataAccessMode getDefaultProcessAccess()
   {
      return (this.defaultProcessAccess);
   }



   /*******************************************************************************
    ** Setter for defaultProcessAccess
    *******************************************************************************/
   public void setDefaultProcessAccess(DataAccessMode defaultProcessAccess)
   {
      this.defaultProcessAccess = defaultProcessAccess;
   }



   /*******************************************************************************
    ** What the assistant may do with a process when nothing narrows it:
    ** READ_WRITE means it may propose a run the signed-in person may start
    ** themselves; NONE that it never sees the process. It is a ceiling, not a
    ** list: which processes run under it is said by
    ** {@link #withReviewedProcesses} (with no list, only a table's own bulk
    ** edit and bulk delete).
    *******************************************************************************/
   public AssistantQBitConfig withDefaultProcessAccess(DataAccessMode defaultProcessAccess)
   {
      this.defaultProcessAccess = defaultProcessAccess;
      return (this);
   }



   /*******************************************************************************
    ** Getter for tableAccess: the tables pinned in code, by name.
    *******************************************************************************/
   public Map<String, DataAccessMode> getTableAccess()
   {
      return (this.tableAccess);
   }



   /*******************************************************************************
    ** Setter for tableAccess
    *******************************************************************************/
   public void setTableAccess(Map<String, DataAccessMode> tableAccess)
   {
      this.tableAccess = tableAccess;
   }



   /*******************************************************************************
    ** Pin one table in code: the mode replaces the default for that table, and
    ** an administrator's row cannot raise it. Pin READ or NONE where the
    ** assistant must never propose a change (or never see the table), whoever
    ** asks.
    *******************************************************************************/
   public AssistantQBitConfig withTableAccess(String tableName, DataAccessMode mode)
   {
      this.tableAccess.put(tableName, mode);
      return (this);
   }



   /*******************************************************************************
    ** Getter for processAccess: the processes pinned in code, by name.
    *******************************************************************************/
   public Map<String, DataAccessMode> getProcessAccess()
   {
      return (this.processAccess);
   }



   /*******************************************************************************
    ** Setter for processAccess
    *******************************************************************************/
   public void setProcessAccess(Map<String, DataAccessMode> processAccess)
   {
      this.processAccess = processAccess;
   }



   /*******************************************************************************
    ** Pin one process in code: the mode replaces the default for that process,
    ** and an administrator's row cannot raise it.
    *******************************************************************************/
   public AssistantQBitConfig withProcessAccess(String processName, DataAccessMode mode)
   {
      this.processAccess.put(processName, mode);
      return (this);
   }



   /*******************************************************************************
    ** Getter for reviewedProcesses: the processes this host reviewed for the
    ** assistant to run; null when it registered no list.
    *******************************************************************************/
   public Set<String> getReviewedProcesses()
   {
      return (this.reviewedProcesses);
   }



   /*******************************************************************************
    ** Setter for reviewedProcesses (null: no list)
    *******************************************************************************/
   public void setReviewedProcesses(Set<String> reviewedProcesses)
   {
      this.reviewedProcesses = reviewedProcesses == null ? null : new LinkedHashSet<>(reviewedProcesses);
   }



   /*******************************************************************************
    ** Register the processes this host reviewed for the assistant to run, by
    ** name (added to what was registered before).
    **
    ** With no list registered the assistant runs only a table's own bulk edit
    ** and bulk delete, which act on records of a table the person may already
    ** change through it. With a list it runs exactly the listed processes and
    ** those two, for a person who may run them themselves, after that person
    ** confirmed the run. A listed process is still never run when a rule of
    ** tools.process.ProcessRunnability keeps the assistant from it (denied to
    ** the assistant channel, data access, hidden, a screen it cannot present),
    ** and an administrator's row can still take it away. An empty list is a
    ** list: nothing beyond the two.
    *******************************************************************************/
   public AssistantQBitConfig withReviewedProcesses(Collection<String> processNames)
   {
      if(this.reviewedProcesses == null)
      {
         this.reviewedProcesses = new LinkedHashSet<>();
      }
      if(processNames != null)
      {
         this.reviewedProcesses.addAll(processNames);
      }
      return (this);
   }



   /*******************************************************************************
    ** Register the reviewed processes from a file on the classpath: one process
    ** name per line; blank lines and lines that start with # are ignored. It is
    ** the file tools.process.RunnableProcessReview asserts in the host's build,
    ** so what was reviewed and what runs are one list in version control.
    **
    ** @throws IllegalArgumentException when the resource is missing or cannot
    **                                  be read: a host that names a list starts
    **                                  with that list or not at all
    *******************************************************************************/
   public AssistantQBitConfig withReviewedProcessesResource(String classpathResource)
   {
      ClassLoader loader = Thread.currentThread().getContextClassLoader() == null ? AssistantQBitConfig.class.getClassLoader() : Thread.currentThread().getContextClassLoader();
      String      name   = classpathResource == null ? "" : (classpathResource.startsWith("/") ? classpathResource.substring(1) : classpathResource);
      try(InputStream stream = loader.getResourceAsStream(name))
      {
         if(stream == null)
         {
            throw (new IllegalArgumentException("The reviewed process list is not on the classpath: " + classpathResource));
         }
         List<String> names = new ArrayList<>();
         for(String line : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split("\\R"))
         {
            String one = line.strip();
            if(!one.isEmpty() && !one.startsWith("#"))
            {
               names.add(one);
            }
         }
         return (withReviewedProcesses(names));
      }
      catch(IOException e)
      {
         throw (new IllegalArgumentException("The reviewed process list could not be read: " + classpathResource, e));
      }
   }



   /*******************************************************************************
    ** Register a tool family of the host or of another QBit: its tools join
    ** the assistant's own in the tool registry when the QBit is produced. This
    ** is the only way a tool gets in from outside the QBit; a family class that
    ** is merely on the classpath is never registered.
    **
    ** Call it before the QBit is produced: once the config has its runtime the
    ** registry is complete, and a later call throws instead of being silently
    ** ignored. The runtime refuses to start when a registered
    ** tool has the name of another tool. A registered tool is
    ** offered and run like the assistant's own: as the signed-in person, after
    ** the checks of engine.ToolCallService, and it must apply its own checks to
    ** what it reads or writes (see tools.registry.ToolCheck).
    *******************************************************************************/
   public AssistantQBitConfig withToolFamily(ToolFamily toolFamily)
   {
      if(runtime != null)
      {
         throw (new IllegalStateException("withToolFamily was called after the assistant's runtime was built: the family would never be registered. Call it before the QBit is produced."));
      }
      if(toolFamily != null)
      {
         toolFamilies.add(toolFamily);
      }
      return (this);
   }



   /*******************************************************************************
    ** The tool families a host or another QBit registered, in that order.
    *******************************************************************************/
   @JsonIgnore
   public List<ToolFamily> getToolFamilies()
   {
      return (toolFamilies);
   }



   /*******************************************************************************
    ** The registered provider types, by type id.
    *******************************************************************************/
   @JsonIgnore
   public Map<String, AssistantProviderType> getProviderTypes()
   {
      return (providerTypes);
   }



   /*******************************************************************************
    ** The environment variable names an assistant_provider row may use as its
    ** API key reference: the configured allow-list plus each registered type's
    ** default (e.g. ANTHROPIC_API_KEY). An admin can therefore never point a
    ** provider at an unrelated secret such as a database password.
    *******************************************************************************/
   @JsonIgnore
   public Set<String> getEffectiveAllowedApiKeyEnvNames()
   {
      Set<String> names = new LinkedHashSet<>(allowedApiKeyEnvNames == null ? Set.of() : allowedApiKeyEnvNames);
      providerTypes.values().forEach(t -> t.getKinds().forEach(k ->
      {
         String name = t.getDefaultApiKeyEnvName(k);
         if(name != null)
         {
            names.add(name);
         }
      }));
      return (names);
   }



   /*******************************************************************************
    ** Resolve a key reference (an environment variable name) to the secret.
    *******************************************************************************/
   @JsonIgnore
   public Function<String, String> getSecretResolver()
   {
      return (secretResolver);
   }



   /*******************************************************************************
    ** Use another secret lookup than System.getenv (a host secret store; tests).
    *******************************************************************************/
   public AssistantQBitConfig withSecretResolver(Function<String, String> secretResolver)
   {
      this.secretResolver = secretResolver;
      return (this);
   }



   /*******************************************************************************
    ** Whether the host's EXTERNAL approval rule allows a scheduled task's result
    ** to leave the app by email. There is no approval rule in the qbit yet (the
    ** scheduled runner is P-g), so this explicit flag stands in; default false.
    *******************************************************************************/
   public Boolean getEmailExternalApproved()
   {
      return (this.emailExternalApproved);
   }



   /*******************************************************************************
    ** Setter for emailExternalApproved
    *******************************************************************************/
   public void setEmailExternalApproved(Boolean emailExternalApproved)
   {
      this.emailExternalApproved = emailExternalApproved;
   }



   /*******************************************************************************
    ** Fluent setter for emailExternalApproved
    *******************************************************************************/
   public AssistantQBitConfig withEmailExternalApproved(Boolean emailExternalApproved)
   {
      this.emailExternalApproved = emailExternalApproved;
      return (this);
   }



   /*******************************************************************************
    ** The hook that turns a task owner's user id into an email address; null
    ** means the default (an owner id that already is an address).
    *******************************************************************************/
   @JsonIgnore
   public Function<String, String> getEmailRecipientResolver()
   {
      return (emailRecipientResolver);
   }



   /*******************************************************************************
    ** Fluent setter for emailRecipientResolver
    *******************************************************************************/
   public AssistantQBitConfig withEmailRecipientResolver(Function<String, String> emailRecipientResolver)
   {
      this.emailRecipientResolver = emailRecipientResolver;
      return (this);
   }



   /*******************************************************************************
    ** Getter for allowedApiKeyEnvNames (extra API key environment variable names a provider row may reference)
    *******************************************************************************/
   public Set<String> getAllowedApiKeyEnvNames()
   {
      return (this.allowedApiKeyEnvNames);
   }



   /*******************************************************************************
    ** Setter for allowedApiKeyEnvNames
    *******************************************************************************/
   public void setAllowedApiKeyEnvNames(Set<String> allowedApiKeyEnvNames)
   {
      this.allowedApiKeyEnvNames = allowedApiKeyEnvNames;
   }



   /*******************************************************************************
    ** Fluent setter for allowedApiKeyEnvNames
    *******************************************************************************/
   public AssistantQBitConfig withAllowedApiKeyEnvNames(Set<String> allowedApiKeyEnvNames)
   {
      this.allowedApiKeyEnvNames = allowedApiKeyEnvNames;
      return (this);
   }



   /*******************************************************************************
    ** Getter for allowedBaseUrls (base URL overrides a provider row may use; empty allows only the type's own URL)
    *******************************************************************************/
   public Set<String> getAllowedBaseUrls()
   {
      return (this.allowedBaseUrls);
   }



   /*******************************************************************************
    ** Setter for allowedBaseUrls
    *******************************************************************************/
   public void setAllowedBaseUrls(Set<String> allowedBaseUrls)
   {
      this.allowedBaseUrls = allowedBaseUrls;
   }



   /*******************************************************************************
    ** Fluent setter for allowedBaseUrls
    *******************************************************************************/
   public AssistantQBitConfig withAllowedBaseUrls(Set<String> allowedBaseUrls)
   {
      this.allowedBaseUrls = allowedBaseUrls;
      return (this);
   }



   /*******************************************************************************
    ** Getter for providerTestTimeoutSeconds (how long Test connection waits for the model)
    *******************************************************************************/
   public Integer getProviderTestTimeoutSeconds()
   {
      return (this.providerTestTimeoutSeconds);
   }



   /*******************************************************************************
    ** Setter for providerTestTimeoutSeconds
    *******************************************************************************/
   public void setProviderTestTimeoutSeconds(Integer providerTestTimeoutSeconds)
   {
      this.providerTestTimeoutSeconds = providerTestTimeoutSeconds;
   }



   /*******************************************************************************
    ** Fluent setter for providerTestTimeoutSeconds
    *******************************************************************************/
   public AssistantQBitConfig withProviderTestTimeoutSeconds(Integer providerTestTimeoutSeconds)
   {
      this.providerTestTimeoutSeconds = providerTestTimeoutSeconds;
      return (this);
   }



   /*******************************************************************************
    ** Getter for homeMaxRows (rows per table the app home reads for one period)
    *******************************************************************************/
   public Integer getHomeMaxRows()
   {
      return (this.homeMaxRows);
   }



   /*******************************************************************************
    ** Setter for homeMaxRows
    *******************************************************************************/
   public void setHomeMaxRows(Integer homeMaxRows)
   {
      this.homeMaxRows = homeMaxRows;
   }



   /*******************************************************************************
    ** Fluent setter for homeMaxRows
    *******************************************************************************/
   public AssistantQBitConfig withHomeMaxRows(Integer homeMaxRows)
   {
      this.homeMaxRows = homeMaxRows;
      return (this);
   }



   /*******************************************************************************
    ** Getter for tablePathPrefix (the front of the links the app home makes to tables and records)
    *******************************************************************************/
   public String getTablePathPrefix()
   {
      return (this.tablePathPrefix);
   }



   /*******************************************************************************
    ** Setter for tablePathPrefix
    *******************************************************************************/
   public void setTablePathPrefix(String tablePathPrefix)
   {
      this.tablePathPrefix = tablePathPrefix;
   }



   /*******************************************************************************
    ** Fluent setter for tablePathPrefix
    *******************************************************************************/
   public AssistantQBitConfig withTablePathPrefix(String tablePathPrefix)
   {
      this.tablePathPrefix = tablePathPrefix;
      return (this);
   }



   /*******************************************************************************
    ** Register server-only trust material, parsed eagerly without retaining PEM.
    *******************************************************************************/
   public AssistantQBitConfig withTrustedCaBundle(String name, String pem)
   {
      if(name == null || name.isBlank() || name.length() > 100 || !name.equals(name.trim()))
      {
         throw (new IllegalArgumentException("CA bundle name must be 1 to 100 characters without surrounding whitespace."));
      }
      trustedCaBundles.put(name, TrustedCaBundle.parse(pem));
      return (this);
   }



   /*******************************************************************************
    ** Read the bundle at startup; no file content or path enters diagnostics.
    *******************************************************************************/
   public AssistantQBitConfig withTrustedCaBundleFile(String name, Path pemFile)
   {
      try
      {
         return (withTrustedCaBundle(name, Files.readString(pemFile)));
      }
      catch(IOException | SecurityException e)
      {
         throw (new IllegalArgumentException("Could not read the configured CA bundle file."));
      }
   }



   /*******************************************************************************
    ** Server-only contexts; never expose trust material in metadata or JSON.
    *******************************************************************************/
   @JsonIgnore
   public Map<String, SSLContext> getTrustedCaBundles()
   {
      return (Map.copyOf(trustedCaBundles));
   }



   /*******************************************************************************
    ** Whether the host opts into record history; false by default.
    *******************************************************************************/
   public Boolean getRecordHistory()
   {
      return (recordHistory);
   }



   /*******************************************************************************
    ** Owner decision — hard wall: record history requires explicit host opt-in.
    ** kof22 does not opt in. The user's own audit permissions still apply.
    *******************************************************************************/
   public AssistantQBitConfig withRecordHistory(boolean recordHistory)
   {
      this.recordHistory = recordHistory;
      return (this);
   }



   /*******************************************************************************
    ** Getter for hipaaMode
    *******************************************************************************/
   public Boolean getHipaaMode()
   {
      return (hipaaMode);
   }



   /*******************************************************************************
    ** Setter for hipaaMode
    *******************************************************************************/
   public void setHipaaMode(Boolean hipaaMode)
   {
      this.hipaaMode = hipaaMode;
   }



   /*******************************************************************************
    ** Fluent setter for hipaaMode
    *******************************************************************************/
   public AssistantQBitConfig withHipaaMode(Boolean hipaaMode)
   {
      this.hipaaMode = hipaaMode;
      return (this);
   }



   /*******************************************************************************
    ** Getter for hipaaRetentionDays
    *******************************************************************************/
   public Integer getHipaaRetentionDays()
   {
      return (hipaaRetentionDays);
   }



   /*******************************************************************************
    ** Setter for hipaaRetentionDays
    *******************************************************************************/
   public void setHipaaRetentionDays(Integer hipaaRetentionDays)
   {
      this.hipaaRetentionDays = hipaaRetentionDays;
   }



   /*******************************************************************************
    ** Fluent setter for hipaaRetentionDays
    *******************************************************************************/
   public AssistantQBitConfig withHipaaRetentionDays(Integer hipaaRetentionDays)
   {
      this.hipaaRetentionDays = hipaaRetentionDays;
      return (this);
   }



   /*******************************************************************************
    ** Getter for conversationEncryptionKeyEnvName
    *******************************************************************************/
   public String getConversationEncryptionKeyEnvName()
   {
      return (conversationEncryptionKeyEnvName);
   }



   /*******************************************************************************
    ** Setter for conversationEncryptionKeyEnvName
    *******************************************************************************/
   public void setConversationEncryptionKeyEnvName(String conversationEncryptionKeyEnvName)
   {
      this.conversationEncryptionKeyEnvName = conversationEncryptionKeyEnvName;
   }



   /*******************************************************************************
    ** Fluent setter for conversationEncryptionKeyEnvName
    *******************************************************************************/
   public AssistantQBitConfig withConversationEncryptionKeyEnvName(String conversationEncryptionKeyEnvName)
   {
      this.conversationEncryptionKeyEnvName = conversationEncryptionKeyEnvName;
      return (this);
   }



   /*******************************************************************************
    ** Use host classifications when supplied, otherwise the configured stand-in.
    *******************************************************************************/
   @JsonIgnore
   public ClassificationSource getClassificationSource()
   {
      return (classificationSource == null ? configuredClassifications : classificationSource);
   }



   /*******************************************************************************
    ** Install a core-metadata adapter when the host supports it.
    *******************************************************************************/
   public AssistantQBitConfig withClassificationSource(ClassificationSource source)
   {
      classificationSource = source;
      return (this);
   }



   /*******************************************************************************
    ** Classify a table until core classification metadata is available.
    *******************************************************************************/
   public AssistantQBitConfig withDataClassification(String tableName, DataClassification classification)
   {
      configuredClassifications.withClassification(tableName, classification);
      return (this);
   }



   /*******************************************************************************
    ** Override the classification of one field.
    *******************************************************************************/
   public AssistantQBitConfig withDataClassification(String tableName, String fieldName, DataClassification classification)
   {
      configuredClassifications.withClassification(tableName, fieldName, classification);
      return (this);
   }



   /*******************************************************************************
    ** Getter for vectorStore
    *******************************************************************************/
   public VectorStore getVectorStore()
   {
      return (vectorStore);
   }



   /*******************************************************************************
    ** Setter for vectorStore
    *******************************************************************************/
   public void setVectorStore(VectorStore vectorStore)
   {
      this.vectorStore = vectorStore;
   }



   /*******************************************************************************
    ** Fluent setter for vectorStore
    *******************************************************************************/
   public AssistantQBitConfig withVectorStore(VectorStore vectorStore)
   {
      this.vectorStore = vectorStore;
      return (this);
   }



   /*******************************************************************************
    ** Getter for allowedScheduledCredentialEnvNames
    *******************************************************************************/
   public Set<String> getAllowedScheduledCredentialEnvNames()
   {
      return (allowedScheduledCredentialEnvNames);
   }



   /*******************************************************************************
    ** Setter for allowedScheduledCredentialEnvNames
    *******************************************************************************/
   public void setAllowedScheduledCredentialEnvNames(Set<String> allowedScheduledCredentialEnvNames)
   {
      this.allowedScheduledCredentialEnvNames = allowedScheduledCredentialEnvNames;
   }



   /*******************************************************************************
    ** Fluent setter for allowedScheduledCredentialEnvNames
    *******************************************************************************/
   public AssistantQBitConfig withAllowedScheduledCredentialEnvNames(Set<String> allowedScheduledCredentialEnvNames)
   {
      this.allowedScheduledCredentialEnvNames = allowedScheduledCredentialEnvNames;
      return (this);
   }



   /*******************************************************************************
    ** Getter for scheduledTasksSchedulerName
    *******************************************************************************/
   public String getScheduledTasksSchedulerName()
   {
      return (scheduledTasksSchedulerName);
   }



   /*******************************************************************************
    ** Setter for scheduledTasksSchedulerName
    *******************************************************************************/
   public void setScheduledTasksSchedulerName(String scheduledTasksSchedulerName)
   {
      this.scheduledTasksSchedulerName = scheduledTasksSchedulerName;
   }



   /*******************************************************************************
    ** Fluent setter for scheduledTasksSchedulerName
    *******************************************************************************/
   public AssistantQBitConfig withScheduledTasksSchedulerName(String scheduledTasksSchedulerName)
   {
      this.scheduledTasksSchedulerName = scheduledTasksSchedulerName;
      return (this);
   }



   /*******************************************************************************
    ** Getter for turnHeartbeatSeconds
    *******************************************************************************/
   public Integer getTurnHeartbeatSeconds()
   {
      return (this.turnHeartbeatSeconds);
   }



   /*******************************************************************************
    ** Setter for turnHeartbeatSeconds
    *******************************************************************************/
   public void setTurnHeartbeatSeconds(Integer turnHeartbeatSeconds)
   {
      this.turnHeartbeatSeconds = turnHeartbeatSeconds;
   }



   /*******************************************************************************
    ** Fluent setter for turnHeartbeatSeconds
    *******************************************************************************/
   public AssistantQBitConfig withTurnHeartbeatSeconds(Integer turnHeartbeatSeconds)
   {
      this.turnHeartbeatSeconds = turnHeartbeatSeconds;
      return (this);
   }



   /*******************************************************************************
    ** Getter for turnLeaseSeconds
    *******************************************************************************/
   public Integer getTurnLeaseSeconds()
   {
      return (this.turnLeaseSeconds);
   }



   /*******************************************************************************
    ** Setter for turnLeaseSeconds
    *******************************************************************************/
   public void setTurnLeaseSeconds(Integer turnLeaseSeconds)
   {
      this.turnLeaseSeconds = turnLeaseSeconds;
   }



   /*******************************************************************************
    ** Fluent setter for turnLeaseSeconds
    *******************************************************************************/
   public AssistantQBitConfig withTurnLeaseSeconds(Integer turnLeaseSeconds)
   {
      this.turnLeaseSeconds = turnLeaseSeconds;
      return (this);
   }



   /*******************************************************************************
    ** Getter for turnForceFinalizeGraceSeconds
    *******************************************************************************/
   public Integer getTurnForceFinalizeGraceSeconds()
   {
      return (this.turnForceFinalizeGraceSeconds);
   }



   /*******************************************************************************
    ** Setter for turnForceFinalizeGraceSeconds
    *******************************************************************************/
   public void setTurnForceFinalizeGraceSeconds(Integer turnForceFinalizeGraceSeconds)
   {
      this.turnForceFinalizeGraceSeconds = turnForceFinalizeGraceSeconds;
   }



   /*******************************************************************************
    ** Fluent setter for turnForceFinalizeGraceSeconds
    *******************************************************************************/
   public AssistantQBitConfig withTurnForceFinalizeGraceSeconds(Integer turnForceFinalizeGraceSeconds)
   {
      this.turnForceFinalizeGraceSeconds = turnForceFinalizeGraceSeconds;
      return (this);
   }



   /*******************************************************************************
    ** Getter for shutdownGraceSeconds
    *******************************************************************************/
   public Integer getShutdownGraceSeconds()
   {
      return (this.shutdownGraceSeconds);
   }



   /*******************************************************************************
    ** Setter for shutdownGraceSeconds
    *******************************************************************************/
   public void setShutdownGraceSeconds(Integer shutdownGraceSeconds)
   {
      this.shutdownGraceSeconds = shutdownGraceSeconds;
   }



   /*******************************************************************************
    ** Fluent setter for shutdownGraceSeconds
    *******************************************************************************/
   public AssistantQBitConfig withShutdownGraceSeconds(Integer shutdownGraceSeconds)
   {
      this.shutdownGraceSeconds = shutdownGraceSeconds;
      return (this);
   }



   /*******************************************************************************
    ** Getter for defaultConcurrencyMode
    *******************************************************************************/
   public String getDefaultConcurrencyMode()
   {
      return (this.defaultConcurrencyMode);
   }



   /*******************************************************************************
    ** Setter for defaultConcurrencyMode
    *******************************************************************************/
   public void setDefaultConcurrencyMode(String defaultConcurrencyMode)
   {
      this.defaultConcurrencyMode = defaultConcurrencyMode;
   }



   /*******************************************************************************
    ** Fluent setter for defaultConcurrencyMode
    *******************************************************************************/
   public AssistantQBitConfig withDefaultConcurrencyMode(String defaultConcurrencyMode)
   {
      this.defaultConcurrencyMode = defaultConcurrencyMode;
      return (this);
   }



   /*******************************************************************************
    ** Getter for registerShutdownHook
    *******************************************************************************/
   public Boolean getRegisterShutdownHook()
   {
      return (this.registerShutdownHook);
   }



   /*******************************************************************************
    ** Setter for registerShutdownHook
    *******************************************************************************/
   public void setRegisterShutdownHook(Boolean registerShutdownHook)
   {
      this.registerShutdownHook = registerShutdownHook;
   }



   /*******************************************************************************
    ** Fluent setter for registerShutdownHook
    *******************************************************************************/
   public AssistantQBitConfig withRegisterShutdownHook(Boolean registerShutdownHook)
   {
      this.registerShutdownHook = registerShutdownHook;
      return (this);
   }

}
