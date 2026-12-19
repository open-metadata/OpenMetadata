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

import { act, fireEvent, render, screen } from '@testing-library/react';
import { AxiosError } from 'axios';
import { AlertRecentEventFilters } from '../../../../../../enums/Alerts.enum';
import {
  Status,
  TypedEvent,
} from '../../../../../../generated/events/api/typedEvent';
import { EventSubscription } from '../../../../../../generated/events/eventSubscription';
import { getAlertEventsFromId } from '../../../../../../rest/alertsAPI';
import NotificationRecentEvents from './NotificationRecentEvents';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

// The core-components primitives are stubbed as pass-throughs, but
// `PaginationCardWithControls` and `Dropdown.Menu` surface real clickable
// controls that invoke the component's genuine `onPageChange` / `onAction`
// handlers, and `Typography` / `Box` preserve the `data-testid` attributes the
// assertions rely on.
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
    Menu: jest.fn().mockImplementation(({ children, onAction }) => {
      const items = (Array.isArray(children) ? children : [children]) as Array<{
        props: { id: string; children: React.ReactNode };
      }>;

      return (
        <div data-testid="filter-menu">
          {items.map((item) => {
            const id = item.props.id;

            return (
              <button
                data-testid={`filter-option-${id}`}
                key={id}
                onClick={() => onAction(id)}>
                {item.props.children}
              </button>
            );
          })}
        </div>
      );
    }),
    Item: jest.fn().mockImplementation(({ children }) => <div>{children}</div>),
  },
  PaginationCardWithControls: jest
    .fn()
    .mockImplementation(({ onPageChange }) => (
      <div data-testid="pagination-controls">
        <button data-testid="goto-page-2" onClick={() => onPageChange(2)}>
          Page 2
        </button>
        <button data-testid="goto-page-3" onClick={() => onPageChange(3)}>
          Page 3
        </button>
      </div>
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
  NoFilterFunnel: jest.fn(() => <span>no-filter-icon</span>),
}));

// Deferred per call: the test controls resolution order so an older in-flight
// response can be made to resolve *after* a newer one, reproducing the race.
jest.mock('../../../../../../rest/alertsAPI', () => ({
  getAlertEventsFromId: jest.fn(),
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
  getEntityName: jest.fn((entity: { name?: string }) => entity.name ?? ''),
}));

jest.mock('../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('../../../../../../utils/Alerts/AlertsUtil', () => ({
  getAlertStatusIcon: jest.fn(() => <span>status-icon</span>),
}));

// Use the REAL `getChangeEventDataFromTypedEvent` (it parses `data[0].id`)
// while overriding only the pure label helpers, so each mock event produces a
// distinct `event-collapse-<id>` row test id end-to-end through the render.
jest.mock('../../../../../../utils/Alerts/AlertsUtilPure', () => {
  const actual = jest.requireActual(
    '../../../../../../utils/Alerts/AlertsUtilPure'
  );

  return {
    ...actual,
    getAlertEventsFilterLabels: jest.fn((key: string) => key),
    getLabelsForEventDetails: jest.fn((key: string) => key),
  };
});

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

const mockAlert = {
  id: 'alert-1',
  name: 'test-alert',
} as unknown as EventSubscription;

const mkEvent = (id: string, status: Status, timestamp: number): TypedEvent =>
  ({
    status,
    timestamp,
    data: [{ id, timestamp, entityType: 'table' }],
  } as unknown as TypedEvent);

type EventsResponse = { data: TypedEvent[]; paging: { total: number } };

interface Deferred {
  promise: Promise<EventsResponse>;
  resolve: (value: EventsResponse) => void;
  reject: (error: unknown) => void;
}

const createDeferred = (): Deferred => {
  let resolve!: (value: EventsResponse) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<EventsResponse>((res, rej) => {
    resolve = res;
    reject = rej;
  });

  return { promise, resolve, reject };
};

const ALL_PAGE_1: EventsResponse = {
  data: [mkEvent('evt-all-p1', Status.Successful, 1001)],
  paging: { total: 45 },
};
const ALL_PAGE_2: EventsResponse = {
  data: [mkEvent('evt-all-p2', Status.Successful, 1002)],
  paging: { total: 45 },
};
const ALL_PAGE_3: EventsResponse = {
  data: [mkEvent('evt-all-p3', Status.Successful, 1003)],
  paging: { total: 45 },
};
const FAILED_PAGE_1: EventsResponse = {
  data: [mkEvent('evt-failed-p1', Status.Failed, 2001)],
  paging: { total: 5 },
};
const SUCCESSFUL_PAGE_1: EventsResponse = {
  data: [mkEvent('evt-successful-p1', Status.Successful, 3001)],
  paging: { total: 8 },
};

const mockGetAlertEventsFromId = getAlertEventsFromId as jest.Mock;

describe('NotificationRecentEvents staleness guard (out-of-order responses)', () => {
  let pending: Deferred[];

  beforeEach(() => {
    pending = [];
    mockGetAlertEventsFromId.mockImplementation(() => {
      const deferred = createDeferred();

      pending.push(deferred);

      return deferred.promise;
    });
  });

  afterEach(() => {
    // Settle any deferred that a test did not explicitly resolve/reject so
    // jest never reports dangling promises between tests.
    pending.forEach((deferred) =>
      deferred.resolve({ data: [], paging: { total: 0 } })
    );
  });

  const renderAndResolveMount = async (mountResponse: EventsResponse) => {
    await act(async () => {
      render(<NotificationRecentEvents alertDetails={mockAlert} />);
    });

    // Mount triggers a single fetch (filter ALL, offset 0): pending[0].
    expect(pending[0]).toBeDefined();

    await act(async () => {
      pending[0].resolve(mountResponse);
    });
  };

  const filterOptions = AlertRecentEventFilters;

  it('ignores a stale page-navigation response when a later filter change wins (the documented race)', async () => {
    await renderAndResolveMount(ALL_PAGE_1);

    // Page 1 (ALL) is on screen; navigate to page 2 and let it resolve.
    expect(screen.getByTestId('event-collapse-evt-all-p1')).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(screen.getByTestId('goto-page-2'));
    });
    await act(async () => {
      pending[1].resolve(ALL_PAGE_2);
    });

    expect(screen.getByTestId('event-collapse-evt-all-p2')).toBeInTheDocument();

    // Begin page-3 navigation (filter ALL) and keep it pending.
    await act(async () => {
      fireEvent.click(screen.getByTestId('goto-page-3'));
    });

    expect(pending[2]).toBeDefined();
    // While the page-3 fetch is in flight the list shows skeletons and the
    // pager is hidden, but the filter dropdown (outside the list) stays active.
    expect(screen.getAllByTestId('skeleton').length).toBeGreaterThan(0);

    // Switch the filter to "failed" mid-flight. This starts a fresh offset-0
    // filtered fetch (pending[3]) that supersedes the page-3 fetch.
    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`filter-option-${filterOptions.FAILED}`)
      );
    });

    expect(pending[3]).toBeDefined();
    expect(
      (mockGetAlertEventsFromId.mock.calls[3][0] as { params: unknown }).params
    ).toMatchObject({ status: Status.Failed, paginationOffset: 0 });

    // The newer filtered response resolves FIRST and must be applied.
    await act(async () => {
      pending[3].resolve(FAILED_PAGE_1);
    });

    expect(screen.getByTestId('applied-filter-text')).toHaveTextContent(
      'failed'
    );
    expect(
      screen.getByTestId('event-collapse-evt-failed-p1')
    ).toBeInTheDocument();

    // The stale page-3 (ALL) response resolves LAST -- it must NOT clobber.
    await act(async () => {
      pending[2].resolve(ALL_PAGE_3);
    });

    expect(screen.getByTestId('applied-filter-text')).toHaveTextContent(
      'failed'
    );
    expect(
      screen.getByTestId('event-collapse-evt-failed-p1')
    ).toBeInTheDocument();
    expect(
      screen.queryByTestId('event-collapse-evt-all-p3')
    ).not.toBeInTheDocument();
  });

  it('ignores a stale filter response when a newer filter change wins', async () => {
    await renderAndResolveMount(ALL_PAGE_1);

    // Switch filter to "successful" (pending[1]) and keep it pending.
    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`filter-option-${filterOptions.SUCCESSFUL}`)
      );
    });

    expect(pending[1]).toBeDefined();

    // Rapidly switch again to "failed" (pending[2]); this supersedes it.
    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`filter-option-${filterOptions.FAILED}`)
      );
    });

    expect(pending[2]).toBeDefined();

    // The newer "failed" response resolves first and wins.
    await act(async () => {
      pending[2].resolve(FAILED_PAGE_1);
    });

    expect(screen.getByTestId('applied-filter-text')).toHaveTextContent(
      'failed'
    );
    expect(
      screen.getByTestId('event-collapse-evt-failed-p1')
    ).toBeInTheDocument();

    // The stale "successful" response resolves last -- it must NOT clobber.
    await act(async () => {
      pending[1].resolve(SUCCESSFUL_PAGE_1);
    });

    expect(screen.getByTestId('applied-filter-text')).toHaveTextContent(
      'failed'
    );
    expect(
      screen.getByTestId('event-collapse-evt-failed-p1')
    ).toBeInTheDocument();
    expect(
      screen.queryByTestId('event-collapse-evt-successful-p1')
    ).not.toBeInTheDocument();
  });

  it('suppresses the error toast (and loading-clear) for a stale request that fails after a newer one wins', async () => {
    await renderAndResolveMount(ALL_PAGE_1);

    // Begin page-3 navigation (filter ALL) and keep it pending.
    await act(async () => {
      fireEvent.click(screen.getByTestId('goto-page-3'));
    });

    // While page-3 is in flight, switch to "failed" (pending[2]) which wins.
    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`filter-option-${filterOptions.FAILED}`)
      );
    });
    await act(async () => {
      pending[2].resolve(FAILED_PAGE_1);
    });

    expect(
      screen.getByTestId('event-collapse-evt-failed-p1')
    ).toBeInTheDocument();

    const { showErrorToast } = jest.requireMock(
      '../../../../../../utils/ToastUtils'
    );

    // The stale page-3 request now fails. It must NOT surface an error toast
    // and must NOT flip loading back, since a newer response already won.
    await act(async () => {
      pending[1].reject(new AxiosError('stale page-3 fetch failed'));
    });

    expect(showErrorToast).not.toHaveBeenCalled();
    expect(
      screen.getByTestId('event-collapse-evt-failed-p1')
    ).toBeInTheDocument();
  });

  it('keeps skeletons visible when a stale request fails while a newer request is still pending', async () => {
    await renderAndResolveMount(ALL_PAGE_1);

    // Begin page-3 navigation (filter ALL) and keep it pending (stale).
    await act(async () => {
      fireEvent.click(screen.getByTestId('goto-page-3'));
    });

    expect(pending[1]).toBeDefined();
    expect(screen.getAllByTestId('skeleton').length).toBeGreaterThan(0);

    // Switch filter to "failed" (pending[2]) which supersedes page-3, and keep
    // it pending so the newer request has NOT yet resolved or cleared loading.
    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`filter-option-${filterOptions.FAILED}`)
      );
    });

    expect(pending[2]).toBeDefined();

    const { showErrorToast } = jest.requireMock(
      '../../../../../../utils/ToastUtils'
    );

    // The stale page-3 request fails while the newer "failed" request is still
    // in flight. Its `finally` must NOT clear loading, or skeletons would
    // vanish before the newer response arrives. An unconditional
    // `setLoading(false)` here would make the next assertion fail.
    await act(async () => {
      pending[1].reject(new AxiosError('stale page-3 fetch failed'));
    });

    expect(showErrorToast).not.toHaveBeenCalled();
    expect(screen.getAllByTestId('skeleton').length).toBeGreaterThan(0);

    // Now the newer "failed" response resolves and its rows take over.
    await act(async () => {
      pending[2].resolve(FAILED_PAGE_1);
    });

    expect(screen.getByTestId('applied-filter-text')).toHaveTextContent(
      'failed'
    );
    expect(
      screen.getByTestId('event-collapse-evt-failed-p1')
    ).toBeInTheDocument();
    expect(screen.queryAllByTestId('skeleton')).toHaveLength(0);
  });
});
