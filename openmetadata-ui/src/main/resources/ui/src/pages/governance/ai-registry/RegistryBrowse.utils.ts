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

import { upperFirst } from 'lodash';
import { DateTime } from 'luxon';
import { isAIRegistryEntityType } from '../../../constants/aiRegistry.constants';
import type { EntityReference } from '../../../generated/type/entityReference';
import type { RegistryAssetType } from '../../../rest/aiRegistryAPI';

import { registryStatusFilter } from './RegistryStatus.utils';

export type RegistryView = 'table' | 'cards' | 'board';
export type RegistrySort = 'updated' | 'name';
export type RegistryTypeFilter = RegistryAssetType | 'agent';
export type RegistryFilters = {
  domain?: string[];
  product?: string[];
  status?: string[];
  type?: RegistryTypeFilter[];
};
export const REGISTRY_FILTER_KEYS = [
  'type',
  'domain',
  'product',
  'status',
] as const;

export interface RegistryRow {
  id: string;
  entityType: RegistryAssetType;
  name: string;
  displayName?: string;
  fullyQualifiedName: string;
  description?: string;
  applicationType?: string;
  owners?: EntityReference[];
  domains?: EntityReference[];
  dataProducts?: EntityReference[];
  status?: string;
  deployment?: string;
  developmentStage?: string;
  weeklyUsage?: number | string;
  accessesPII?: boolean;
  riskLevel?: string;
  registeredAt?: number;
  updatedAt?: number;
}

export const formatReviewCreatedAt = (
  createdAt: number | undefined,
  locale: string,
  now = Date.now()
): string => {
  if (createdAt === undefined || !Number.isFinite(createdAt)) {
    return '';
  }
  const date = DateTime.fromMillis(createdAt, { locale });
  const today = DateTime.fromMillis(now, { locale });
  if (!date.isValid) {
    return '';
  }
  const calendarDay = () =>
    upperFirst(date.toRelativeCalendar({ base: today, unit: 'days' }) ?? '');
  if (date.hasSame(today, 'day')) {
    const hoursAgo = today.diff(date, 'hours').hours;
    if (hoursAgo >= 0 && hoursAgo < 3) {
      return date.toRelative({ base: today }) ?? '';
    }

    return `${calendarDay()}, ${date.toFormat('HH:mm')}`;
  }
  if (date.hasSame(today.minus({ days: 1 }), 'day')) {
    return calendarDay();
  }

  return date.toLocaleString({
    month: 'short',
    day: 'numeric',
    year: date.year === today.year ? undefined : 'numeric',
  });
};

export const classifyApplication = (type?: string) =>
  type === 'Agent' || type === 'MultiAgent';

const AGENT_TYPES = ['Agent', 'MultiAgent'];
const anyOf = (clauses: object[]) =>
  clauses.length === 1
    ? clauses[0]
    : { bool: { should: clauses, minimum_should_match: 1 } };

// Agents and other applications share one index; picking only one of them hides the other.
function applicationTypeFilter(type: RegistryTypeFilter[]) {
  const agent = type.includes('agent');
  const application = type.includes('aiApplication');
  if (agent === application) {
    return undefined;
  }
  const agents = { terms: { 'applicationType.keyword': AGENT_TYPES } };

  return {
    bool: {
      must_not: [
        application
          ? agents
          : {
              bool: {
                filter: [{ term: { entityType: 'aiApplication' } }],
                must_not: [agents],
              },
            },
      ],
    },
  };
}

export const buildRegistryFilter = ({
  domain = [],
  product = [],
  status = [],
  type = [],
}: RegistryFilters) => {
  const filter: object[] = [];
  if (domain.length) {
    filter.push({ terms: { 'domains.fullyQualifiedName': domain } });
  }
  if (product.length) {
    filter.push({ terms: { 'dataProducts.fullyQualifiedName': product } });
  }
  if (status.length) {
    filter.push(anyOf(status.map(registryStatusFilter)));
  }
  const application = applicationTypeFilter(type);
  if (application) {
    filter.push(application);
  }

  return filter.length ? { query: { bool: { filter } } } : undefined;
};

export const registryPageNumber = (value: string | null) => {
  const n = Number(value);

  return Number.isSafeInteger(n) && n > 0 ? n : 1;
};
export const readRegistryFilters = (
  params: URLSearchParams
): RegistryFilters => ({
  domain: params.getAll('domain').filter(Boolean),
  product: params.getAll('product').filter(Boolean),
  status: params.getAll('status').filter(Boolean),
  type: params
    .getAll('type')
    .filter(
      (type): type is RegistryTypeFilter =>
        isAIRegistryEntityType(type) || type === 'agent'
    ),
});

/** Search indexes for the picked types; none picked means every registry index. */
export const registryIndexTypes = (type: RegistryTypeFilter[] = []) =>
  new Set(type.map((item) => (item === 'agent' ? 'aiApplication' : item)));

export const registryView = (value: string | null): RegistryView =>
  value === 'cards' || value === 'board' ? value : 'table';

export const registrySort = (value: string | null): RegistrySort =>
  value === 'name' ? 'name' : 'updated';
