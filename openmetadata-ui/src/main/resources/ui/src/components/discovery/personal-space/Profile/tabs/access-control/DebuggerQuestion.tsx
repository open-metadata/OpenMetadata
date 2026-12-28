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
  Box,
  Button,
  Card,
  EmptyPlaceholder,
  Select,
  Typography,
} from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import type { ComponentType, ReactNode } from 'react';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';

import {
  AccessPrincipal,
  AccessResult,
  Operation,
} from '../../../../../../generated/api/permissions/accessEvaluation';
import type { ResourceDescriptor } from '../../../../../../generated/entity/policies/accessControl/resourceDescriptor';
import { getPolicyResources } from '../../../../../../rest/rolesAPIV1';

import { getTeams } from '../../../../../../rest/teamsAPI';
import {
  availableOperations,
  searchPrincipals,
  searchAssets,
} from './Debugger.api';
import { DebuggerDetails } from './DebuggerDetails';
import { subjectLabel } from './Debugger.utils';
import { DebuggerMatrix } from './DebuggerMatrix';
import { DebuggerSearch } from './DebuggerSearch';
import { DebuggerStatus } from './DebuggerStatus';
import { operationLabel } from './PermissionMatrix.utils';

export interface DebuggerProps {
  onSetHeaderActions?: (actions: ReactNode) => void;
  /** Optional contribution supplied by the settings dialog for a completed evaluation. */
  resultActions?: ComponentType<{ result: AccessResult }>;
}

function nextField(action: boolean, asset: boolean) {
  if (action) {
    return 'label.debug-add-asset';
  }

  return asset ? 'label.debug-add-action' : 'label.debug-add-both';
}

interface DebuggerAnswerProps extends Pick<DebuggerProps, 'resultActions'> {
  asset?: { resource: string; assetFqn: string };
  principal?: AccessPrincipal;
  operation?: Operation;
  descriptors: ResourceDescriptor[];
  displayName: string;
  onMember: (item: AccessPrincipal, label: string) => void;
}

function DebuggerAnswer({
  principal,
  asset,
  operation,
  displayName,
  descriptors,
  resultActions,
  onMember,
}: DebuggerAnswerProps) {
  const { t } = useTranslation();
  if (!principal) {
    return (
      <Box className="tw:relative tw:h-72" data-testid="debugger-empty">
        <EmptyPlaceholder
          description={asset && operation ? undefined : t('label.debug-guide')}
          title={t('label.debug-empty')}
        />
      </Box>
    );
  }
  if (!asset || !operation) {
    return (
      <Box data-testid="debugger-person-only" direction="col" gap={4}>
        <Box direction="col">
          <Typography size="text-md" weight="semibold">
            {t('label.debug-all', {
              name: subjectLabel(principal, displayName),
            })}
          </Typography>
          <Typography className="tw:text-tertiary" size="text-sm">
            {t(nextField(Boolean(operation), Boolean(asset)))}
          </Typography>
        </Box>
        {descriptors.length > 0 && (
          <DebuggerMatrix principal={principal} resources={descriptors} />
        )}
      </Box>
    );
  }
  const check = { ...asset, operation };

  return (
    <DebuggerDetails
      check={check}
      displayName={displayName}
      key={JSON.stringify([principal, check])}
      principal={principal}
      resources={descriptors}
      resultActions={resultActions}
      onMember={onMember}
    />
  );
}

export function DebuggerQuestion({
  onSetHeaderActions,
  resultActions,
}: DebuggerProps) {
  const { t } = useTranslation();
  const [principal, setPrincipal] = useState<AccessPrincipal>();
  const [selection, setSelection] = useState(0);
  const [displayName, setDisplayName] = useState('');
  const [asset, setAsset] = useState<{ resource: string; assetFqn: string }>();
  const [operation, setOperation] = useState<Operation>();
  const started = Boolean(principal || asset || operation);
  useEffect(() => {
    if (started && onSetHeaderActions) {
      onSetHeaderActions(
        <Button
          color="secondary"
          data-testid="start-over"
          size="xs"
          onPress={() => {
            setPrincipal(undefined);
            setDisplayName('');
            setAsset(undefined);
            setOperation(undefined);
          }}>
          {t('label.debug-reset')}
        </Button>
      );

      return () => onSetHeaderActions(undefined);
    }

    return undefined;
  }, [started, onSetHeaderActions, t]);
  const resources = useQuery({
    queryKey: ['debugger-resources'],
    queryFn: getPolicyResources,
    retry: false,
  });
  const descriptors = resources.data?.data ?? [];
  const operations = availableOperations(descriptors, asset?.resource);
  const counts = useQuery({
    queryKey: ['debugger-team-counts'],
    queryFn: () => getTeams({ fields: 'userCount', limit: 200 }),
    retry: false,
    select: ({ data }) =>
      new Map(data.map((team) => [team.name, team.userCount])),
  });
  const searchPeople = async (input: string) => {
    const { items } = await searchPrincipals(input);

    return [...items]
      .sort(
        (a, b) =>
          Number(b.principal.type === 'team') -
          Number(a.principal.type === 'team')
      )
      .map(({ principal: value, displayName, isBot, userCount }) => {
        const { type, name } = value;
        const count = counts.data?.get(name) ?? userCount;
        let hint = t(isBot ? 'label.bot' : 'label.' + type);
        if (type === 'team' && typeof count === 'number') {
          hint = t(
            count === 1 ? 'label.debug-team-one' : 'label.debug-team-many',
            { total: count }
          );
        }

        return {
          id: type + ':' + name,
          label: displayName || name,
          supportingText: hint,
          value,
        };
      });
  };
  const choosePrincipal = (item: AccessPrincipal, label: string) => {
    setSelection((index) => index + 1);
    setPrincipal(item);
    setDisplayName(label);
  };

  return (
    <Box
      className="tw:px-8 tw:pb-8"
      data-testid="admin-permission-debugger"
      direction="col"
      gap={6}>
      <Card
        className="tw:overflow-visible!"
        data-testid="debugger-question"
        variant="muted">
        <div className="tw:grid tw:grid-cols-1 tw:gap-4 tw:p-5 tw:lg:grid-cols-3">
          <DebuggerSearch
            id="debugger-subject"
            label={t('label.debug-subject')}
            scope={counts.dataUpdatedAt}
            search={searchPeople}
            valueId={
              principal ? principal.type + ':' + principal.name : undefined
            }
            valueLabel={displayName}
            onSelect={choosePrincipal}
          />
          <Select
            aria-label={t('label.debug-action')}
            data-testid="debugger-operation"
            items={operations.map((id) => ({
              id,
              label:
                id === 'ViewSampleData'
                  ? t('label.debug-sample')
                  : operationLabel(id, t),
            }))}
            label={t('label.debug-action')}
            placeholder={t('label.debug-choose')}
            selectedKey={operation ?? null}
            size="sm"
            onSelectionChange={(id) =>
              setOperation(operations.find((op) => op === id))
            }>
            {(item) => (
              <Select.Item id={item.id} key={item.id}>
                {item.label}
              </Select.Item>
            )}
          </Select>
          <DebuggerSearch
            id="debugger-asset"
            label={t('label.debug-asset')}
            scope={resources.dataUpdatedAt}
            search={(input) => searchAssets(input, descriptors)}
            valueId={asset ? asset.resource + ':' + asset.assetFqn : undefined}
            valueLabel={asset?.assetFqn ?? ''}
            onSelect={(item) => {
              setAsset(item);
              if (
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
          <DebuggerStatus query={resources} />
        </div>
      </Card>
      <DebuggerAnswer
        asset={asset}
        descriptors={descriptors}
        displayName={displayName}
        key={selection}
        operation={operations.find((item) => item === operation)}
        principal={principal}
        resultActions={resultActions}
        onMember={choosePrincipal}
      />
    </Box>
  );
}
