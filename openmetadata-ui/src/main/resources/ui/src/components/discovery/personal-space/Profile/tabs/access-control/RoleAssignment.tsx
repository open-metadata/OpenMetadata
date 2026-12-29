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

import { Box, Button, Typography } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../../../../enums/entity.enum';
import { Role } from '../../../../../../generated/entity/teams/role';
import { EntityReference } from '../../../../../../generated/entity/type';
import {
  getTeamByName,
  patchTeamDetail,
} from '../../../../../../rest/teamsAPI';
import { getUserById, updateUserDetail } from '../../../../../../rest/userAPI';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import { UserTeamSelectableList } from '../../../../../common/UserTeamSelectableList/UserTeamSelectableList.component';

interface RoleAssignmentProps {
  role: Role;
  onAssigned: () => Promise<void>;
}

async function assignRole(target: EntityReference, role: Role) {
  const ref = { id: role.id, type: EntityType.ROLE };
  if (target.type === EntityType.USER) {
    const user = await getUserById(target.id, { fields: 'roles' });
    if (!user.roles?.some((item) => item.id === role.id)) {
      // eslint-disable-next-line openmetadata-imports/review-sequential-api-calls -- patch requires fetched roles
      await updateUserDetail(
        user.id,
        compare(user, { ...user, roles: [...(user.roles ?? []), ref] })
      );
    }
  } else if (target.type === EntityType.TEAM) {
    const team = await getTeamByName(
      target.fullyQualifiedName ?? target.name ?? '',
      { fields: 'defaultRoles' }
    );
    if (!team.defaultRoles?.some((item) => item.id === role.id)) {
      // eslint-disable-next-line openmetadata-imports/review-sequential-api-calls -- patch requires fetched roles
      await patchTeamDetail(
        team.id,
        compare(team, {
          ...team,
          defaultRoles: [...(team.defaultRoles ?? []), ref],
        })
      );
    }
  }
}

export function RoleAssignment({ role, onAssigned }: RoleAssignmentProps) {
  const { t } = useTranslation();
  const [target, setTarget] = useState<EntityReference>();
  const [saving, setSaving] = useState(false);
  const assign = async () => {
    if (!target || saving) {
      return;
    }

    setSaving(true);
    try {
      await assignRole(target, role);
      showSuccessToast(
        t('server.entity-updated-success', { entity: t('label.role') })
      );
      setTarget(undefined);
      await onAssigned();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setSaving(false);
    }
  };

  return (
    <Box align="center" className="tw:p-4" gap={3}>
      <UserTeamSelectableList
        hasPermission
        multiple={{ user: false, team: false }}
        owner={target ? [target] : []}
        onUpdate={(refs) => setTarget(refs?.[0])}>
        <Button color="secondary" isDisabled={saving} size="sm">
          {t('label.assign-to')}
        </Button>
      </UserTeamSelectableList>
      {target && (
        <>
          <Typography size="text-sm">
            {t(target.type === 'team' ? 'label.team' : 'label.user')} ·{' '}
            {getEntityName(target)}
          </Typography>
          <Button isLoading={saving} size="sm" onPress={assign}>
            {t('label.assign-entity', { entity: t('label.role') })}
          </Button>
        </>
      )}
    </Box>
  );
}
