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
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ResourceEntity } from '../../../../../../enums/permissions.enum';
import { Policy } from '../../../../../../generated/entity/policies/policy';
import { Role } from '../../../../../../generated/entity/teams/role';
import { useEntityPermissions } from '../../../../../../hooks/useEntityPermissions/useEntityPermissions';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import Loader from '../../../../../common/Loader/Loader';
import { loadPolicies } from './AccessList.utils';
import { PermissionMatrix } from './PermissionMatrix';
import { PolicyRules } from './PolicyRules';
import { RuleSentence } from './RuleSentence';
import { isSpecial } from './RuleStorage.utils';

function RolePolicyEditor({
  policy,
  onSaved,
}: {
  policy: Policy;
  onSaved: (policy: Policy) => void;
}) {
  const { canEditAll, isLoading } = useEntityPermissions(
    ResourceEntity.POLICY,
    policy.fullyQualifiedName ?? policy.name
  );
  const [editName, setEditName] = useState<string>();

  return (
    <PolicyRules
      canEdit={canEditAll && !isLoading}
      editName={editName}
      key={JSON.stringify([policy.id, editName])}
      policy={policy}
      onCancel={() => setEditName(undefined)}
      onEdit={(name) => setEditName(name ?? '')}
      onSaved={(updated) => {
        onSaved({ ...policy, ...updated });
        setEditName(undefined);
      }}
    />
  );
}

export function RoleAccess({ role, matrix }: { role: Role; matrix: boolean }) {
  const { t } = useTranslation();
  const [policies, setPolicies] = useState<Policy[]>();
  const [selected, select] = useState<string>();
  const [failed, setFailed] = useState(false);
  const [attempt, retry] = useState(0);
  const ids = JSON.stringify(role.policies?.map((policy) => policy.id) ?? []);
  useEffect(() => {
    const controller = new AbortController();
    setFailed(false);
    setPolicies(undefined);
    const references: string[] = JSON.parse(ids);
    loadPolicies(controller.signal)
      .then((all) => {
        if (!controller.signal.aborted) {
          setPolicies(all.filter((policy) => references.includes(policy.id)));
        }
      })
      .catch((error: AxiosError) => {
        if (!controller.signal.aborted) {
          showErrorToast(error);
          setFailed(true);
        }
      });

    return () => controller.abort();
  }, [ids, attempt]);
  if (failed) {
    return (
      <Button color="secondary" onPress={() => retry(attempt + 1)}>
        {t('label.retry')}
      </Button>
    );
  }
  if (!policies) {
    return <Loader />;
  }
  if (!policies.length) {
    return <Typography size="text-sm">{t('label.no-data')}</Typography>;
  }
  if (matrix) {
    return (
      <PermissionMatrix
        rules={policies
          .filter((policy) => !policy.disabled && policy.enabled !== false)
          .flatMap((policy) => policy.rules)}
      />
    );
  }

  return (
    <Box className="tw:p-4" direction="col" gap={3}>
      {policies.map((policy) => (
        <Card key={policy.id} size="sm" variant="muted">
          <Card.Header
            extra={
              <Button
                color="secondary"
                size="xs"
                onPress={() =>
                  select(selected === policy.id ? undefined : policy.id)
                }>
                {t(
                  selected === policy.id ? 'label.close' : 'label.rule-plural'
                )}
              </Button>
            }
            title={getEntityName(policy)}
          />
          <Card.Content>
            <Typography className="tw:text-tertiary" size="text-xs">
              {t('label.role-plural')} ·{' '}
              {policy.roles?.map(getEntityName).join(', ')}
            </Typography>
            {selected === policy.id ? (
              <RolePolicyEditor
                policy={policy}
                onSaved={(updated) =>
                  setPolicies(
                    policies.map((item) =>
                      item.id === updated.id ? updated : item
                    )
                  )
                }
              />
            ) : (
              <Box direction="col" gap={2}>
                {policy.rules
                  .filter((rule) => !rule.operations.every(isSpecial))
                  .map((rule) => (
                    <RuleSentence key={rule.name} rule={rule} />
                  ))}
              </Box>
            )}
          </Card.Content>
        </Card>
      ))}
    </Box>
  );
}
