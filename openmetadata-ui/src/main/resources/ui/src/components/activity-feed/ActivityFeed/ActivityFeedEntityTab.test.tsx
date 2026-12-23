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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import ActivityFeedEntityTab from './ActivityFeedEntityTab';

const TABLE_LINK = '<#E::table::svc.db.schema.customers>';
let mockSubTab: string | undefined;
const mockNavigate = jest.fn();
let mockLinkedTaskId: string | undefined;
let mockSearch = '?taskStatus=closed';
const mockGetTaskById = jest.fn();

const mockSetTaskStatus = jest.fn();

jest.mock('react-router-dom', () => ({
  useParams: () => ({ subTab: mockSubTab }),
  useNavigate: () => mockNavigate,
  useLocation: () => ({ search: mockSearch }),
}));

jest.mock('../../discovery/personal-space/InboxPage/useLinkedTaskId', () => ({
  useLinkedTaskId: () => mockLinkedTaskId,
}));

jest.mock('../../../rest/tasksAPI', () => ({
  getTaskById: (...args: unknown[]) => mockGetTaskById(...args),
}));

jest.mock('../../common/Loader/Loader', () => ({
  __esModule: true,
  default: () => <div data-testid="loader" />,
}));

jest.mock('./useTaskStatusParam', () => ({
  useTaskStatusParam: () => ['closed', mockSetTaskStatus],
}));

const mockSetDatePreset = jest.fn();
const SEVEN_DAYS = { startTs: 7, endTs: 8, key: 'last7days' };

jest.mock('./useActivityDatePresetParam', () => ({
  useActivityDatePresetParam: () => [SEVEN_DAYS, mockSetDatePreset],
}));

jest.mock('../../../utils/EntityUtilClassBase', () => ({
  __esModule: true,
  default: {
    getEntityLink: (type: string, fqn: string, tab: string, subTab: string) =>
      `/${type}/${fqn}/${tab}/${subTab}`,
  },
}));

jest.mock('./ActivityFeed', () => ({
  __esModule: true,
  default: ({
    entityLink,
    view,
    taskStatus,
    dateRange,
    onDatePresetChange,
    onTaskChange,
    onTaskStatusChange,
    onViewChange,
  }: {
    entityLink: string;
    view: string;
    taskStatus: string;
    dateRange: { key: string };
    onDatePresetChange: (preset: string) => void;
    onTaskChange: () => void;
    onTaskStatusChange: (status: string) => void;
    onViewChange: (view: string) => void;
  }) => (
    <div
      data-date={dateRange.key}
      data-link={entityLink}
      data-task-status={taskStatus}
      data-testid="activity-feed"
      data-view={view}>
      <button onClick={onTaskChange}>task-changed</button>
      <button onClick={() => onViewChange('tasks')}>to-tasks</button>
      <button onClick={() => onTaskStatusChange('all')}>to-all</button>
      <button onClick={() => onDatePresetChange('yesterday')}>
        to-yesterday
      </button>
    </div>
  ),
}));

const renderTab = () => {
  const props = {
    entityLink: TABLE_LINK,
    onFeedUpdate: jest.fn(),
    onUpdateEntityDetails: jest.fn(),
  };
  render(<ActivityFeedEntityTab {...props} />);

  return props;
};

describe('ActivityFeedEntityTab', () => {
  beforeEach(() => {
    mockSubTab = undefined;
    mockLinkedTaskId = undefined;
    mockSearch = '?taskStatus=closed';
    mockNavigate.mockClear();
    mockGetTaskById.mockReset();
  });

  // A registry review links to `…/activity_feed/tasks?taskId=<id>`.
  describe('linked task', () => {
    beforeEach(() => {
      mockSubTab = 'tasks';
      mockLinkedTaskId = 't1';
      mockSearch = '?taskStatus=closed&taskId=t1';
    });

    it('opens the task queue on a task about this entity', async () => {
      mockGetTaskById.mockResolvedValue({
        data: {
          id: 't1',
          about: {
            type: 'table',
            fullyQualifiedName: 'svc.db.schema.customers',
          },
        },
      });
      renderTab();

      expect(screen.getByTestId('loader')).toBeInTheDocument();
      expect(await screen.findByTestId('activity-feed')).toHaveAttribute(
        'data-view',
        'tasks'
      );
      expect(mockGetTaskById).toHaveBeenCalledWith('t1', { fields: 'about' });
      expect(mockNavigate).not.toHaveBeenCalled();
    });

    it("drops a link to another asset's task before the queue can show it", async () => {
      mockGetTaskById.mockResolvedValue({
        data: {
          id: 't1',
          about: { type: 'table', fullyQualifiedName: 'svc.db.schema.orders' },
        },
      });
      renderTab();

      await waitFor(() =>
        expect(mockNavigate).toHaveBeenCalledWith(
          { search: 'taskStatus=closed' },
          { replace: true }
        )
      );

      expect(screen.queryByTestId('activity-feed')).not.toBeInTheDocument();
    });

    it('drops a link whose task cannot be read', async () => {
      mockGetTaskById.mockRejectedValue(new Error('404'));
      renderTab();

      await waitFor(() =>
        expect(mockNavigate).toHaveBeenCalledWith(
          { search: 'taskStatus=closed' },
          { replace: true }
        )
      );
    });

    it('ignores a verification that lands after the link changed', async () => {
      let resolveFirst: ((value: unknown) => void) | undefined;
      mockGetTaskById.mockReturnValueOnce(
        new Promise((resolve) => {
          resolveFirst = resolve;
        })
      );
      mockGetTaskById.mockReturnValueOnce(new Promise(() => undefined));
      const props = {
        entityLink: TABLE_LINK,
        onFeedUpdate: jest.fn(),
        onUpdateEntityDetails: jest.fn(),
      };
      const { rerender } = render(<ActivityFeedEntityTab {...props} />);

      mockLinkedTaskId = 't2';
      mockSearch = '?taskStatus=closed&taskId=t2';
      rerender(<ActivityFeedEntityTab {...props} />);
      resolveFirst?.({
        data: {
          id: 't1',
          about: { type: 'table', fullyQualifiedName: 'svc.db.schema.orders' },
        },
      });

      await waitFor(() =>
        expect(mockGetTaskById).toHaveBeenCalledWith('t2', { fields: 'about' })
      );

      expect(mockNavigate).not.toHaveBeenCalled();
    });

    it("checks the same task id again on another asset's page", async () => {
      mockGetTaskById.mockResolvedValueOnce({
        data: {
          id: 't1',
          about: {
            type: 'table',
            fullyQualifiedName: 'svc.db.schema.customers',
          },
        },
      });
      mockGetTaskById.mockReturnValueOnce(new Promise(() => undefined));
      const props = {
        entityLink: TABLE_LINK,
        onFeedUpdate: jest.fn(),
        onUpdateEntityDetails: jest.fn(),
      };
      const { rerender } = render(<ActivityFeedEntityTab {...props} />);
      await screen.findByTestId('activity-feed');

      rerender(
        <ActivityFeedEntityTab
          {...props}
          entityLink="<#E::table::svc.db.schema.orders>"
        />
      );

      expect(screen.getByTestId('loader')).toBeInTheDocument();
      expect(screen.queryByTestId('activity-feed')).not.toBeInTheDocument();

      await waitFor(() => expect(mockGetTaskById).toHaveBeenCalledTimes(2));
    });

    it('lets the Activity view through without a lookup', () => {
      mockSubTab = undefined;
      renderTab();

      expect(screen.getByTestId('activity-feed')).toBeInTheDocument();
      expect(mockGetTaskById).not.toHaveBeenCalled();
    });
  });

  it("shows the Inbox's feed for the entity", () => {
    renderTab();

    expect(screen.getByTestId('activity-feed')).toHaveAttribute(
      'data-link',
      TABLE_LINK
    );
  });

  it('opens on Tasks from the tasks route', () => {
    mockSubTab = 'tasks';
    renderTab();

    expect(screen.getByTestId('activity-feed')).toHaveAttribute(
      'data-view',
      'tasks'
    );
  });

  // A resolved task can change the entity and the tab's count.
  it('refreshes the page after a task changes', () => {
    const { onFeedUpdate, onUpdateEntityDetails } = renderTab();

    fireEvent.click(screen.getByText('task-changed'));

    expect(onUpdateEntityDetails).toHaveBeenCalled();
    expect(onFeedUpdate).toHaveBeenCalled();
  });

  // The route names the view, so a switch is a link others can open.
  it('puts the chosen view in the route', () => {
    renderTab();

    expect(screen.getByTestId('activity-feed')).toHaveAttribute(
      'data-view',
      'activity'
    );

    fireEvent.click(screen.getByText('to-tasks'));

    expect(mockNavigate).toHaveBeenCalledWith(
      {
        pathname: '/table/svc.db.schema.customers/activity_feed/tasks',
        search: '?taskStatus=closed',
      },
      { replace: true }
    );
  });

  // The page's tab label reads the same Status from the URL.
  it('keeps the Tasks Status in the URL', () => {
    renderTab();

    expect(screen.getByTestId('activity-feed')).toHaveAttribute(
      'data-task-status',
      'closed'
    );

    fireEvent.click(screen.getByText('to-all'));

    expect(mockSetTaskStatus).toHaveBeenCalledWith('all');
  });

  // In the URL, so the page's tab label counts the same window.
  it('keeps the Activity window in the URL', () => {
    renderTab();

    expect(screen.getByTestId('activity-feed')).toHaveAttribute(
      'data-date',
      'last7days'
    );

    fireEvent.click(screen.getByText('to-yesterday'));

    expect(mockSetDatePreset).toHaveBeenCalledWith('yesterday');
  });
});
