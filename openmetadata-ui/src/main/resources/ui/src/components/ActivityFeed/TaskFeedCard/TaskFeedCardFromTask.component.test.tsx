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
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { ReviewVoteDecision } from '../../../generated/entity/tasks/task';
import {
  resolveTask,
  Task,
  TaskCategory,
  TaskEntityStatus,
  TaskEntityType,
  TaskPriority,
  TaskResolutionType,
} from '../../../rest/tasksAPI';
import EntityLink from '../../../utils/EntityLink';
import {
  isDescriptionTaskType,
  isRecognizerFeedbackTask,
  isTagsTaskType,
} from '../../../utils/TaskActionUtils';
import { showSuccessToast } from '../../../utils/ToastUtils';
import { useActivityFeedActions } from '../ActivityFeedProvider/ActivityFeedProvider';
import TaskFeedCardFromTask from './TaskFeedCardFromTask.component';

const MOCK_TASK: Task = {
  id: 'task-id-1',
  taskId: 'TASK-00002',
  name: 'RequestTag-dim.shop-shop_id',
  category: TaskCategory.MetadataUpdate,
  type: TaskEntityType.TagUpdate,
  status: TaskEntityStatus.Open,
  priority: TaskPriority.Medium,
  about: {
    id: 'table-id-1',
    type: 'table',
    name: 'dim.shop',
    fullyQualifiedName: 'sample_data.ecommerce_db.shopify."dim.shop"',
  },
  createdBy: {
    id: 'user-id-1',
    type: 'user',
    name: 'admin',
    displayName: 'Admin User',
  },
  assignees: [
    {
      id: 'team-id-1',
      type: 'team',
      name: 'DataGovernance',
      fullyQualifiedName: 'DataGovernance',
    },
  ],
  payload: {
    field: 'tags',
    fieldPath: 'columns.shop_id.tags',
    currentValue: '[]',
    suggestedValue:
      '[{"tagFQN":"PersonalData.SpecialCategory","source":"Classification","name":"SpecialCategory"}]',
  },
  comments: [],
  commentCount: 0,
  createdAt: 1701686127533,
};

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useNavigate: jest.fn(),
}));

jest.mock('../ActivityFeedProvider/ActivityFeedProvider', () => ({
  useActivityFeedActions: jest.fn().mockImplementation(() => ({
    setActiveTask: jest.fn(),
    showTaskDrawer: jest.fn(),
  })),
}));

jest.mock('../../../hooks/authHooks', () => ({
  useAuth: jest.fn().mockImplementation(() => ({
    isAdminUser: false,
  })),
}));

jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn().mockImplementation(() => ({
    currentUser: {
      id: 'current-user-id',
      name: 'current-user',
      teams: [],
    },
  })),
}));

jest.mock('../../../hooks/user-profile/useUserProfile', () => ({
  useUserProfile: jest.fn().mockImplementation(() => [
    undefined,
    undefined,
    {
      id: 'user-id-1',
      name: 'admin',
      displayName: 'Admin User',
    },
  ]),
}));

jest.mock('../../../pages/TasksPage/shared/TagsTaskFromTask', () => {
  return jest.fn().mockImplementation(() => <p>TagsTaskFromTask</p>);
});

jest.mock('../../../pages/TasksPage/shared/DescriptionTaskFromTask', () => {
  return jest.fn().mockImplementation(() => <p>DescriptionTaskFromTask</p>);
});

jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  Owner: jest.fn().mockReturnValue(null),
}));

jest.mock('../../../components/common/PopOverCard/EntityPopOverCard', () => {
  return jest.fn().mockImplementation(({ children }) => children);
});

jest.mock('../../../components/common/PopOverCard/UserPopOverCard', () => {
  return jest.fn().mockImplementation(({ children }) => children);
});

jest.mock('../../../rest/tasksAPI', () => ({
  ...jest.requireActual('../../../rest/tasksAPI'),
  resolveTask: jest.fn().mockResolvedValue({}),
  closeTask: jest.fn().mockResolvedValue({}),
}));

jest.mock('../../../utils/FqnUtils', () => ({
  getNameFromFQN: jest.fn().mockReturnValue('entityName'),
}));

jest.mock('../../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn().mockReturnValue('Admin User'),
}));

jest.mock('../../../utils/date-time/DateTimeUtils', () => ({
  formatDateTime: jest.fn().mockReturnValue('2023-12-04 10:15:27'),
  getRelativeTime: jest.fn().mockReturnValue('2 hours ago'),
  getEpochMillisForPastDays: jest.fn().mockReturnValue(1234567890),
  getCurrentMillis: jest.fn().mockReturnValue(1234567890),
  getStartOfDayInMillis: jest.fn().mockReturnValue(1234567890),
  getEndOfDayInMillis: jest.fn().mockReturnValue(1234567890),
}));

jest.mock('../../../utils/EntityLink', () => ({
  __esModule: true,
  default: {
    getTableColumnName: jest.fn().mockReturnValue('shop_id'),
  },
}));

jest.mock('../../../utils/TaskActionUtils', () => ({
  ...jest.requireActual('../../../utils/TaskActionUtils'),
  isTagsTaskType: jest.fn().mockReturnValue(true),
  isDescriptionTaskType: jest.fn().mockReturnValue(false),
  isRecognizerFeedbackTask: jest.fn().mockReturnValue(false),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../../utils/TaskNavigationUtils', () => ({
  ...jest.requireActual('../../../utils/TaskNavigationUtils'),
  getTaskDetailPathFromTask: jest.fn().mockReturnValue('/tasks/1'),
}));

describe('TaskFeedCardFromTask', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (EntityLink.getTableColumnName as jest.Mock).mockReturnValue('shop_id');
    (isTagsTaskType as jest.Mock).mockReturnValue(true);
    (isDescriptionTaskType as jest.Mock).mockReturnValue(false);
    (isRecognizerFeedbackTask as jest.Mock).mockReturnValue(false);
  });

  it('should display the numeric task id like main UI', async () => {
    await act(async () => {
      render(<TaskFeedCardFromTask task={MOCK_TASK} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByTestId('redirect-task-button-link')).toHaveTextContent(
      '#2'
    );
    expect(
      screen.getByTestId('redirect-task-button-link')
    ).not.toHaveTextContent('#TASK-00002');
  });

  it('should use the normalized field path to render the column label', async () => {
    await act(async () => {
      render(<TaskFeedCardFromTask task={MOCK_TASK} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByText(/shop_id/)).toBeInTheDocument();
  });

  it('renders the creator, timestamp, and tag task content', async () => {
    await act(async () => {
      render(<TaskFeedCardFromTask task={MOCK_TASK} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByTestId('task-created-by')).toHaveTextContent(
      'Admin User'
    );
    expect(screen.getByTestId('timestamp')).toHaveTextContent('2 hours ago');
    expect(screen.getByText('TagsTaskFromTask')).toBeInTheDocument();
  });

  it('renders description task content for description updates', async () => {
    (isTagsTaskType as jest.Mock).mockReturnValue(false);
    (isDescriptionTaskType as jest.Mock).mockReturnValue(true);

    await act(async () => {
      render(<TaskFeedCardFromTask task={MOCK_TASK} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByText('DescriptionTaskFromTask')).toBeInTheDocument();
    expect(screen.queryByText('TagsTaskFromTask')).not.toBeInTheDocument();
  });

  it('renders the reply count from normalized task comments', async () => {
    const taskWithComments: Task = {
      ...MOCK_TASK,
      comments: [
        {
          id: 'comment-id-1',
          message: 'A task reply',
          createdAt: 1701686127534,
          author: MOCK_TASK.createdBy,
        },
      ],
      commentCount: 1,
    };

    await act(async () => {
      render(<TaskFeedCardFromTask task={taskWithComments} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByTestId('replies-count')).toBeInTheDocument();
  });

  it('opens the task replies from the keyboard when there are no comments', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    const showTaskDrawer = jest.fn();
    (useActivityFeedActions as jest.Mock).mockReturnValue({
      setActiveTask: jest.fn(),
      showTaskDrawer,
    });

    await act(async () => {
      render(<TaskFeedCardFromTask task={MOCK_TASK} />, {
        wrapper: MemoryRouter,
      });
    });

    const replyButton = screen.getByRole('button', { name: 'label.reply' });

    expect(screen.queryByTestId('replies-count')).not.toBeInTheDocument();

    replyButton.focus();
    await user.keyboard('{Enter}');

    expect(showTaskDrawer).toHaveBeenCalledWith(MOCK_TASK);
  });

  it('opens the task replies and lets the click select the card', async () => {
    const showTaskDrawer = jest.fn();
    const onTaskClick = jest.fn();
    (useActivityFeedActions as jest.Mock).mockReturnValue({
      setActiveTask: jest.fn(),
      showTaskDrawer,
    });

    await act(async () => {
      render(
        <TaskFeedCardFromTask task={MOCK_TASK} onTaskClick={onTaskClick} />,
        {
          wrapper: MemoryRouter,
        }
      );
    });

    fireEvent.click(screen.getByRole('button', { name: 'label.reply' }));

    expect(showTaskDrawer).toHaveBeenCalledWith(MOCK_TASK);
    expect(onTaskClick).toHaveBeenCalledWith(MOCK_TASK);
  });

  it('does not select the card again while it is open', async () => {
    const onTaskClick = jest.fn();

    await act(async () => {
      render(
        <TaskFeedCardFromTask
          isActive
          task={MOCK_TASK}
          onTaskClick={onTaskClick}
        />,
        { wrapper: MemoryRouter }
      );
    });

    fireEvent.click(screen.getByTestId('task-feed-card'));

    expect(onTaskClick).not.toHaveBeenCalled();
  });

  it('does not re-render when its list re-renders with the same props', async () => {
    const onTaskClick = jest.fn();
    const { rerender } = render(
      <TaskFeedCardFromTask task={MOCK_TASK} onTaskClick={onTaskClick} />,
      { wrapper: MemoryRouter }
    );
    await waitFor(() => expect(useActivityFeedActions).toHaveBeenCalled());
    (useActivityFeedActions as jest.Mock).mockClear();

    rerender(
      <TaskFeedCardFromTask task={MOCK_TASK} onTaskClick={onTaskClick} />
    );

    expect(useActivityFeedActions).not.toHaveBeenCalled();
  });

  it('hides quick Approve/Reject from an unassigned admin on a workflow change-request review', async () => {
    const { useAuth } = require('../../../hooks/authHooks');
    useAuth.mockReturnValue({ isAdminUser: true });
    const reviewTask: Task = {
      ...MOCK_TASK,
      workflowInstanceId: 'wf-1',
      payload: { ...MOCK_TASK.payload, changeRequestId: 'cr-1' },
      assignees: [{ id: 'other-id', type: 'user', name: 'other' }],
    };

    await act(async () => {
      render(<TaskFeedCardFromTask task={reviewTask} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.queryByTestId('approve-button')).not.toBeInTheDocument();

    useAuth.mockReturnValue({ isAdminUser: false });
  });

  it('drops quick Approve/Reject once the assignee voted in the current stage', async () => {
    const votedTask: Task = {
      ...MOCK_TASK,
      workflowStageId: 'review',
      assignees: [
        { id: 'current-user-id', type: 'user', name: 'current-user' },
        { id: 'other-id', type: 'user', name: 'other' },
      ],
      reviewVotes: [
        {
          voter: { id: 'current-user-id', type: 'user', name: 'current-user' },
          assignee: {
            id: 'current-user-id',
            type: 'user',
            name: 'current-user',
          },
          decision: ReviewVoteDecision.Approved,
          stage: 'review',
          timestamp: 1,
        },
      ],
    };

    await act(async () => {
      render(<TaskFeedCardFromTask task={votedTask} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.queryByTestId('approve-button')).not.toBeInTheDocument();
  });

  it('offers no quick Approve/Reject on a batch approval, decided per item', async () => {
    const assigned = {
      ...MOCK_TASK,
      assignees: [
        { id: 'current-user-id', type: 'user', name: 'current-user' },
      ],
    };
    const { unmount } = render(<TaskFeedCardFromTask task={assigned} />, {
      wrapper: MemoryRouter,
    });

    expect(screen.getByTestId('approve-button')).toBeInTheDocument();

    unmount();
    await act(async () => {
      render(
        <TaskFeedCardFromTask
          task={{ ...assigned, type: TaskEntityType.BatchApproval }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    expect(screen.queryByTestId('approve-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId('reject-button')).not.toBeInTheDocument();
  });

  it('tells the voter their vote is recorded while the task waits for other approvers', async () => {
    const assignedTask: Task = {
      ...MOCK_TASK,
      assignees: [
        {
          id: 'current-user-id',
          type: 'user',
          name: 'current-user',
        },
      ],
    };
    (resolveTask as jest.Mock).mockResolvedValueOnce(assignedTask);

    await act(async () => {
      render(<TaskFeedCardFromTask task={assignedTask} />, {
        wrapper: MemoryRouter,
      });
    });

    fireEvent.click(screen.getByTestId('approve-button'));

    await waitFor(() =>
      expect(showSuccessToast).toHaveBeenCalledWith(
        'message.vote-recorded-waiting-for-other-approvers'
      )
    );
  });

  it('approves and rejects an assigned task through the Task V2 API', async () => {
    const assignedTask: Task = {
      ...MOCK_TASK,
      assignees: [
        {
          id: 'current-user-id',
          type: 'user',
          name: 'current-user',
        },
      ],
    };

    await act(async () => {
      render(<TaskFeedCardFromTask task={assignedTask} />, {
        wrapper: MemoryRouter,
      });
    });

    fireEvent.click(screen.getByTestId('approve-button'));
    await waitFor(() =>
      expect(resolveTask).toHaveBeenCalledWith(
        assignedTask.id,
        expect.objectContaining({
          resolutionType: TaskResolutionType.Approved,
        })
      )
    );

    fireEvent.click(screen.getByTestId('reject-button'));
    await waitFor(() =>
      expect(resolveTask).toHaveBeenCalledWith(
        assignedTask.id,
        expect.objectContaining({
          resolutionType: TaskResolutionType.Rejected,
        })
      )
    );
  });

  it('does not render approval actions for an empty suggestion', async () => {
    const taskWithEmptySuggestion: Task = {
      ...MOCK_TASK,
      assignees: [
        {
          id: 'current-user-id',
          type: 'user',
          name: 'current-user',
        },
      ],
      payload: {
        ...MOCK_TASK.payload,
        suggestedValue: '',
      },
    };

    await act(async () => {
      render(<TaskFeedCardFromTask task={taskWithEmptySuggestion} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.queryByTestId('approve-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId('reject-button')).not.toBeInTheDocument();
  });

  const ontologyReview: Task = {
    ...MOCK_TASK,
    type: TaskEntityType.RequestApproval,
    category: TaskCategory.Approval,
    about: { id: 'release-id', type: 'ontologyRelease' },
    assignees: [{ id: 'current-user-id', type: 'user', name: 'current-user' }],
    payload: { proposedChanges: { description: 'Captured definition' } },
  };

  it.each([
    { availableTransitions: [] },
    {
      availableTransitions: [
        {
          id: 'approve',
          label: 'Approve',
          targetStageId: 'approved',
          targetTaskStatus: TaskEntityStatus.Approved,
        },
      ],
    },
    {
      availableTransitions: [
        {
          id: 'reject',
          label: 'Reject',
          requiresComment: true,
          targetStageId: 'rejected',
          targetTaskStatus: TaskEntityStatus.Rejected,
        },
      ],
    },
  ])(
    'requires opening a release review even when a quick transition is available',
    async ({ availableTransitions }) => {
      (isTagsTaskType as jest.Mock).mockReturnValue(false);
      await act(async () => {
        render(
          <TaskFeedCardFromTask
            task={{ ...ontologyReview, availableTransitions }}
          />,
          {
            wrapper: MemoryRouter,
          }
        );
      });

      expect(screen.queryByTestId('approve-button')).not.toBeInTheDocument();
      expect(screen.queryByTestId('reject-button')).not.toBeInTheDocument();
    }
  );

  it('preserves quick actions for non-ontology approval tasks', async () => {
    await act(async () => {
      render(
        <TaskFeedCardFromTask
          task={{
            ...ontologyReview,
            about: { id: 'glossary-id', type: 'glossary' },
            payload: MOCK_TASK.payload,
            availableTransitions: [
              {
                id: 'reject',
                label: 'Reject',
                requiresComment: true,
                targetStageId: 'rejected',
                targetTaskStatus: TaskEntityStatus.Rejected,
              },
            ],
          }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    expect(screen.getByTestId('approve-button')).toBeInTheDocument();
    expect(screen.getByTestId('reject-button')).toBeInTheDocument();
  });
});
