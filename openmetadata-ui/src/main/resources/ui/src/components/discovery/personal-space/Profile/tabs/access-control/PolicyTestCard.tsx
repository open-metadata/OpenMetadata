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
  Checkbox,
  Input,
  NativeSelect,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { AccessResult } from '../../../../../../generated/api/permissions/accessEvaluation';
import {
  AccessDraft,
  Operation,
  Type,
} from '../../../../../../generated/api/permissions/evaluateAccess';
import { evaluateAccess } from '../../../../../../rest/permissionAPI';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import { operationLabel } from './PermissionMatrix.utils';
import { PolicyImpactCard } from './PolicyImpactCard';

interface PolicyTestCardProps {
  draft: AccessDraft;
  teams?: string[];
  disabled?: boolean;
}

export function PolicyTestCard({
  draft,
  teams = [],
  disabled,
}: PolicyTestCardProps) {
  const { t } = useTranslation();
  const [assign, setAssign] = useState(() =>
    draft.policies.some((policy) => policy.baseVersion === undefined)
  );
  const [type, setType] = useState(Type.Team);
  const [name, setName] = useState(teams.slice(0, 25).join(', '));
  const [resource, setResource] = useState('table');
  const [assets, setAssets] = useState('');
  const [operation, setOperation] = useState(Operation.ViewBasic);
  const [results, setResults] = useState<AccessResult[]>();
  const [busy, setBusy] = useState(false);
  const controller = useRef<AbortController>();
  const split = (input: string) => [
    ...new Set(
      input
        .split(',')
        .map((part) => part.trim())
        .filter(Boolean)
    ),
  ];
  const principals = split(name).map((value) => ({ name: value, type }));
  const fqns = split(assets);
  const checks = (fqns.length ? fqns : [undefined]).map((assetFqn) => ({
    assetFqn,
    operation,
    resource: resource.trim(),
  }));
  const invalidCount =
    principals.length === 0 || principals.length > 25 || checks.length > 50;
  const role = 'Preview-' + draft.policies[0]?.name;
  const preview = assign
    ? {
        ...draft,
        roles: [
          ...draft.roles,
          { name: role, policies: draft.policies.map((item) => item.name) },
        ],
        assignments: [
          ...draft.assignments,
          ...principals.map((to) => ({ role, to })),
        ],
      }
    : draft;
  const fingerprint = JSON.stringify({ principals, checks, draft: preview });
  useEffect(() => {
    setResults(undefined);
    setBusy(false);

    return () => controller.current?.abort();
  }, [fingerprint]);
  const run = async () => {
    const request = new AbortController();
    controller.current?.abort();
    controller.current = request;
    setBusy(true);
    setResults(undefined);
    try {
      const { data } = await evaluateAccess(
        { draft: preview, principals, checks },
        request.signal
      );
      if (!request.signal.aborted) {
        setResults(data.results);
      }
    } catch (error) {
      if (!request.signal.aborted) {
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (!request.signal.aborted) {
        setBusy(false);
      }
    }
  };

  return (
    <Card size="sm" variant="muted">
      <Card.Header title={t('label.evaluate-permission')} />
      <Card.Content>
        <Box direction="col" gap={3}>
          <Box align="end" gap={2}>
            <NativeSelect
              label={t('label.type')}
              options={[
                { value: Type.Team, label: t('label.team') },
                { value: Type.User, label: t('label.user') },
              ]}
              value={type}
              onChange={(event) => {
                setType(event.target.value as Type);
                setName('');
              }}
            />
            <Input
              label={
                t(
                  type === Type.Team ? 'label.team-plural' : 'label.user-plural'
                ) + ' (≤25)'
              }
              value={name}
              onChange={setName}
            />
          </Box>
          <Checkbox
            isSelected={assign}
            label={
              t('label.assign-entity', { entity: t('label.draft') }) +
              ' · ' +
              t('label.preview')
            }
            onChange={setAssign}
          />
          <Box align="end" gap={2}>
            <Input
              label={t('label.resource')}
              value={resource}
              onChange={setResource}
            />
            <NativeSelect
              label={t('label.operation')}
              options={Object.values(Operation).map((value) => ({
                value,
                label: operationLabel(value, t),
              }))}
              value={operation}
              onChange={(event) =>
                setOperation(event.target.value as Operation)
              }
            />
          </Box>
          <Input
            label={t('label.entity-fqn') + ' (≤50)'}
            value={assets}
            onChange={setAssets}
          />
          <Button
            color="secondary"
            isDisabled={disabled || invalidCount || !resource.trim()}
            isLoading={busy}
            onPress={run}>
            {t('label.compare')}
          </Button>
          {results && (
            <Box aria-live="polite" direction="col" gap={2}>
              {results.map(
                ({
                  principal,
                  check,
                  saved,
                  withDraft,
                  membersChecked,
                  membersTotal,
                }) => (
                  <Typography
                    key={JSON.stringify([principal, check])}
                    size="text-sm">
                    {principal.name} · {check.assetFqn ?? check.resource} ·{' '}
                    {t('label.saved')} {saved.decision} → {t('label.draft')}{' '}
                    {withDraft?.decision ?? '—'}{' '}
                    {principal.type === Type.Team &&
                      ' · ' +
                        t('label.member-plural') +
                        ' ' +
                        membersChecked +
                        '/' +
                        membersTotal}
                  </Typography>
                )
              )}
              <PolicyImpactCard results={results} />
            </Box>
          )}
        </Box>
      </Card.Content>
    </Card>
  );
}
