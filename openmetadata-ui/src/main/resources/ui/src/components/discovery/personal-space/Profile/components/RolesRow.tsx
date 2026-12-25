/*
 *  Copyright 2025 Collate.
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

import { Autocomplete } from '@openmetadata/ui-core-components';
import { isEmpty, uniqBy, xor } from 'lodash';
import React, { useCallback, useMemo, useState } from 'react';
import type { Key } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { TERM_ADMIN } from '../../../../../constants/constants';
import { User } from '../../../../../generated/entity/teams/user';
import { useAuth } from '../../../../../hooks/authHooks';
import { useProfileCopy } from '../../../../../hooks/discovery/personal-space/useUserProfile';
import { useRoleSearch } from '../../../../../hooks/useRoleSearch';
import { getEntityName } from '../../../../../utils/EntityNameUtils';
import { getUserRoleRefs } from '../../../../../utils/UserRoleUtils';
import ChipBadgeList from './ChipBadgeList';
import InlineEditCard from './InlineEditCard';

interface RolesRowProps {
  userData: User;
  updateUserDetails: (data: Partial<User>, key: keyof User) => Promise<boolean>;
  // Overrides the default admin-only rule (e.g. per-user EditAll permission).
  canEdit?: boolean;
  // Overrides the first-person description used on your own profile.
  description?: string;
  // Offer Admin as an editable pseudo-role; off where a dedicated admin toggle
  // exists. The Admin chip in the view shows either way.
  showAdminRole?: boolean;
}

const RolesRow: React.FC<RolesRowProps> = ({
  userData,
  updateUserDetails,
  canEdit: canEditProp,
  description,
  showAdminRole = true,
}) => {
  const { t } = useTranslation();
  const copy = useProfileCopy(userData);
  const { isAdminUser } = useAuth();
  const canEdit = canEditProp ?? (Boolean(isAdminUser) && !userData.deleted);

  const initialRoleIds = useMemo(() => {
    const ids = (userData.roles ?? []).map((r) => r.id);
    if (showAdminRole && userData.isAdmin) {
      ids.push(TERM_ADMIN);
    }

    return ids;
  }, [userData.roles, userData.isAdmin, showAdminRole]);

  const adminOption = useMemo(
    () =>
      isAdminUser && showAdminRole
        ? [{ id: TERM_ADMIN, label: t('label.admin-superuser') }]
        : [],
    [isAdminUser, showAdminRole, t]
  );
  // Labels for the draft selection, so a chip keeps its name after a search
  // replaces the options.
  const initialPickedItems = useMemo(
    () => [
      ...adminOption,
      ...(userData.roles ?? []).map((r) => ({
        id: r.id,
        label: getEntityName(r),
      })),
    ],
    [adminOption, userData.roles]
  );

  const [draftRoleIds, setDraftRoleIds] = useState<string[]>(initialRoleIds);
  const [pickedItems, setPickedItems] = useState(initialPickedItems);
  const rolePicker = useRoleSearch();

  const options = useMemo(
    () => [
      ...adminOption,
      ...rolePicker.options.map((r) => ({ id: r.id, label: getEntityName(r) })),
    ],
    [adminOption, rolePicker.options]
  );

  const selectedItems = useMemo(
    () =>
      draftRoleIds.map(
        (id) => pickedItems.find((item) => item.id === id) ?? { id, label: id }
      ),
    [pickedItems, draftRoleIds]
  );

  const handleRoleInserted = useCallback(
    (key: Key) => {
      const item = options.find((option) => option.id === key);
      if (item) {
        setPickedItems((prev) => uniqBy([...prev, item], 'id'));
      }
      setDraftRoleIds((prev) =>
        prev.includes(key as string) ? prev : [...prev, key as string]
      );
    },
    [options]
  );

  const resetDraft = () => {
    setDraftRoleIds(initialRoleIds);
    setPickedItems(initialPickedItems);
  };

  const handleRoleCleared = useCallback((key: Key) => {
    setDraftRoleIds((prev) => prev.filter((id) => id !== key));
  }, []);

  const handleSave = async () => {
    const isAdmin = showAdminRole
      ? draftRoleIds.includes(TERM_ADMIN)
      : userData.isAdmin;
    const currentRoles = userData.roles ?? [];
    const draftRoleIdSet = new Set(draftRoleIds);
    const currentRoleIdSet = new Set(currentRoles.map((role) => role.id));
    const retainedRoles = currentRoles.filter((role) =>
      draftRoleIdSet.has(role.id)
    );
    const newlyAddedRoles = draftRoleIds
      .filter((id) => id !== TERM_ADMIN && !currentRoleIdSet.has(id))
      .map((id) => ({ id, type: 'role' }));

    return updateUserDetails(
      { roles: [...retainedRoles, ...newlyAddedRoles], isAdmin },
      'roles'
    );
  };

  const roleChips = useMemo(
    () => getUserRoleRefs(userData, t('label.admin-superuser')),
    [userData, t]
  );

  return (
    <InlineEditCard
      canEdit={canEdit}
      description={
        description ??
        copy(
          'message.role-granting-description',
          'message.role-granting-description-of-user'
        )
      }
      isSaveDisabled={isEmpty(xor(draftRoleIds, initialRoleIds))}
      lockedLabel={t('label.admin-managed')}
      renderEdit={() => (
        <Autocomplete
          multiple
          aria-label={t('label.role-plural')}
          data-testid="roles-multiselect"
          entityLabel={t('label.role-plural')}
          filterOption={() => true}
          isLoading={rolePicker.isFetching}
          items={options}
          maxVisibleItems={3}
          placeholder={t('label.select-entity', {
            entity: t('label.role-plural'),
          })}
          selectedItems={selectedItems}
          onFocus={rolePicker.onFocus}
          onItemCleared={handleRoleCleared}
          onItemInserted={handleRoleInserted}
          onSearchChange={rolePicker.onSearchChange}>
          {(item) => (
            <Autocomplete.Item id={item.id}>{item.label}</Autocomplete.Item>
          )}
        </Autocomplete>
      )}
      testId="roles"
      title={t('label.role-plural')}
      view={
        <ChipBadgeList
          color="purple"
          noDataPlaceholder={t('message.no-roles-assigned')}
          values={roleChips}
        />
      }
      onCancel={resetDraft}
      onEnterEdit={() => {
        resetDraft();
        rolePicker.onFocus();
      }}
      onSave={handleSave}
    />
  );
};

export default RolesRow;
