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

import { act, renderHook, waitFor } from '@testing-library/react';
import {
  EventSubscription,
  ProviderType,
} from '../../../generated/events/eventSubscription';
import { useObservabilityAlerts } from './useObservabilityAlerts';

const mockGetAllAlerts = jest.fn();
const mockGetEntityPermissionByFqn = jest.fn();

jest.mock('../../../rest/alertsAPI', () => ({
  getAllAlerts: (params: unknown) => mockGetAllAlerts(params),
}));

jest.mock('react-router-dom', () => ({
  useNavigate: () => jest.fn(),
}));

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

jest.mock('../../../hooks/paging/usePaging', () => ({
  usePaging: () => ({
    currentPage: 1,
    handlePageChange: jest.fn(),
    handlePageSizeChange: jest.fn(),
    handlePagingChange: jest.fn(),
    pageSize: 10,
    paging: { total: 0 },
    pagingCursor: undefined,
    showPagination: false,
  }),
}));

jest.mock('../../../context/LimitsProvider/useLimitsStore', () => ({
  useLimitStore: () => ({ getResourceLimit: jest.fn() }),
}));

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: () => ({
    getEntityPermissionByFqn: mockGetEntityPermissionByFqn,
    getResourcePermission: jest.fn().mockResolvedValue({ Create: true }),
  }),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const userAlert = {
  id: 'user-alert',
  name: 'user_alert',
  fullyQualifiedName: 'user_alert',
  provider: ProviderType.User,
} as EventSubscription;

const otherAlert = {
  id: 'other-alert',
  name: 'other_alert',
  fullyQualifiedName: 'other_alert',
  provider: ProviderType.User,
} as EventSubscription;

describe('useObservabilityAlerts', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockGetAllAlerts.mockResolvedValue({
      data: [userAlert],
      paging: { total: 1 },
    });
    mockGetEntityPermissionByFqn.mockResolvedValue({ Delete: true });
  });

  it('ignores a superseded list response that resolves after the newer one', async () => {
    const { result } = renderHook(() => useObservabilityAlerts());

    await waitFor(() => expect(result.current.loading).toBe(false));

    let resolveStaleList: (value: unknown) => void = jest.fn();
    mockGetAllAlerts
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveStaleList = resolve;
          })
      )
      .mockResolvedValueOnce({ data: [otherAlert], paging: { total: 1 } });

    await act(async () => {
      result.current.fetchAlerts({ after: 'stale' });
      await result.current.fetchAlerts({ after: 'current' });
    });

    await act(async () => {
      resolveStaleList({ data: [userAlert], paging: { total: 1 } });
    });

    expect(result.current.alerts).toEqual([otherAlert]);
    expect(result.current.alertPermissions).toEqual([
      { id: otherAlert.id, edit: undefined, delete: true },
    ]);
  });

  it('keeps the current permissions when a superseded permission fetch resolves late', async () => {
    const { result } = renderHook(() => useObservabilityAlerts());

    await waitFor(() => expect(result.current.loading).toBe(false));

    let resolveStalePermission: (value: unknown) => void = jest.fn();
    mockGetAllAlerts
      .mockResolvedValueOnce({ data: [userAlert], paging: { total: 1 } })
      .mockResolvedValueOnce({ data: [otherAlert], paging: { total: 1 } });
    mockGetEntityPermissionByFqn.mockImplementation(
      (_resource: string, fqn: string) =>
        fqn === userAlert.fullyQualifiedName
          ? new Promise((resolve) => {
              resolveStalePermission = resolve;
            })
          : Promise.resolve({ Delete: true })
    );

    await act(async () => {
      await result.current.fetchAlerts({ after: 'stale' });
      await result.current.fetchAlerts({ after: 'current' });
    });

    await act(async () => {
      resolveStalePermission({ Delete: true });
    });

    expect(result.current.alerts).toEqual([otherAlert]);
    expect(result.current.alertPermissions).toEqual([
      { id: otherAlert.id, edit: undefined, delete: true },
    ]);
  });
});
