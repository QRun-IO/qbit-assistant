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


import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import com.kingsrook.qbits.assistant.api.AssistantApi;
import com.kingsrook.qbits.assistant.api.AssistantApiException;
import com.kingsrook.qbits.assistant.api.extension.ExtensionHost;
import com.kingsrook.qbits.assistant.model.AssistantProfile;
import com.kingsrook.qbits.assistant.model.AssistantProfileSkill;
import com.kingsrook.qbits.assistant.model.AssistantSkill;
import com.kingsrook.qbits.assistant.tools.registry.ExtensionToolFamily;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QBadRequestException;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.exceptions.QPermissionDeniedException;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.metadata.MetaDataProducerMultiOutput;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.session.QSession;


/*******************************************************************************
 ** Application-side binding for an extension on a dynamically published instance.
 *******************************************************************************/
public final class AssistantExtensions implements ExtensionHost
{
   private final AssistantQBitConfig config;
   private ExtensionToolFamily      family;
   private volatile AssistantRuntime runtime;
   private volatile boolean          closed;


   /*******************************************************************************
    ** The application supplies a fresh Assistant configuration per instance.
    *******************************************************************************/
   public AssistantExtensions(AssistantQBitConfig config)
   {
      this.config = Objects.requireNonNull(config);
   }


   /*******************************************************************************
    ** Bind the family exactly once, before the runtime captures its registry.
    *******************************************************************************/
   @Override
   public synchronized void register(Family extension)
   {
      if(closed || family != null)
      {
         throw (new IllegalStateException("Use a fresh Assistant extension host."));
      }
      var binding = new ExtensionToolFamily(extension);
      config.withToolFamily(binding);
      family = binding;
   }


   /*******************************************************************************
    ** Detached graphs share the live runtime, its credentials and the same action service.
    *******************************************************************************/
   @Override
   public synchronized void contribute(QInstance graph) throws QException
   {
      if(closed || family == null || config.getRuntime() != runtime)
      {
         throw (new IllegalStateException("The Assistant extension has no active configuration."));
      }
      new AssistantQBitProducer()
      {
         /*******************************************************************************
          ** Validation must never replace or close the runtime serving current users.
          *******************************************************************************/
         @Override
         public void postProduceActions(MetaDataProducerMultiOutput output, QInstance instance) throws QException
         {
            if(runtime == null)
            {
               super.postProduceActions(output, instance);
               runtime = config.getRuntime();
            }
            else
            {
               registerMetadata(instance);
            }
         }
      }.withQBitConfig(config).produce(graph);
   }


   /*******************************************************************************
    ** One designated reader across metadata replacements.
    *******************************************************************************/
   @Override
   public QInstance reader()
   {
      return (runtime == null ? null : runtime.getQInstance());
   }


   /*******************************************************************************
    ** Access to the running Assistant, separate from the extension's own permission.
    *******************************************************************************/
   @Override
   public boolean available(QSession user)
   {
      return (!closed && runtime != null && runtime == config.getRuntime() && config.isEffectivelyEnabled()
         && user != null && user.hasPermission(AssistantQBitConfig.ACCESS_PERMISSION));
   }


   /*******************************************************************************
    ** Policy is always read fresh at a decision.
    *******************************************************************************/
   @Override
   public boolean allowsRecordCreation(String table, List<String> fields) throws QException
   {
      return (available(QContext.getQSession()) && allows("create_record")
         && runtime.getDataAccessService().allowsRecordCreation(table, fields));
   }


   /*******************************************************************************
    ** Read the current kill switch and tool policy.
    *******************************************************************************/
   @Override
   public boolean allows(String name) throws QException
   {
      if(closed || runtime == null || runtime != config.getRuntime())
      {
         return (false);
      }
      var policy = runtime.getPolicyService().current(true);
      return (!policy.killSwitch() && policy.tools().allows(name));
   }


   /*******************************************************************************
    ** Refuse a session from a different runtime, even with the same textual user id.
    *******************************************************************************/
   private AssistantApi api() throws QException
   {
      var actor = QContext.getQSession();
      if(!available(actor) || AssistantRuntime.of(QContext.getQInstance()) != runtime)
      {
         throw (unavailable());
      }
      return (new AssistantApi(runtime, actor));
   }


   /*******************************************************************************
    ** A common failure avoids revealing ownership, prior status or action content.
    *******************************************************************************/
   private QPermissionDeniedException unavailable()
   {
      return (new QPermissionDeniedException("Choose a current proposal from your own Assistant conversation."));
   }


   /*******************************************************************************
    ** List the current person's actions without returning stored parameters.
    *******************************************************************************/
   @Override
   public List<Pending> pending() throws QException
   {
      var api = api();
      var policy = runtime.getPolicyService().current(true);
      if(policy.killSwitch())
      {
         return (List.of());
      }
      try
      {
         var result = new ArrayList<Pending>();
         for(var entry : (List<?>) api.listActions("PENDING", null).get("actions"))
         {
            if(entry instanceof Map<?, ?> row && row.get("id") instanceof Integer id && row.get("toolName") instanceof String tool
               && family.ownsWrite(tool) && tool.equals(row.get("actionKind")) && policy.tools().allows(tool))
            {
               result.add(new Pending(id, tool, String.valueOf(row.get("summary")), null));
            }
         }
         return (List.copyOf(result));
      }
      catch(AssistantApiException e)
      {
         throw (unavailable());
      }
   }


   /*******************************************************************************
    ** Enforce expiry, family, policy and ownership. Never consume an ephemeral execution payload.
    *******************************************************************************/
   @Override
   public Pending review(int id) throws QException
   {
      var api = api();
      try
      {
         var action = api.actionState(id);
         if("PENDING".equals(action.get("status")) && action.get("toolName") instanceof String tool
            && tool.equals(action.get("actionKind")) && family.ownsWrite(tool) && allows(tool))
         {
            var stored = runtime.getStore().getPendingAction(AssistantSecurity.userId(QContext.getQSession()), id);
            if(stored != null && "PENDING".equals(stored.getStatus()) && tool.equals(stored.getToolName()))
            {
               return (new Pending(id, tool, stored.getSummary(), stored.getParamsJson()));
            }
         }
      }
      catch(AssistantApiException e)
      {
         throw (unavailable());
      }
      throw (unavailable());
   }


   /*******************************************************************************
    ** Insert-only setup. Preserve a previously disabled or edited skill and avoid duplicate profile links.
    *******************************************************************************/
   @Override
   public synchronized int installSkill(int profileId, String name, String description, String triggers, String instructions) throws QException
   {
      var actor = QContext.getQSession();
      if(closed || runtime == null || runtime != config.getRuntime() || actor == null
         || !actor.hasPermission(AssistantQBitConfig.ADMIN_PERMISSION) || runtime != AssistantRuntime.of(QContext.getQInstance()))
      {
         throw (new QPermissionDeniedException("Assistant administration is required."));
      }
      var store = runtime.getStore();
      var profile = new QQueryFilter().withCriteria("id", QCriteriaOperator.EQUALS, profileId);
      if(profileId <= 0 || store.query(AssistantProfile.TABLE_NAME, profile, AssistantProfile.class).size() != 1)
      {
         throw (new QBadRequestException("Choose an existing Assistant profile."));
      }
      var byName = new QQueryFilter().withCriteria("name", QCriteriaOperator.EQUALS, name);
      var skills = store.query(AssistantSkill.TABLE_NAME, byName, AssistantSkill.class);
      var skill = skills.isEmpty() ? store.insert(new AssistantSkill().withName(name).withDescription(description)
         .withTriggerKeywords(triggers).withInstructions(instructions).withEnabled(true)) : skills.getFirst();
      var link = new QQueryFilter().withCriteria("profileId", QCriteriaOperator.EQUALS, profileId)
         .withCriteria("skillId", QCriteriaOperator.EQUALS, skill.getId());
      if(store.query(AssistantProfileSkill.TABLE_NAME, link, AssistantProfileSkill.class).isEmpty())
      {
         store.insert(new AssistantProfileSkill().withProfileId(profileId).withSkillId(skill.getId()));
      }
      runtime.getProfileService().invalidate();
      return (skill.getId());
   }


   /*******************************************************************************
    ** Only close the runtime created by this binding.
    *******************************************************************************/
   @Override
   public synchronized void close()
   {
      if(!closed && runtime != null)
      {
         runtime.close();
      }
      closed = true;
   }
}
