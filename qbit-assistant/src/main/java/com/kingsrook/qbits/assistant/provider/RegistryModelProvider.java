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

package com.kingsrook.qbits.assistant.provider;


import com.kingsrook.qbits.assistant.model.AssistantModel;
import com.kingsrook.qbits.assistant.spi.AssistantModelProvider;
import com.kingsrook.qbits.assistant.spi.EmbeddingRequest;
import com.kingsrook.qbits.assistant.spi.EmbeddingResponse;
import com.kingsrook.qbits.assistant.spi.ModelCapabilities;
import com.kingsrook.qbits.assistant.spi.ModelEventListener;
import com.kingsrook.qbits.assistant.spi.ModelProviderException;
import com.kingsrook.qbits.assistant.spi.ModelRequest;
import com.kingsrook.qbits.assistant.spi.StreamHandle;
import com.kingsrook.qbits.assistant.spi.TokenCount;


/*******************************************************************************
 ** Applies registry capabilities to both the engine and the adapter's request.
 *******************************************************************************/
public class RegistryModelProvider implements AssistantModelProvider
{
   private final AssistantModelProvider delegate;
   private final AssistantModel         model;
   private final Integer                minOutputTokens;



   /*******************************************************************************
    ** One resolved model's overrides.
    *******************************************************************************/
   public RegistryModelProvider(AssistantModelProvider delegate, AssistantModel model)
   {
      this(delegate, model, null);
   }



   /*******************************************************************************
    ** One resolved model's overrides, with the floor the host's code sets under
    ** what a row may lower the output ceiling of one reply to.
    *******************************************************************************/
   public RegistryModelProvider(AssistantModelProvider delegate, AssistantModel model, Integer minOutputTokens)
   {
      this.delegate = delegate;
      this.model = model;
      this.minOutputTokens = minOutputTokens;
   }



   /*******************************************************************************
    ** The most output tokens one reply may have, given what was asked for and
    ** what a row of data says: the row lowers what was asked for, never raises
    ** it, and never lowers it below the floor in code (or below what was asked
    ** for, when that is less than the floor: a request for 32 tokens stays one
    ** for 32). The same rule holds for a provider's row and for a model's row.
    *******************************************************************************/
   public static Integer outputCeiling(Integer asked, Integer rowLimit, Integer floor)
   {
      if(rowLimit == null || asked == null || rowLimit >= asked)
      {
         return (asked == null ? rowLimit : asked);
      }
      return (Math.max(rowLimit, Math.min(asked, floor == null ? 0 : floor)));
   }



   /*******************************************************************************
    ** Adapter identity.
    *******************************************************************************/
   @Override
   public String getName()
   {
      return (delegate.getName());
   }



   /*******************************************************************************
    ** Copy defaults without mutating a cached adapter capability object.
    *******************************************************************************/
   @Override
   public ModelCapabilities getCapabilities(String modelId)
   {
      ModelCapabilities defaults = delegate.getCapabilities(modelId);
      return (new ModelCapabilities()
         .withTools(model.getSupportsTools() == null ? defaults.getTools() : model.getSupportsTools())
         .withVision(model.getSupportsVision() == null ? defaults.getVision() : model.getSupportsVision())
         .withStreaming(model.getSupportsStreaming() == null ? defaults.getStreaming() : model.getSupportsStreaming())
         .withReasoningEffort(model.getSupportsReasoningEffort() == null ? defaults.getReasoningEffort() : model.getSupportsReasoningEffort())
         .withMaxContextTokens(model.getContextWindowTokens() == null ? defaults.getMaxContextTokens() : model.getContextWindowTokens())
         .withParallelToolCalls(defaults.getParallelToolCalls()).withThinking(defaults.getThinking()).withPromptCaching(defaults.getPromptCaching()));
   }



   /*******************************************************************************
    ** Pass effective capabilities and the output ceiling to the adapter.
    *******************************************************************************/
   @Override
   public StreamHandle stream(ModelRequest request, ModelEventListener listener)
   {
      ModelRequest effective = request.copy().withCapabilities(getCapabilities(request.getModel()));
      if(model.getMaxOutputTokens() != null)
      {
         ///////////////////////////////////////////////////////////////////////
         // the model's row lowers the ceiling like the provider's row does:  //
         // never below the floor in code. A model that cannot write that     //
         // much in one reply is refused by its provider, which an operator   //
         // sees, instead of every answer with a tool call being cut off      //
         ///////////////////////////////////////////////////////////////////////
         effective.setMaxTokens(outputCeiling(request.getMaxTokens(), model.getMaxOutputTokens(), minOutputTokens));
      }
      return (delegate.stream(effective, listener));
   }



   /*******************************************************************************
    ** Preserve optional token counting.
    *******************************************************************************/
   @Override
   public TokenCount countTokens(ModelRequest request)
   {
      return (delegate.countTokens(request));
   }


   /*******************************************************************************
    ** Preserve the delegate's optional embedding capability.
    *******************************************************************************/
   @Override
   public EmbeddingResponse embed(EmbeddingRequest request) throws ModelProviderException
   {
      return (delegate.embed(request));
   }

}
