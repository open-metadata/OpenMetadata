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
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { AxiosError } from 'axios';
import { AlertRecentEventFilters } from '../../../../../../enums/Alerts.enum';
import {
  Status,
  TypedEvent,
} from '../../../../../../generated/events/api/typedEvent';
import { EventSubscription } from '../../../../../../generated/events/eventSubscription';
import NotificationRecentEvents from './NotificationRecentEvents';

jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  Accordion: jest
    .fn()
    .mockImplementation(({ children }) => (
      <div data-testid="accordion">{children}</div>
    )),
  AccordionHeader: jest
    .fn()
    .mockImplementation(({ children }) => <div>{children}</div>),
  AccordionItem: jest
    .fn()
    .mockImplementation(({ children }) => <div>{children}</div>),
  AccordionPanel: jest
    .fn()
    .mockImplementation(({ children }) => <div>{children}</div>),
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
  Dropdown: {
    Root: jest.fn().mockImplementation(({ children }) => <div>{children}</div>),
    Popover: jest
      .fn()
      .mockImplementation(({ children }) => <div>{children}</div>),
    Menu: jest.fn().mockImplementation(({ children, onAction }) => (
      <div data-testid="filter-menu">
        {(
          children as Array<{
            props: { id: string; children: React.ReactNode };
          }>
        ).map(({ props }) => (
          <button
            data-testid={`filter-option-${props.id}`}
            key={props.id}
            onClick={() => onAction(props.id)}>
            {props.children}
          </button>
        ))}
      </div>
    )),
    Item: jest.fn().mockImplementation(({ children }) => <div>{children}</div>),
  },
  EmptyPlaceholder: jest.fn(() => <div data-testid="empty-placeholder" />),
  PaginationCardWithControls: jest
    .fn()
    .mockImplementation(({ onPageChange }) => (
      <button data-testid="goto-page-3" onClick={() => onPageChange(3)}>
        Page 3
      </button>
    )),
  Skeleton: jest.fn(() => <div data-testid="skeleton" />),
  Tooltip: jest
    .fn()
    .mockImplementation(({ children }) => <div>{children}</div>),
  Typography: jest
    .fn()
    .mockImplementation(({ children, ...props }) => (
      <span {...props}>{children}</span>
    )),
}));

jest.mock('@openmetadata/ui-core-components/icons', () => ({
  Bell01: jest.fn(() => <span>bell-icon</span>),
  FilterLines: jest.fn(() => <span>filter-icon</span>),
}));

jest.mock('../../../../../../rest/alertsAPI', () => ({
  getAlertEventsFromId: jest
    .fn()
    .mockResolvedValue({ data: [], paging: { total: 0 } }),
}));

jest.mock('../../../../../../hooks/useSettingsHash', () => ({
  useHashPagingParams: () => ({
    page: 1,
    pageSize: undefined,
    resolvedPageSize: 15,
    savePageSize: jest.fn(),
    cursor: undefined,
    cursorType: undefined,
    setPage: jest.fn(),
  }),
  useSettingsHash: () => ({
    state: { params: {} },
    updateParams: jest.fn(),
  }),
}));

jest.mock('../../../../../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn((entity) => entity.name ?? ''),
}));

jest.mock('../../../../../../utils/Alerts/AlertsUtil', () => ({
  getAlertStatusIcon: jest.fn(() => <span>status-icon</span>),
}));

jest.mock('../../../../../../utils/Alerts/AlertsUtilPure', () => ({
  getAlertEventsFilterLabels: jest.fn((key: string) => key),
  getChangeEventDataFromTypedEvent: jest.fn(() => ({
    changeEventData: {
      id: 'event-1',
      timestamp: 1234567890,
      entityType: 'table',
    },
    changeEventDataToDisplay: {},
  })),
  getLabelsForEventDetails: jest.fn((key: string) => key),
}));

jest.mock('../../../../../../utils/date-time/DateTimeUtils', () => ({
  formatDateTime: jest.fn(() => 'mock-date'),
}));

jest.mock('../../../../../../utils/SearchClassBase', () => ({
  __esModule: true,
  default: {
    getEntityIcon: jest.fn(() => <span>entity-icon</span>),
  },
}));

jest.mock('../../../../../AppRouter/withSuspenseFallback', () => ({
  withSuspenseFallback: (component: unknown) => component,
}));

jest.mock('../../../../../Database/SchemaEditor/SchemaEditor', () =>
  jest.fn(() => <div data-testid="schema-editor" />)
);

jest.mock('../../../../../../constants/constants', () => ({
  ...jest.requireActual('../../../../../../constants/constants'),
  PAGE_SIZE_BASE: 10,
  PAGE_SIZE_MEDIUM: 25,
  PAGE_SIZE_LARGE: 50,
}));

const mockAlert = {
  id: 'alert-1',
  name: 'test-alert',
} as unknown as EventSubscription;

describe('NotificationRecentEvents', () => {
  it('should show empty placeholder when no events', async () => {
    await act(async () => {
      render(<NotificationRecentEvents alertDetails={mockAlert} />);
    });

    await waitFor(() => {
      expect(screen.getByTestId('empty-placeholder')).toBeInTheDocument();
    });
  });

  it('should render filter button', async () => {
    await act(async () => {
      render(<NotificationRecentEvents alertDetails={mockAlert} />);
    });

    expect(screen.getByTestId('filter-button')).toBeInTheDocument();
  });

  it('should show skeletons while loading', async () => {
    const { getAlertEventsFromId } = jest.requireMock(
      '../../../../../../rest/alertsAPI'
    );

    getAlertEventsFromId.mockReturnValue(new Promise(() => {}));

    await act(async () => {
      render(<NotificationRecentEvents alertDetails={mockAlert} />);
    });

    expect(screen.getAllByTestId('skeleton').length).toBeGreaterThan(0);

    getAlertEventsFromId.mockResolvedValue({
      data: [],
      paging: { total: 0 },
    });
  });

  it('renders an unreadable (empty-data) row through the real getChangeEventDataFromTypedEvent without crashing', async () => {
    // Swap the module mock for the real pure function so this test exercises
    // the actual fix end-to-end through the component's render-phase .map.
    const realAlertsUtilPure = jest.requireActual(
      '../../../../../../utils/Alerts/AlertsUtilPure'
    );
    const alertsUtilPureMock = jest.requireMock(
      '../../../../../../utils/Alerts/AlertsUtilPure'
    );
    alertsUtilPureMock.getChangeEventDataFromTypedEvent.mockImplementation(
      realAlertsUtilPure.getChangeEventDataFromTypedEvent
    );

    const { getAlertEventsFromId } = jest.requireMock(
      '../../../../../../rest/alertsAPI'
    );
    getAlertEventsFromId.mockResolvedValue({
      data: [
        {
          status: Status.Failed,
          data: [],
          timestamp: 1700000000001,
        },
      ],
      paging: { total: 1 },
    });

    await act(async () => {
      render(<NotificationRecentEvents alertDetails={mockAlert} />);
    });

    // The unreadable row degrades gracefully into a header carrying the
    // fallback id `unreadable-<status>-<timestamp>`.
    expect(
      await screen.findByTestId(
        'event-collapse-unreadable-failed-1700000000001'
      )
    ).toBeInTheDocument();

    // The header shows a translated label, not the synthetic fallback id.
    expect(screen.getByText('label.unreadable-event')).toBeInTheDocument();
    expect(
      screen.queryByText('unreadable-failed-1700000000001')
    ).not.toBeInTheDocument();

    // No global 500 fallback is rendered.
    expect(screen.queryByText('500')).not.toBeInTheDocument();

    // Restore the default mock implementation for subsequent tests.
    alertsUtilPureMock.getChangeEventDataFromTypedEvent.mockReturnValue({
      changeEventData: {
        id: 'event-1',
        timestamp: 1234567890,
        entityType: 'table',
      },
      changeEventDataToDisplay: {},
    });
    getAlertEventsFromId.mockResolvedValue({ data: [], paging: { total: 0 } });
  });

  describe('out-of-order responses (#41038)', () => {
    type EventsResponse = { data: TypedEvent[]; paging: { total: number } };
    type Deferred = {
      resolve: (value: EventsResponse) => void;
      reject: (error: unknown) => void;
    };

    const mkResponse = (id: string, status: Status): EventsResponse => ({
      data: [
        { status, timestamp: 1, data: [{ id, timestamp: 1 }] },
      ] as unknown as TypedEvent[],
      paging: { total: 45 },
    });

    const { getAlertEventsFromId } = jest.requireMock(
      '../../../../../../rest/alertsAPI'
    );
    const alertsUtilPureMock = jest.requireMock(
      '../../../../../../utils/Alerts/AlertsUtilPure'
    );
    const { showErrorToast } = jest.requireMock(
      '../../../../../../utils/ToastUtils'
    );
    let pending: Deferred[];

    const settle = async (settleFn: () => void) => {
      await act(async () => settleFn());
    };

    const click = async (testId: string) => {
      await act(async () => fireEvent.click(screen.getByTestId(testId)));
    };

    beforeEach(async () => {
      pending = [];
      getAlertEventsFromId.mockImplementation(
        () =>
          new Promise((resolve, reject) => pending.push({ resolve, reject }))
      );
      // The real helper derives each row's test id from the event's data id.
      const { getChangeEventDataFromTypedEvent } = jest.requireActual(
        '../../../../../../utils/Alerts/AlertsUtilPure'
      );
      alertsUtilPureMock.getChangeEventDataFromTypedEvent.mockImplementation(
        getChangeEventDataFromTypedEvent
      );

      await act(async () => {
        render(<NotificationRecentEvents alertDetails={mockAlert} />);
      });
      await settle(() =>
        pending[0].resolve(mkResponse('all-p1', Status.Successful))
      );
    });

    afterEach(() => {
      pending.forEach(({ resolve }) =>
        resolve({ data: [], paging: { total: 0 } })
      );
      getAlertEventsFromId.mockResolvedValue({
        data: [],
        paging: { total: 0 },
      });
      alertsUtilPureMock.getChangeEventDataFromTypedEvent.mockReturnValue({
        changeEventData: {
          id: 'event-1',
          timestamp: 1234567890,
          entityType: 'table',
        },
        changeEventDataToDisplay: {},
      });
    });

    const expectFailedFilterRows = () => {
      expect(screen.getByTestId('applied-filter-text')).toHaveTextContent(
        AlertRecentEventFilters.FAILED
      );
      expect(
        screen.getByTestId('event-collapse-failed-p1')
      ).toBeInTheDocument();
    };

    it('ignores a page response that resolves after a later filter change', async () => {
      await click('goto-page-3');
      await click(`filter-option-${AlertRecentEventFilters.FAILED}`);

      await settle(() =>
        pending[2].resolve(mkResponse('failed-p1', Status.Failed))
      );
      await settle(() =>
        pending[1].resolve(mkResponse('all-p3', Status.Successful))
      );

      expectFailedFilterRows();

      expect(
        screen.queryByTestId('event-collapse-all-p3')
      ).not.toBeInTheDocument();
    });

    it('ignores a filter response that resolves after a newer filter change', async () => {
      await click(`filter-option-${AlertRecentEventFilters.SUCCESSFUL}`);
      await click(`filter-option-${AlertRecentEventFilters.FAILED}`);

      await settle(() =>
        pending[2].resolve(mkResponse('failed-p1', Status.Failed))
      );
      await settle(() =>
        pending[1].resolve(mkResponse('successful-p1', Status.Successful))
      );

      expectFailedFilterRows();

      expect(
        screen.queryByTestId('event-collapse-successful-p1')
      ).not.toBeInTheDocument();
    });

    it('neither toasts nor ends loading when a superseded request fails', async () => {
      await click('goto-page-3');
      await click(`filter-option-${AlertRecentEventFilters.FAILED}`);

      await settle(() => pending[1].reject(new AxiosError('stale failure')));

      expect(showErrorToast).not.toHaveBeenCalled();
      expect(screen.getAllByTestId('skeleton').length).toBeGreaterThan(0);

      await settle(() =>
        pending[2].resolve(mkResponse('failed-p1', Status.Failed))
      );

      expectFailedFilterRows();

      expect(screen.queryAllByTestId('skeleton')).toHaveLength(0);
    });
  });
});
