/*
 *  Copyright 2022 Collate.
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
  ButtonUtility,
  Card,
} from '@openmetadata/ui-core-components';
import { Check, Edit01, XClose } from '@openmetadata/ui-core-components/icons';
import { isArray, toLower, uniqBy } from 'lodash';
import { Key, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { TERM_ADMIN } from '../../../constants/constants';
import { EntityReference } from '../../../generated/entity/type';
import { useAuth } from '../../../hooks/authHooks';
import { useRoleSearch } from '../../../hooks/useRoleSearch';
import { getEntityName } from '../../../utils/EntityNameUtils';
import RolesElement from '../RolesElement/RolesElement.component';
import { RolesComponentProps } from './RolesCard.interfaces';

const RolesCard = ({
  userData,
  updateUserDetails,
  selectedRoles,
  setSelectedRoles,
}: RolesComponentProps) => {
  const [isRolesEdit, setIsRolesEdit] = useState(false);
  // The roles behind the draft selection, so chips and the save payload keep
  // their names after a search replaces the options.
  const [pickedRoles, setPickedRoles] = useState<EntityReference[]>([]);
  const rolePicker = useRoleSearch();

  const { t } = useTranslation();
  const { isAdminUser } = useAuth();

  const findRole = (roleId: string) =>
    pickedRoles.find((r) => r.id === roleId) ??
    userData.roles?.find((r) => r.id === roleId);

  const startRolesEdit = () => {
    setPickedRoles(userData.roles ?? []);
    rolePicker.onFocus();
    setIsRolesEdit(true);
  };

  const handleRolesChange = () => {
    // filter out the roles , and exclude the admin one
    const updatedRoles = isArray(selectedRoles)
      ? selectedRoles.filter((roleId) => roleId !== toLower(TERM_ADMIN))
      : [];
    // get the admin role and send it as boolean value `isAdmin=Boolean(isAdmin)
    const isAdmin = isArray(selectedRoles)
      ? selectedRoles.find((roleId) => roleId === toLower(TERM_ADMIN))
      : [];

    updateUserDetails({
      roles: updatedRoles.map((roleId) => {
        return { id: roleId, type: 'role', name: findRole(roleId)?.name ?? '' };
      }),
      isAdmin: Boolean(isAdmin),
    });

    setIsRolesEdit(false);
  };

  const userRolesOption = rolePicker.options.map((role) => ({
    id: role.id,
    label: getEntityName(role),
  }));

  if (!userData.isAdmin) {
    userRolesOption.push({
      id: toLower(TERM_ADMIN),
      label: t('label.admin-superuser'),
    });
  }

  const selectedRoleItems = selectedRoles.map((roleId) => {
    const role = findRole(roleId);
    const fallbackLabel =
      roleId === toLower(TERM_ADMIN) ? t('label.admin-superuser') : roleId;

    return { id: roleId, label: role ? getEntityName(role) : fallbackLabel };
  });

  const handleRoleInserted = (key: Key) => {
    const role = rolePicker.options.find((r) => r.id === key);
    if (role) {
      setPickedRoles((prev) =>
        uniqBy(
          [
            ...prev,
            {
              id: role.id,
              type: 'role',
              name: role.name,
              displayName: role.displayName,
            },
          ],
          'id'
        )
      );
    }
    setSelectedRoles([...selectedRoles, String(key)]);
  };

  const handleRoleCleared = (key: Key) =>
    setSelectedRoles(selectedRoles.filter((roleId) => roleId !== key));

  if (isAdminUser) {
    return (
      <Card className="bot-page-roles-card-header" key="roles-card">
        <Card.Header
          extra={
            !isRolesEdit && (
              <ButtonUtility
                data-testid="edit-roles"
                icon={Edit01}
                tooltip={t('label.edit-entity', {
                  entity: t('label.role-plural'),
                })}
                onClick={startRolesEdit}
              />
            )
          }
          title={t('label.role-plural')}
        />
        <Card.Content>
          <div className="mb-4">
            {isRolesEdit ? (
              <Box
                inline
                align="stretch"
                className="layout-space w-full"
                direction="col"
                gap={2}
                itemClassName="layout-space-item">
                <Autocomplete
                  aria-label={t('label.role-plural')}
                  entityLabel={t('label.role-plural')}
                  filterOption={() => true}
                  id="select-role"
                  isLoading={rolePicker.isFetching}
                  items={userRolesOption}
                  placeholder={`${t('label.role-plural')}...`}
                  selectedItems={selectedRoleItems}
                  onFocus={rolePicker.onFocus}
                  onItemCleared={handleRoleCleared}
                  onItemInserted={handleRoleInserted}
                  onSearchChange={rolePicker.onSearchChange}>
                  {(item) => (
                    <Autocomplete.Item id={item.id} label={item.label} />
                  )}
                </Autocomplete>
                <div className="flex justify-end" data-testid="buttons">
                  <ButtonUtility
                    className="tw:mr-1"
                    color="primary"
                    data-testid="cancel-roles"
                    icon={XClose}
                    size="sm"
                    tooltip={t('label.cancel')}
                    onMouseDown={() => setIsRolesEdit(false)}
                  />
                  <ButtonUtility
                    color="primary"
                    data-testid="save-roles"
                    icon={Check}
                    size="sm"
                    tooltip={t('label.save')}
                    onClick={handleRolesChange}
                  />
                </div>
              </Box>
            ) : (
              <RolesElement userData={userData} />
            )}
          </div>
        </Card.Content>
      </Card>
    );
  } else {
    return (
      <Card className="new-header-border-card" key="roles-card">
        <Card.Header title={t('label.role-plural')} />
        <Card.Content>
          <div className="flex items-center justify-between mb-4">
            <RolesElement userData={userData} />
          </div>
        </Card.Content>
      </Card>
    );
  }
};

export default RolesCard;
