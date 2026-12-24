/*
 *  Copyright 2023 Collate.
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
import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { MOCK_TASK_DATA } from '../../../../mocks/TestCase.mock';
import { getListTestCaseIncidentByStateId } from '../../../../rest/incidentManagerAPI';
import {
  getTaskCounts,
  listTasks,
  Task,
  TaskEntityStatus,
  TaskEntityType,
  TaskStatusGroup,
} from '../../../../rest/tasksAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { useActivityFeedProvider } from '../../../ActivityFeed/ActivityFeedProvider/ActivityFeedProvider';
import TestCaseIncidentTab from './TestCaseIncidentTab.component';

const mockUseActivityFeedProviderValue = {
  selectedTask: MOCK_TASK_DATA[0] as Task | undefined,
  setActiveTask: jest.fn(),
};
const mockTestCaseFqn =
  'sample_data.ecommerce_db.shopify.dim_address.table_column_count_between';
const mockGetTaskById = jest.fn();
const mockSearchParams = new URLSearchParams();

jest.mock('../../../../rest/tasksAPI', () => ({
  ...jest.requireActual('../../../../rest/tasksAPI'),
  getTaskById: (...args: unknown[]) => mockGetTaskById(...args),
  getTaskCounts: jest.fn().mockResolvedValue({}),
  listTasks: jest.fn(),
}));

jest.mock('../../../../rest/incidentManagerAPI', () => ({
  ...jest.requireActual('../../../../rest/incidentManagerAPI'),
  getListTestCaseIncidentByStateId: jest.fn().mockResolvedValue({ data: [] }),
}));

const expectTaskListRequest = (statusGroup: TaskStatusGroup) =>
  expect(listTasks).toHaveBeenLastCalledWith(
    expect.objectContaining({ aboutEntity: mockTestCaseFqn, statusGroup })
  );

// The panel loads the full task itself; its own suite covers what it shows.
jest.mock(
  '../../../discovery/personal-space/InboxPage/components/TaskDetailPanel',
  () =>
    jest
      .fn()
      .mockImplementation(
        ({
          taskId,
          fallbackTask,
          onResolved,
          onTaskUpdated,
          onCommentsChanged,
        }) => (
          <div>
            TaskDetailPanel
            <span data-testid="incident-detail-id">{taskId}</span>
            <button
              data-testid="resolve-btn"
              onClick={() =>
                onResolved({
                  ...fallbackTask,
                  status: TaskEntityStatus.Completed,
                })
              }>
              Resolve
            </button>
            <button
              data-testid="ack-btn"
              onClick={() =>
                onResolved({
                  ...fallbackTask,
                  status: TaskEntityStatus.InProgress,
                })
              }>
              Ack
            </button>
            <button
              data-testid="reassign-btn"
              onClick={() => onTaskUpdated(fallbackTask)}>
              Reassign
            </button>
            <button
              data-testid="comment-btn"
              onClick={() => onCommentsChanged(fallbackTask)}>
              Comment
            </button>
          </div>
        )
      )
);
jest.mock('../../../common/Loader/Loader', () => {
  return jest.fn().mockImplementation(() => <div>Loader</div>);
});
jest.mock(
  '../../../ActivityFeed/ActivityFeedProvider/ActivityFeedProvider',
  () => ({
    useActivityFeedProvider: jest
      .fn()
      .mockImplementation(() => mockUseActivityFeedProviderValue),
  })
);
jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useParams: () => ({
    fqn: mockTestCaseFqn,
  }),
  useSearchParams: () => [mockSearchParams],
}));

const row = (task: Task) => screen.findByTestId(`inbox-task-${task.id}`);

describe('TestCaseIssueTab', () => {
  beforeEach(() => {
    mockSearchParams.delete('taskId');
    mockUseActivityFeedProviderValue.selectedTask = MOCK_TASK_DATA[0];
    (listTasks as jest.Mock).mockResolvedValue({
      data: MOCK_TASK_DATA,
      paging: { total: 4 },
    });
  });

  it('opens the linked resolved incident in the closed view', async () => {
    const task = {
      ...MOCK_TASK_DATA[0],
      id: 'resolved-incident',
      type: TaskEntityType.TestCaseResolution,
      status: TaskEntityStatus.Completed,
      about: {
        id: 'test-case',
        type: 'testCase',
        fullyQualifiedName: mockTestCaseFqn,
      },
    };
    mockSearchParams.set('taskId', task.id);
    mockGetTaskById.mockResolvedValue({ data: task });

    renderWithQueryClient(<TestCaseIncidentTab />);

    await waitFor(() => {
      expect(
        mockUseActivityFeedProviderValue.setActiveTask
      ).toHaveBeenCalledWith(task);

      expectTaskListRequest(TaskStatusGroup.Closed);
    });
  });

  it('keeps a linked closed incident selected outside the loaded page', async () => {
    const incident = {
      ...MOCK_TASK_DATA[0],
      id: 'older-closed-incident',
      type: TaskEntityType.TestCaseResolution,
      status: TaskEntityStatus.Completed,
      about: {
        id: 'test-case',
        type: 'testCase',
        fullyQualifiedName: mockTestCaseFqn,
      },
    };
    mockSearchParams.set('taskId', incident.id);
    let finishLookup!: () => void;
    mockGetTaskById.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishLookup = () => resolve({ data: incident });
        })
    );

    (listTasks as jest.Mock).mockResolvedValue({
      data: [{ ...incident, id: 'first-closed-incident' }],
      paging: {},
    });
    const mockProvider = useActivityFeedProvider as jest.Mock;
    const previousProvider = mockProvider.getMockImplementation();
    mockProvider.mockImplementation(function useTestProvider() {
      const [selectedTask, setActiveTask] = useState<Task>();

      return { selectedTask, setActiveTask };
    });

    try {
      renderWithQueryClient(<TestCaseIncidentTab />);

      expect(
        screen.queryByTestId('incident-detail-id')
      ).not.toBeInTheDocument();

      await act(async () => finishLookup());
      await waitFor(() =>
        expect(screen.getByTestId('incident-detail-id')).toHaveTextContent(
          incident.id
        )
      );

      expect(await row(incident)).toBeInTheDocument();
    } finally {
      if (previousProvider) {
        mockProvider.mockImplementation(previousProvider);
      }
    }
  });

  it('lists the incidents with the inbox rows beside the task detail panel', async () => {
    renderWithQueryClient(<TestCaseIncidentTab />);

    expect(
      await screen.findByTestId('issue-tab-container')
    ).toBeInTheDocument();
    expect(screen.getByTestId('open-task')).toBeInTheDocument();
    expect(screen.getByTestId('closed-task')).toBeInTheDocument();
    expect(await row(MOCK_TASK_DATA[0])).toBeInTheDocument();
    expect(await row(MOCK_TASK_DATA[1])).toBeInTheDocument();
    expect(await screen.findByTestId('incident-detail-id')).toHaveTextContent(
      MOCK_TASK_DATA[0].id
    );

    expectTaskListRequest(TaskStatusGroup.Open);
  });

  it('shows the open and closed counts', async () => {
    (getTaskCounts as jest.Mock).mockResolvedValueOnce({
      open: 3,
      completed: 7,
    });
    renderWithQueryClient(<TestCaseIncidentTab />);

    expect(await screen.findByTestId('open-task')).toHaveTextContent(
      '3 label.open'
    );
    expect(screen.getByTestId('closed-task')).toHaveTextContent(
      '7 label.closed'
    );
  });

  it('shows the loader and no task while the list loads', async () => {
    (listTasks as jest.Mock).mockReturnValue(new Promise(() => undefined));
    renderWithQueryClient(<TestCaseIncidentTab />);

    expect(await screen.findAllByText('Loader')).not.toHaveLength(0);
    expect(screen.queryByText('TaskDetailPanel')).not.toBeInTheDocument();
  });

  it('shows the empty state when there are no incidents', async () => {
    mockUseActivityFeedProviderValue.selectedTask = undefined;
    (listTasks as jest.Mock).mockResolvedValue({ data: [], paging: {} });
    renderWithQueryClient(<TestCaseIncidentTab />);

    expect(await screen.findByTestId('no-tasks')).toBeInTheDocument();
    expect(screen.queryByText('TaskDetailPanel')).not.toBeInTheDocument();
  });

  it('opens the first incident when nothing listed is selected', async () => {
    mockUseActivityFeedProviderValue.selectedTask = undefined;
    renderWithQueryClient(<TestCaseIncidentTab />);

    const [firstRow] = await screen.findAllByTestId(/^inbox-task-/);

    await waitFor(() =>
      expect(
        mockUseActivityFeedProviderValue.setActiveTask
      ).toHaveBeenCalledWith(
        expect.objectContaining({
          id: firstRow.dataset.testid?.replace('inbox-task-', ''),
        })
      )
    );
  });

  it('selects the incident whose row is clicked', async () => {
    renderWithQueryClient(<TestCaseIncidentTab />);

    fireEvent.click(await row(MOCK_TASK_DATA[1]));

    expect(mockUseActivityFeedProviderValue.setActiveTask).toHaveBeenCalledWith(
      MOCK_TASK_DATA[1]
    );
  });

  it('moves to the closed list, keeping the incident, once it is resolved', async () => {
    renderWithQueryClient(<TestCaseIncidentTab />);

    fireEvent.click(await screen.findByTestId('resolve-btn'));

    await waitFor(() => expectTaskListRequest(TaskStatusGroup.Closed));

    expect(mockUseActivityFeedProviderValue.setActiveTask).toHaveBeenCalledWith(
      expect.objectContaining({
        id: MOCK_TASK_DATA[0].id,
        status: TaskEntityStatus.Completed,
      })
    );
  });

  it('stays on the open list when an action keeps the incident open', async () => {
    renderWithQueryClient(<TestCaseIncidentTab />);
    await screen.findByTestId('ack-btn');
    const requests = (listTasks as jest.Mock).mock.calls.length;

    fireEvent.click(screen.getByTestId('ack-btn'));

    await waitFor(() =>
      expect((listTasks as jest.Mock).mock.calls.length).toBeGreaterThan(
        requests
      )
    );
    expectTaskListRequest(TaskStatusGroup.Open);
  });

  it('reads the new status and the list again after a reassign', async () => {
    mockUseActivityFeedProviderValue.selectedTask = {
      ...MOCK_TASK_DATA[0],
      type: TaskEntityType.TestCaseResolution,
      payload: { testCaseResolutionStatusId: 'pre-upgrade-state' },
    } as unknown as Task;
    renderWithQueryClient(<TestCaseIncidentTab />);
    await screen.findByTestId('reassign-btn');
    (listTasks as jest.Mock).mockClear();

    fireEvent.click(screen.getByTestId('reassign-btn'));

    // New statuses are filed under the task id, never the payload's.
    await waitFor(() =>
      expect(getListTestCaseIncidentByStateId).toHaveBeenLastCalledWith(
        MOCK_TASK_DATA[0].id,
        { limit: 1 }
      )
    );
    await waitFor(() => expect(listTasks).toHaveBeenCalled());
  });

  it('reads the list again when a comment changes', async () => {
    renderWithQueryClient(<TestCaseIncidentTab />);
    await screen.findByTestId('comment-btn');
    (listTasks as jest.Mock).mockClear();

    fireEvent.click(screen.getByTestId('comment-btn'));

    await waitFor(() => expect(listTasks).toHaveBeenCalled());
  });

  it('says so when the new status cannot be read for the page header', async () => {
    const error = new Error('down');
    (getListTestCaseIncidentByStateId as jest.Mock).mockRejectedValueOnce(
      error
    );
    mockUseActivityFeedProviderValue.selectedTask = {
      ...MOCK_TASK_DATA[0],
      type: TaskEntityType.TestCaseResolution,
    };
    renderWithQueryClient(<TestCaseIncidentTab />);

    fireEvent.click(await screen.findByTestId('ack-btn'));

    await waitFor(() => expect(showErrorToast).toHaveBeenCalledWith(error));
  });

  it('switches between the open and closed lists', async () => {
    renderWithQueryClient(<TestCaseIncidentTab />);

    fireEvent.click(await screen.findByTestId('closed-task'));

    await waitFor(() => expectTaskListRequest(TaskStatusGroup.Closed));

    fireEvent.click(screen.getByTestId('open-task'));

    await waitFor(() => expectTaskListRequest(TaskStatusGroup.Open));
  });
});
