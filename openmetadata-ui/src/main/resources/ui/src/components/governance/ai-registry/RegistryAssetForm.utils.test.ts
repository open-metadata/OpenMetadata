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
import { applyPatch } from 'fast-json-patch';
import type { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { EntityType } from '../../../enums/entity.enum';
import {
  AIApplication,
  ApplicationType,
  DevelopmentStage,
} from '../../../generated/entity/ai/aiApplication';
import { RegistryAsset } from '../../../rest/aiRegistryAPI';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { getEntityRulesValidation } from '../../../utils/RuleEnforcementUtils';
import { REGISTRY_CONFIGURATION } from './RegistryAssetForm.constants';
import {
  brokenAssignmentRule,
  buildRegistryCreate,
  buildRegistryPatch,
  getRegistryFormDefaults,
  getRegistryLifecycle,
  initialRegistryType,
  inlineTypeName,
  keepsDataProducts,
  registryDefaultKind,
  registryKindDefaults,
  syncPromptVariables,
  toRegistryId,
} from './RegistryAssetForm.utils';

describe('registry authoring', () => {
  const domain = { id: 'd', type: 'domain', fullyQualifiedName: 'Sales' };
  const service = {
    id: 's',
    type: 'llmService',
    fullyQualifiedName: 'my.service',
  };
  const asset = {
    id: 'a',
    name: 'agent',
    applicationType: ApplicationType.Agent,
    developmentStage: DevelopmentStage.Production,
    domains: [domain],
    governanceMetadata: {
      registrationStatus: 'Approved',
      riskAssessment: { assessedBy: 'reviewer' },
    },
  } as RegistryAsset;

  it('stores declared skill consumers and data as catalog references', () => {
    const consumer = { id: 'a', type: 'aiApplication', name: 'Assistant' };
    const table = { id: 't', type: 'table', name: 'Orders' };
    const request = buildRegistryCreate('aiSkill', {
      name: 'summarize',
      instructions: 'Summarize open orders.',
      usedByAgents: [
        { id: consumer.id, label: consumer.name, value: consumer },
      ],
      dataSources: [{ id: table.id, label: table.name, value: table }],
    });

    expect(request).toMatchObject({
      usedByAgents: [consumer],
      dataSources: [table],
    });
  });

  it('serializes references according to the create endpoint and preserves template whitespace', () => {
    expect(
      buildRegistryCreate('llmModel', {
        name: '  model  ',
        baseModel: 'base',
        service: { id: 's', label: 'service', value: service },
        domains: [{ id: 'd', label: 'Sales', value: domain }],
      })
    ).toEqual({
      name: 'model',
      baseModel: 'base',
      service: 'my.service',
      domains: ['Sales'],
    });
    expect(
      buildRegistryCreate('promptTemplate', {
        name: 'p',
        templateContent: '  {{body}}\n',
      })
    ).toEqual({ name: 'p', templateContent: '  {{body}}\n' });
  });

  it('preserves metadata, registration state and untouched relationships when editing', () => {
    const defaults = getRegistryFormDefaults('aiApplication', asset);

    expect(buildRegistryPatch('aiApplication', asset, defaults)).toEqual([]);
    expect(
      buildRegistryPatch('aiApplication', asset, {
        ...defaults,
        governanceMetadata_riskAssessment_riskLevel: {
          id: 'High',
          label: 'High',
        },
      })
    ).toEqual([
      {
        op: 'add',
        path: '/governanceMetadata/riskAssessment/riskLevel',
        value: 'High',
      },
    ]);
  });

  it('cannot set lifecycle state through form values or overwrite immutable names', () => {
    expect(
      buildRegistryCreate('aiApplication', {
        name: 'agent',
        entityStatus: 'Approved',
        governanceStatus: 'Approved',
        governanceMetadata: { registrationStatus: 'Approved' },
      })
    ).toEqual({ name: 'agent' });
    expect(
      buildRegistryPatch('aiApplication', asset, {
        ...getRegistryFormDefaults('aiApplication', asset),
        name: 'renamed',
      })
    ).toEqual([]);
  });

  it('only records supplied EU risk and deployment evidence on create', () => {
    const defaults = getRegistryFormDefaults('aiApplication');

    expect(buildRegistryCreate('aiApplication', defaults)).not.toHaveProperty(
      'governanceMetadata'
    );

    const body = buildRegistryCreate('aiApplication', {
      ...defaults,
      euAIAct_highRiskSystems: [{ id: 'employment', label: 'Employment' }],
      scopeAndDeployment_deploymentRegions: 'DE\nFR',
    });

    expect(body.governanceMetadata).toEqual({
      aiCompliance: {
        complianceRecords: [
          {
            framework: 'EU_AI_Act',
            status: 'UnderReview',
            euAIAct: { highRiskSystems: { employment: true } },
            scopeAndDeployment: { deploymentRegions: ['DE', 'FR'] },
          },
        ],
      },
    });
  });

  it('updates the newest EU assessment while retaining explicit negatives, other frameworks and assessment history', () => {
    const history = [
      { framework: 'NIST_AI_RMF', status: 'Compliant' },
      {
        framework: 'EU_AI_Act',
        assessedAt: 1,
        status: 'NonCompliant',
        euAIAct: { riskRationale: 'Historical' },
      },
      {
        framework: 'EU_AI_Act',
        assessedAt: 2,
        status: 'UnderReview',
        euAIAct: {
          riskRationale: 'Current',
          highRiskSystems: { employment: true, criticalInfrastructure: false },
        },
      },
    ];
    const existing = {
      ...asset,
      governanceMetadata: { aiCompliance: { complianceRecords: history } },
    } as AIApplication;
    const defaults = getRegistryFormDefaults('aiApplication', existing);

    expect(defaults.euAIAct_riskRationale).toBe('Current');
    expect(defaults.euAIAct_highRiskSystems).toEqual([
      expect.objectContaining({ id: 'employment' }),
    ]);

    const patch = buildRegistryPatch('aiApplication', existing, {
      ...defaults,
      euAIAct_riskRationale: 'Updated',
      euAIAct_highRiskSystems: [
        { id: 'lawEnforcement', label: 'Law enforcement' },
      ],
    });

    expect(
      applyPatch(existing, patch, false, false).newDocument.governanceMetadata
    ).toEqual({
      aiCompliance: {
        complianceRecords: [
          ...history.slice(0, 2),
          {
            ...history[2],
            euAIAct: {
              riskRationale: 'Updated',
              highRiskSystems: {
                employment: false,
                criticalInfrastructure: false,
                lawEnforcement: true,
              },
            },
          },
        ],
      },
    });
  });

  it('round-trips the applications loading a skill and its referenced catalog assets', () => {
    const agent = { id: 'agent-id', type: 'aiApplication', name: 'assistant' };
    const table = { id: 'table-id', type: 'table', name: 'orders' };
    const skill = {
      id: 'skill-id',
      name: 'triage',
      instructions: 'Inspect',
      usedByAgents: [agent],
      dataSources: [table],
    };
    const values = getRegistryFormDefaults('aiSkill', skill);

    expect(buildRegistryCreate('aiSkill', values)).toMatchObject({
      usedByAgents: [agent],
      dataSources: [table],
    });
    expect(buildRegistryPatch('aiSkill', skill, values)).toEqual([]);
    expect(
      buildRegistryPatch('aiSkill', skill, { ...values, dataSources: [] })
    ).toEqual([{ op: 'remove', path: '/dataSources' }]);
  });

  it('preserves skill package contents and MCP tool access controls', () => {
    const files = [
      {
        path: 'examples/query.md',
        kind: 'Reference',
        content: '  sample\n',
        sizeBytes: 9,
      },
    ];

    expect(
      buildRegistryCreate('aiSkill', {
        instructions: '  do work\n',
        allowedTools: 'lookup\nread',
        files,
      })
    ).toEqual({
      instructions: '  do work\n',
      allowedTools: ['lookup', 'read'],
      files,
    });

    const tools = [
      {
        name: 'search',
        dataAccess: { readsData: true, writesData: false },
        sideEffects: false,
      },
    ];

    expect(buildRegistryCreate('mcpServer', { tools })).toEqual({ tools });
  });

  it('uses the canonical workflow status and honors explicit edit status denial', () => {
    const allow = getDerivedPermissionFlags({
      EditAll: true,
    } as OperationPermission);
    const deny = getDerivedPermissionFlags({
      EditAll: true,
      EditStatus: false,
    } as OperationPermission);

    expect(
      getRegistryLifecycle(
        'aiApplication',
        { ...asset, entityStatus: 'Unprocessed' } as RegistryAsset,
        allow
      ).canSubmit
    ).toBe(false);
    expect(
      getRegistryLifecycle(
        'aiApplication',
        { ...asset, entityStatus: 'In Review' } as RegistryAsset,
        allow
      ).inReview
    ).toBe(true);

    const draft = { ...asset, entityStatus: 'Draft' } as RegistryAsset;

    expect(getRegistryLifecycle('aiApplication', draft, allow)).toMatchObject({
      canSubmit: true,
      missingReviewer: true,
    });
    expect(getRegistryLifecycle('aiApplication', draft, deny).canSubmit).toBe(
      false
    );
  });

  it('lets a user who may edit only the description request a review', () => {
    const draft = { ...asset, entityStatus: 'Draft' } as RegistryAsset;
    const partial = getDerivedPermissionFlags({
      EditAll: false,
      EditDescription: true,
    } as OperationPermission);

    expect(
      getRegistryLifecycle('aiApplication', draft, partial).canSubmit
    ).toBe(true);
  });

  it('starts a model as a base model and keeps its type required', () => {
    expect(getRegistryFormDefaults('llmModel').modelType).toMatchObject({
      id: 'BaseModel',
    });
    expect(
      REGISTRY_CONFIGURATION.llmModel.find(({ path }) => path === 'modelType')
        ?.required
    ).toBe(true);
  });

  it('keeps data products only while the asset stays inside their domain', () => {
    expect(keepsDataProducts(['Sales'], ['Sales.Retail'])).toBe(true);
    expect(keepsDataProducts(['Sales.Retail'], ['Sales'])).toBe(false);
    expect(keepsDataProducts(['Sales'], ['Finance'])).toBe(false);
    expect(keepsDataProducts(['Sales'], [])).toBe(false);
  });

  describe('assignment rules', () => {
    const relaxed = getEntityRulesValidation([], EntityType.AI_SKILL);
    const strict = {
      ...relaxed,
      canAddMultipleTeamOwner: false,
      canAddMultipleDomains: false,
      requireDomainForDataProduct: true,
    };
    const pick = (...types: string[]) =>
      types.map((type, index) => ({
        id: `${type}-${index}`,
        label: type,
        value: { id: `${type}-${index}`, type },
      }));

    it.each([
      ['owners', pick('user', 'user'), [], undefined],
      ['owners', pick('team'), [], undefined],
      [
        'owners',
        pick('team', 'user'),
        [],
        'message.owner-multiple-users-or-single-team',
      ],
      ['domains', pick('domain'), [], undefined],
      [
        'domains',
        pick('domain', 'domain'),
        [],
        'message.select-only-one-domain',
      ],
      [
        'dataProducts',
        pick('dataProduct'),
        [],
        'message.select-domain-to-add-data-product',
      ],
      ['dataProducts', pick('dataProduct'), ['Sales'], undefined],
      ['dataProducts', [], [], undefined],
    ])('checks %s %#', (path, value, domains, expected) => {
      const field = { path, label: path };

      expect(brokenAssignmentRule(field, value, strict, domains)).toBe(
        expected
      );
      expect(
        brokenAssignmentRule(field, value, relaxed, domains)
      ).toBeUndefined();
    });
  });

  it('opens the form as an AI Application of type Agent when asked for an agent', () => {
    expect(initialRegistryType('agent', ['llmModel'])).toBe('aiApplication');
    expect(initialRegistryType(undefined, ['llmModel'])).toBe('llmModel');
    expect(registryDefaultKind('aiApplication', undefined, 'agent')).toBe(
      'agent'
    );
    expect(registryDefaultKind('aiApplication')).toBe('aiApplication');
    expect(registryKindDefaults('agent')).toEqual({
      applicationType: { id: 'Agent', label: 'Agent' },
    });
    expect(registryKindDefaults('llmModel')).toEqual({});
  });
});

describe('new asset helpers', () => {
  it('lowercases a type name mid-sentence but keeps acronyms', () => {
    expect(inlineTypeName('LLM Model')).toBe('LLM model');
    expect(inlineTypeName('Agent')).toBe('agent');
    expect(inlineTypeName('AI Skill')).toBe('AI skill');
  });

  it('derives the saved ID from the name people type', () => {
    expect(toRegistryId('  Support Triage Agent! ')).toBe(
      'support_triage_agent'
    );
    expect(toRegistryId('GPT-4o mini')).toBe('gpt-4o_mini');
    expect(toRegistryId('contract-review')).toBe('contract-review');
    expect(toRegistryId('!!!')).toBe('');
    expect(toRegistryId(undefined)).toBe('');
  });

  it('lists prompt variables in order and keeps what was filled in', () => {
    const current = [
      { name: 'customer', description: 'Who wrote in', required: false },
    ];

    expect(
      syncPromptVariables(
        'Hi {{ customer }}, re {{topic}} and {{customer}}',
        current
      )
    ).toEqual([current[0], { name: 'topic', required: true }]);
    expect(syncPromptVariables('No variables', current)).toEqual([]);
  });

  it('returns the same list when the prompt uses the same variables', () => {
    const current = [{ name: 'topic' }];

    expect(syncPromptVariables('About {{topic}}', current)).toBe(current);
  });
});
