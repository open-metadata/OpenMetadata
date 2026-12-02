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

import { PaginationCardWithControls } from '@openmetadata/ui-core-components';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { usePermissionProvider } from '../../../../../../context/PermissionProvider/PermissionProvider';
import { getAllAlerts } from '../../../../../../rest/alertsAPI';
import { deleteEntity } from '../../../../../../rest/miscAPI';
import NotificationAlertsPanel from './NotificationAlertsPanel';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string) => key,
  }),
}));

jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  Box: jest
    .fn()
    .mockImplementation(({ children, ...props }) => (
      <div {...props}>{children}</div>
    )),
  Button: jest.fn().mockImplementation(({ children, onPress, ...props }) => (
    <button {...props} onClick={onPress}>
      {children}
    </button>
  )),
  Typography: jest
    .fn()
    .mockImplementation(({ children }) => <span>{children}</span>),
  Skeleton: jest.fn(() => <div data-testid="skeleton" />),
  EmptyPlaceholder: jest.fn(() => <div data-testid="empty-placeholder" />),
  PaginationCardWithControls: jest.fn(() => null),
  Table: Object.assign(
    jest
      .fn()
      .mockImplementation(({ children, ...props }) => (
        <table {...props}>{children}</table>
      )),
    {
      Header: jest.fn().mockImplementation(({ children, columns }) => (
        <thead>
          <tr>
            {columns?.map((col: { id: string; label: string }) =>
              children(col)
            )}
          </tr>
        </thead>
      )),
      Head: jest
        .fn()
        .mockImplementation(({ label, ...props }) => (
          <th {...props}>{label}</th>
        )),
      Body: jest
        .fn()
        .mockImplementation(({ children, items, renderEmptyState }) =>
          items?.length > 0 ? (
            <tbody>
              {items.map((item: Record<string, unknown>) => children(item))}
            </tbody>
          ) : (
            <tbody>
              <tr>
                <td>{renderEmptyState?.()}</td>
              </tr>
            </tbody>
          )
        ),
      Row: jest
        .fn()
        .mockImplementation(({ children, columns, ...props }) => (
          <tr {...props}>
            {columns?.map((col: { id: string }) => children(col))}
          </tr>
        )),
      Cell: jest
        .fn()
        .mockImplementation(({ children, ...props }) => (
          <td {...props}>{children}</td>
        )),
    }
  ),
  TableCard: {
    Root: jest
      .fn()
      .mockImplementation(({ children, ...props }) => (
        <div {...props}>{children}</div>
      )),
  },
}));

jest.mock('@openmetadata/ui-core-components/icons', () => ({
  Edit01: jest.fn(() => <span>edit-icon</span>),
  Trash01: jest.fn(() => <span>delete-icon</span>),
}));

jest.mock('../../../../../../rest/alertsAPI', () => ({
  getAllAlerts: jest.fn().mockResolvedValue({
    data: [
      {
        id: 'alert-1',
        name: 'user-alert',
        fullyQualifiedName: 'user-alert',
        provider: 'user',
        filteringRules: { resources: ['table'] },
        description: 'A user alert',
      },
    ],
    paging: { total: 1 },
  }),
  getAlertsFromName: jest.fn().mockResolvedValue({
    id: 'system-alert-id',
    name: 'ActivityFeedAlert',
    fullyQualifiedName: 'ActivityFeedAlert',
    provider: 'system',
    filteringRules: { resources: ['all'] },
    description: 'System alert',
  }),
}));

jest.mock(
  '../../../../../../context/PermissionProvider/PermissionProvider',
  () => ({
    usePermissionProvider: jest.fn().mockReturnValue({
      getEntityPermissionByFqn: jest.fn().mockResolvedValue({
        Delete: true,
        EditAll: true,
        ViewAll: true,
      }),
    }),
  })
);

jest.mock('../../../../../../utils/PermissionDerivation', () => ({
  getDerivedPermissionFlags: jest.fn().mockReturnValue({
    canEditAll: true,
    canDelete: true,
  }),
}));

jest.mock('../../../../../../rest/miscAPI', () => ({
  deleteEntity: jest.fn().mockResolvedValue({ status: 200, data: {} }),
}));

jest.mock('../../../../../Auth/AuthProviders/AuthProvider', () => ({
  useAuthProvider: () => ({ onLogoutHandler: jest.fn() }),
}));

jest.mock('../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../../../../../utils/EntityNameUtils', () => ({
  getEntityName: (entity: { name?: string; displayName?: string }) =>
    entity?.displayName ?? entity?.name ?? '',
}));

jest.mock('../../../../../../hooks/useSettingsHash', () => ({
  useHashPagingParams: () => ({
    page: 1,
    pageSize: 10,
    resolvedPageSize: 15,
    savePageSize: jest.fn(),
    cursorType: undefined,
    cursor: undefined,
    setPage: jest.fn(),
  }),
}));

jest.mock(
  '../../../../../common/RichTextEditor/RichTextEditorPreviewerV1',
  () => jest.fn(({ markdown }) => <span>{markdown}</span>)
);

jest.mock('../../../../../../constants/constants', () => ({
  ...jest.requireActual('../../../../../../constants/constants'),
  PAGE_SIZE_BASE: 10,
  PAGE_SIZE_MEDIUM: 25,
  PAGE_SIZE_LARGE: 50,
}));

describe('NotificationAlertsPanel', () => {
  const mockOnNavigate = jest.fn();

  afterEach(() => {
    jest.clearAllTimers();
  });

  it('should render alerts table after loading', async () => {
    await act(async () => {
      render(<NotificationAlertsPanel onNavigate={mockOnNavigate} />);
    });

    await waitFor(() => {
      expect(screen.getByTestId('alerts-list-table')).toBeInTheDocument();
    });
  });

  it('should show alert names in the table', async () => {
    await act(async () => {
      render(<NotificationAlertsPanel onNavigate={mockOnNavigate} />);
    });

    await waitFor(() => {
      expect(screen.getAllByTestId('alert-name').length).toBeGreaterThanOrEqual(
        1
      );
    });
  });

  it('shows a Disabled status for an alert that is switched off', async () => {
    const defaultResponse = (getAllAlerts as jest.Mock).getMockImplementation();
    (getAllAlerts as jest.Mock).mockResolvedValue({
      data: [
        {
          id: 'alert-2',
          name: 'disabled-alert',
          fullyQualifiedName: 'disabled-alert',
          provider: 'user',
          enabled: false,
          filteringRules: { resources: ['table'] },
        },
      ],
      paging: { total: 1 },
    });

    try {
      await act(async () => {
        render(<NotificationAlertsPanel onNavigate={mockOnNavigate} />);
      });

      const badges = await screen.findAllByTestId('alert-status-badge');

      expect(
        badges.filter((badge) => badge.textContent === 'label.disabled')
      ).toHaveLength(1);
    } finally {
      (getAllAlerts as jest.Mock).mockImplementation(defaultResponse);
    }
  });

  it('should show edit and delete buttons for user alerts', async () => {
    render(<NotificationAlertsPanel onNavigate={mockOnNavigate} />);

    expect(
      await screen.findByTestId('alert-edit-user-alert')
    ).toBeInTheDocument();
    expect(screen.getByTestId('alert-delete-user-alert')).toBeInTheDocument();
  });

  it('should show placeholder for system alert actions', async () => {
    render(<NotificationAlertsPanel onNavigate={mockOnNavigate} />);

    await screen.findByTestId('alert-edit-user-alert', undefined, {
      timeout: 5000,
    });
    const dashes = screen.getAllByText('--');

    expect(dashes.length).toBeGreaterThanOrEqual(1);
  });

  it('deletes the alert once the delete popover is confirmed', async () => {
    (deleteEntity as jest.Mock).mockClear();
    render(<NotificationAlertsPanel onNavigate={mockOnNavigate} />);

    fireEvent.click(await screen.findByTestId('alert-delete-user-alert'));

    expect(
      await screen.findByTestId('delete-alert-popover-title')
    ).toHaveTextContent('label.delete-entity');

    fireEvent.click(screen.getByTestId('delete-alert-popover-confirm'));

    await waitFor(() =>
      expect(deleteEntity).toHaveBeenCalledWith(
        'events/subscriptions',
        'alert-1',
        false,
        true
      )
    );
    await waitFor(() =>
      expect(
        screen.queryByTestId('delete-alert-popover')
      ).not.toBeInTheDocument()
    );
  });

  it('does not delete the alert when the popover is cancelled', async () => {
    (deleteEntity as jest.Mock).mockClear();
    render(<NotificationAlertsPanel onNavigate={mockOnNavigate} />);

    fireEvent.click(await screen.findByTestId('alert-delete-user-alert'));
    fireEvent.click(await screen.findByTestId('delete-alert-popover-cancel'));

    await waitFor(() =>
      expect(
        screen.queryByTestId('delete-alert-popover')
      ).not.toBeInTheDocument()
    );

    expect(deleteEntity).not.toHaveBeenCalled();
  });

  it('keeps the current page actions when a superseded permission fetch resolves late', async () => {
    const page1Alert = {
      id: 'alert-1',
      name: 'user-alert',
      fullyQualifiedName: 'user-alert',
      provider: 'user',
    };
    const page2Alert = {
      id: 'alert-2',
      name: 'page2-alert',
      fullyQualifiedName: 'page2-alert',
      provider: 'user',
    };
    const { getEntityPermissionByFqn } = (usePermissionProvider as jest.Mock)();
    const defaultAlerts = (getAllAlerts as jest.Mock).getMockImplementation();
    const defaultPermission = (
      getEntityPermissionByFqn as jest.Mock
    ).getMockImplementation();
    let resolvePage1Permission: (value: unknown) => void = jest.fn();

    (getAllAlerts as jest.Mock).mockImplementation(({ after }) =>
      Promise.resolve(
        after === 'page-2-cursor'
          ? { data: [page2Alert], paging: { total: 2 } }
          : { data: [page1Alert], paging: { after: 'page-2-cursor', total: 2 } }
      )
    );
    (getEntityPermissionByFqn as jest.Mock).mockImplementation(
      (_resource: string, fqn: string) =>
        fqn === page1Alert.fullyQualifiedName
          ? new Promise((resolve) => {
              resolvePage1Permission = resolve;
            })
          : Promise.resolve({})
    );
    (PaginationCardWithControls as jest.Mock).mockImplementation(
      ({ onPageChange }) => (
        <button
          aria-label="go to page 2"
          data-testid="go-to-page-2"
          onClick={() => onPageChange(2)}
        />
      )
    );

    try {
      render(<NotificationAlertsPanel onNavigate={mockOnNavigate} />);

      fireEvent.click(await screen.findByTestId('go-to-page-2'));

      expect(
        await screen.findByTestId('alert-edit-page2-alert')
      ).toBeInTheDocument();

      await act(async () => {
        resolvePage1Permission({});
      });

      expect(screen.getByTestId('alert-edit-page2-alert')).toBeInTheDocument();
    } finally {
      (getAllAlerts as jest.Mock).mockImplementation(defaultAlerts);
      (getEntityPermissionByFqn as jest.Mock).mockImplementation(
        defaultPermission
      );
      (PaginationCardWithControls as jest.Mock).mockImplementation(() => null);
    }
  });

  it('keeps the current page actions when a superseded permission fetch fails late', async () => {
    const page2Alert = {
      id: 'alert-2',
      name: 'page2-alert',
      fullyQualifiedName: 'page2-alert',
      provider: 'user',
    };
    const { getEntityPermissionByFqn } = (usePermissionProvider as jest.Mock)();
    const defaultAlerts = (getAllAlerts as jest.Mock).getMockImplementation();
    const defaultPermission = (
      getEntityPermissionByFqn as jest.Mock
    ).getMockImplementation();
    let rejectFirstPage2Permission: (reason: unknown) => void = jest.fn();
    let page2PermissionCalls = 0;

    (getAllAlerts as jest.Mock).mockImplementation(({ after }) =>
      Promise.resolve(
        after === 'page-2-cursor'
          ? { data: [page2Alert], paging: { total: 2 } }
          : {
              data: [{ ...page2Alert, id: 'alert-1', name: 'user-alert' }],
              paging: { after: 'page-2-cursor', total: 2 },
            }
      )
    );
    (getEntityPermissionByFqn as jest.Mock).mockImplementation(
      (_resource: string, fqn: string) => {
        if (fqn !== page2Alert.fullyQualifiedName) {
          return Promise.resolve({});
        }
        page2PermissionCalls += 1;

        return page2PermissionCalls === 1
          ? new Promise((_resolve, reject) => {
              rejectFirstPage2Permission = reject;
            })
          : Promise.resolve({});
      }
    );
    (PaginationCardWithControls as jest.Mock).mockImplementation(
      ({ onPageChange }) => (
        <button
          aria-label="go to page 2"
          data-testid="go-to-page-2"
          onClick={() => onPageChange(2)}
        />
      )
    );

    try {
      render(<NotificationAlertsPanel onNavigate={mockOnNavigate} />);

      fireEvent.click(await screen.findByTestId('go-to-page-2'));
      fireEvent.click(await screen.findByTestId('go-to-page-2'));

      expect(
        await screen.findByTestId('alert-edit-page2-alert')
      ).toBeInTheDocument();

      await act(async () => {
        rejectFirstPage2Permission(new Error('permission lookup failed'));
      });

      expect(screen.getByTestId('alert-edit-page2-alert')).toBeInTheDocument();
    } finally {
      (getAllAlerts as jest.Mock).mockImplementation(defaultAlerts);
      (getEntityPermissionByFqn as jest.Mock).mockImplementation(
        defaultPermission
      );
      (PaginationCardWithControls as jest.Mock).mockImplementation(() => null);
    }
  });

  it('shows the actions of a page reached by walking the cursors page by page', async () => {
    const defaultAlerts = (getAllAlerts as jest.Mock).getMockImplementation();
    const alertOnPage = (page: number) => ({
      id: `alert-page-${page}`,
      name: `page${page}-alert`,
      fullyQualifiedName: `page${page}-alert`,
      provider: 'user',
    });

    (getAllAlerts as jest.Mock).mockImplementation(({ after }) => {
      const page = after ? Number(after.replace('cursor-', '')) : 1;

      return Promise.resolve({
        data: [alertOnPage(page)],
        paging: { after: `cursor-${page + 1}`, total: 3 },
      });
    });
    (PaginationCardWithControls as jest.Mock).mockImplementation(
      ({ onPageChange }) => (
        <button
          aria-label="go to page 3"
          data-testid="go-to-page-3"
          onClick={() => onPageChange(3)}
        />
      )
    );

    try {
      render(<NotificationAlertsPanel onNavigate={mockOnNavigate} />);

      fireEvent.click(await screen.findByTestId('go-to-page-3'));

      expect(
        await screen.findByTestId('alert-edit-page3-alert')
      ).toBeInTheDocument();
      expect(getAllAlerts).toHaveBeenCalledWith(
        expect.objectContaining({ after: 'cursor-2' })
      );
      expect(getAllAlerts).toHaveBeenCalledWith(
        expect.objectContaining({ after: 'cursor-3' })
      );
    } finally {
      (getAllAlerts as jest.Mock).mockImplementation(defaultAlerts);
      (PaginationCardWithControls as jest.Mock).mockImplementation(() => null);
    }
  });
});
