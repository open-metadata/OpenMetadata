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
import { ResourceEntity } from '../../enums/permissions.enum';
import { useBulkEntityPermissions } from '../../hooks/useEntityPermissions/useBulkEntityPermissions';
import { TestCaseIncidentStatusData } from '../../pages/IncidentManager/IncidentManager.interface';
import { TestCasePermission } from '../Database/Profiler/ProfilerDashboard/profilerDashboard.interface';

export interface UseIncidentRowPermissionsProps {
  testCaseListData: TestCaseIncidentStatusData;
}

/**
 * The TEST_CASE permission of each loaded incident row, tagged with its fqn,
 * from one batched request per page. Results are keyed by the rows' fqns, so
 * a slower answer for rows the table no longer shows never replaces the
 * current rows' permissions.
 */
export const useIncidentRowPermissions = ({
  testCaseListData,
}: UseIncidentRowPermissionsProps) => {
  const testCaseFqns = useMemo(
    () =>
      testCaseListData.data.map(
        (incident) => incident.testCaseReference?.fullyQualifiedName ?? ''
      ),
    [testCaseListData.data]
  );
  const { permissionsByFqn, isLoading } = useBulkEntityPermissions(
    ResourceEntity.TEST_CASE,
    testCaseFqns
  );

  const testCasePermissions = useMemo<TestCasePermission[]>(
    () =>
      testCaseFqns
        .filter((fqn) => permissionsByFqn[fqn])
        .map((fqn) => ({ ...permissionsByFqn[fqn], fullyQualifiedName: fqn })),
    [testCaseFqns, permissionsByFqn]
  );

  return {
    isPermissionLoading: isLoading,
    testCasePermissions,
  };
};
