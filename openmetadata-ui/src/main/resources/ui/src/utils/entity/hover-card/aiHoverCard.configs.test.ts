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
import { EntityType } from '../../../enums/entity.enum';
import {
  AIApplication,
  ApplicationType,
  DevelopmentStage,
  Name as FrameworkName,
  Purpose,
} from '../../../generated/entity/ai/aiApplication';
import {
  GovernanceStatus,
  LlmModel,
  ModelType,
} from '../../../generated/entity/ai/llmModel';
import { MCPServer, ServerType } from '../../../generated/entity/ai/mcpServer';
import type { PromptTemplate } from '../../../generated/entity/ai/promptTemplate';
import {
  ContextMemory,
  ShareVisibility,
  SourceType,
} from '../../../generated/entity/context/contextMemory';
import { Include } from '../../../generated/type/include';
import {
  getAiApplicationByName,
  getLlmModelByName,
  getMcpServerByName,
  getPromptTemplateByName,
} from '../../../rest/aiAssetAPI';
import { getContextMemoryByName } from '../../../rest/contextMemoryAPI';
import { getRelativeTime } from '../../date-time/DateTimeUtils';
import entityUtilClassBase from '../../EntityUtilClassBase';
import {
  AI_APPLICATION_HOVER_CARD_CONFIG,
  CONTEXT_MEMORY_HOVER_CARD_CONFIG,
  LLM_MODEL_HOVER_CARD_CONFIG,
  MCP_SERVER_HOVER_CARD_CONFIG,
  PROMPT_TEMPLATE_HOVER_CARD_CONFIG,
} from './aiHoverCard.configs';
import { HOVER_CARD_CONFIGS } from './hoverCard.configs';
import { HOVER_CARD_FAMILY_BY_TYPE } from './hoverCard.constants';
import type { HoverCardView } from './hoverCard.types';
import { getHoverCardViewMoreHref } from './hoverCardViewMore.utils';

jest.mock('../../../rest/aiAssetAPI', () => ({
  getAiApplicationByName: jest.fn().mockResolvedValue({}),
  getLlmModelByName: jest.fn().mockResolvedValue({}),
  getMcpServerByName: jest.fn().mockResolvedValue({}),
  getPromptTemplateByName: jest.fn().mockResolvedValue({}),
}));
jest.mock('../../../rest/contextMemoryAPI', () => ({
  getContextMemoryByName: jest.fn().mockResolvedValue({}),
}));

// Keys stay readable, with their interpolation values.
const t = ((key: string, options?: Record<string, unknown>) =>
  options ? `${key}${JSON.stringify(options)}` : key) as unknown as TFunction;

const pillValues = (view: HoverCardView) =>
  Object.fromEntries(view.pills.map((pill) => [pill.id, pill.value]));

const ref = (name: string, type: string) => ({ id: name, type, name });

const AI_TYPES = [
  EntityType.LLM_MODEL,
  EntityType.MCP_SERVER,
  EntityType.AI_APPLICATION,
  EntityType.PROMPT_TEMPLATE,
  EntityType.CONTEXT_MEMORY,
];

describe('AI hover-card configs', () => {
  beforeEach(() => jest.clearAllMocks());

  it('routes the AI family to its registered detail pages', () => {
    for (const type of AI_TYPES) {
      const config = HOVER_CARD_CONFIGS[type];

      expect(config).toBeDefined();
      expect(HOVER_CARD_FAMILY_BY_TYPE[type]).toBe('ai');
      expect(getHoverCardViewMoreHref(type, 'svc.thing', config, {})).toBe(
        type === EntityType.CONTEXT_MEMORY
          ? undefined
          : `/ai-registry/${type}/svc.thing`
      );
    }
  });

  describe('once a downstream build routes them', () => {
    // Collate routes its AI asset pages through these two hooks.
    let hasEntityLink: jest.SpyInstance;
    let getEntityLink: jest.SpyInstance;

    beforeEach(() => {
      hasEntityLink = jest
        .spyOn(entityUtilClassBase, 'hasEntityLink')
        .mockReturnValue(true);
      getEntityLink = jest
        .spyOn(entityUtilClassBase, 'getEntityLink')
        .mockImplementation((indexType, fqn) => `/ai/${indexType}/${fqn}`);
    });

    afterEach(() => {
      hasEntityLink.mockRestore();
      getEntityLink.mockRestore();
    });

    it.each(AI_TYPES)('%s has a View more to that page', (type) => {
      expect(
        getHoverCardViewMoreHref(
          type,
          'svc.thing',
          HOVER_CARD_CONFIGS[type],
          {}
        )
      ).toBe(`/ai/${type}/svc.thing`);
      expect(hasEntityLink).toHaveBeenCalledWith(type);
    });
  });

  it.each([
    [
      'an LLM model',
      LLM_MODEL_HOVER_CARD_CONFIG,
      getLlmModelByName,
      'ai_llm.claude',
      'usedByAgents',
    ],
    [
      'an MCP server',
      MCP_SERVER_HOVER_CARD_CONFIG,
      getMcpServerByName,
      'reg.mcp',
      'tools,resources,usedByApplications',
    ],
    [
      'an AI application',
      AI_APPLICATION_HOVER_CARD_CONFIG,
      getAiApplicationByName,
      'copilot',
      '',
    ],
    [
      'a prompt template',
      PROMPT_TEMPLATE_HOVER_CARD_CONFIG,
      getPromptTemplateByName,
      'summarise',
      'usedByAgents',
    ],
  ])(
    'reads %s even when deleted, so its card can say Deleted',
    async (_name, config, request, fqn, fields) => {
      await config.fetch?.(fqn, config.fields);

      expect(config.fields).toBe(fields);
      expect(request).toHaveBeenCalledWith(fqn, {
        fields,
        include: Include.All,
      });
    }
  );

  describe('LLM model', () => {
    const MODEL: LlmModel = {
      id: 'm1',
      name: 'claude_sonnet',
      displayName: 'claude-sonnet',
      fullyQualifiedName: 'ai_llm.claude_sonnet',
      modelType: ModelType.BaseModel,
      baseModel: 'Claude Sonnet',
      modelVersion: '5.5',
      governanceStatus: GovernanceStatus.Approved,
      usedByAgents: [
        ref('a1', 'aiAgent'),
        ref('a2', 'aiAgent'),
        ref('a3', 'aiAgent'),
        ref('a4', 'aiAgent'),
        { ...ref('former', 'aiApplication'), deleted: true },
      ],
    };

    it('shows its approval, base model, version and how many agents use it', () => {
      const view = LLM_MODEL_HOVER_CARD_CONFIG.toCard(
        MODEL,
        MODEL.fullyQualifiedName ?? '',
        t
      );

      expect(view.title).toBe('claude-sonnet');
      expect(view.path).toEqual(['ai_llm']);
      expect(view.status).toEqual({
        status: 'success',
        label: 'label.approved',
      });
      expect(pillValues(view)).toEqual({
        'base-model': 'Claude Sonnet',
        version: '5.5',
        'used-by': 'label.count-agent{"count":4}',
      });
      expect(view.rows).toEqual([]);
    });

    it.each([
      [GovernanceStatus.PendingReview, 'warning', 'label.pending-review'],
      [GovernanceStatus.Rejected, 'error', 'label.rejected'],
      [GovernanceStatus.Unauthorized, 'error', 'label.unauthorized'],
    ])('a %s model reads %s', (governanceStatus, status, label) => {
      const view = LLM_MODEL_HOVER_CARD_CONFIG.toCard(
        { ...MODEL, governanceStatus },
        'ai_llm.claude_sonnet',
        t
      );

      expect(view.status).toEqual({ status, label });
    });

    it('a sparse model has no status, and no Used by when it lists no agents', () => {
      const view = LLM_MODEL_HOVER_CARD_CONFIG.toCard(
        {
          id: 'm2',
          name: 'shadow',
          modelType: ModelType.Custom,
          baseModel: 'unknown',
        },
        'ai_llm.shadow',
        t
      );

      expect(view.status).toBeUndefined();
      expect(pillValues(view)).toEqual({
        'base-model': 'unknown',
        version: undefined,
        'used-by': undefined,
      });
    });

    it('a deleted model shows Deleted over its approval', () => {
      const view = LLM_MODEL_HOVER_CARD_CONFIG.toCard(
        { ...MODEL, deleted: true, updatedAt: 1 },
        'ai_llm.claude_sonnet',
        t
      );

      expect(view.status).toEqual({ status: 'deleted', time: 1 });
    });
  });

  describe('MCP server', () => {
    const SERVER: MCPServer = {
      id: 's1',
      name: 'collate_mcp',
      fullyQualifiedName: 'mcp_registry.collate_mcp',
      serverType: ServerType.DataAccess,
      developmentStage:
        DevelopmentStage.Production as MCPServer['developmentStage'],
      tools: Array.from({ length: 31 }, (_, index) => ({
        name: `tool_${index}`,
      })),
      resources: [{ name: 'tables' }, { name: 'glossary' }],
      usedByApplications: [ref('copilot', 'aiApplication')],
    } as MCPServer;

    it('shows its stage, tools, resources and the apps that use it', () => {
      const view = MCP_SERVER_HOVER_CARD_CONFIG.toCard(
        SERVER,
        'mcp_registry.collate_mcp',
        t
      );

      expect(view.title).toBe('collate_mcp');
      expect(view.status).toEqual({
        status: 'success',
        label: 'label.production',
      });
      expect(pillValues(view)).toEqual({
        tools: 31,
        resources: 2,
        'used-by': 'label.count-app{"count":1}',
      });
    });

    it.each([
      ['Staging', 'brand', 'label.staging'],
      ['Testing', 'brand', 'label.testing'],
      ['Development', 'brand', 'label.development'],
      ['Proposal', 'gray', 'label.proposal'],
      ['Deprecated', 'warning', 'label.deprecated'],
      ['Unauthorized', 'error', 'label.unauthorized'],
    ])('a server in %s reads %s', (developmentStage, status, label) => {
      const view = MCP_SERVER_HOVER_CARD_CONFIG.toCard(
        { ...SERVER, developmentStage } as MCPServer,
        'mcp_registry.collate_mcp',
        t
      );

      expect(view.status).toEqual({ status, label });
    });

    it('a sparse server shows only its name', () => {
      const view = MCP_SERVER_HOVER_CARD_CONFIG.toCard(
        { id: 's2', name: 'local', serverType: ServerType.Custom },
        'mcp_registry.local',
        t
      );

      expect(view.status).toBeUndefined();
      expect(Object.values(pillValues(view))).toEqual([
        undefined,
        undefined,
        undefined,
      ]);
    });
  });

  describe('AI application', () => {
    const APPLICATION: AIApplication = {
      id: 'app1',
      name: 'support_copilot',
      displayName: 'Support Copilot',
      applicationType: ApplicationType.Copilot,
      developmentStage: DevelopmentStage.Testing,
      primaryModel: {
        id: 'm1',
        type: 'llmModel',
        name: 'claude_sonnet',
        displayName: 'claude-sonnet',
      },
      modelConfigurations: [],
      framework: { name: FrameworkName.LangChain, version: '0.2' },
      tools: [ref('search', 'mcpServer'), ref('profile', 'mcpServer')],
    };

    it('shows its stage, model, framework and tools', () => {
      const view = AI_APPLICATION_HOVER_CARD_CONFIG.toCard(
        APPLICATION,
        'support_copilot',
        t
      );

      expect(view.title).toBe('Support Copilot');
      expect(view.status).toEqual({ status: 'brand', label: 'label.testing' });
      expect(pillValues(view)).toEqual({
        model: 'claude-sonnet',
        framework: 'LangChain',
        tools: 2,
      });
    });

    it('takes the first configured model when there is no primary one', () => {
      const view = AI_APPLICATION_HOVER_CARD_CONFIG.toCard(
        {
          ...APPLICATION,
          primaryModel: undefined,
          modelConfigurations: [
            {
              model: { id: 'm2', type: 'llmModel', name: 'gpt_4o' },
              purpose: Purpose.Primary,
            },
          ],
        },
        'support_copilot',
        t
      );

      expect(pillValues(view).model).toBe('gpt_4o');
    });

    it('a sparse application has no status and no pills with values', () => {
      const view = AI_APPLICATION_HOVER_CARD_CONFIG.toCard(
        {
          id: 'app2',
          name: 'draft',
          applicationType: ApplicationType.Custom,
          modelConfigurations: [],
        },
        'draft',
        t
      );

      expect(view.status).toBeUndefined();
      expect(pillValues(view)).toEqual({
        model: undefined,
        framework: undefined,
        tools: undefined,
      });
    });
  });

  describe('prompt template', () => {
    it('shows its variables and the agents that use it, and no status', () => {
      const template: PromptTemplate = {
        id: 'p1',
        name: 'summarise_table',
        displayName: 'Summarise table',
        templateContent: 'Summarise {{table}} for {{audience}} in {{words}}',
        variables: [{ name: 'table' }, { name: 'audience' }, { name: 'words' }],
        usedByAgents: [ref('a1', 'aiAgent'), ref('a2', 'aiAgent')],
      } as PromptTemplate;
      const view = PROMPT_TEMPLATE_HOVER_CARD_CONFIG.toCard(
        template,
        'summarise_table',
        t
      );

      expect(view.title).toBe('Summarise table');
      expect(view.status).toBeUndefined();
      expect(pillValues(view)).toEqual({
        variables: 3,
        'used-by': 'label.count-agent{"count":2}',
      });
    });
  });

  describe('context memory', () => {
    const REVIEWED_AT = Date.now() - 5 * 24 * 60 * 60 * 1000;
    const MEMORY: ContextMemory = {
      id: 'mem1',
      name: 'mem_8f2a',
      title: 'Sales fiscal year starts in Feb',
      pinned: true,
      shareConfig: { visibility: ShareVisibility.Shared },
      usageCount: 34,
      lastReviewedAt: REVIEWED_AT,
      sourceType: SourceType.ChatPromotion,
      sourceEntity: {
        id: 'f1',
        type: 'contextFile',
        name: 'fiscal-calendar.pdf',
      },
    };

    it('reads it by name with where it came from, which the server leaves out unless asked', async () => {
      await CONTEXT_MEMORY_HOVER_CARD_CONFIG.fetch?.(
        'mem_8f2a',
        CONTEXT_MEMORY_HOVER_CARD_CONFIG.fields
      );

      expect(getContextMemoryByName).toHaveBeenCalledWith(
        'mem_8f2a',
        'sourceEntity,sourceFile'
      );
    });

    it('shows its title, that it is pinned and shared, its use, review and source', () => {
      const view = CONTEXT_MEMORY_HOVER_CARD_CONFIG.toCard(
        MEMORY,
        'mem_8f2a',
        t
      );

      expect(view.title).toBe('Sales fiscal year starts in Feb');
      expect(view.status).toEqual({
        status: 'gray',
        label: 'label.pinned · label.shared',
      });
      expect(pillValues(view)).toEqual({
        used: 'label.n-times{"count":34}',
        reviewed: getRelativeTime(REVIEWED_AT),
      });
      expect(view.rows).toEqual([
        {
          kind: 'text',
          id: 'source',
          label: 'label.source',
          text: 'fiscal-calendar.pdf',
        },
      ]);
    });

    it('an unpinned memory states only who can see it; with no asset, the source is how it was made', () => {
      const view = CONTEXT_MEMORY_HOVER_CARD_CONFIG.toCard(
        {
          ...MEMORY,
          pinned: false,
          shareConfig: { visibility: ShareVisibility.Private },
          sourceEntity: undefined,
        },
        'mem_8f2a',
        t
      );

      expect(view.status?.label).toBe('label.private');
      expect(view.rows[0]).toMatchObject({ text: 'label.conversation' });
    });

    it('a sparse memory keeps its name, with no status, values or source', () => {
      const view = CONTEXT_MEMORY_HOVER_CARD_CONFIG.toCard(
        { id: 'mem2', name: 'mem_1c3d' },
        'mem_1c3d',
        t
      );

      expect(view.title).toBe('mem_1c3d');
      expect(view.status).toBeUndefined();
      expect(pillValues(view)).toEqual({
        used: undefined,
        reviewed: undefined,
      });
      expect(view.rows).toEqual([]);
    });
  });
});
