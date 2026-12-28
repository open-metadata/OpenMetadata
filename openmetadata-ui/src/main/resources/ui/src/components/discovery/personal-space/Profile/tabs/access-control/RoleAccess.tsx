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
  Autocomplete,
  Box,
  Button,
  Card,
  Typography,
} from '@openmetadata/ui-core-components';
import { Plus } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { ReactNode, useEffect, useMemo, useState } from 'react';
import { useFilter } from 'react-aria';
import { useTranslation } from 'react-i18next';
import { ResourceDescriptor } from '../../../../../../generated/entity/policies/accessControl/resourceDescriptor';
import {
  Effect,
  Operation,
  Policy,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import { Role } from '../../../../../../generated/entity/teams/role';
import { EntityReference } from '../../../../../../generated/entity/type';
import { getPolicyResources } from '../../../../../../rest/rolesAPIV1';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import Loader from '../../../../../common/Loader/Loader';
import { AccessControlView } from './AccessControl.types';
import { loadPolicies } from './AccessList.utils';
import { PermissionMatrix } from './PermissionMatrix';
import { roleMatrix } from './PermissionMatrix.utils';
import { RuleSentence } from './RuleSentence';
import { anyAsset } from './RuleStorage.utils';

// Default graph access is implicit. Keep restrictions and compound rules visible.
function visibleRule(rule: Rule) {
  const defaultGrant =
    rule.effect === Effect.Allow && !rule.condition && anyAsset(rule);

  return (
    !defaultGrant ||
    rule.operations.length !== 1 ||
    rule.operations[0] !== Operation.ExecuteSparqlQuery
  );
}

interface PolicyActions {
  saving?: boolean;
  onAdd?: (policies: Policy[]) => Promise<void>;
  onCreate?: () => void;
}

function PolicyPicker({
  available,
  saving,
  onAdd,
  onCreate,
}: PolicyActions & { available: Policy[] }) {
  const { t } = useTranslation();
  const { contains } = useFilter({ sensitivity: 'base' });
  const [selected, setSelected] = useState<string[]>([]);
  const items = available.map((p) => ({
    id: p.id,
    label: getEntityName(p),
    supportingText: p.name,
  }));
  const picked = available.filter((p) => selected.includes(p.id));

  return (
    <Box align="end" gap={3} wrap="wrap">
      <Box className="tw:min-w-0 tw:w-full tw:max-w-120" direction="col">
        <Autocomplete
          data-testid="add-policy-select"
          filterOption={(item, text) =>
            contains(item.label ?? '', text) ||
            contains(item.supportingText ?? '', text)
          }
          isDisabled={saving}
          items={items}
          label={t('label.access-use-existing')}
          placeholder={t('label.access-search-policies', {
            total: items.length,
          })}
          selectedItems={items.filter((i) => selected.includes(i.id))}
          onItemCleared={(key) =>
            setSelected((prev) => prev.filter((id) => id !== key))
          }
          onItemInserted={(key) =>
            setSelected((prev) => [...prev, String(key)])
          }>
          {(item) => (
            <Autocomplete.Item id={item.id} key={item.id}>
              {item.label}
            </Autocomplete.Item>
          )}
        </Autocomplete>
      </Box>
      {picked.length > 0 && onAdd ? (
        <>
          <Button isLoading={saving} size="md" onPress={() => onAdd(picked)}>
            {t('label.save')}
          </Button>
          <Button
            color="tertiary"
            isDisabled={saving}
            size="md"
            onPress={() => setSelected([])}>
            {t('label.cancel')}
          </Button>
        </>
      ) : (
        onCreate && (
          <Button
            color="secondary"
            iconLeading={Plus}
            size="md"
            onPress={onCreate}>
            {t('label.access-new-policy')}
          </Button>
        )
      )}
    </Box>
  );
}

export function RoleAccess({
  role,
  matrix,
  renderRemove,
  saving,
  onAdd,
  onCreate,
  onNavigate,
  onCount,
}: PolicyActions & {
  role: Role;
  matrix: boolean;
  renderRemove?: (item: EntityReference) => ReactNode;
  onNavigate: (view: AccessControlView) => void;
  onCount: (count: number) => void;
}) {
  const [resources, setResources] = useState<ResourceDescriptor[]>([]);
  const { t } = useTranslation();
  const [catalog, setCatalog] = useState<Policy[]>();
  const linked = useMemo(
    () => new Set(role.policies?.map((p) => p.id)),
    [role.policies]
  );
  const policies = useMemo(
    () => catalog?.filter((p) => linked.has(p.id)),
    [catalog, linked]
  );
  const rows = useMemo(
    () => roleMatrix(policies ?? [], resources),
    [policies, resources]
  );
  useEffect(() => {
    if (!matrix) {
      return undefined;
    }
    let active = true;
    getPolicyResources()
      .then(({ data }) => {
        if (active) {
          setResources(data);
        }
      })
      .catch((error: AxiosError) => {
        if (active) {
          showErrorToast(error);
        }
      });

    return () => {
      active = false;
    };
  }, [matrix]);
  const [failed, setFailed] = useState(false);
  const [attempt, retry] = useState(0);
  useEffect(() => {
    if (policies) {
      onCount(
        policies.reduce(
          (count, p) => count + p.rules.filter(visibleRule).length,
          0
        )
      );
    }
  }, [policies, onCount]);
  useEffect(() => {
    const controller = new AbortController();
    setFailed(false);
    setCatalog(undefined);
    loadPolicies(controller.signal)
      .then((all) => {
        if (!controller.signal.aborted) {
          setCatalog(all);
        }
      })
      .catch((error: AxiosError) => {
        if (!controller.signal.aborted) {
          showErrorToast(error);
          setFailed(true);
        }
      });

    return () => controller.abort();
  }, [role.id, linked, attempt]);
  if (failed) {
    return (
      <Button color="secondary" onPress={() => retry(attempt + 1)}>
        {t('label.retry')}
      </Button>
    );
  }
  if (!catalog || !policies) {
    return <Loader />;
  }
  if (matrix && !policies.length) {
    return <Typography size="text-sm">{t('label.no-data')}</Typography>;
  }
  if (matrix) {
    return (
      <PermissionMatrix
        rows={rows}
        rules={policies
          .filter((policy) => !policy.disabled && policy.enabled !== false)
          .flatMap((policy) => policy.rules)}
      />
    );
  }

  return (
    <Box direction="col" gap={4}>
      {onAdd && (
        <PolicyPicker
          available={catalog.filter((p) => !linked.has(p.id))}
          key={[role.id, ...linked].join(',')}
          saving={saving}
          onAdd={onAdd}
          onCreate={onCreate}
        />
      )}
      {role.policies?.map((reference) => {
        const policy = policies.find((item) => item.id === reference.id);
        const name = getEntityName(reference);
        const rules = policy?.rules.filter(visibleRule) ?? [];
        const shared = policy?.roles
          ?.filter((r) => r.id !== role.id)
          .map((r) => getEntityName(r));
        const target = {
          fqn: reference.fullyQualifiedName ?? reference.name ?? '',
          name,
        };

        return (
          <Card
            className="tw:divide-y tw:divide-secondary"
            data-testid={name}
            key={reference.id}
            variant="muted">
            <Box align="center" className="tw:px-4 tw:py-3" gap={2} wrap="wrap">
              <Box
                align="start"
                className="tw:min-w-0 tw:flex-1"
                direction="col">
                <Button
                  color="link-color"
                  size="sm"
                  onPress={() =>
                    onNavigate({ ...target, type: 'policies-detail' })
                  }>
                  {name}
                </Button>
                {shared && (
                  <Typography color="secondary" size="text-xs">
                    {shared.length
                      ? t('label.access-also-in', { roles: shared.join(', ') })
                      : t('label.access-only-role')}
                  </Typography>
                )}
              </Box>
              <Button
                color="secondary"
                iconLeading={Plus}
                size="sm"
                onPress={() =>
                  onNavigate({ ...target, type: 'policies-rule' })
                }>
                {t('label.ontology-add-rule')}
              </Button>
              {renderRemove?.(reference)}
            </Box>
            {rules.map((rule) => (
              <Box
                align="center"
                className="tw:px-4 tw:py-2.5"
                gap={3}
                key={rule.name}>
                <RuleSentence rule={rule} showDescription={false} />
                <Button
                  color="secondary"
                  size="xs"
                  onPress={() =>
                    onNavigate({
                      ...target,
                      type: 'policies-rule',
                      ruleName: rule.name,
                    })
                  }>
                  {t('label.edit')}
                </Button>
              </Box>
            ))}
          </Card>
        );
      })}
    </Box>
  );
}
