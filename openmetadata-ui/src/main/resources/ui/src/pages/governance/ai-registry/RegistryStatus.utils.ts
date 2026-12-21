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

import type { RegistryAsset } from '../../../rest/aiRegistryAPI';

interface RegistryStatusFields {
  entityStatus?: string;
  governanceMetadata?: { registrationStatus?: string };
  governanceStatus?: string;
}

const legacyStatuses = [
  { display: 'Registered', registration: 'Registered' },
  {
    display: 'Unregistered',
    registration: 'Unregistered',
    model: 'Unauthorized',
  },
  {
    display: 'In Review',
    registration: 'PendingApproval',
    model: 'PendingReview',
  },
  { display: 'Approved', registration: 'Approved', model: 'Approved' },
  { display: 'Rejected', registration: 'Rejected', model: 'Rejected' },
];

export function getRegistryStatus(
  asset: RegistryStatusFields | Pick<RegistryAsset, 'id'>
) {
  const entityStatus = 'entityStatus' in asset ? asset.entityStatus : undefined;
  if (entityStatus && entityStatus !== 'Unprocessed') {
    return entityStatus;
  }

  const registrationStatus =
    'governanceMetadata' in asset
      ? asset.governanceMetadata?.registrationStatus
      : undefined;
  const governanceStatus =
    'governanceStatus' in asset ? asset.governanceStatus : undefined;

  return (
    legacyStatuses.find(
      ({ registration, model }) =>
        registration === registrationStatus ||
        (model !== undefined && model === governanceStatus)
    )?.display ?? entityStatus
  );
}

function anyStatusMatch(queries: Record<string, unknown>[]) {
  return { bool: { should: queries, minimum_should_match: 1 } };
}

// Application and model mappings dynamically add a keyword subfield. MCP maps
// registrationStatus itself as a keyword.
function exactStatus(field: string, value: string) {
  return anyStatusMatch([
    { term: { [field]: value } },
    { term: { [field + '.keyword']: value } },
  ]);
}

const registrationField = 'governanceMetadata.registrationStatus';
const projectionField = 'aiGovernance.registrationStatus';

export function registryStatusFilter(status: string) {
  const canonical = exactStatus('entityStatus', status);
  if (status === 'Unprocessed') {
    const legacyFields = [
      registrationField,
      projectionField,
      'governanceStatus',
    ];

    return {
      bool: {
        filter: [canonical],
        must_not: legacyFields.map((field) => ({ exists: { field } })),
      },
    };
  }

  const legacy = legacyStatuses.find((entry) => entry.display === status);
  if (!legacy) {
    return canonical;
  }

  const unset = anyStatusMatch([
    { bool: { must_not: [{ exists: { field: 'entityStatus' } }] } },
    exactStatus('entityStatus', 'Unprocessed'),
  ]);
  const registration = anyStatusMatch([
    { term: { [projectionField]: legacy.registration } },
    exactStatus(registrationField, legacy.registration),
    ...(legacy.model ? [exactStatus('governanceStatus', legacy.model)] : []),
  ]);

  return anyStatusMatch([
    canonical,
    { bool: { filter: [unset, registration] } },
  ]);
}
