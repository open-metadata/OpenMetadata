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
import type { ContextCardPill } from '@openmetadata/ui-core-components';
import { isAxiosError } from 'axios';
import type { TFunction } from 'i18next';
import { startCase } from 'lodash';
import { EntityType } from '../../../enums/entity.enum';
import { SearchIndex } from '../../../enums/search.enum';
import type { Classification } from '../../../generated/entity/classification/classification';
import type { Tag } from '../../../generated/entity/classification/tag';
import {
  ContractExecutionStatus,
  ContractSLA,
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
import type {
  DataProduct,
  SlaDefinition,
} from '../../../generated/entity/domains/dataProduct';
import type { Domain } from '../../../generated/entity/domains/domain';
import type { Policy } from '../../../generated/entity/policies/policy';
import type { EntityReference } from '../../../generated/entity/type';
import { Include } from '../../../generated/type/include';
import {
  LabelType,
  State,
  TagLabel,
  TagSource,
} from '../../../generated/type/tagLabel';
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
import { getEntityName } from '../../EntityNameUtils';
import entityUtilClassBase from '../../EntityUtilClassBase';
import Fqn from '../../Fqn';
import { getTermQuery } from '../../SearchPureUtils';
import type {
  HoverCardBadge,
  HoverCardConfig,
  HoverCardFactResult,
  HoverCardLiveFact,
  HoverCardRow,
  HoverCardStatus,
  HoverCardView,
} from './hoverCard.types';
import {
  getMinimalHoverCardView,
  getTextRows,
  HoverCardEntityFields,
} from './hoverCard.utils';

const MINUTE_MS = 60_000;
const UNIT_MS: Record<string, number> = {
  minute: MINUTE_MS,
  hour: 60 * MINUTE_MS,
  day: 24 * 60 * MINUTE_MS,
};

interface StatusPresentation {
  status: HoverCardStatus['status'];
  labelKey: string;
}

interface GovernanceViewParts {
  status?: HoverCardStatus;
  path?: string[];
  badges?: HoverCardBadge[];
  visualTags?: TagLabel[];
  pills?: ContextCardPill[];
  rows?: HoverCardRow[];
}

/**
 * A governance card: the shared header and description, then the type's own
 * status, pills and rows. Governance types are not data assets, so there is
 * no Owner row unless the type lists one, and an empty people row is hidden.
 * Deleted wins over the type's status.
 */
export const getGovernanceHoverCardView = (
  entity: HoverCardEntityFields,
  entityType: string,
  fqn: string,
  t: TFunction,
  parts: GovernanceViewParts = {}
): HoverCardView => {
  const base = getMinimalHoverCardView(entity, entityType, fqn, t);

  return {
    ...base,
    path: parts.path ?? base.path,
    status: base.status ?? parts.status,
    badges: parts.badges,
    visualTags: parts.visualTags,
    pills: [...base.pills, ...(parts.pills ?? [])],
    rows: parts.rows ?? [],
  };
};

export const getPeopleRow = (
  id: string,
  label: string,
  people?: EntityReference[]
): HoverCardRow => ({ kind: 'people', id, label, people: people ?? [] });

/** "PRODUCTION" → "Production": the enums are upper case on the wire. */
const toEnumLabel = (value?: string) =>
  value ? startCase(value.toLowerCase()) : undefined;

const getStatus = <K extends string>(
  map: Record<K, StatusPresentation>,
  key: K | undefined,
  t: TFunction,
  time?: number
): HoverCardStatus | undefined => {
  const presentation = key ? map[key] : undefined;

  return presentation
    ? { status: presentation.status, label: t(presentation.labelKey), time }
    : undefined;
};

/** "1 parent, 4 children"; no value when neither side was returned. */
const joinCounts = (
  parts: Array<{ key: string; items?: unknown[] }>,
  t: TFunction
) =>
  parts.some(({ items }) => items !== undefined)
    ? parts
        .map(({ key, items }) => t(key, { count: items?.length ?? 0 }))
        .join(', ')
    : undefined;

const joinSynonyms = (synonyms?: string[]) =>
  synonyms?.length ? synonyms.join(', ') : undefined;

/**
 * A count from the search index, made as the entity's own page makes it;
 * nothing is listed (`pageSize: 0`), and counts past 10,000 stay exact.
 */
export const getSearchCountFact = <E>({
  id,
  labelKey,
  searchIndex,
  getQueryFilter,
}: {
  id: string;
  labelKey: string;
  searchIndex: SearchIndex;
  getQueryFilter: (fqn: string, entity: E) => Record<string, unknown>;
}): HoverCardLiveFact<E> => ({
  id,
  pills: (t) => [{ id, label: t(labelKey) }],
  load: (entity, fqn, t): Promise<HoverCardFactResult> =>
    searchQuery({
      query: '',
      pageNumber: 1,
      pageSize: 0,
      queryFilter: getQueryFilter(fqn, entity),
      searchIndex,
      trackTotalHits: true,
    }).then((response) => ({
      pills: [{ id, label: t(labelKey), value: response.hits.total.value }],
    })),
});

const getAssetCountFact = <E>(
  getQueryFilter: (fqn: string) => Record<string, unknown>
) =>
  getSearchCountFact<E>({
    id: 'assets',
    labelKey: 'label.asset-plural',
    searchIndex: SearchIndex.ALL,
    getQueryFilter,
  });

export const DOMAIN_HOVER_CARD_CONFIG: HoverCardConfig<Domain> = {
  fields: 'owners,experts',
  // The shared domain fetcher asks for owners only.
  fetch: (fqn, fields) => getDomainByName(fqn, { fields }),
  toCard: (domain, fqn, t) =>
    getGovernanceHoverCardView(domain, EntityType.DOMAIN, fqn, t, {
      pills: [
        {
          id: 'domain-type',
          label: t('label.domain-type'),
          value: domain.domainType,
        },
      ],
      rows: [
        getPeopleRow('owners', t('label.owner'), domain.owners),
        getPeopleRow('experts', t('label.expert-plural'), domain.experts),
      ],
    }),
  liveFacts: [
    // Direct sub-domains, as the domain page counts them; the domain's
    // `childrenCount` counts every level below it.
    getSearchCountFact<Domain>({
      id: 'sub-domains',
      labelKey: 'label.sub-domain-plural',
      searchIndex: SearchIndex.DOMAIN,
      getQueryFilter: (fqn) =>
        getTermQuery({ 'parent.fullyQualifiedName.keyword': fqn }),
    }),
    getAssetCountFact<Domain>(getQueryFilterForDomain),
  ],
};

const getDataProductSla = (sla: SlaDefinition | undefined, t: TFunction) =>
  sla?.dataFreshness
    ? t('label.fresh-within', {
        duration: formatDuration(sla.dataFreshness * MINUTE_MS),
      })
    : toEnumLabel(sla?.tier);

export const DATA_PRODUCT_HOVER_CARD_CONFIG: HoverCardConfig<DataProduct> = {
  fields: 'experts,domains',
  // The shared data product fetcher asks for owners and domains only.
  fetch: (fqn, fields) => getDataProductByName(fqn, { fields }),
  toCard: (dataProduct, fqn, t) =>
    getGovernanceHoverCardView(dataProduct, EntityType.DATA_PRODUCT, fqn, t, {
      // A data product's FQN is its name alone; its place is its domain.
      path: (dataProduct.domains ?? []).map((domain) => getEntityName(domain)),
      pills: [
        {
          id: 'lifecycle',
          label: t('label.lifecycle-stage'),
          value: toEnumLabel(dataProduct.lifecycleStage),
        },
        {
          id: 'visibility',
          label: t('label.visibility'),
          value: toEnumLabel(dataProduct.visibility),
        },
        {
          id: 'sla',
          label: t('label.sla'),
          value: getDataProductSla(dataProduct.sla, t),
        },
      ],
      rows: [
        getPeopleRow('experts', t('label.expert-plural'), dataProduct.experts),
      ],
    }),
  liveFacts: [
    getAssetCountFact<DataProduct>((fqn) =>
      getTermQuery({ 'dataProducts.fullyQualifiedName': fqn })
    ),
  ],
};

export const GLOSSARY_HOVER_CARD_CONFIG: HoverCardConfig<Glossary> = {
  fields: 'reviewers,termCount,usageCount',
  // The shared glossary fetcher asks for owners only. A soft-deleted glossary
  // still loads, so the card shows it as Deleted.
  fetch: (fqn, fields) =>
    getGlossariesByName(fqn, { fields, include: Include.All }),
  toCard: (glossary, fqn, t) =>
    getGovernanceHoverCardView(glossary, EntityType.GLOSSARY, fqn, t, {
      pills: [
        {
          id: 'terms',
          label: t('label.term-plural'),
          value: glossary.termCount,
        },
        { id: 'usage', label: t('label.usage'), value: glossary.usageCount },
      ],
      rows: [
        getPeopleRow(
          'reviewers',
          t('label.reviewer-plural'),
          glossary.reviewers
        ),
      ],
    }),
};

const GLOSSARY_TERM_STATUS: Record<EntityStatus, StatusPresentation> = {
  [EntityStatus.Approved]: { status: 'success', labelKey: 'label.approved' },
  [EntityStatus.InReview]: { status: 'brand', labelKey: 'label.in-review' },
  [EntityStatus.Draft]: { status: 'gray', labelKey: 'label.draft' },
  [EntityStatus.Rejected]: { status: 'error', labelKey: 'label.rejected' },
  [EntityStatus.Deprecated]: {
    status: 'warning',
    labelKey: 'label.deprecated',
  },
  [EntityStatus.Archived]: { status: 'gray', labelKey: 'label.archived' },
  [EntityStatus.Unprocessed]: {
    status: 'gray',
    labelKey: 'label.unprocessed',
  },
};

/**
 * A term records no time for its status alone. Its last change dates the
 * status only when that change set it; any other edit would misdate it.
 */
const getTermStatusTime = (term: GlossaryTerm) => {
  const { fieldsAdded = [], fieldsUpdated = [] } = term.changeDescription ?? {};
  const statusChanged = [...fieldsAdded, ...fieldsUpdated].some(
    (change) => change.name === 'entityStatus'
  );

  return statusChanged ? term.updatedAt : undefined;
};

export const GLOSSARY_TERM_HOVER_CARD_CONFIG: HoverCardConfig<GlossaryTerm> = {
  fields: 'reviewers,usageCount',
  // The shared term fetcher asks for owners only. A soft-deleted term still
  // loads, so the card shows it as Deleted.
  fetch: (fqn, fields) =>
    getGlossaryTermByFQN(fqn, { fields, include: Include.All }),
  toCard: (term, fqn, t) =>
    getGovernanceHoverCardView(term, EntityType.GLOSSARY_TERM, fqn, t, {
      status: getStatus(
        GLOSSARY_TERM_STATUS,
        term.entityStatus,
        t,
        getTermStatusTime(term)
      ),
      pills: [
        {
          id: 'synonyms',
          label: t('label.synonym-plural'),
          value: joinSynonyms(term.synonyms),
        },
        {
          id: 'tagged-on',
          label: t('label.tagged-on'),
          value: term.usageCount,
        },
      ],
      rows: [
        getPeopleRow('reviewers', t('label.reviewer-plural'), term.reviewers),
      ],
    }),
};

export const CLASSIFICATION_HOVER_CARD_CONFIG: HoverCardConfig<Classification> =
  {
    fields: 'usageCount,termCount,autoClassificationConfig',
    // The shared classification fetcher sends no fields. A soft-deleted
    // classification still loads, so the card shows it as Deleted.
    fetch: (fqn, fields) =>
      getClassificationByName(fqn, { fields, include: Include.All }),
    toCard: (classification, fqn, t) =>
      getGovernanceHoverCardView(
        classification,
        EntityType.CLASSIFICATION,
        fqn,
        t,
        {
          badges: [
            ...(classification.autoClassificationConfig?.enabled
              ? [
                  {
                    id: 'auto-classification',
                    label: t('label.auto-classification'),
                    color: 'gray' as const,
                  },
                ]
              : []),
            ...(classification.mutuallyExclusive
              ? [
                  {
                    id: 'mutually-exclusive',
                    label: t('label.mutually-exclusive'),
                    color: 'gray' as const,
                  },
                ]
              : []),
          ],
          pills: [
            {
              id: 'tags',
              label: t('label.tag-plural'),
              value: classification.termCount,
            },
            {
              id: 'usage',
              label: t('label.usage'),
              value: classification.usageCount,
            },
          ],
        }
      ),
  };

export const TAG_HOVER_CARD_CONFIG: HoverCardConfig<Tag> = {
  fields: 'owners,domains,usageCount',
  // The shared tag fetcher sends no fields. A soft-deleted tag still loads, so
  // the card shows it as Deleted.
  fetch: (fqn, fields) => getTagByFqn(fqn, { fields, include: Include.All }),
  toCard: (tag, fqn, t) =>
    getGovernanceHoverCardView(tag, EntityType.TAG, fqn, t, {
      // The tag as it appears on an asset, in its own colour.
      visualTags: [
        {
          tagFQN: tag.fullyQualifiedName ?? fqn,
          name: tag.name,
          displayName: tag.displayName,
          style: tag.style,
          source: TagSource.Classification,
          labelType: LabelType.Manual,
          state: State.Confirmed,
        },
      ],
      pills: [{ id: 'usage', label: t('label.usage'), value: tag.usageCount }],
      rows: [
        getPeopleRow('owners', t('label.owner'), tag.owners),
        {
          kind: 'domains',
          id: 'domains',
          label: t('label.domain'),
          domains: tag.domains ?? [],
        },
      ],
    }),
};

const CONTRACT_RESULT_STATUS: Record<
  ContractExecutionStatus,
  StatusPresentation
> = {
  [ContractExecutionStatus.Success]: {
    status: 'success',
    labelKey: 'label.validation-passed',
  },
  [ContractExecutionStatus.Failed]: {
    status: 'error',
    labelKey: 'label.validation-failed',
  },
  [ContractExecutionStatus.PartialSuccess]: {
    status: 'warning',
    labelKey: 'label.partial-success',
  },
  [ContractExecutionStatus.Running]: {
    status: 'brand',
    labelKey: 'label.running',
  },
  [ContractExecutionStatus.Queued]: {
    status: 'gray',
    labelKey: 'label.queued',
  },
  [ContractExecutionStatus.Aborted]: {
    status: 'gray',
    labelKey: 'label.aborted',
  },
};

const getContractSla = (sla: ContractSLA | undefined, t: TFunction) => {
  let value: string | undefined;

  if (sla?.availabilityTime) {
    value = t('label.fresh-by', { time: sla.availabilityTime });
  } else if (sla?.maxLatency) {
    value = t('label.fresh-within', {
      duration: formatDuration(
        sla.maxLatency.value * (UNIT_MS[sla.maxLatency.unit] ?? 0)
      ),
    });
  }

  return value;
};

// Typed as Date, but JSON carries the ISO string.
const toDate = (value?: Date | string | number) => {
  const date = value ? new Date(value) : undefined;

  return date && !Number.isNaN(date.getTime()) ? date : undefined;
};

/** "Jan – Dec 2026" (or the given format); an open end shows only the known side. */
export const formatEffectiveRange = (
  from?: Date | string | number,
  until?: Date | string | number,
  options: Intl.DateTimeFormatOptions = { month: 'short', year: 'numeric' }
) => {
  const format = new Intl.DateTimeFormat(undefined, options);
  const start = toDate(from);
  const end = toDate(until);
  let range: string | undefined;

  if (start && end) {
    range = format.formatRange(start, end);
  } else if (start) {
    range = `${format.format(start)} –`;
  } else if (end) {
    range = `– ${format.format(end)}`;
  }

  return range;
};

/** "shopify › dim_address": the covered entity and its parent. */
const getCoveredEntityText = (entity?: EntityReference) =>
  entity?.fullyQualifiedName
    ? Fqn.split(entity.fullyQualifiedName)
        .slice(-2)
        .map((part) => Fqn.unquoteName(part))
        .join(' › ')
    : entity && getEntityName(entity);

export const DATA_CONTRACT_HOVER_CARD_CONFIG: HoverCardConfig<DataContract> = {
  fields: 'reviewers',
  // The shared contract fetcher sends no fields. A soft-deleted contract still
  // loads, so the card shows it as Deleted.
  fetch: (fqn, fields) => getContract(fqn, { fields, include: Include.All }),
  toCard: (contract, fqn, t) =>
    getGovernanceHoverCardView(contract, EntityType.DATA_CONTRACT, fqn, t, {
      status: getStatus(
        CONTRACT_RESULT_STATUS,
        contract.latestResult?.status,
        t,
        contract.latestResult?.timestamp
      ),
      // The FQN is the covered entity's plus the contract name; the Covers
      // row says the same in two segments.
      path: [],
      pills: [
        {
          id: 'sla',
          label: t('label.sla'),
          value: getContractSla(contract.sla, t),
        },
        {
          id: 'quality',
          label: t('label.quality-rule-plural'),
          value: contract.qualityExpectations?.length,
        },
        {
          id: 'effective',
          label: t('label.effective'),
          value: formatEffectiveRange(
            contract.effectiveFrom,
            contract.effectiveUntil
          ),
        },
      ],
      rows: [
        ...getTextRows(
          'covers',
          t('label.covers'),
          getCoveredEntityText(contract.entity)
        ),
        getPeopleRow(
          'reviewers',
          t('label.reviewer-plural'),
          contract.reviewers
        ),
      ],
    }),
};

export const POLICY_HOVER_CARD_CONFIG: HoverCardConfig<Policy> = {
  fields: 'roles,teams',
  fetch: (fqn, fields) => getPolicyByName(fqn, fields),
  toCard: (policy, fqn, t) =>
    getGovernanceHoverCardView(policy, EntityType.POLICY, fqn, t, {
      status:
        policy.enabled === undefined
          ? undefined
          : {
              status: policy.enabled ? 'success' : 'gray',
              label: t(policy.enabled ? 'label.enabled' : 'label.disabled'),
            },
      pills: [
        {
          id: 'rules',
          label: t('label.rule-plural'),
          value: policy.rules?.length,
        },
        {
          id: 'attached-to',
          label: t('label.attached-to'),
          value: joinCounts(
            [
              { key: 'label.role-count', items: policy.roles },
              { key: 'label.team-count', items: policy.teams },
            ],
            t
          ),
        },
      ],
    }),
};

const ONTOLOGY_CONCEPT_STATUS: Record<
  OntologyDefinitionStatus,
  StatusPresentation
> = {
  // An approved concept is part of a release: the design calls it Published.
  [OntologyDefinitionStatus.Approved]: {
    status: 'success',
    labelKey: 'label.published',
  },
  [OntologyDefinitionStatus.InReview]: {
    status: 'brand',
    labelKey: 'label.in-review',
  },
  [OntologyDefinitionStatus.Draft]: { status: 'gray', labelKey: 'label.draft' },
};

export const ONTOLOGY_CONCEPT_HOVER_CARD_CONFIG: HoverCardConfig<OntologyConcept> =
  {
    // The status and the hierarchy are worked out on the server, and only
    // when asked for. The concept API has no count endpoint, so the hierarchy
    // is listed; past 10,000 axioms the server refuses it with a 400, and the
    // card shows the concept without it.
    fields: 'lifecycleStatus,superClasses,subClasses',
    fetch: (fqn, fields) =>
      getOntologyConceptByName(fqn, { fields }).catch((error: unknown) =>
        isAxiosError(error) && error.response?.status === 400
          ? getOntologyConceptByName(fqn, { fields: 'lifecycleStatus' })
          : Promise.reject(error)
      ),
    // Concepts have no page in OpenMetadata yet; a build that routes them
    // overrides `hasEntityLink` as well as `getEntityLink`.
    viewMoreHref: (fqn) =>
      entityUtilClassBase.hasEntityLink(EntityType.ONTOLOGY_CONCEPT)
        ? entityUtilClassBase.getEntityLink(EntityType.ONTOLOGY_CONCEPT, fqn)
        : undefined,
    toCard: (concept, fqn, t) =>
      getGovernanceHoverCardView(concept, EntityType.ONTOLOGY_CONCEPT, fqn, t, {
        status: concept.deprecated
          ? { status: 'warning', label: t('label.deprecated') }
          : getStatus(ONTOLOGY_CONCEPT_STATUS, concept.lifecycleStatus, t),
        pills: [
          {
            id: 'synonyms',
            label: t('label.synonym-plural'),
            value: joinSynonyms(concept.synonyms),
          },
          {
            id: 'hierarchy',
            label: t('label.hierarchy'),
            value: joinCounts(
              [
                { key: 'label.parent-count', items: concept.superClasses },
                { key: 'label.child-count', items: concept.subClasses },
              ],
              t
            ),
          },
        ],
      }),
  };
