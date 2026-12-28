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

import { Box, Card, Select } from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import type { ComponentType } from 'react';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { SearchIndex } from '../../../../../../enums/search.enum';
import {
  AccessPrincipal,
  AccessResult,
  Operation,
} from '../../../../../../generated/api/permissions/accessEvaluation';
import { getPolicyResources } from '../../../../../../rest/rolesAPIV1';
import { searchQuery } from '../../../../../../rest/searchAPI';
import { searchPrincipals } from './Debugger.api';
import { DebuggerDetails } from './DebuggerDetails';
import { DebuggerSearch } from './DebuggerSearch';
import { DebuggerStatus } from './DebuggerStatus';
import { operationLabel } from './PermissionMatrix.utils';

export interface DebuggerProps {
  /** Optional contribution supplied by the settings dialog for a completed evaluation. */
  resultActions?: ComponentType<{ result: AccessResult }>;
}

export function DebuggerQuestion({ resultActions }: DebuggerProps) {
  const { t } = useTranslation();
  const [principal, setPrincipal] = useState<AccessPrincipal>();
  const [asset, setAsset] = useState<{ resource: string; assetFqn: string }>();
  const [operation, setOperation] = useState<Operation>();
  const resources = useQuery({
    queryKey: ['debugger-resources'],
    queryFn: getPolicyResources,
    retry: false,
  });
  const descriptors = resources.data?.data ?? [];
  const operations: Operation[] = [
    ...new Set(
      descriptors
        .filter(
          (item) =>
            item.name !== 'all' && (!asset || item.name === asset.resource)
        )
        .flatMap((item) => item.operations ?? [])
    ),
  ].filter((op) => op !== Operation.All);
  const searchPeople = async (input: string) => {
    const { items } = await searchPrincipals(input);

    return items.map(({ principal: value, displayName }) => {
      const { type, name } = value;
      const label =
        displayName && displayName !== name
          ? displayName + ' (' + name + ')'
          : name;

      return {
        id: type + ':' + name,
        label: label + ' · ' + t('label.' + type),
        value,
      };
    });
  };
  const searchAssets = async (input: string) => {
    const response = await searchQuery({
      searchIndex: SearchIndex.DATA_ASSET,
      query: input.trim() || '*',
      pageSize: 25,
      fetchSource: true,
      includeFields: ['entityType', 'fullyQualifiedName'],
    });

    return response.hits.hits.flatMap(
      ({ _source: { entityType: resource, fullyQualifiedName: assetFqn } }) =>
        resource && assetFqn
          ? [
              {
                id: resource + ':' + assetFqn,
                label: assetFqn + ' · ' + resource,
                value: { resource, assetFqn },
              },
            ]
          : []
    );
  };
  const check =
    asset && operation && operations.includes(operation)
      ? { ...asset, operation }
      : undefined;

  return (
    <Box
      className="tw:px-8 tw:pb-8"
      data-testid="admin-permission-debugger"
      direction="col"
      gap={6}>
      <Card data-testid="debugger-question" variant="muted">
        <Card.Content>
          <Box align="start" gap={4} wrap="wrap">
            <DebuggerSearch
              id="debugger-subject"
              label={t('label.debug-subject')}
              search={searchPeople}
              onSelect={setPrincipal}
            />
            <Box className="tw:min-w-0 tw:flex-1 tw:basis-48" direction="col">
              <Select
                aria-label={t('label.action')}
                data-testid="debugger-operation"
                items={operations.map((id) => ({
                  id,
                  label: operationLabel(id, t),
                }))}
                label={t('label.action')}
                placeholder={t('label.select-entity', {
                  entity: t('label.action'),
                })}
                selectedKey={operation ?? null}
                onSelectionChange={(id) =>
                  setOperation(operations.find((op) => op === id))
                }>
                {(item) => (
                  <Select.Item id={item.id} key={item.id}>
                    {item.label}
                  </Select.Item>
                )}
              </Select>
              <DebuggerStatus query={resources} />
            </Box>
            <DebuggerSearch
              id="debugger-asset"
              label={t('label.asset')}
              search={searchAssets}
              onSelect={(item) => {
                setAsset(item);
                if (
                  item &&
                  operation &&
                  !descriptors.some(
                    (entry) =>
                      entry.name === item.resource &&
                      entry.operations?.includes(operation)
                  )
                ) {
                  setOperation(undefined);
                }
              }}
            />
          </Box>
        </Card.Content>
      </Card>
      {principal && check && (
        <DebuggerDetails
          check={check}
          key={JSON.stringify([principal, check])}
          principal={principal}
          resources={descriptors}
          resultActions={resultActions}
        />
      )}
    </Box>
  );
}
