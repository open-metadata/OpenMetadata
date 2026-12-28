/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
import type { TFunction } from 'i18next';
import { compact } from 'lodash';
import { MEMORY_SOURCE_LABEL_KEYS } from '../../../components/discovery/context-center/MemoryConflictCompare/MemoryConflictCompare.constants';
import { VISIBILITY_OPTIONS } from '../../../constants/ContextCenter.constants';
import { EntityType } from '../../../enums/entity.enum';
import {
  AIApplication,
  DevelopmentStage,
} from '../../../generated/entity/ai/aiApplication';
import {
  GovernanceStatus,
  LlmModel,
} from '../../../generated/entity/ai/llmModel';
import type { MCPServer } from '../../../generated/entity/ai/mcpServer';
import type { PromptTemplate } from '../../../generated/entity/ai/promptTemplate';
import type { ContextMemory } from '../../../generated/entity/context/contextMemory';
import type { EntityReference } from '../../../generated/entity/type';
import { Include } from '../../../generated/type/include';
import {
  getAiApplicationByName,
  getLlmModelByName,
  getMcpServerByName,
  getPromptTemplateByName,
} from '../../../rest/aiAssetAPI';
import { getContextMemoryByName } from '../../../rest/contextMemoryAPI';
import { getRelativeTime } from '../../date-time/DateTimeUtils';
import { getEntityName } from '../../EntityNameUtils';
import { getGovernanceHoverCardView } from './governanceHoverCard.configs';
import type { HoverCardConfig, HoverCardStatus } from './hoverCard.types';
import {
  getMappedStatus,
  getTextRows,
  StatusPresentation,
  toPill,
} from './hoverCard.utils';
import { getRoutedViewMoreHref } from './hoverCardViewMore.utils';

/** "4 agents"; no value when the entity does not list them. */
const countOf = (
  refs: EntityReference[] | undefined,
  labelKey: string,
  t: TFunction
) =>
  refs
    ? t(labelKey, { count: refs.filter((ref) => !ref.deleted).length })
    : undefined;

// ---------------------------------------------------------------- llm model

// An unapproved model is what governance has to act on.
const GOVERNANCE_STATUS: Record<GovernanceStatus, StatusPresentation> = {
  [GovernanceStatus.Approved]: {
    status: 'success',
    labelKey: 'label.approved',
  },
  [GovernanceStatus.PendingReview]: {
    status: 'warning',
    labelKey: 'label.pending-review',
  },
  [GovernanceStatus.Rejected]: { status: 'error', labelKey: 'label.rejected' },
  [GovernanceStatus.Unauthorized]: {
    status: 'error',
    labelKey: 'label.unauthorized',
  },
};

export const LLM_MODEL_HOVER_CARD_CONFIG: HoverCardConfig<LlmModel> = {
  fields: 'usedByAgents',
  fetch: (fqn, fields) =>
    getLlmModelByName(fqn, { fields, include: Include.All }),
  viewMoreHref: getRoutedViewMoreHref(EntityType.LLM_MODEL),
  toCard: (model, fqn, t) =>
    getGovernanceHoverCardView(model, EntityType.LLM_MODEL, fqn, t, {
      status: getMappedStatus(GOVERNANCE_STATUS, model.governanceStatus, t),
      pills: [
        toPill('base-model', t('label.base-model'), model.baseModel),
        toPill('version', t('label.version'), model.modelVersion),
        toPill(
          'used-by',
          t('label.used-by'),
          countOf(model.usedByAgents, 'label.count-agent', t)
        ),
      ],
    }),
};

// ------------------------------------------------------ development stage

// An MCP server and an AI application share the stage enum. Production is
// healthy; deprecated or unregistered (shadow AI) needs attention.
const DEVELOPMENT_STAGE_STATUS: Record<DevelopmentStage, StatusPresentation> = {
  [DevelopmentStage.Production]: {
    status: 'success',
    labelKey: 'label.production',
  },
  [DevelopmentStage.Staging]: { status: 'brand', labelKey: 'label.staging' },
  [DevelopmentStage.Testing]: { status: 'brand', labelKey: 'label.testing' },
  [DevelopmentStage.Development]: {
    status: 'brand',
    labelKey: 'label.development',
  },
  [DevelopmentStage.Proposal]: { status: 'gray', labelKey: 'label.proposal' },
  [DevelopmentStage.Deprecated]: {
    status: 'warning',
    labelKey: 'label.deprecated',
  },
  [DevelopmentStage.Unauthorized]: {
    status: 'error',
    labelKey: 'label.unauthorized',
  },
};

const getStageStatus = (stage: string | undefined, t: TFunction) =>
  getMappedStatus(
    DEVELOPMENT_STAGE_STATUS,
    stage as DevelopmentStage | undefined,
    t
  );

// --------------------------------------------------------------- mcp server

export const MCP_SERVER_HOVER_CARD_CONFIG: HoverCardConfig<MCPServer> = {
  fields: 'tools,resources,usedByApplications',
  fetch: (fqn, fields) =>
    getMcpServerByName(fqn, { fields, include: Include.All }),
  viewMoreHref: getRoutedViewMoreHref(EntityType.MCP_SERVER),
  toCard: (server, fqn, t) =>
    getGovernanceHoverCardView(server, EntityType.MCP_SERVER, fqn, t, {
      status: getStageStatus(server.developmentStage, t),
      pills: [
        toPill('tools', t('label.tool-plural'), server.tools?.length),
        toPill(
          'resources',
          t('label.resource-plural'),
          server.resources?.length
        ),
        toPill(
          'used-by',
          t('label.used-by'),
          countOf(server.usedByApplications, 'label.count-app', t)
        ),
      ],
    }),
};

// ----------------------------------------------------------- ai application

/** The model it is built on: the primary one, else the first it configures. */
const getApplicationModel = (application: AIApplication) => {
  const model =
    application.primaryModel ?? application.modelConfigurations?.[0]?.model;

  return model ? getEntityName(model) : undefined;
};

export const AI_APPLICATION_HOVER_CARD_CONFIG: HoverCardConfig<AIApplication> =
  {
    fields: '',
    fetch: (fqn, fields) =>
      getAiApplicationByName(fqn, { fields, include: Include.All }),
    viewMoreHref: getRoutedViewMoreHref(EntityType.AI_APPLICATION),
    toCard: (application, fqn, t) =>
      getGovernanceHoverCardView(
        application,
        EntityType.AI_APPLICATION,
        fqn,
        t,
        {
          status: getStageStatus(application.developmentStage, t),
          pills: [
            toPill('model', t('label.model'), getApplicationModel(application)),
            toPill(
              'framework',
              t('label.framework'),
              application.framework?.name
            ),
            toPill('tools', t('label.tool-plural'), application.tools?.length),
          ],
        }
      ),
  };

// ---------------------------------------------------------- prompt template

export const PROMPT_TEMPLATE_HOVER_CARD_CONFIG: HoverCardConfig<PromptTemplate> =
  {
    fields: 'usedByAgents',
    fetch: (fqn, fields) =>
      getPromptTemplateByName(fqn, { fields, include: Include.All }),
    viewMoreHref: getRoutedViewMoreHref(EntityType.PROMPT_TEMPLATE),
    toCard: (template, fqn, t) =>
      getGovernanceHoverCardView(template, EntityType.PROMPT_TEMPLATE, fqn, t, {
        pills: [
          toPill(
            'variables',
            t('label.variable-plural'),
            template.variables?.length
          ),
          toPill(
            'used-by',
            t('label.used-by'),
            countOf(template.usedByAgents, 'label.count-agent', t)
          ),
        ],
      }),
  };

// ----------------------------------------------------------- context memory

/** "Pinned · Shared": whether it is pinned, then who can see it. */
const getMemoryStatus = (
  memory: ContextMemory,
  t: TFunction
): HoverCardStatus | undefined => {
  const visibilityKey = VISIBILITY_OPTIONS.find(
    ({ id }) => id === memory.shareConfig?.visibility
  )?.labelKey;
  const parts = compact([
    memory.pinned && t('label.pinned'),
    visibilityKey && t(visibilityKey),
  ]);

  return parts.length
    ? { status: 'gray', label: parts.join(' · ') }
    : undefined;
};

/** Where it came from: the asset it was drawn from, else how it was made. */
const getMemorySource = (memory: ContextMemory, t: TFunction) => {
  const entity = memory.sourceEntity ?? memory.sourceFile;
  let source: string | undefined;

  if (entity) {
    source = getEntityName(entity);
  } else if (memory.sourceType) {
    source = t(MEMORY_SOURCE_LABEL_KEYS[memory.sourceType]);
  }

  return source;
};

export const CONTEXT_MEMORY_HOVER_CARD_CONFIG: HoverCardConfig<ContextMemory> =
  {
    // The server leaves out where a memory came from unless asked.
    fields: 'sourceEntity,sourceFile',
    fetch: (fqn, fields) => getContextMemoryByName(fqn, fields),
    viewMoreHref: getRoutedViewMoreHref(EntityType.CONTEXT_MEMORY),
    toCard: (memory, fqn, t) => ({
      ...getGovernanceHoverCardView(memory, EntityType.CONTEXT_MEMORY, fqn, t, {
        status: getMemoryStatus(memory, t),
        pills: [
          toPill(
            'used',
            t('label.used'),
            memory.usageCount === undefined
              ? undefined
              : t('label.n-times', { count: memory.usageCount })
          ),
          toPill(
            'reviewed',
            t('label.reviewed'),
            getRelativeTime(memory.lastReviewedAt) || undefined
          ),
        ],
        rows: getTextRows(
          'source',
          t('label.source'),
          getMemorySource(memory, t)
        ),
      }),
      // A memory's name is generated; Context Center lists it by its title.
      ...(memory.title ? { title: memory.title } : {}),
    }),
  };
