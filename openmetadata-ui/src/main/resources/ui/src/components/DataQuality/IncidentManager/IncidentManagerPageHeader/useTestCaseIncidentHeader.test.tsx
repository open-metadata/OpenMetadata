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
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import { act, ReactNode } from 'react';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import {
  Severities,
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../../generated/tests/testCaseResolutionStatus';
import { useEntityPermissions } from '../../../../hooks/useEntityPermissions/useEntityPermissions';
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

const mockFeedActions = {
  fetchUpdatedTask: jest.fn(),
};
const mockAddStatuses = jest.fn();

import { useIncidentHistory } from '../../../../hooks/useIncidentHistory';

jest.mock('../../../../hooks/useIncidentHistory', () => ({
  getIncidentStateId: jest.requireActual('../../../../hooks/useIncidentHistory')
    .getIncidentStateId,
  useIncidentHistory: jest.fn().mockImplementation(() => ({
    statuses: MOCK_TEST_CASE_RESOLUTION_STATUS,
    addStatuses: mockAddStatuses,
  })),
}));

const mockFetchTaskCount = jest.fn();

jest.mock('../../../../rest/incidentManagerAPI', () => ({
  // Spread the real module: the transition ids are plain constants the
  // source reads at import time, and a bare factory leaves them undefined.
  ...jest.requireActual('../../../../rest/incidentManagerAPI'),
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

jest.mock('../../../ActivityFeed/ActivityFeedProvider/useFeedActions', () => ({
  useFeedActions: jest.fn().mockImplementation(() => mockFeedActions),
}));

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
  testCasePermission: mockEntityPermissions,
  mergeTestCase: jest.fn(),
};
jest.mock(
  '../../../../pages/IncidentManager/IncidentManagerDetailPage/useTestCase.store',
  () => ({
    useTestCaseStore: jest.fn().mockImplementation(() => mockUseTestCaseStore),
  })
);

let mockTablePermission: Record<string, boolean> = {};

jest.mock(
  '../../../../hooks/useEntityPermissions/useEntityPermissions',
  () => ({
    useEntityPermissions: jest.fn(() => ({ permissions: mockTablePermission })),
  })
);

jest.mock('../../../../hooks/useEntityRules', () => ({
  useEntityRules: jest.fn().mockImplementation(() => ({
    entityRules: {
      canAddMultipleUserOwners: true,
      canAddMultipleTeamOwner: false,
    },
  })),
}));

// PermissionsUtils is intentionally left unmocked (no jest.mock call at all):
// the source under test calls getPrioritizedEditPermission directly, and
// getDerivedPermissionFlags (from PermissionDerivation.ts) calls both
// getPrioritizedEditPermission and getPrioritizedViewPermission internally.
// Stubbing either would force every derived canEdit*/hasEdit* flag to a
// constant, making allow/deny assertions below vacuous. Running the real
// implementation means the permission fixtures below (mockEntityPermissions
// and its deny variants) genuinely exercise field-priority-over-EditAll.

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

const queryClient = new QueryClient();
const wrapper = ({ children }: { children: ReactNode }) => (
  <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
);

const renderIncidentHeaderHook = (isVersionPage = false) =>
  renderHook(
    () =>
      useTestCaseIncidentHeader({
        fetchTaskCount: mockFetchTaskCount,
        isVersionPage,
      }),
    { wrapper }
  );

describe('useTestCaseIncidentHeader', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockParams = { fqn: 'fqn' };
    mockUseTestCaseStore.testCase = {
      ...MOCK_TEST_CASE_DATA,
      incidentId: '123',
    };
    // Reset between tests: the deny-path tests below mutate this fixture in
    // place, and it must not leak into unrelated tests.
    mockUseTestCaseStore.testCasePermission = mockEntityPermissions;
    mockTablePermission = {};
  });

  it('should fetch the incident task and resolution status on mount', async () => {
    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(getIncidentTaskByStateId).toHaveBeenCalledWith('123');
    expect(getListTestCaseIncidentByStateId).toHaveBeenCalledWith('123', {
      limit: 1,
    });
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

  it("shares the task view's history entry when the task carries its own stateId", async () => {
    const task = {
      ...MOCK_TASK_DATA[1],
      payload: { testCaseResolutionStatusId: 'resolution-state-id' },
    };
    (getIncidentTaskByStateId as jest.Mock).mockResolvedValueOnce(task);
    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.incidentTask).toEqual(task));

    expect(useIncidentHistory).toHaveBeenLastCalledWith(
      'resolution-state-id',
      false
    );

    await act(async () => {
      await result.current.handleSeverityUpdate(Severities.Severity1);
    });

    expect(mockFeedActions.fetchUpdatedTask).toHaveBeenCalledWith(task.id);
  });

  // The history cache outlives the page. An incident resolved elsewhere comes
  // back with a newer status than the one cached here.
  it.each([
    ['keeps the fetched status over an older cached one', 1, 'Resolved'],
    ['takes a cached status newer than the fetched one', 3, 'Assigned'],
  ])('%s', async (_, cachedAt, expected) => {
    const stateId = MOCK_TASK_DATA[1].id;
    (getListTestCaseIncidentByStateId as jest.Mock).mockResolvedValueOnce({
      data: [
        {
          id: 'fetched',
          stateId,
          timestamp: 2,
          testCaseResolutionStatusType: 'Resolved',
        },
      ],
    });
    const cached = [
      {
        id: 'cached',
        stateId,
        timestamp: cachedAt,
        testCaseResolutionStatusType: 'Assigned',
      },
    ];
    const history = useIncidentHistory as jest.Mock;
    const original = history.getMockImplementation();
    history.mockImplementation(() => ({
      statuses: cached,
      addStatuses: mockAddStatuses,
    }));

    const { result } = renderIncidentHeaderHook();
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    history.mockImplementation(original);

    expect(
      result.current.testCaseStatusData?.testCaseResolutionStatusType
    ).toBe(expected);
  });

  // A severity edit rewrites the same record and moves only its updatedAt.
  it('keeps a fetched severity edited after the cached copy', async () => {
    const record = {
      id: 'status',
      stateId: MOCK_TASK_DATA[1].id,
      timestamp: 1,
      testCaseResolutionStatusType: 'Ack',
    };
    (getListTestCaseIncidentByStateId as jest.Mock).mockResolvedValueOnce({
      data: [{ ...record, updatedAt: 2, severity: Severities.Severity1 }],
    });
    const cached = [
      { ...record, updatedAt: 1, severity: Severities.Severity2 },
    ];
    const history = useIncidentHistory as jest.Mock;
    const original = history.getMockImplementation();
    history.mockImplementation(() => ({
      statuses: cached,
      addStatuses: mockAddStatuses,
    }));

    const { result } = renderIncidentHeaderHook();
    await waitFor(() => expect(result.current.isLoading).toBe(false));
    history.mockImplementation(original);

    expect(result.current.testCaseStatusData?.severity).toBe(
      Severities.Severity1
    );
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
    expect(mockAddStatuses).toHaveBeenCalled();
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
    expect(mockAddStatuses).toHaveBeenCalled();
  });

  it('handleAcknowledgeIncident should ack the incident and publish the new status', async () => {
    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(async () => {
      await result.current.handleAcknowledgeIncident();
    });

    expect(transitionIncident).toHaveBeenCalledWith(
      MOCK_TEST_CASE_INCIDENT.data[0].stateId,
      { transitionId: 'ack' }
    );
    expect(result.current.testCaseStatusData).toEqual(
      MOCK_TEST_CASE_INCIDENT.data[0]
    );
    expect(mockAddStatuses).toHaveBeenCalled();
  });

  // The server has applied the transition by the time the read-back runs, so a
  // read-back that fails or comes back empty must not leave the header on New -
  // it would invite the user to acknowledge the same incident again.
  it.each([
    [
      'fails',
      () =>
        (getListTestCaseIncidentByStateId as jest.Mock).mockRejectedValueOnce(
          new Error('read-back failed')
        ),
    ],
    [
      'returns nothing',
      () =>
        (getListTestCaseIncidentByStateId as jest.Mock).mockResolvedValueOnce({
          data: [],
        }),
    ],
  ])(
    'handleAcknowledgeIncident should move off New when the read-back %s',
    async (_label, stubReadBack) => {
      (getListTestCaseIncidentByStateId as jest.Mock).mockResolvedValueOnce({
        ...MOCK_TEST_CASE_INCIDENT,
        data: [
          {
            ...MOCK_TEST_CASE_INCIDENT.data[0],
            testCaseResolutionStatusType: TestCaseResolutionStatusTypes.New,
          },
        ],
      });

      const { result } = renderIncidentHeaderHook();

      await waitFor(() => expect(result.current.isLoading).toBe(false));

      expect(
        result.current.testCaseStatusData?.testCaseResolutionStatusType
      ).toBe(TestCaseResolutionStatusTypes.New);

      stubReadBack();

      await act(async () => {
        await result.current.handleAcknowledgeIncident();
      });

      expect(
        result.current.testCaseStatusData?.testCaseResolutionStatusType
      ).toBe(TestCaseResolutionStatusTypes.ACK);
    }
  );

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
    expect(mockUseTestCaseStore.mergeTestCase).toHaveBeenCalled();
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

  it('should deny hasEditStatusPermission/hasEditOwnerPermission when the field-level permission explicitly denies, even with EditAll granted', async () => {
    // Field-level denial wins over the broader EditAll grant (explicit
    // deny-wins — getPrioritizedEditPermission returns the field key when
    // present, regardless of EditAll). Assigned through a variable (not a
    // fresh literal) so the extra keys don't trip excess-property checking.
    const deniedFieldPermissions = {
      ...mockEntityPermissions,
      EditAll: true,
      EditStatus: false,
      EditOwners: false,
    };
    mockUseTestCaseStore.testCasePermission = deniedFieldPermissions;

    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.hasEditStatusPermission).toBe(false);
    expect(result.current.hasEditOwnerPermission).toBe(false);
    // hasEditDomainPermission is unaffected by denial of other fields: with no
    // EditDomains key present it falls back to EditAll (canEditDomains), so an
    // EditStatus/EditOwners denial does not touch it.
    expect(result.current.hasEditDomainPermission).toBe(true);
  });

  it('should deny hasEditDomainPermission when EditAll is denied', async () => {
    const deniedEditAllPermissions = {
      ...mockEntityPermissions,
      EditAll: false,
    };
    mockUseTestCaseStore.testCasePermission = deniedEditAllPermissions;

    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.hasEditDomainPermission).toBe(false);
    // No EditStatus/EditOwners field key is present in the fixture, so both
    // fall back to the (now-denied) EditAll value.
    expect(result.current.hasEditStatusPermission).toBe(false);
    expect(result.current.hasEditOwnerPermission).toBe(false);
  });

  it('should grant hasEditStatusPermission from table EditTests when the test case permission denies it', async () => {
    const deniedTestCasePermissions = {
      ...mockEntityPermissions,
      EditAll: false,
      EditStatus: false,
    };
    mockUseTestCaseStore.testCasePermission = deniedTestCasePermissions;
    mockTablePermission = { EditAll: false, EditTests: true };

    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(useEntityPermissions).toHaveBeenCalledWith(
      ResourceEntity.TABLE,
      'sample_data.ecommerce_db.shopify.dim_address',
      { enabled: true }
    );
    expect(result.current.hasEditStatusPermission).toBe(true);
    expect(result.current.hasEditOwnerPermission).toBe(false);
  });

  it('should grant hasEditStatusPermission from table EditAll when the test case permission denies it', async () => {
    mockUseTestCaseStore.testCasePermission = {
      ...mockEntityPermissions,
      EditAll: false,
    };
    mockTablePermission = { EditAll: true };

    const { result } = renderIncidentHeaderHook();

    await waitFor(() => expect(result.current.isLoading).toBe(false));

    expect(result.current.hasEditStatusPermission).toBe(true);
  });

  it('should keep table EditTests from granting edit on version pages and deleted test cases', async () => {
    mockTablePermission = { EditTests: true };
    const { result: versionResult } = renderIncidentHeaderHook(true);

    await waitFor(() => expect(versionResult.current.isLoading).toBe(false));

    expect(versionResult.current.hasEditStatusPermission).toBe(false);

    mockUseTestCaseStore.testCase = { ...MOCK_TEST_CASE_DATA, deleted: true };
    const { result: deletedResult } = renderIncidentHeaderHook();

    await waitFor(() => expect(deletedResult.current.isLoading).toBe(false));

    expect(deletedResult.current.hasEditStatusPermission).toBe(false);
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
