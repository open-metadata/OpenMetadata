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
import { useMemo } from 'react';
import { TestCaseIncidentStatusData } from '../../pages/IncidentManager/IncidentManager.interface';
import { DEFAULT_ENTITY_PERMISSION } from '../../utils/PermissionsUtils';
import { TestCasePermission } from '../Database/Profiler/ProfilerDashboard/profilerDashboard.interface';

export interface UseIncidentRowPermissionsProps {
  testCaseListData: TestCaseIncidentStatusData;
}

/**
 * Each incident row's TEST_CASE permissions, read from the list response the
 * rows came in (`includePermissions=true`), so a page costs no permission
 * request at all. Rows and permissions arrive together, so a slow page can
 * never pair its permissions with another page's rows. A row whose test case
 * has no entry gets no edit rights.
 */
export const useIncidentRowPermissions = ({
  testCaseListData,
}: UseIncidentRowPermissionsProps) => {
  const { data, isLoading, permissionsByFqn } = testCaseListData;

  const testCasePermissions = useMemo<TestCasePermission[]>(
    () =>
      data.map((incident) => {
        const fullyQualifiedName =
          incident.testCaseReference?.fullyQualifiedName ?? '';

        return {
          ...(permissionsByFqn?.[fullyQualifiedName] ??
            DEFAULT_ENTITY_PERMISSION),
          fullyQualifiedName,
        };
      }),
    [data, permissionsByFqn]
  );

  return { isPermissionLoading: isLoading, testCasePermissions };
};
