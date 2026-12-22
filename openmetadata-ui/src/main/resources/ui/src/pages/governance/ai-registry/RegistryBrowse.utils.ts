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
export type RegistryFilters = {
  domain?: string;
  product?: string;
  status?: string;
  type?: RegistryAssetType | 'agent';
};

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

export const buildRegistryFilter = ({
  domain,
  product,
  status,
  type,
}: RegistryFilters) => {
  const filter = [];
  if (domain) {
    filter.push({ term: { 'domains.fullyQualifiedName': domain } });
  }
  if (product) {
    filter.push({ term: { 'dataProducts.fullyQualifiedName': product } });
  }
  if (status) {
    filter.push(registryStatusFilter(status));
  }
  if (type === 'agent') {
    filter.push({
      terms: { 'applicationType.keyword': ['Agent', 'MultiAgent'] },
    });
  } else if (type === 'aiApplication') {
    filter.push({
      bool: {
        must_not: [
          { terms: { 'applicationType.keyword': ['Agent', 'MultiAgent'] } },
        ],
      },
    });
  }

  return filter.length ? { query: { bool: { filter } } } : undefined;
};

export const registryPageNumber = (value: string | null) => {
  const n = Number(value);

  return Number.isSafeInteger(n) && n > 0 ? n : 1;
};
export const readRegistryFilters = (
  params: URLSearchParams
): RegistryFilters => {
  const type = params.get('type') ?? '';

  return {
    domain: params.get('domain') || undefined,
    product: params.get('product') || undefined,
    status: params.get('status') || undefined,
    type: isAIRegistryEntityType(type) || type === 'agent' ? type : undefined,
  };
};
export const registryView = (value: string | null): RegistryView =>
  value === 'cards' || value === 'board' ? value : 'table';

export const registrySort = (value: string | null): RegistrySort =>
  value === 'name' ? 'name' : 'updated';

export const singleFilterSelection = (value?: string) => (value ? [value] : []);
