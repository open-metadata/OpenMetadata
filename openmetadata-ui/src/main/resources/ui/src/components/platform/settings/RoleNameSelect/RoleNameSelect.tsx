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
  AutocompleteProps,
} from '@openmetadata/ui-core-components';
import { pick } from 'lodash';
import { Key, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Role } from '../../../../generated/entity/teams/role';
import { useRoleSearch } from '../../../../hooks/useRoleSearch';

export interface RoleNameSelectProps
  extends Omit<
    AutocompleteProps,
    | 'children'
    | 'items'
    | 'selectedItems'
    | 'onItemInserted'
    | 'onItemCleared'
    | 'onSearchChange'
    | 'onChange'
    | 'value'
  > {
  /** Selected role names. */
  value: string[];
  onChange: (roleNames: string[]) => void;
}

const getRoleLabel = (role: Role) => role.displayName || role.name;

/** Multi-select of roles by name, searched server-side. */
const RoleNameSelect = ({ value, onChange, ...rest }: RoleNameSelectProps) => {
  const { t } = useTranslation();
  // Loaded up front so roles already selected show their display name.
  const { options, onSearchChange, isFetching } = useRoleSearch(true);
  // A chip keeps the label it was picked with once a search replaces the
  // options; holds only the current selection.
  const [pickedLabels, setPickedLabels] = useState<Record<string, string>>({});

  const items = useMemo(
    () => options.map((role) => ({ id: role.name, label: getRoleLabel(role) })),
    [options]
  );

  const selectedItems = value.map((name) => ({
    id: name,
    label:
      pickedLabels[name] ??
      items.find((item) => item.id === name)?.label ??
      name,
  }));

  const handleItemInserted = (key: Key) => {
    const name = String(key);
    const label = items.find((item) => item.id === name)?.label ?? name;
    setPickedLabels((prev) => ({ ...pick(prev, value), [name]: label }));
    onChange([...value, name]);
  };

  return (
    <Autocomplete
      {...rest}
      entityLabel={t('label.role-plural')}
      filterOption={() => true}
      isLoading={isFetching}
      items={items}
      selectedItems={selectedItems}
      onItemCleared={(key) => onChange(value.filter((name) => name !== key))}
      onItemInserted={handleItemInserted}
      onSearchChange={onSearchChange}>
      {(item) => <Autocomplete.Item id={item.id} label={item.label} />}
    </Autocomplete>
  );
};

export default RoleNameSelect;
