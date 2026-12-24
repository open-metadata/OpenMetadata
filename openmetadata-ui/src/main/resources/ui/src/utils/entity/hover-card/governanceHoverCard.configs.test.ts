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
import { SearchIndex } from '../../../enums/search.enum';
import type { Classification } from '../../../generated/entity/classification/classification';
import type { Tag } from '../../../generated/entity/classification/tag';
import {
  ContractExecutionStatus,
  DataContract,
} from '../../../generated/entity/data/dataContract';
import type { Glossary } from '../../../generated/entity/data/glossary';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import {
  OntologyConcept,
  OntologyDefinitionStatus,
} from '../../../generated/entity/data/ontologyConcept';
import {
  DataProduct,
  Visibility,
} from '../../../generated/entity/domains/dataProduct';
import { Domain, DomainType } from '../../../generated/entity/domains/domain';
import type { Policy } from '../../../generated/entity/policies/policy';
import { getContract } from '../../../rest/contractAPI';
import { getDataProductByName } from '../../../rest/dataProductAPI';
import { getDomainByName } from '../../../rest/domainAPI';
import {
  getGlossariesByName,
  getGlossaryTermByFQN,
} from '../../../rest/glossaryAPI';
import { getOntologyConceptByName } from '../../../rest/ontologyAPI';
import { getPolicyByName } from '../../../rest/rolesAPIV1';
import { searchQuery } from '../../../rest/searchAPI';
import { getClassificationByName, getTagByFqn } from '../../../rest/tagAPI';
import { formatDuration } from '../../date-time/DateTimeUtils';
import { getQueryFilterForDomain } from '../../DomainFilterUtils';
import entityUtilClassBase from '../../EntityUtilClassBase';
import { getTermQuery } from '../../SearchPureUtils';
import {
  CLASSIFICATION_HOVER_CARD_CONFIG,
  DATA_CONTRACT_HOVER_CARD_CONFIG,
  DATA_PRODUCT_HOVER_CARD_CONFIG,
  DOMAIN_HOVER_CARD_CONFIG,
  formatEffectiveRange,
  GLOSSARY_HOVER_CARD_CONFIG,
  GLOSSARY_TERM_HOVER_CARD_CONFIG,
  ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG,
  POLICY_HOVER_CARD_CONFIG,
  TAG_HOVER_CARD_CONFIG,
} from './governanceHoverCard.configs';
import { HOVER_CARD_CONFIGS } from './hoverCard.configs';
import { HOVER_CARD_FAMILY_BY_TYPE } from './hoverCard.constants';
import type { HoverCardView } from './hoverCard.types';

jest.mock('../../../rest/contractAPI', () => ({
  getContract: jest.fn(),
}));
jest.mock('../../../rest/dataProductAPI', () => ({
  getDataProductByName: jest.fn(),
}));
jest.mock('../../../rest/domainAPI', () => ({ getDomainByName: jest.fn() }));
jest.mock('../../../rest/glossaryAPI', () => ({
  getGlossariesByName: jest.fn(),
  getGlossaryTermByFQN: jest.fn(),
}));
jest.mock('../../../rest/ontologyAPI', () => ({
  getOntologyConceptByName: jest.fn(),
}));
jest.mock('../../../rest/rolesAPIV1', () => ({ getPolicyByName: jest.fn() }));
jest.mock('../../../rest/searchAPI', () => ({ searchQuery: jest.fn() }));
jest.mock('../../../rest/tagAPI', () => ({
  getClassificationByName: jest.fn(),
  getTagByFqn: jest.fn(),
}));

// Keys stay readable, with their interpolation values, so a test can tell
// "1 role" from "3 roles" and which duration an SLA carries.
const t = ((key: string, options?: Record<string, unknown>) =>
  options ? `${key}${JSON.stringify(options)}` : key) as unknown as TFunction;

const AT = 1_733_380_000_000;
const OWNER = { id: 'u1', type: 'team', name: 'analytics' };
const EXPERT = { id: 'u2', type: 'user', name: 'laura' };
const REVIEWER = { id: 'u3', type: 'user', name: 'adam' };
const DOMAIN_REF = {
  id: 'd1',
  type: 'domain',
  name: 'Sales',
  fullyQualifiedName: 'Sales',
};

const pillValues = (view: HoverCardView) =>
  Object.fromEntries(view.pills.map((pill) => [pill.id, pill.value]));

const rowIds = (view: HoverCardView) => view.rows.map((row) => row.id);

const domainFact = (id: string) =>
  DOMAIN_HOVER_CARD_CONFIG.liveFacts?.find((fact) => fact.id === id);

const GOVERNANCE_TYPES = [
  EntityType.DOMAIN,
  EntityType.DATA_PRODUCT,
  EntityType.GLOSSARY,
  EntityType.GLOSSARY_TERM,
  EntityType.CLASSIFICATION,
  EntityType.TAG,
  EntityType.DATA_CONTRACT,
  EntityType.POLICY,
  EntityType.ONTOLOGY_CONCEPT,
];

describe('governance hover-card configs', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('registers all nine types in the governance family', () => {
    for (const type of GOVERNANCE_TYPES) {
      expect(HOVER_CARD_CONFIGS[type]).toBeDefined();
      expect(HOVER_CARD_FAMILY_BY_TYPE[type]).toBe('governance');
    }
  });

  describe('domain', () => {
    it('full: type, Owner and Expert rows, path to its parent', () => {
      const view = DOMAIN_HOVER_CARD_CONFIG.toCard(
        {
          name: 'DataEngineering',
          displayName: 'Data Engineering',
          domainType: DomainType.Aggregate,
          owners: [OWNER],
          experts: [EXPERT],
        } as Domain,
        'Engineering.DataEngineering',
        t
      );

      expect(view.title).toBe('Data Engineering');
      expect(view.path).toEqual(['Engineering']);
      expect(pillValues(view)).toEqual({ 'domain-type': 'Aggregate' });
      expect(rowIds(view)).toEqual(['owners', 'experts']);
      expect(view.status).toBeUndefined();
    });

    it('counts its assets through search without listing them', async () => {
      (searchQuery as jest.Mock).mockResolvedValue({
        hits: { total: { value: 125 } },
      });

      const result = await domainFact('assets')?.load(
        {} as Domain,
        'Engineering',
        t
      );

      expect(searchQuery).toHaveBeenCalledWith({
        query: '',
        pageNumber: 1,
        pageSize: 0,
        queryFilter: getQueryFilterForDomain('Engineering'),
        searchIndex: SearchIndex.ALL,
        trackTotalHits: true,
      });
      expect(result?.pills).toEqual([
        { id: 'assets', label: 'label.asset-plural', value: 125 },
      ]);
    });

    it('counts its direct sub-domains, not every level below it', async () => {
      (searchQuery as jest.Mock).mockResolvedValue({
        hits: { total: { value: 3 } },
      });

      const result = await domainFact('sub-domains')?.load(
        {} as Domain,
        'Engineering',
        t
      );

      expect(searchQuery).toHaveBeenCalledWith({
        query: '',
        pageNumber: 1,
        pageSize: 0,
        queryFilter: getTermQuery({
          'parent.fullyQualifiedName.keyword': 'Engineering',
        }),
        searchIndex: SearchIndex.DOMAIN,
        trackTotalHits: true,
      });
      expect(result?.pills).toEqual([
        { id: 'sub-domains', label: 'label.sub-domain-plural', value: 3 },
      ]);
    });

    it('fetches owners and experts', async () => {
      await DOMAIN_HOVER_CARD_CONFIG.fetch?.(
        'Engineering',
        DOMAIN_HOVER_CARD_CONFIG.fields
      );

      expect(getDomainByName).toHaveBeenCalledWith('Engineering', {
        fields: 'owners,experts',
      });
    });
  });

  describe('data product', () => {
    it('full: status, visibility and SLA as words, its domain as the path', async () => {
      const view = DATA_PRODUCT_HOVER_CARD_CONFIG.toCard(
        {
          name: 'Customer360',
          displayName: 'Customer 360',
          entityStatus: EntityStatus.Deprecated,
          visibility: Visibility.Organisation,
          sla: { dataFreshness: 360 },
          domains: [DOMAIN_REF],
          experts: [EXPERT],
        } as DataProduct,
        'Customer360',
        t
      );

      await DATA_PRODUCT_HOVER_CARD_CONFIG.fetch?.(
        'Customer360',
        DATA_PRODUCT_HOVER_CARD_CONFIG.fields
      );

      expect(getDataProductByName).toHaveBeenCalledWith('Customer360', {
        fields: 'experts,domains',
      });
      expect(view.path).toEqual(['Sales']);
      expect(view.status).toEqual({
        status: 'warning',
        label: 'label.deprecated',
        time: undefined,
      });
      expect(pillValues(view)).toEqual({
        visibility: 'Organisation',
        sla: `label.fresh-within${JSON.stringify({
          duration: formatDuration(360 * 60_000),
        })}`,
      });
      expect(rowIds(view)).toEqual(['experts']);
    });

    it('an SLA with only a tier shows the tier', () => {
      const view = DATA_PRODUCT_HOVER_CARD_CONFIG.toCard(
        { name: 'p', sla: { tier: 'GOLD' } } as DataProduct,
        'p',
        t
      );

      expect(pillValues(view).sla).toBe('Gold');
    });

    it('counts the assets tagged with this data product', async () => {
      (searchQuery as jest.Mock).mockResolvedValue({
        hits: { total: { value: 18 } },
      });

      const result = await DATA_PRODUCT_HOVER_CARD_CONFIG.liveFacts?.[0].load(
        {} as DataProduct,
        'Customer360',
        t
      );

      expect(
        (searchQuery as jest.Mock).mock.calls[0][0].queryFilter
      ).toMatchObject({
        query: {
          bool: {
            must: [
              {
                term: { 'dataProducts.fullyQualifiedName': 'Customer360' },
              },
            ],
          },
        },
      });
      expect(result?.pills?.[0].value).toBe(18);
    });

    it('sparse: no status, no pill values, no path, the Experts row empty', () => {
      const view = DATA_PRODUCT_HOVER_CARD_CONFIG.toCard(
        { name: 'p' } as DataProduct,
        'p',
        t
      );

      expect(view.status).toBeUndefined();
      expect(view.path).toEqual([]);
      expect(Object.values(pillValues(view))).toEqual([
        undefined,
        undefined,
        undefined,
      ]);
    });
  });

  describe('glossary and glossary term', () => {
    it('glossary: terms, usage and reviewers; fetched with deleted ones', async () => {
      const view = GLOSSARY_HOVER_CARD_CONFIG.toCard(
        {
          name: 'BusinessGlossary',
          termCount: 86,
          usageCount: 412,
          reviewers: [REVIEWER],
        } as Glossary,
        'BusinessGlossary',
        t
      );
      await GLOSSARY_HOVER_CARD_CONFIG.fetch?.(
        'BusinessGlossary',
        GLOSSARY_HOVER_CARD_CONFIG.fields
      );

      expect(pillValues(view)).toEqual({ terms: 86, usage: 412 });
      expect(rowIds(view)).toEqual(['reviewers']);
      expect(getGlossariesByName).toHaveBeenCalledWith('BusinessGlossary', {
        fields: 'reviewers,termCount,usageCount',
        include: 'all',
      });
    });

    it('term: its status and when, synonyms, usage, path through its glossary', async () => {
      const view = GLOSSARY_TERM_HOVER_CARD_CONFIG.toCard(
        {
          name: 'CLV',
          displayName: 'Customer Lifetime Value',
          entityStatus: EntityStatus.Approved,
          updatedAt: AT,
          changeDescription: {
            fieldsUpdated: [
              { name: 'entityStatus', oldValue: 'Draft', newValue: 'Approved' },
            ],
          },
          synonyms: ['CLV', 'LTV'],
          usageCount: 18,
          reviewers: [REVIEWER],
        } as GlossaryTerm,
        'BusinessGlossary.Finance.CLV',
        t
      );

      expect(view.status).toEqual({
        status: 'success',
        label: 'label.approved',
        time: AT,
      });

      await GLOSSARY_TERM_HOVER_CARD_CONFIG.fetch?.(
        'BusinessGlossary.Finance.CLV',
        GLOSSARY_TERM_HOVER_CARD_CONFIG.fields
      );

      expect(getGlossaryTermByFQN).toHaveBeenCalledWith(
        'BusinessGlossary.Finance.CLV',
        { fields: 'reviewers,usageCount', include: 'all' }
      );
      expect(view.path).toEqual(['BusinessGlossary', 'Finance']);
      expect(pillValues(view)).toEqual({
        synonyms: 'CLV, LTV',
        'tagged-on': 18,
      });
    });

    it('term: an edit that left the status alone does not date it', () => {
      const view = GLOSSARY_TERM_HOVER_CARD_CONFIG.toCard(
        {
          name: 'CLV',
          entityStatus: EntityStatus.Approved,
          updatedAt: AT,
          changeDescription: {
            fieldsUpdated: [
              { name: 'description', oldValue: 'a', newValue: 'b' },
            ],
          },
        } as GlossaryTerm,
        'g.CLV',
        t
      );

      expect(view.status).toEqual({
        status: 'success',
        label: 'label.approved',
        time: undefined,
      });
    });

    it.each([
      [EntityStatus.InReview, 'brand', 'label.in-review'],
      [EntityStatus.Draft, 'gray', 'label.draft'],
      [EntityStatus.Rejected, 'error', 'label.rejected'],
      [EntityStatus.Deprecated, 'warning', 'label.deprecated'],
    ])('term status %s is a %s line', (entityStatus, status, label) => {
      const view = GLOSSARY_TERM_HOVER_CARD_CONFIG.toCard(
        { name: 'x', entityStatus } as GlossaryTerm,
        'g.x',
        t
      );

      expect(view.status).toEqual({ status, label, time: undefined });
    });

    it('a deleted term shows Deleted over its approval', () => {
      const view = GLOSSARY_TERM_HOVER_CARD_CONFIG.toCard(
        {
          name: 'x',
          deleted: true,
          updatedAt: AT,
          entityStatus: EntityStatus.Approved,
        } as GlossaryTerm,
        'g.x',
        t
      );

      expect(view.status).toEqual({ status: 'deleted', time: AT });
    });
  });

  describe('classification and tag', () => {
    it('classification: tags, usage and its two setting badges', () => {
      const view = CLASSIFICATION_HOVER_CARD_CONFIG.toCard(
        {
          name: 'PII',
          termCount: 6,
          usageCount: 540,
          mutuallyExclusive: true,
          autoClassificationConfig: { enabled: true },
        } as Classification,
        'PII',
        t
      );

      expect(pillValues(view)).toEqual({ tags: 6, usage: 540 });
      expect(view.badges?.map((badge) => badge.label)).toEqual([
        'label.auto-classification',
        'label.mutually-exclusive',
      ]);
      expect(view.rows).toEqual([]);
    });

    it('classification without those settings has no badges', () => {
      const view = CLASSIFICATION_HOVER_CARD_CONFIG.toCard(
        { name: 'PII' } as Classification,
        'PII',
        t
      );

      expect(view.badges).toEqual([]);
    });

    it('tag: its own chip in its colour, usage, Owner and Domain rows', async () => {
      const view = TAG_HOVER_CARD_CONFIG.toCard(
        {
          name: 'Sensitive',
          fullyQualifiedName: 'PII.Sensitive',
          style: { color: '#f04438' },
          usageCount: 312,
          owners: [OWNER],
          domains: [DOMAIN_REF],
        } as Tag,
        'PII.Sensitive',
        t
      );
      await TAG_HOVER_CARD_CONFIG.fetch?.(
        'PII.Sensitive',
        TAG_HOVER_CARD_CONFIG.fields
      );

      expect(view.path).toEqual(['PII']);
      expect(view.visualTags).toEqual([
        expect.objectContaining({
          tagFQN: 'PII.Sensitive',
          style: { color: '#f04438' },
        }),
      ]);
      expect(pillValues(view)).toEqual({ usage: 312 });
      expect(rowIds(view)).toEqual(['owners', 'domains']);
      expect(getTagByFqn).toHaveBeenCalledWith('PII.Sensitive', {
        fields: 'owners,domains,usageCount',
        include: 'all',
      });
      expect(getClassificationByName).not.toHaveBeenCalled();
    });
  });

  describe('data contract', () => {
    const CONTRACT = {
      name: 'dim_address_contract',
      displayName: 'dim_address contract',
      latestResult: {
        status: ContractExecutionStatus.Failed,
        timestamp: AT,
      },
      sla: { availabilityTime: '07:00' },
      qualityExpectations: Array.from({ length: 12 }, (_, index) => ({
        id: `q${index}`,
        type: 'testCase',
      })),
      effectiveFrom: '2026-01-01T00:00:00Z',
      effectiveUntil: '2026-12-31T00:00:00Z',
      entity: {
        id: 't1',
        type: 'table',
        fullyQualifiedName: 'svc.ecommerce_db.shopify.dim_address',
      },
      reviewers: [REVIEWER],
    } as unknown as DataContract;

    it('full: last validation, SLA, quality rules, effective range, Covers and Reviewers', async () => {
      const view = DATA_CONTRACT_HOVER_CARD_CONFIG.toCard(
        CONTRACT,
        'svc.ecommerce_db.shopify.dim_address.dataContract_dim_address_contract',
        t
      );
      await DATA_CONTRACT_HOVER_CARD_CONFIG.fetch?.(
        'c',
        DATA_CONTRACT_HOVER_CARD_CONFIG.fields
      );

      expect(view.status).toEqual({
        status: 'error',
        label: 'label.validation-failed',
        time: AT,
      });
      expect(view.path).toEqual([]);
      expect(pillValues(view)).toEqual({
        sla: 'label.fresh-by{"time":"07:00"}',
        quality: 12,
        effective: formatEffectiveRange(
          CONTRACT.effectiveFrom,
          CONTRACT.effectiveUntil
        ),
      });
      expect(view.rows[0]).toEqual({
        kind: 'text',
        id: 'covers',
        label: 'label.covers',
        text: 'shopify › dim_address',
      });
      expect(rowIds(view)).toEqual(['covers', 'reviewers']);
      expect(getContract).toHaveBeenCalledWith('c', {
        fields: 'reviewers',
        include: 'all',
      });
    });

    it('an SLA with only a latency reads as "within" that duration', () => {
      const view = DATA_CONTRACT_HOVER_CARD_CONFIG.toCard(
        {
          name: 'c',
          sla: { maxLatency: { value: 6, unit: 'hour' } },
        } as unknown as DataContract,
        'c',
        t
      );

      expect(pillValues(view).sla).toBe(
        `label.fresh-within${JSON.stringify({
          duration: formatDuration(6 * 60 * 60_000),
        })}`
      );
    });

    it('sparse: no status, no pills values, no Covers row', () => {
      const view = DATA_CONTRACT_HOVER_CARD_CONFIG.toCard(
        { name: 'c' } as DataContract,
        'c',
        t
      );

      expect(view.status).toBeUndefined();
      expect(Object.values(pillValues(view))).toEqual([
        undefined,
        undefined,
        undefined,
      ]);
      expect(rowIds(view)).toEqual(['reviewers']);
    });

    it('formats the effective range by month, with an open end', () => {
      expect(formatEffectiveRange('2026-01-01T00:00:00Z')).toMatch(/–$/);
      expect(formatEffectiveRange(undefined, '2026-12-31T00:00:00Z')).toMatch(
        /^–/
      );
      expect(formatEffectiveRange('not a date')).toBeUndefined();
      expect(formatEffectiveRange()).toBeUndefined();
    });
  });

  describe('policy', () => {
    it('enabled, its rules and what it is attached to', async () => {
      const view = POLICY_HOVER_CARD_CONFIG.toCard(
        {
          name: 'PIIAccess',
          enabled: true,
          rules: [{}, {}, {}, {}, {}],
          roles: [{}, {}, {}],
          teams: [{}, {}],
        } as unknown as Policy,
        'PIIAccess',
        t
      );
      await POLICY_HOVER_CARD_CONFIG.fetch?.(
        'PIIAccess',
        POLICY_HOVER_CARD_CONFIG.fields
      );

      expect(view.status).toEqual({
        status: 'success',
        label: 'label.enabled',
      });
      expect(pillValues(view)).toEqual({
        rules: 5,
        'attached-to':
          'label.role-count{"count":3}, label.team-count{"count":2}',
      });
      expect(getPolicyByName).toHaveBeenCalledWith('PIIAccess', 'roles,teams');
    });

    it('a disabled policy is a gray line; one attached to nothing says so', () => {
      const view = POLICY_HOVER_CARD_CONFIG.toCard(
        {
          name: 'p',
          enabled: false,
          rules: [],
          roles: [],
          teams: [],
        } as unknown as Policy,
        'p',
        t
      );

      expect(view.status).toEqual({ status: 'gray', label: 'label.disabled' });
      expect(pillValues(view)).toEqual({
        rules: 0,
        'attached-to':
          'label.role-count{"count":0}, label.team-count{"count":0}',
      });
    });

    it('sparse: no status and no attachment pill', () => {
      const view = POLICY_HOVER_CARD_CONFIG.toCard(
        { name: 'p' } as Policy,
        'p',
        t
      );

      expect(view.status).toBeUndefined();
      expect(pillValues(view)['attached-to']).toBeUndefined();
    });
  });

  describe('ontology concept', () => {
    it('an approved concept is Published, with synonyms and its hierarchy', async () => {
      const view = ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG.toCard(
        {
          name: 'Customer',
          lifecycleStatus: OntologyDefinitionStatus.Approved,
          synonyms: ['Client', 'Buyer'],
          superClasses: ['https://x/Party'],
          subClasses: ['a', 'b', 'c', 'd'],
        } as unknown as OntologyConcept,
        'Commerce.Customer',
        t
      );
      (getOntologyConceptByName as jest.Mock).mockResolvedValueOnce({});
      await ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG.fetch?.(
        'Commerce.Customer',
        ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG.fields
      );

      expect(view.status).toEqual({
        status: 'success',
        label: 'label.published',
        time: undefined,
      });
      expect(pillValues(view)).toEqual({
        synonyms: 'Client, Buyer',
        hierarchy:
          'label.parent-count{"count":1}, label.child-count{"count":4}',
      });
      expect(getOntologyConceptByName).toHaveBeenCalledWith(
        'Commerce.Customer',
        { fields: 'lifecycleStatus,superClasses,subClasses' }
      );
    });

    it('re-fetches without the hierarchy when the server refuses it', async () => {
      const refused = Object.assign(new Error('axiom limit'), {
        isAxiosError: true,
        response: { status: 400 },
      });
      (getOntologyConceptByName as jest.Mock)
        .mockRejectedValueOnce(refused)
        .mockResolvedValueOnce({ name: 'Thing' });

      const concept = await ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG.fetch?.(
        'Commerce.Thing',
        ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG.fields
      );

      expect(concept).toEqual({ name: 'Thing' });
      expect(getOntologyConceptByName).toHaveBeenLastCalledWith(
        'Commerce.Thing',
        { fields: 'lifecycleStatus' }
      );
    });

    it('any other failure is the card failing', async () => {
      const denied = Object.assign(new Error('forbidden'), {
        isAxiosError: true,
        response: { status: 403 },
      });
      (getOntologyConceptByName as jest.Mock).mockRejectedValueOnce(denied);

      await expect(
        ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG.fetch?.(
          'Commerce.Thing',
          ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG.fields
        )
      ).rejects.toBe(denied);
      expect(getOntologyConceptByName).toHaveBeenCalledTimes(1);
    });

    it('deprecated wins over its review state', () => {
      const view = ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG.toCard(
        {
          name: 'Old',
          deprecated: true,
          lifecycleStatus: OntologyDefinitionStatus.Approved,
        } as unknown as OntologyConcept,
        'Commerce.Old',
        t
      );

      expect(view.status).toEqual({
        status: 'warning',
        label: 'label.deprecated',
      });
    });

    it('sparse: no status and no pills values', () => {
      const view = ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG.toCard(
        { name: 'X' } as OntologyConcept,
        'Commerce.X',
        t
      );

      expect(view.status).toBeUndefined();
      expect(Object.values(pillValues(view))).toEqual([undefined, undefined]);
    });

    it('offers View more only when the build routes concepts', () => {
      const hasLink = jest
        .spyOn(entityUtilClassBase, 'hasEntityLink')
        .mockReturnValueOnce(false);

      expect(
        ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG.viewMoreHref?.('Commerce.Customer')
      ).toBeUndefined();

      hasLink.mockRestore();
    });
  });
});
