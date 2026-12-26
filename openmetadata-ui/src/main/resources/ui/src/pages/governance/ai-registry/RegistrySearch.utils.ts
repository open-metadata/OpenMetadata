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

import {
  AI_REGISTRY_ASSETS,
  isAIRegistryEntityType,
} from '../../../constants/aiRegistry.constants';
import { searchQuery } from '../../../rest/searchAPI';
import { DISPLAY_NAME_SORT_FIELD } from '../../../utils/EntitySortUtils';
import {
  buildRegistryFilter,
  RegistryFilters,
  registryIndexTypes,
  RegistryRow,
  RegistrySort,
} from './RegistryBrowse.utils';
import { REGISTRY_PAGE_SIZE } from './RegistryPresentation.constants';

import { getRegistryStatus } from './RegistryStatus.utils';

interface DeploymentFields {
  developmentStage?: string;
  deploymentInfo?: { deploymentType?: string; region?: string };
  governanceMetadata?: {
    aiCompliance?: {
      complianceRecords?: {
        scopeAndDeployment?: { deploymentRegions?: string[] };
      }[];
    };
  };
  extension?: unknown;
}

function customValues(properties: unknown, key: string): string[] {
  if (!properties || typeof properties !== 'object') {
    return [];
  }
  const value: unknown = Reflect.get(properties, key);
  if (typeof value === 'string') {
    return value ? [value] : [];
  }

  return Array.isArray(value)
    ? value.filter(
        (item): item is string => typeof item === 'string' && Boolean(item)
      )
    : [];
}

function deploymentSummary(asset: DeploymentFields) {
  const customEnvironment = customValues(asset.extension, 'environment')[0];
  const environment =
    customEnvironment ??
    asset.developmentStage ??
    asset.deploymentInfo?.deploymentType;
  const records =
    asset.governanceMetadata?.aiCompliance?.complianceRecords ?? [];
  const regions = new Set(
    [
      asset.deploymentInfo?.region,
      ...records.flatMap(
        (record) => record.scopeAndDeployment?.deploymentRegions ?? []
      ),
      ...customValues(asset.extension, 'region'),
      ...customValues(asset.extension, 'regions'),
    ].filter(Boolean)
  );

  const deployment = [environment, Array.from(regions).join(', ')]
    .filter(Boolean)
    .join(' · ');

  return {
    developmentStage: asset.developmentStage ?? customEnvironment,
    deployment,
  };
}

export const fetchRegistryPage = async (
  filters: RegistryFilters,
  search: string,
  page: number,
  sort: RegistrySort,
  signal: AbortSignal
) => {
  const indexTypes = registryIndexTypes(filters.type);
  const indexes = AI_REGISTRY_ASSETS.filter(
    (asset) => !indexTypes.size || indexTypes.has(asset.entityType)
  ).map((asset) => asset.searchIndex);
  const response = await searchQuery({
    searchIndex: indexes,
    query: search,
    queryFilter: buildRegistryFilter(filters),
    pageNumber: page,
    pageSize: REGISTRY_PAGE_SIZE,
    ...(sort === 'name'
      ? { sortField: DISPLAY_NAME_SORT_FIELD, sortOrder: 'asc' }
      : { sortField: 'updatedAt', sortOrder: 'desc' }),
    trackTotalHits: true,
    signal,
    fetchSource: true,
    includeFields: [
      'id',
      'entityType',
      'name',
      'displayName',
      'fullyQualifiedName',
      'description',
      'applicationType',
      'owners',
      'domains',
      'dataProducts',
      'entityStatus',
      'developmentStage',
      'extension',
      'deploymentInfo',
      'governanceStatus',
      'detection',
      'usageSummary',
      'governanceMetadata',
      'updatedAt',
    ],
  });
  const rows: RegistryRow[] = response.hits.hits.flatMap(
    ({ _source: source }) => {
      if (
        !isAIRegistryEntityType(source.entityType) ||
        !source.fullyQualifiedName
      ) {
        return [];
      }
      const governance =
        'governanceMetadata' in source ? source.governanceMetadata : undefined;
      const detection =
        'detection' in source ? source.detection : governance?.detection;
      const weeklyUsage =
        ('usageSummary' in source
          ? source.usageSummary?.weeklyStats?.count
          : undefined) ?? detection?.volume7d;

      return [
        {
          ...source,
          entityType: source.entityType,
          fullyQualifiedName: source.fullyQualifiedName,
          status: getRegistryStatus(source),
          ...deploymentSummary(source),
          weeklyUsage,
          accessesPII: governance?.dataClassification?.accessesPII,
          riskLevel: governance?.riskAssessment?.riskLevel,
          registeredAt: governance?.registeredAt,
        },
      ];
    }
  );

  return { rows, total: response.hits.total.value };
};
