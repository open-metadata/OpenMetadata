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
import { renderHook, waitFor } from '@testing-library/react';
import { act } from 'react';
import { ResourceEntity } from '../../../../context/PermissionProvider/PermissionProvider.interface';
import {
  Severities,
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../../generated/tests/testCaseResolutionStatus';
import {
  MOCK_TASK_DATA,
  MOCK_TEST_CASE_DATA,
  MOCK_TEST_CASE_INCIDENT,
  MOCK_TEST_CASE_RESOLUTION_STATUS,
} from '../../../../mocks/TestCase.mock';
import {
  getIncidentTaskByStateId,
  getListTestCaseIncidentByStateId,
  transitionIncident,
  updateTestCaseIncidentById,
} from '../../../../rest/incidentManagerAPI';
import { updateTestCaseById } from '../../../../rest/testAPI';
import { useTestCaseIncidentHeader } from './useTestCaseIncidentHeader';

const mockEntityPermissions = {
  Create: true,
  Delete: true,
  ViewAll: true,
  ViewBasic: true,
  EditAll: true,
  EditTags: true,
  EditDescription: true,
  EditDisplayName: true,
  EditCustomFields: true,
};

const mockUseActivityFeedProviderValue = {
  postFeed: jest.fn(),
  testCaseResolutionStatus: MOCK_TEST_CASE_RESOLUTION_STATUS,
  updateTestCaseIncidentStatus: jest.fn(),
};

const mockFetchTaskCount = jest.fn();

jest.mock('../../../../rest/incidentManagerAPI', () => ({
  getIncidentTaskByStateId: jest
    .fn()
    .mockImplementation(() =>
      Promise.resolve(
        jest.requireActual('../../../../mocks/TestCase.mock').MOCK_TASK_DATA[1]
      )
    ),
  getListTestCaseIncidentByStateId: jest
    .fn()
    .mockImplementation(() =>
      Promise.resolve(
        jest.requireActual('../../../../mocks/TestCase.mock')
          .MOCK_TEST_CASE_INCIDENT
      )
    ),
  updateTestCaseIncidentById: jest
    .fn()
    .mockImplementation(() => Promise.resolve()),
  transitionIncident: jest.fn().mockImplementation(() => Promise.resolve()),
}));

jest.mock('../../../../rest/testAPI', () => ({
  updateTestCaseById: jest
    .fn()
    .mockImplementation(() =>
      Promise.resolve(
        jest.requireActual('../../../../mocks/TestCase.mock')
          .MOCK_TEST_CASE_DATA
      )
    ),
}));

jest.mock(
  '../../../ActivityFeed/ActivityFeedProvider/ActivityFeedProvider',
  () => ({
    useActivityFeedProvider: jest
      .fn()
      .mockImplementation(() => mockUseActivityFeedProviderValue),
    __esModule: true,
    default: 'ActivityFeedProvider',
  })
);

let mockParams: Record<string, string | undefined> = { fqn: 'fqn' };

jest.mock('react-router-dom', () => ({
  useParams: jest.fn().mockImplementation(() => mockParams),
}));

const mockUseTestCaseStore = {
  testCase: { ...MOCK_TEST_CASE_DATA, incidentId: '123' } as
    | (typeof MOCK_TEST_CASE_DATA & {
        incidentId?: string;
        incidentStatus?: TestCaseResolutionStatus;
      })
    | undefined,
  testCasePermission: mockEntityPermissions as Record<string, boolean>,
  setTestCase: jest.fn(),
};
jest.mock(
  '../../../../pages/IncidentManager/IncidentManagerDetailPage/useTestCase.store',
  () => ({
    useTestCaseStore: jest.fn().mockImplementation(() => mockUseTestCaseStore),
  })
);

const mockGetEntityPermissionByFqn = jest.fn();

jest.mock('../../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn(() => ({
    getEntityPermissionByFqn: mockGetEntityPermissionByFqn,
  })),
}));

jest.mock('../../../../hooks/useEntityRules', () => ({
  useEntityRules: jest.fn().mockImplementation(() => ({
    entityRules: {
      canAddMultipleUserOwners: true,
      canAddMultipleTeamOwner: false,
    },
  })),
}));

jest.mock('../../../../utils/PermissionsUtils', () => ({
  getPrioritizedEditPermission: jest.requireActual(
    '../../../../utils/PermissionsUtils'
  ).getPrioritizedEditPermission,
}));

jest.mock('../../../../utils/TaskNavigationUtils', () => ({
  getTaskDisplayId: jest.fn().mockReturnValue(9),
}));

jest.mock('../../../../utils/ObservabilityRouterClassBase', () => ({
  __esModule: true,
  default: {
    getIncidentTaskPath: jest.fn().mockReturnValue('/task/9'),
  },
}));

jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const renderIncidentHeaderHook = (isVersionPage = false) =>
  renderHook(() =>
    useTestCaseIncidentHeader({
      fetchTaskCount: mockFetchTaskCount,
      isVersionPage,
    })
  );

describe('useTestCaseIncidentHeader', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockParams = { fqn: 'fqn' };
    mockUseTestCaseStore.testCase = {
      ...MOCK_TEST_CASE_DATA,
      incidentId: '123',
    };
    mockUseTestCaseStore.testCasePermission = mockEntityPermissions;
    mockGetEntityPermissionByFqn.mockResolvedValue({
      EditAll: false,
      EditTests: false,
    });
  });

  it('should fetch the incident task and resolution status on mount', async () => {
    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getIncidentTaskByStateId).toHaveBeenCalledWith('123');
    expect(getListTestCaseIncidentByStateId).toHaveBeenCalledWith('123');
    expect(result.current.testCaseStatusData).toEqual(
      MOCK_TEST_CASE_INCIDENT.data[0]
    );
    expect(result.current.incidentTask).toEqual(MOCK_TASK_DATA[1]);
  });

  it('should skip incident fetches when there is no incident id', async () => {
    mockUseTestCaseStore.testCase = { ...MOCK_TEST_CASE_DATA };

    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getIncidentTaskByStateId).not.toHaveBeenCalled();
    expect(getListTestCaseIncidentByStateId).not.toHaveBeenCalled();
    expect(result.current.testCaseStatusData).toBeUndefined();
  });

  it('should render the resolved inline status when there is no incident id', async () => {
    const resolvedInlineStatus = {
      ...MOCK_TEST_CASE_INCIDENT.data[0],
      testCaseResolutionStatusType: TestCaseResolutionStatusTypes.Resolved,
    } as unknown as TestCaseResolutionStatus;
    mockUseTestCaseStore.testCase = {
      ...MOCK_TEST_CASE_DATA,
      incidentStatus: resolvedInlineStatus,
    };

    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getListTestCaseIncidentByStateId).not.toHaveBeenCalled();
    expect(getIncidentTaskByStateId).toHaveBeenCalledWith(
      resolvedInlineStatus.stateId
    );
    expect(result.current.testCaseStatusData).toEqual(resolvedInlineStatus);
    expect(result.current.incidentTask).toEqual(MOCK_TASK_DATA[1]);
  });

  it('should ignore a non-resolved inline status when there is no incident id', async () => {
    mockUseTestCaseStore.testCase = {
      ...MOCK_TEST_CASE_DATA,
      incidentStatus: MOCK_TEST_CASE_INCIDENT
        .data[0] as unknown as TestCaseResolutionStatus,
    };

    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getIncidentTaskByStateId).not.toHaveBeenCalled();
    expect(getListTestCaseIncidentByStateId).not.toHaveBeenCalled();
    expect(result.current.testCaseStatusData).toBeUndefined();
  });

  it('should clear stale incident state when moving to a test case without an incident', async () => {
    mockUseTestCaseStore.testCase = {
      ...MOCK_TEST_CASE_DATA,
      incidentId: '123',
    };

    const { result, rerender } = renderIncidentHeaderHook();

    await waitFor(() =>
      expect(result.current.testCaseStatusData).toEqual(
        MOCK_TEST_CASE_INCIDENT.data[0]
      )
    );

    mockUseTestCaseStore.testCase = { ...MOCK_TEST_CASE_DATA };
    rerender();

    await waitFor(() =>
      expect(result.current.testCaseStatusData).toBeUndefined()
    );

    expect(result.current.incidentTask).toBeNull();
  });

  it('should expose the owner version diff only on the version page', async () => {
    const { result: liveResult } = renderIncidentHeaderHook();

    await waitFor(() => expect(liveResult.current.isLoading).toBe(false));

    expect(liveResult.current.ownerDisplayName).toBeUndefined();
    expect(liveResult.current.ownerRef).toBeUndefined();

    const { result: versionResult } = renderIncidentHeaderHook(true);

    await waitFor(() => expect(versionResult.current.isLoading).toBe(false));

    expect(versionResult.current.ownerDisplayName).not.toBeUndefined();
  });

  it('should build the task link info from the incident task', async () => {
    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.taskLinkInfo).toEqual({
      path: '/task/9',
      label: '#9',
    });
  });

  it('handleSeverityUpdate should patch the incident and update the provider', async () => {
    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(async () => {
      await result.current.handleSeverityUpdate(Severities.Severity1);
    });

    expect(updateTestCaseIncidentById).toHaveBeenCalledWith(
      MOCK_TEST_CASE_INCIDENT.data[0].id,
      expect.arrayContaining([expect.objectContaining({ path: '/severity' })])
    );
    expect(
      mockUseActivityFeedProviderValue.updateTestCaseIncidentStatus
    ).toHaveBeenCalled();
    expect(result.current.testCaseStatusData?.severity).toBe(
      Severities.Severity1
    );
  });

  it('handleAssigneeUpdate should transition the incident and refresh the status', async () => {
    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(async () => {
      await result.current.handleAssigneeUpdate([
        { id: 'assignee-id', type: 'user', name: 'assignee' },
      ]);
    });

    expect(transitionIncident).toHaveBeenCalledWith(
      MOCK_TEST_CASE_INCIDENT.data[0].stateId,
      expect.objectContaining({ transitionId: 'assign' })
    );
    expect(
      mockUseActivityFeedProviderValue.updateTestCaseIncidentStatus
    ).toHaveBeenCalled();
  });

  it('handleDomainUpdate should patch the test case domains', async () => {
    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(async () => {
      await result.current.handleDomainUpdate({
        id: 'domain-id',
        type: 'domain',
      });
    });

    expect(updateTestCaseById).toHaveBeenCalledWith(
      MOCK_TEST_CASE_DATA.id,
      expect.arrayContaining([expect.objectContaining({ path: '/domains' })])
    );
    expect(mockUseTestCaseStore.setTestCase).toHaveBeenCalled();
  });

  it('should expose edit permissions from the test case permission', async () => {
    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.hasEditStatusPermission).toBe(true);
    expect(result.current.hasEditOwnerPermission).toBe(true);
    expect(result.current.hasEditDomainPermission).toBe(true);
    expect(result.current.canAddMultipleUserOwners).toBe(true);
    expect(result.current.canAddMultipleTeamOwner).toBe(false);
  });

  it('should grant hasEditStatusPermission from table EditTests when the test case permission denies it', async () => {
    mockUseTestCaseStore.testCasePermission = {
      ...mockEntityPermissions,
      EditAll: false,
      EditStatus: false,
    };
    mockGetEntityPermissionByFqn.mockResolvedValue({
      EditAll: false,
      EditTests: true,
    });

    const { result } = renderIncidentHeaderHook();

    await waitFor(() =>
      expect(result.current.hasEditStatusPermission).toBe(true)
    );

    expect(mockGetEntityPermissionByFqn).toHaveBeenCalledWith(
      ResourceEntity.TABLE,
      'sample_data.ecommerce_db.shopify.dim_address'
    );
    expect(result.current.hasEditOwnerPermission).toBe(false);
  });

  it('should grant hasEditStatusPermission from table EditAll when the test case permission denies it', async () => {
    mockUseTestCaseStore.testCasePermission = {
      ...mockEntityPermissions,
      EditAll: false,
    };
    mockGetEntityPermissionByFqn.mockResolvedValue({ EditAll: true });

    const { result } = renderIncidentHeaderHook();

    await waitFor(() =>
      expect(result.current.hasEditStatusPermission).toBe(true)
    );
  });

  it('should deny hasEditStatusPermission when neither the test case nor the table grants edit', async () => {
    mockUseTestCaseStore.testCasePermission = {
      ...mockEntityPermissions,
      EditAll: false,
    };

    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));
    await waitFor(() =>
      expect(mockGetEntityPermissionByFqn).toHaveBeenCalled()
    );

    expect(result.current.hasEditStatusPermission).toBe(false);
  });

  it("should not apply a previous table's grant to the next test case's table", async () => {
    mockUseTestCaseStore.testCasePermission = {
      ...mockEntityPermissions,
      EditAll: false,
    };
    mockGetEntityPermissionByFqn
      .mockResolvedValueOnce({ EditTests: true })
      .mockReturnValueOnce(new Promise(() => undefined));

    const { result, rerender } = renderIncidentHeaderHook();

    await waitFor(() =>
      expect(result.current.hasEditStatusPermission).toBe(true)
    );

    mockUseTestCaseStore.testCase = {
      ...MOCK_TEST_CASE_DATA,
      incidentId: '123',
      entityLink: '<#E::table::sample_data.ecommerce_db.shopify.other_table>',
    };
    rerender();

    expect(mockGetEntityPermissionByFqn).toHaveBeenLastCalledWith(
      ResourceEntity.TABLE,
      'sample_data.ecommerce_db.shopify.other_table'
    );
    expect(result.current.hasEditStatusPermission).toBe(false);
  });

  it('should keep table EditTests from granting edit on version pages and deleted test cases', async () => {
    mockGetEntityPermissionByFqn.mockResolvedValue({ EditTests: true });
    const { result: versionResult } = renderIncidentHeaderHook(true);

    await waitFor(() => expect(versionResult.current.isLoading).toBe(false));

    expect(versionResult.current.hasEditStatusPermission).toBe(false);

    mockUseTestCaseStore.testCase = { ...MOCK_TEST_CASE_DATA, deleted: true };
    const { result: deletedResult } = renderIncidentHeaderHook();

    await waitFor(() => expect(deletedResult.current.isLoading).toBe(false));

    expect(deletedResult.current.hasEditStatusPermission).toBe(false);
    expect(mockGetEntityPermissionByFqn).not.toHaveBeenCalled();
  });

  it('should disable edit permissions on version pages', async () => {
    const { result } = renderIncidentHeaderHook(true);

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.hasEditStatusPermission).toBe(false);
    expect(result.current.hasEditOwnerPermission).toBe(false);
    expect(result.current.hasEditDomainPermission).toBe(false);
  });

  it('should disable edit permissions for deleted test cases', async () => {
    mockUseTestCaseStore.testCase = {
      ...MOCK_TEST_CASE_DATA,
      deleted: true,
    };

    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.hasEditStatusPermission).toBe(false);
    expect(result.current.hasEditOwnerPermission).toBe(false);
    expect(result.current.hasEditDomainPermission).toBe(false);
  });

  it('should expose the table fqn and dimension key', async () => {
    mockParams = { fqn: 'fqn', dimensionKey: 'completeness' };

    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.tableFqn).toBe(
      'sample_data.ecommerce_db.shopify.dim_address'
    );
    expect(result.current.dimensionKey).toBe('completeness');
  });
});
