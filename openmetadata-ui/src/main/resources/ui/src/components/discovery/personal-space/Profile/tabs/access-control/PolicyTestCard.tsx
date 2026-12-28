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
  Badge,
  Select,
  Button,
  Card,
  Checkbox,
  Input,
  NativeSelect,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { useEffect, useState } from 'react';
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

import { getPolicyResources } from '../../../../../../rest/rolesAPIV1';
import { ResourceDescriptor } from '../../../../../../generated/entity/policies/accessControl/resourceDescriptor';
import { searchAssets, searchPrincipals } from './Debugger.api';
import { availableOperations } from './Debugger.api';
import { DebuggerSearch } from './DebuggerSearch';
import { decisions, reasons } from './Debugger.utils';
interface PolicyTestCardProps {
  draft: AccessDraft;
  teams?: string[];
  disabled?: boolean;
}

function usePolicyTypes() {
  const [resources, setResources] = useState<ResourceDescriptor[]>([]);
  useEffect(() => {
    let mounted = true;
    getPolicyResources()
      .then((response) => {
        if (mounted) {
          setResources(response.data.filter((item) => !item.internal));
        }
      })
      .catch((err: AxiosError) => {
        if (mounted) {
          showErrorToast(err);
        }
      });

    return () => {
      mounted = false;
    };
  }, []);

  return resources;
}

function usePreview({
  disabled,
  advanced,
  submitted,
  invalidCount,
  resource,
  checks,
  fingerprint,
  manual,
}: {
  disabled?: boolean;
  advanced: boolean;
  submitted: string;
  invalidCount: boolean;
  resource: string;
  checks: unknown[];
  fingerprint: string;
  manual: number;
}) {
  const [results, setResults] = useState<AccessResult[]>();
  const [busy, setBusy] = useState(false);

  const requested =
    !advanced || (submitted === fingerprint && Boolean(resource.trim()));
  const ready =
    !disabled && !invalidCount && Boolean(checks.length) && requested;

  useEffect(() => {
    setResults(undefined);
    setBusy(false);
    if (!ready) {
      return undefined;
    }
    const request = new AbortController();
    const timer = setTimeout(
      async () => {
        setBusy(true);
        try {
          const { data } = await evaluateAccess(
            JSON.parse(fingerprint),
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
      },
      advanced ? 0 : 350
    );

    return () => {
      clearTimeout(timer);
      request.abort();
    };
  }, [advanced, fingerprint, manual, ready]);

  return { busy, results };
}

const tones = {
  Allow: 'success',
  Deny: 'error',
  Conditional: 'warning',
} as const;

function TestResults({
  results,
  advanced,
}: {
  results?: AccessResult[];
  advanced: boolean;
}) {
  const { t } = useTranslation();

  return (
    <>
      {' '}
      {results?.map((result) => {
        const {
          principal,
          check,
          saved,
          withDraft,
          members,
          membersChecked,
          membersTotal,
        } = result;
        const outcome = withDraft ?? saved;

        return (
          <Box
            aria-live="polite"
            direction="col"
            gap={2}
            key={JSON.stringify([principal, check])}>
            <Box align="center" gap={2}>
              <Badge color={tones[outcome.decision]} size="sm" type="color">
                {t(decisions[outcome.decision])}
              </Badge>
              <Typography size="text-sm">
                {outcome.decidedBy?.policy ??
                  (outcome.reason
                    ? t(reasons[outcome.reason])
                    : principal.name)}
              </Typography>
            </Box>
            {advanced && (
              <Typography size="text-sm">
                {principal.name} · {check.assetFqn ?? check.resource} ·{' '}
                {saved.decision} → {outcome.decision}
              </Typography>
            )}
            {principal.type === Type.Team && (
              <Typography className="tw:text-tertiary" size="text-xs">
                {t('label.member-plural')} {membersChecked}/{membersTotal}
              </Typography>
            )}
            {members.map((member) => {
              const decision = member.withDraft ?? member.saved;

              return (
                <Box
                  className="tw:border-t tw:border-secondary tw:pt-3"
                  direction="col"
                  gap={1}
                  key={member.principal.name}>
                  <Typography size="text-sm" weight="medium">
                    {member.principal.name} · {t(decisions[decision.decision])}
                  </Typography>
                  <Typography className="tw:text-tertiary" size="text-sm">
                    {decision.decidedBy?.policy ??
                      (decision.reason ? t(reasons[decision.reason]) : '')}
                  </Typography>
                </Box>
              );
            })}
          </Box>
        );
      })}
    </>
  );
}

function usePolicyPickers(teams: string[], resources: ResourceDescriptor[]) {
  const { t } = useTranslation();
  const [person, setPerson] = useState(teams[0] ?? '');
  const [asset, setAsset] = useState<{ assetFqn: string; resource: string }>();
  const [displayName, setDisplayName] = useState(person);
  const [subjectType, setSubjectType] = useState(Type.Team);
  const [action, setAction] = useState<Operation>();
  const operations = availableOperations(resources, asset?.resource);
  const search = async (input: string) =>
    (await searchPrincipals(input)).items.map(
      ({ principal, displayName: label }) => ({
        id: principal.type + ':' + principal.name,
        label: label || principal.name,
        supportingText: t('label.' + principal.type),
        value: principal,
      })
    );

  const controls = (
    <>
      {' '}
      <DebuggerSearch
        compact
        id="policy-subject"
        label={t('label.access-subject')}
        scope={0}
        search={search}
        valueId={person ? subjectType + ':' + person : undefined}
        valueLabel={displayName}
        onSelect={(principal, label) => {
          setSubjectType(principal.type);
          setPerson(principal.name);
          setDisplayName(label);
        }}
      />
      <Select
        aria-label={t('label.access-permission')}
        data-testid="policy-operation"
        items={operations.map((id) => ({
          id,
          label: operationLabel(id, t),
        }))}
        label={t('label.access-permission')}
        placeholder={t('label.debug-choose')}
        selectedKey={action ?? null}
        size="sm"
        onSelectionChange={(key) =>
          setAction(operations.find((op) => op === key))
        }>
        {(item) => (
          <Select.Item id={item.id} key={item.id}>
            {item.label}
          </Select.Item>
        )}
      </Select>
      <DebuggerSearch
        compact
        id="policy-asset"
        label={t('label.asset')}
        scope={resources.length}
        search={(input) => searchAssets(input, resources)}
        valueId={asset ? asset.resource + ':' + asset.assetFqn : undefined}
        valueLabel={asset?.assetFqn ?? ''}
        onSelect={(item) => {
          setAsset(item);
          if (
            action &&
            !resources.some(
              (row) =>
                row.name === item.resource && row.operations?.includes(action)
            )
          ) {
            setAction(undefined);
          }
        }}
      />
    </>
  );

  return { person, subjectType, asset, action, controls };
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
  const [advanced, setAdvanced] = useState(false);
  const [manual, compare] = useState(0);
  const resources = usePolicyTypes();
  const { person, subjectType, asset, action, controls } = usePolicyPickers(
    teams,
    resources
  );
  const split = (input: string) => [
    ...new Set(
      input
        .split(',')
        .map((part) => part.trim())
        .filter(Boolean)
    ),
  ];

  const selectedPrincipal = () =>
    person ? [{ name: person, type: subjectType }] : [];
  const selectedCheck = () =>
    asset && action ? [{ ...asset, operation: action }] : [];
  const principals = advanced
    ? split(name).map((value) => ({ name: value, type }))
    : selectedPrincipal();
  const advancedChecks = () => {
    const fqns = split(assets);

    return (fqns.length ? fqns : [undefined]).map((assetFqn) => ({
      assetFqn,
      operation,
      resource: resource.trim(),
    }));
  };
  const checks = advanced ? advancedChecks() : selectedCheck();

  function previewRequest() {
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

    return { invalidCount, fingerprint };
  }
  const { invalidCount, fingerprint } = previewRequest();
  const [submitted, submit] = useState('');
  const { busy, results } = usePreview({
    disabled,
    advanced,
    submitted,
    invalidCount,
    resource,
    checks,
    fingerprint,
    manual,
  });

  return (
    <>
      <Card
        className="tw:overflow-visible!"
        data-testid="policy-test"
        variant="muted">
        <Box className="tw:p-4" direction="col" gap={4}>
          <Typography
            className="tw:text-primary"
            size="text-md"
            weight="semibold">
            {t('label.access-test')}
          </Typography>
          {!advanced ? (
            <>
              {controls}
              {assign && (
                <Typography className="tw:text-tertiary" size="text-xs">
                  {t('label.assign-entity', { entity: t('label.draft') })} ·{' '}
                  {t('label.preview')}
                </Typography>
              )}
            </>
          ) : (
            <>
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
                      type === Type.Team
                        ? 'label.team-plural'
                        : 'label.user-plural'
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
                onPress={() => {
                  submit(fingerprint);
                  compare((count) => count + 1);
                }}>
                {t('label.compare')}
              </Button>
            </>
          )}
          <TestResults advanced={advanced} results={results} />
          <Button
            className="tw:self-start"
            color="link-gray"
            data-testid="policy-advanced"
            size="xs"
            onPress={() => {
              setAdvanced(!advanced);
              submit('');
            }}>
            {t(advanced ? 'label.back' : 'label.advanced')}
          </Button>
        </Box>
      </Card>
      {results && <PolicyImpactCard results={results} />}
    </>
  );
}
