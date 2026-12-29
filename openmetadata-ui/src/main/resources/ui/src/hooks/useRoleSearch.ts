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
import { QueryClient, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { useEffect } from 'react';
import { useTranslation } from 'react-i18next';
import { Role } from '../generated/entity/teams/role';
import { searchRoles } from '../rest/rolesAPIV1';
import { showErrorToast } from '../utils/ToastUtils';
import { useSearchPicker } from './useSearchPicker';

const fetchRoles = (searchText: string): Promise<Role[]> =>
  searchRoles(searchText, 50);

// Several pickers can read one failed query (a row per LDAP mapping); the
// failure is reported once, not once per picker. Keyed by client, so the entry
// goes with it.
const lastReportedErrorAt = new WeakMap<QueryClient, number>();

/** Roles matching the typed text, shared by every role picker. */
export const useRoleSearch = (fetchOnMount = false) => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const picker = useSearchPicker('roles', fetchRoles, { fetchOnMount });
  const { error, errorUpdatedAt } = picker;

  useEffect(() => {
    if (error && errorUpdatedAt !== lastReportedErrorAt.get(queryClient)) {
      lastReportedErrorAt.set(queryClient, errorUpdatedAt);
      showErrorToast(
        error as AxiosError,
        t('server.entity-fetch-error', { entity: t('label.role-plural') })
      );
    }
  }, [error, errorUpdatedAt, queryClient, t]);

  return picker;
};
