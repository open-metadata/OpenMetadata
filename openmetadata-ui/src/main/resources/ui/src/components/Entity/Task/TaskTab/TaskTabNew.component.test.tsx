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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { act } from 'react';
import { MemoryRouter } from 'react-router-dom';
import {
  AI_APP_MODE,
  DEFAULT_APP_MODE,
} from '../../../../constants/appMode.constants';
import { EntityType } from '../../../../enums/entity.enum';
import { ReviewVoteDecision } from '../../../../generated/entity/tasks/task';
import { TestCaseResolutionStatusTypes } from '../../../../generated/tests/testCaseResolutionStatus';
import { AccessType } from '../../../../generated/type/dataAccessRequestPayload';
import { useAppModeStore } from '../../../../hooks/useAppMode';
import APIClient from '../../../../rest/axiosClient';
import {
  Task,
  TaskCategory,
  TaskEntityStatus,
  TaskEntityType,
  TaskPriority,
  TaskResolutionType,
} from '../../../../rest/tasksAPI';
import {
  renderWithQueryClient,
  runQueryNotificationsSynchronously,
} from '../../../../test/unit/test-utils';
import ontologyExplorerClassBase, {
  OntologyReviewPanelProps,
} from '../../../../utils/OntologyExplorerClassBase';
import { TaskTabNew } from './TaskTabNew.component';

jest.mock('../../../../rest/axiosClient', () => ({ get: jest.fn() }));
runQueryNotificationsSynchronously();

const MOCK_TASK: Task = {
  id: '8b5076bb-8284-46b0-b00d-5e43a184ba9b',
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
    id: 'admin-user-id',
    type: 'user',
    name: 'admin',
    displayName: 'Admin User',
  },
  assignees: [
    {
      id: 'd6764107-e8b4-4748-b256-c86fecc66064',
      type: 'team',
      name: 'Sales',
      fullyQualifiedName: 'Sales',
      deleted: false,
    },
  ],
  payload: {
    field: 'tags',
    fieldPath: 'columns.shop_id.tags',
    currentValue: '[]',
    suggestedValue: JSON.stringify([
      {
        tagFQN: 'PersonalData.SpecialCategory',
        source: 'Classification',
        name: 'SpecialCategory',
        description:
          'GDPR special category data is personal information of data subjects that is especially sensitive.',
      },
    ]),
  },
  comments: [],
  commentCount: 0,
};

const MOCK_TASK_RECOGNIZER_FEEDBACK: Task = {
  id: 'feedback-8b5076bb-8284-46b0-b00d-5e43a184ba9b',
  taskId: 'TASK-00004',
  name: 'RecognizerFeedbackApproval-dim.shop-email',
  category: TaskCategory.Review,
  type: TaskEntityType.TagUpdate,
  status: TaskEntityStatus.Open,
  priority: TaskPriority.Medium,
  about: {
    id: 'table-id-2',
    type: 'table',
    name: 'dim.shop',
    fullyQualifiedName: 'sample_data.ecommerce_db.shopify."dim.shop"',
  },
  createdBy: {
    id: 'admin-user-id',
    type: 'user',
    name: 'admin',
    displayName: 'Admin User',
  },
  assignees: [
    {
      id: '31d072f8-7873-4976-88ea-ac0d2f51f632',
      type: 'team',
      name: 'DataGovernance',
      fullyQualifiedName: 'DataGovernance',
      deleted: false,
    },
  ],
  payload: {
    field: 'tags',
    fieldPath: 'columns::email',
    suggestedValue:
      '[{"tagFQN":"PII.Sensitive","source":"Classification","name":"Sensitive"}]',
    currentValue: '[]',
    feedback: {
      entityLink:
        '<#E::table::sample_data.ecommerce_db.shopify."dim.shop"::columns::email>',
      feedbackType: 'FalsePositive',
      tagFQN: 'PII.Sensitive',
      userComments: 'This is not a sensitive field',
      createdBy: {
        id: 'd6764107-e8b4-4748-b256-c86fecc66064',
        type: 'user',
        name: 'admin',
        displayName: 'Admin User',
        deleted: false,
      },
      createdAt: 1701686127533,
    },
  } as Task['payload'],
  comments: [],
  commentCount: 0,
};

const MOCK_INCIDENT_TASK: Task = {
  id: 'incident-8b5076bb-8284-46b0-b00d-5e43a184ba9b',
  taskId: 'TASK-00005',
  name: 'TestCaseResolution-dim.shop',
  category: TaskCategory.Incident,
  type: TaskEntityType.TestCaseResolution,
  status: TaskEntityStatus.Open,
  priority: TaskPriority.Medium,
  about: {
    id: 'test-case-id-1',
    type: 'testCase',
    name: 'table_row_count',
    fullyQualifiedName:
      'sample_data.ecommerce_db.shopify."dim.shop".table_row_count',
  },
  createdBy: {
    id: 'admin-user-id',
    type: 'user',
    name: 'admin',
    displayName: 'Admin User',
  },
  assignees: [
    {
      id: 'test-user-id',
      type: 'user',
      name: 'test-user',
      displayName: 'Test User',
      deleted: false,
    },
  ],
  payload: {
    field: 'testCaseStatus',
    testCaseResolutionStatusId: 'resolution-status-id',
  } as Task['payload'],
  comments: [],
  commentCount: 0,
};

const MOCK_CUSTOM_TASK: Task = {
  id: 'custom-task-8b5076bb-8284-46b0-b00d-5e43a184ba9b',
  taskId: 'TASK-00006',
  name: 'CustomTask-dim.shop-description',
  category: TaskCategory.Custom,
  type: TaskEntityType.CustomTask,
  status: TaskEntityStatus.Open,
  priority: TaskPriority.Medium,
  about: {
    id: 'table-id-3',
    type: 'table',
    name: 'dim.shop',
    fullyQualifiedName: 'sample_data.ecommerce_db.shopify."dim.shop"',
  },
  createdBy: {
    id: 'admin-user-id',
    type: 'user',
    name: 'admin',
    displayName: 'Admin User',
  },
  assignees: [
    {
      id: 'test-user-id',
      type: 'user',
      name: 'test-user',
      displayName: 'Test User',
      deleted: false,
    },
  ],
  payload: {
    targetField: 'description',
    proposedText: 'Custom description proposal',
    reviewNotes: 'Needs final verification',
  } as Task['payload'],
  comments: [],
  commentCount: 0,
};

const MOCK_WORKFLOW_TASK: Task = {
  ...MOCK_CUSTOM_TASK,
  id: 'workflow-task-123',
  taskId: 'TASK-00999',
  status: TaskEntityStatus.Pending,
  workflowStageId: 'pending-review',
  workflowStageDisplayName: 'Pending Review',
  availableTransitions: [
    {
      id: 'startProgress',
      label: 'Start Progress',
      targetStageId: 'in-progress',
      targetTaskStatus: TaskEntityStatus.InProgress,
      resolutionType: TaskResolutionType.Approved,
      requiresComment: false,
    },
  ],
};

const MOCK_APPROVAL_TASK: Task = {
  id: 'approval-4569705b-78b9-448f-8d1a-060401f03d9d',
  taskId: 'TASK-01803',
  name: 'RequestApproval-v_incnet_location-location_id',
  category: TaskCategory.Approval,
  type: TaskEntityType.RequestApproval,
  status: TaskEntityStatus.Open,
  priority: TaskPriority.Medium,
  description: 'this is a test, I am a very good programmer',
  about: {
    id: '1bf67076-346e-46a6-b7ad-4914d89f7a3a',
    type: 'table',
    name: 'v_incnet_location',
    fullyQualifiedName: 'starburst.cdl.sharp_incnet.v_incnet_location',
    displayName: 'v_incnet_location',
  },
  createdBy: {
    id: 'creator-id',
    type: 'user',
    name: 'calebknight',
    displayName: 'Caleb Knight',
  },
  assignees: [
    {
      id: 'ce782180-36f6-4d4a-9fbe-ee6103d4146f',
      type: 'user',
      name: 'calebknight',
      fullyQualifiedName: 'calebknight',
      displayName: 'Caleb Knight',
      deleted: false,
    },
  ],
  payload: {
    field: 'description',
    currentValue: 'this is a test suggestion',
    suggestedValue: 'this is a different test suggestion2',
  } as Task['payload'],
  comments: [],
  commentCount: 0,
};

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useNavigate: jest.fn(),
}));

jest.mock(
  '../../../PendingChanges/ChangeRequestChanges/ChangeRequestChangesById.component',
  () =>
    jest.fn(({ changeRequestId }: { changeRequestId: string }) => (
      <div data-testid="change-request-changes-by-id">{changeRequestId}</div>
    ))
);

jest.mock('../../../../hooks/authHooks', () => ({
  useAuth: jest.fn().mockImplementation(() => ({
    isAdminUser: false,
  })),
}));

jest.mock('../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn().mockImplementation(() => ({
    currentUser: {
      id: 'test-user-id',
      name: 'test-user',
      teams: [],
    },
  })),
}));

jest.mock('../../../../utils/TaskFormSchemaUtils', () => {
  const actual = jest.requireActual('../../../../utils/TaskFormSchemaUtils');

  return {
    ...actual,
    getResolvedTaskFormSchema: jest
      .fn()
      .mockImplementation((taskType, taskCategory) =>
        Promise.resolve(actual.getDefaultTaskFormSchema(taskType, taskCategory))
      ),
  };
});

jest.mock('../../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn().mockImplementation(() => ({
    permissions: {},
  })),
}));

const mockFetchUpdatedTask = jest.fn().mockResolvedValue({});
const mockPostFeed = jest.fn().mockResolvedValue({});
jest.mock(
  '../../../ActivityFeed/ActivityFeedProvider/ActivityFeedProvider',
  () => ({
    useActivityFeedProvider: jest.fn().mockImplementation(() => ({
      setActiveTask: jest.fn(),
    })),
  })
);

jest.mock('../../../ActivityFeed/ActivityFeedProvider/useFeedActions', () => ({
  useFeedActions: jest.fn().mockImplementation(() => ({
    postFeed: mockPostFeed,
    updateTask: jest.fn(),
    fetchUpdatedTask: mockFetchUpdatedTask,
  })),
}));

const mockAddIncidentStatuses = jest.fn();
jest.mock('../../../../hooks/useIncidentHistory', () => ({
  ...jest.requireActual('../../../../hooks/useIncidentHistory'),
  useIncidentHistory: jest.fn().mockImplementation(() => ({
    statuses: [],
    addStatuses: mockAddIncidentStatuses,
  })),
}));

const mockShowErrorToast = jest.fn();
const mockShowSuccessToast = jest.fn();
jest.mock('../../../../utils/ToastUtils', () => ({
  ...jest.requireActual('../../../../utils/ToastUtils'),
  showErrorToast: (...args: unknown[]) => mockShowErrorToast(...args),
  showSuccessToast: (...args: unknown[]) => mockShowSuccessToast(...args),
}));

jest.mock('../../../../rest/tasksAPI', () => ({
  ...jest.requireActual('../../../../rest/tasksAPI'),
  resolveTask: jest.fn().mockResolvedValue({}),
  closeTask: jest.fn().mockResolvedValue({}),
  patchTask: jest.fn().mockResolvedValue({}),
  editTaskComment: jest.fn().mockResolvedValue({}),
  deleteTaskComment: jest.fn().mockResolvedValue({}),
}));

jest.mock('../../../../rest/userAPI', () => ({
  getUsers: jest.fn().mockResolvedValue({ data: [] }),
}));

const mockTransitionIncident = jest.fn().mockResolvedValue({});
const mockGetIncidentHistory = jest.fn();
jest.mock('../../../../rest/incidentManagerAPI', () => ({
  postTestCaseIncidentStatus: jest.fn().mockResolvedValue({}),
  transitionIncident: (...args: unknown[]) => mockTransitionIncident(...args),
  getListTestCaseIncidentByStateId: (...args: unknown[]) =>
    mockGetIncidentHistory(...args),
}));

jest.mock('../../../../utils/EntityLink', () => {
  return {
    __esModule: true,
    default: {
      getTableColumnName: jest.fn().mockReturnValue(null),
    },
  };
});

jest.mock('../../../../utils/TaskActionUtils', () => ({
  ...jest.requireActual('../../../../utils/TaskActionUtils'),
  isDescriptionTaskType: jest.fn().mockReturnValue(false),
  isRecognizerFeedbackTask: jest.fn().mockReturnValue(false),
}));

jest.mock('../../../../utils/TaskAssigneeUtils', () => ({
  ...jest.requireActual('../../../../utils/TaskAssigneeUtils'),
  fetchOptions: jest.fn(),
  generateOptions: jest.fn().mockReturnValue([]),
}));

jest.mock('../../../../utils/TaskNavigationUtils', () => ({
  ...jest.requireActual('../../../../utils/TaskNavigationUtils'),
  getTaskDetailPathFromTask: jest.fn().mockReturnValue('/tasks/1'),
}));

jest.mock('../../../../utils/FqnUtils', () => ({
  ...jest.requireActual('../../../../utils/FqnUtils'),
  getNameFromFQN: jest.fn().mockReturnValue('entityName'),
}));

jest.mock('../../../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn().mockReturnValue('Admin User'),
}));

jest.mock('../../../../utils/EntityReferenceUtils', () => ({
  getEntityReferenceListFromEntities: jest.fn().mockReturnValue([]),
}));

jest.mock('../../../../utils/RouterUtils', () => ({
  getUserPath: jest.fn().mockReturnValue('/users/admin'),
}));

jest.mock('../../../../pages/TasksPage/shared/TagsTaskFromTask', () => {
  return jest.fn().mockImplementation(() => <p>TagsTask</p>);
});

jest.mock('../../../../pages/TasksPage/shared/DescriptionTaskFromTask', () => {
  return jest.fn().mockImplementation(() => <p>DescriptionTaskFromTask</p>);
});

jest.mock('../../../../pages/TasksPage/shared/FeedbackApprovalTask', () => {
  return jest.fn().mockImplementation(() => <p>FeedbackApprovalTask</p>);
});

jest.mock('../../../../pages/TasksPage/shared/Assignees', () => {
  return jest.fn().mockImplementation(() => <p>Assignees</p>);
});

jest.mock('../../../common/PopOverCard/EntityPopOverCard', () => {
  return jest.fn().mockImplementation(({ children }) => children);
});

jest.mock('../../../common/PopOverCard/UserPopOverCard', () => {
  return jest.fn().mockImplementation(({ children }) => children);
});

jest.mock('../../../common/ProfilePicture/ProfilePicture', () => {
  return jest.fn().mockImplementation(() => <p>ProfilePicture</p>);
});

jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  Owner: jest.fn().mockReturnValue(null),
}));

jest.mock(
  '../TaskTabIncidentManagerHeader/TasktabIncidentManagerHeaderNewFromTask',
  () => {
    return jest.fn().mockImplementation(() => <p>IncidentManagerHeader</p>);
  }
);

const mockCommentCardProps: Record<string, unknown>[] = [];
jest.mock(
  '../../../ActivityFeed/ActivityFeedCardNew/CommentCard.component',
  () => {
    return jest.fn().mockImplementation((props) => {
      mockCommentCardProps.push(props);

      return <p>CommentCard</p>;
    });
  }
);

jest.mock('../../../common/CommentComposer/CommentComposer', () =>
  jest.fn(({ onSave }) => (
    <button data-testid="comment-composer" onClick={() => onSave('hello')}>
      CommentComposer
    </button>
  ))
);

// A transition form's data, as a person fills it in. While it is set, the edit
// modal's form (the one with `onChange`) is one button that submits it; otherwise
// that form is a plain comment field the tests can type in. The read-only
// payload details render for real.
let mockFilledPayload: Record<string, unknown> | undefined;
jest.mock('../../../../pages/TasksPage/shared/TaskPayloadSchemaFields', () => {
  const Actual = jest.requireActual(
    '../../../../pages/TasksPage/shared/TaskPayloadSchemaFields'
  ).default;

  return {
    __esModule: true,
    default: (props: {
      payload?: Record<string, unknown>;
      onChange?: (payload: Record<string, unknown>) => void;
    }) =>
      mockFilledPayload && props.onChange ? (
        <button
          data-testid="fill-payload"
          onClick={() => props.onChange?.(mockFilledPayload as never)}>
          fill
        </button>
      ) : props.onChange ? (
        <textarea
          aria-label="comment"
          data-testid="transition-comment"
          value={
            typeof props.payload?.comment === 'string'
              ? props.payload.comment
              : ''
          }
          onChange={(event) =>
            props.onChange?.({ ...props.payload, comment: event.target.value })
          }
        />
      ) : (
        <Actual {...props} />
      ),
  };
});

jest.mock('../../../common/InlineEdit/InlineEdit.component', () => ({
  __esModule: true,
  default: jest.fn().mockImplementation(({ children }) => children),
}));

jest.mock('../MetadataCompletionTask/MetadataCompletionTask', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<p>MetadataCompletionTask</p>),
}));

const mockProps = {
  task: MOCK_TASK,
  owners: [],
  entityType: EntityType.TABLE,
  hasGlossaryReviewer: false,
};

describe('TaskTabNew Component', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockCommentCardProps.length = 0;
    const { useAuth } = require('../../../../hooks/authHooks');
    const {
      useApplicationStore,
    } = require('../../../../hooks/useApplicationStore');
    const {
      getResolvedTaskFormSchema,
    } = require('../../../../utils/TaskFormSchemaUtils');
    const {
      isDescriptionTaskType,
      isRecognizerFeedbackTask,
    } = require('../../../../utils/TaskActionUtils');
    const actualTaskFormSchemaUtils = jest.requireActual(
      '../../../../utils/TaskFormSchemaUtils'
    );

    useAuth.mockReturnValue({ isAdminUser: false });
    useApplicationStore.mockReturnValue({
      currentUser: {
        id: 'test-user-id',
        name: 'test-user',
        teams: [],
      },
    });
    getResolvedTaskFormSchema.mockImplementation(
      (taskType: TaskEntityType, taskCategory: TaskCategory) =>
        Promise.resolve(
          actualTaskFormSchemaUtils.getDefaultTaskFormSchema(
            taskType,
            taskCategory
          )
        )
    );
    isDescriptionTaskType.mockReturnValue(false);
    isRecognizerFeedbackTask.mockReturnValue(false);
  });

  it('should render the component', async () => {
    await act(async () => {
      render(<TaskTabNew {...mockProps} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByTestId('task-tab')).toBeInTheDocument();
  });

  it('should display task title and id', async () => {
    await act(async () => {
      render(<TaskTabNew {...mockProps} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByTestId('task-title')).toBeInTheDocument();
    expect(screen.getByTestId('task-title')).toHaveTextContent('#2');
    expect(screen.getByTestId('task-title')).not.toHaveTextContent(
      '#TASK-00002'
    );
  });

  // AI mode serves no `/users` page: a task about a user opens the settings
  // modal, resolved when the title is clicked.
  it('should open a task about a user in the settings modal in AI mode', async () => {
    const mockNavigate = jest.fn();
    const { useNavigate } = require('react-router-dom');
    const {
      getTaskDetailPathFromTask,
    } = require('../../../../utils/TaskNavigationUtils');
    useNavigate.mockReturnValue(mockNavigate);
    getTaskDetailPathFromTask.mockReturnValueOnce(
      '/users/alice/activity_feed/tasks'
    );
    useAppModeStore.getState().setMode(AI_APP_MODE);

    try {
      await act(async () => {
        render(<TaskTabNew {...mockProps} />, {
          wrapper: MemoryRouter,
        });
      });
      fireEvent.click(screen.getByTestId('task-title'));

      expect(mockNavigate).toHaveBeenCalledWith('#members/user/alice/tasks');
    } finally {
      useAppModeStore.getState().setMode(DEFAULT_APP_MODE);
    }
  });

  it('should display created by information', async () => {
    await act(async () => {
      render(<TaskTabNew {...mockProps} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByText('label.created-by')).toBeInTheDocument();
  });

  it('should display assignees section', async () => {
    await act(async () => {
      render(<TaskTabNew {...mockProps} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByText('label.assignee-plural')).toBeInTheDocument();
  });

  it('should expose assignee edit action for editable single-assignee tasks', async () => {
    const { useAuth } = require('../../../../hooks/authHooks');
    useAuth.mockReturnValue({ isAdminUser: true });

    const singleAssigneeTask: Task = {
      ...MOCK_TASK,
      assignees: [
        {
          id: 'single-assignee-id',
          type: 'user',
          name: 'single-assignee',
          displayName: 'Single Assignee',
          deleted: false,
        },
      ],
    };

    await act(async () => {
      render(<TaskTabNew {...mockProps} task={singleAssigneeTask} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByTestId('edit-assignees')).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(screen.getByTestId('edit-assignees'));
    });

    expect(screen.getByText('Assignees')).toBeInTheDocument();
  });

  it('should render schema-driven tag payload details for tag-related tasks', async () => {
    await act(async () => {
      render(<TaskTabNew {...mockProps} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByTestId('task-payload-details')).toBeInTheDocument();
    expect(
      screen.getByText('PersonalData.SpecialCategory')
    ).toBeInTheDocument();
  });

  it('should render schema-driven description payload details for description tasks', async () => {
    const {
      isDescriptionTaskType,
    } = require('../../../../utils/TaskActionUtils');
    isDescriptionTaskType.mockReturnValue(true);

    const descriptionTask: Task = {
      ...MOCK_TASK,
      type: TaskEntityType.DescriptionUpdate,
      payload: {
        field: 'description',
        currentValue: 'Old description',
        suggestedValue: 'New description',
      },
    };

    await act(async () => {
      render(<TaskTabNew {...mockProps} task={descriptionTask} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByTestId('task-payload-details')).toBeInTheDocument();
    expect(screen.getByText('Old description')).toBeInTheDocument();
    expect(screen.getByText('New description')).toBeInTheDocument();
  });

  it('should render FeedbackApprovalTask for recognizer feedback approval tasks', async () => {
    const {
      isRecognizerFeedbackTask,
    } = require('../../../../utils/TaskActionUtils');
    isRecognizerFeedbackTask.mockReturnValue(true);

    await act(async () => {
      render(
        <TaskTabNew {...mockProps} task={MOCK_TASK_RECOGNIZER_FEEDBACK} />,
        {
          wrapper: MemoryRouter,
        }
      );
    });

    expect(await screen.findByText('FeedbackApprovalTask')).toBeInTheDocument();
  });

  it('should display action required section for open tasks', async () => {
    const { useAuth } = require('../../../../hooks/authHooks');
    const {
      useApplicationStore,
    } = require('../../../../hooks/useApplicationStore');

    useAuth.mockReturnValue({ isAdminUser: true });
    useApplicationStore.mockReturnValue({
      currentUser: {
        id: 'd6764107-e8b4-4748-b256-c86fecc66064',
        name: 'test-user',
        teams: [],
      },
    });

    await act(async () => {
      render(<TaskTabNew {...mockProps} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByText('label.action-required')).toBeInTheDocument();
  });

  it('offers no action on a Revise and resubmit task but keeps its comments', async () => {
    const { useAuth } = require('../../../../hooks/authHooks');
    const {
      useApplicationStore,
    } = require('../../../../hooks/useApplicationStore');

    useAuth.mockReturnValue({ isAdminUser: true });
    useApplicationStore.mockReturnValue({
      currentUser: {
        id: 'd6764107-e8b4-4748-b256-c86fecc66064',
        name: 'test-user',
        teams: [],
      },
    });
    const revisionTask = {
      ...MOCK_TASK,
      type: TaskEntityType.MetadataCompletion,
      availableTransitions: [],
      payload: {
        missingFields: [],
        revision: { comment: 'Add a definition', requestedBy: 'karan' },
      },
    } as Task;

    await act(async () => {
      render(<TaskTabNew {...mockProps} task={revisionTask} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(
      await screen.findByText('MetadataCompletionTask')
    ).toBeInTheDocument();
    expect(screen.queryByText('label.action-required')).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('edit-accept-task-dropdown')
    ).not.toBeInTheDocument();
    expect(screen.getByTestId('comments-input-field')).toBeInTheDocument();
  });

  it('should display comments section', async () => {
    await act(async () => {
      render(<TaskTabNew {...mockProps} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByText('label.comment-plural')).toBeInTheDocument();
  });

  it('should allow posting comments on open tasks', async () => {
    await act(async () => {
      render(<TaskTabNew {...mockProps} />, {
        wrapper: MemoryRouter,
      });
    });

    const commentInput = screen.getByTestId('comments-input-field');

    expect(commentInput).toBeInTheDocument();
  });

  it('should display approve/reject buttons for recognizer feedback approval when user has access', async () => {
    const {
      useApplicationStore,
    } = require('../../../../hooks/useApplicationStore');
    const {
      isRecognizerFeedbackTask,
    } = require('../../../../utils/TaskActionUtils');

    isRecognizerFeedbackTask.mockReturnValue(true);

    useApplicationStore.mockReturnValue({
      currentUser: {
        id: '31d072f8-7873-4976-88ea-ac0d2f51f632',
        name: 'test-user',
        teams: [
          {
            id: '31d072f8-7873-4976-88ea-ac0d2f51f632',
            name: 'DataGovernance',
          },
        ],
      },
    });

    await act(async () => {
      render(
        <TaskTabNew {...mockProps} task={MOCK_TASK_RECOGNIZER_FEEDBACK} />,
        {
          wrapper: MemoryRouter,
        }
      );
    });

    expect(screen.getByTestId('task-cta-buttons')).toBeInTheDocument();
  });

  it('should default assigned incident tasks to reassign even before incident status is loaded', async () => {
    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          entityType={EntityType.TEST_CASE}
          task={MOCK_INCIDENT_TASK}
        />,
        {
          wrapper: MemoryRouter,
        }
      );
    });

    expect(
      screen.getByTestId('incident-task-action-primary')
    ).toHaveTextContent('label.re-assign');
  });

  it('adds the latest status to the incident history after resolving', async () => {
    const latest = {
      id: 'resolved-status',
      testCaseResolutionStatusType: TestCaseResolutionStatusTypes.Resolved,
    };
    mockGetIncidentHistory.mockResolvedValueOnce({ data: [latest] });
    const unassignedIncident = { ...MOCK_INCIDENT_TASK, assignees: [] };

    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          entityType={EntityType.TEST_CASE}
          task={unassignedIncident}
        />,
        { wrapper: MemoryRouter }
      );
    });
    fireEvent.click(screen.getByTestId('incident-task-action-primary'));
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'label.save' }));
    });

    expect(mockTransitionIncident).toHaveBeenCalledWith(
      unassignedIncident.id,
      expect.objectContaining({ transitionId: 'resolve' })
    );
    expect(mockGetIncidentHistory).toHaveBeenCalledWith(
      'resolution-status-id',
      { limit: 1 }
    );
    expect(mockAddIncidentStatuses).toHaveBeenCalledWith([latest]);
    expect(mockFetchUpdatedTask).toHaveBeenCalledWith(unassignedIncident.id);
  });

  it('does not read incident history for a task that is not an incident', async () => {
    await act(async () => {
      render(<TaskTabNew {...mockProps} task={MOCK_APPROVAL_TASK} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(mockGetIncidentHistory).not.toHaveBeenCalled();
  });

  it('should resolve task form schema for approval tasks as well', async () => {
    const {
      getResolvedTaskFormSchema,
    } = require('../../../../utils/TaskFormSchemaUtils');

    await act(async () => {
      render(<TaskTabNew {...mockProps} task={MOCK_APPROVAL_TASK} />, {
        wrapper: MemoryRouter,
      });
    });

    await waitFor(() => {
      expect(getResolvedTaskFormSchema).toHaveBeenCalledWith(
        MOCK_APPROVAL_TASK.type,
        MOCK_APPROVAL_TASK.category,
        expect.objectContaining({
          taskFormSchemaId: MOCK_APPROVAL_TASK.taskFormSchemaId,
          payload: MOCK_APPROVAL_TASK.payload,
        })
      );
    });
  });

  it('should handle approve action for recognizer feedback', async () => {
    const {
      useApplicationStore,
    } = require('../../../../hooks/useApplicationStore');
    const {
      isRecognizerFeedbackTask,
    } = require('../../../../utils/TaskActionUtils');

    isRecognizerFeedbackTask.mockReturnValue(true);

    useApplicationStore.mockReturnValue({
      currentUser: {
        id: '31d072f8-7873-4976-88ea-ac0d2f51f632',
        name: 'test-user',
        teams: [
          {
            id: '31d072f8-7873-4976-88ea-ac0d2f51f632',
            name: 'DataGovernance',
          },
        ],
      },
    });

    await act(async () => {
      render(
        <TaskTabNew {...mockProps} task={MOCK_TASK_RECOGNIZER_FEEDBACK} />,
        {
          wrapper: MemoryRouter,
        }
      );
    });

    const dropdownButton = await screen.findByTestId(
      'glossary-accept-reject-task-dropdown'
    );

    expect(dropdownButton).toBeInTheDocument();
  });

  it('should show edit task modal when edit action is triggered', async () => {
    const { useAuth } = require('../../../../hooks/authHooks');
    useAuth.mockReturnValue({ isAdminUser: true });

    await act(async () => {
      render(<TaskTabNew {...mockProps} />, {
        wrapper: MemoryRouter,
      });
    });

    const editButton = screen.getByTestId('edit-accept-task-dropdown');
    await act(async () => {
      fireEvent.click(editButton);
    });
  });

  it('should not show action buttons for tasks without edit access', async () => {
    const { useAuth } = require('../../../../hooks/authHooks');
    const {
      useApplicationStore,
    } = require('../../../../hooks/useApplicationStore');

    useAuth.mockReturnValue({ isAdminUser: false });
    useApplicationStore.mockReturnValue({
      currentUser: {
        id: 'different-user-id',
        name: 'different-user',
        teams: [],
      },
    });

    await act(async () => {
      render(<TaskTabNew {...mockProps} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(
      screen.queryByTestId('edit-accept-task-dropdown')
    ).not.toBeInTheDocument();
  });

  it('should handle reject action for recognizer feedback approval', async () => {
    const {
      useApplicationStore,
    } = require('../../../../hooks/useApplicationStore');
    const {
      isRecognizerFeedbackTask,
    } = require('../../../../utils/TaskActionUtils');

    isRecognizerFeedbackTask.mockReturnValue(true);

    useApplicationStore.mockReturnValue({
      currentUser: {
        id: '31d072f8-7873-4976-88ea-ac0d2f51f632',
        name: 'test-user',
        teams: [
          {
            id: '31d072f8-7873-4976-88ea-ac0d2f51f632',
            name: 'DataGovernance',
          },
        ],
      },
    });

    await act(async () => {
      render(
        <TaskTabNew {...mockProps} task={MOCK_TASK_RECOGNIZER_FEEDBACK} />,
        {
          wrapper: MemoryRouter,
        }
      );
    });

    const dropdownButton = await screen.findByTestId(
      'glossary-accept-reject-task-dropdown'
    );

    expect(dropdownButton).toBeInTheDocument();
  });

  it('should display comment editor when input is clicked', async () => {
    await act(async () => {
      render(<TaskTabNew {...mockProps} />, {
        wrapper: MemoryRouter,
      });
    });

    const commentInput = screen.getByTestId('comments-input-field');
    act(() => {
      commentInput.focus();
    });

    expect(screen.getByTestId('comment-composer')).toBeInTheDocument();
  });

  it('posts the comment the composer sends to the task', async () => {
    await act(async () => {
      render(<TaskTabNew {...mockProps} />, {
        wrapper: MemoryRouter,
      });
    });

    act(() => {
      screen.getByTestId('comments-input-field').focus();
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('comment-composer'));
    });

    expect(mockPostFeed).toHaveBeenCalledWith('hello', MOCK_TASK.id, true);
  });

  it('should only allow reviewers to approve/reject recognizer feedback', async () => {
    const {
      useApplicationStore,
    } = require('../../../../hooks/useApplicationStore');
    const {
      isRecognizerFeedbackTask,
    } = require('../../../../utils/TaskActionUtils');

    isRecognizerFeedbackTask.mockReturnValue(true);

    useApplicationStore.mockReturnValue({
      currentUser: {
        id: 'non-reviewer-id',
        name: 'non-reviewer',
        teams: [],
      },
    });

    await act(async () => {
      render(
        <TaskTabNew {...mockProps} task={MOCK_TASK_RECOGNIZER_FEEDBACK} />,
        {
          wrapper: MemoryRouter,
        }
      );
    });

    const dropdown = await screen.findByTestId(
      'glossary-accept-reject-task-dropdown'
    );

    expect(dropdown).toBeInTheDocument();
    expect(screen.getByTestId('glossary-task-action-primary')).toBeDisabled();
    expect(screen.getByTestId('glossary-task-action-trigger')).toBeDisabled();
  });

  it('should render posts/comments when available', async () => {
    const taskWithComments: Task = {
      ...MOCK_TASK,
      comments: [
        {
          id: 'comment-1',
          message: 'Test comment',
          author: {
            id: 'user-1',
            type: 'user',
            name: 'user1',
          },
          createdAt: 1701686127533,
        },
      ],
    };

    await act(async () => {
      render(<TaskTabNew {...mockProps} task={taskWithComments} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByTestId('feed-replies')).toBeInTheDocument();
  });

  it('should display the task information for approval tasks with suggestion data', async () => {
    const {
      isDescriptionTaskType,
    } = require('../../../../utils/TaskActionUtils');
    isDescriptionTaskType.mockReturnValue(false);

    await act(async () => {
      render(<TaskTabNew {...mockProps} task={MOCK_APPROVAL_TASK} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(
      screen.getByText('message.request-approval-message')
    ).toBeInTheDocument();
    expect(screen.getByTestId('entity-link')).toHaveTextContent('entityName');
    expect(screen.getByText('label.created-by')).toBeInTheDocument();
    expect(screen.getByText('label.assignee-plural')).toBeInTheDocument();
  });

  it('shows the change request a review task names instead of its preview chips', async () => {
    const {
      isDescriptionTaskType,
    } = require('../../../../utils/TaskActionUtils');
    isDescriptionTaskType.mockReturnValue(false);

    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          task={{
            ...MOCK_APPROVAL_TASK,
            payload: {
              changeRequestId: 'cr-42',
              proposedChanges: {
                tags: { added: ['PII.Sensitive'], removed: [] },
              },
            },
          }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    expect(
      screen.getByTestId('change-request-changes-by-id')
    ).toHaveTextContent('cr-42');
    expect(
      screen.getByText('label.proposed-change-plural')
    ).toBeInTheDocument();
  });

  it('warns that the proposed changes are incomplete when the task says so', async () => {
    const {
      isDescriptionTaskType,
    } = require('../../../../utils/TaskActionUtils');
    isDescriptionTaskType.mockReturnValue(false);

    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          task={{
            ...MOCK_APPROVAL_TASK,
            payload: {
              proposedChanges: {
                synonyms: { added: ['Alias'], removed: [] },
              },
              proposedChangesIncomplete: true,
            },
          }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    expect(screen.getByTestId('proposed-changes-incomplete')).toHaveTextContent(
      'message.proposed-changes-incomplete'
    );
    expect(screen.getByText('Alias')).toBeInTheDocument();
  });

  it('shows the incomplete warning even when no listed change remains', async () => {
    const {
      isDescriptionTaskType,
    } = require('../../../../utils/TaskActionUtils');
    isDescriptionTaskType.mockReturnValue(false);

    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          task={{
            ...MOCK_APPROVAL_TASK,
            payload: { proposedChangesIncomplete: true },
          }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    expect(
      screen.getByText('label.proposed-change-plural')
    ).toBeInTheDocument();
    expect(
      screen.getByTestId('proposed-changes-incomplete')
    ).toBeInTheDocument();
  });

  it('shows no incomplete warning for a preview that covers the whole cycle', async () => {
    const {
      isDescriptionTaskType,
    } = require('../../../../utils/TaskActionUtils');
    isDescriptionTaskType.mockReturnValue(false);

    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          task={{
            ...MOCK_APPROVAL_TASK,
            payload: {
              proposedChanges: {
                synonyms: { added: ['Alias'], removed: [] },
              },
            },
          }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    expect(screen.getByText('Alias')).toBeInTheDocument();
    expect(
      screen.queryByTestId('proposed-changes-incomplete')
    ).not.toBeInTheDocument();
  });

  it('diffs a markdown description against its editor HTML re-save word by word', async () => {
    const {
      isDescriptionTaskType,
    } = require('../../../../utils/TaskActionUtils');
    isDescriptionTaskType.mockReturnValue(false);

    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          task={{
            ...MOCK_APPROVAL_TASK,
            payload: {
              proposedChanges: {
                description: {
                  removed: [
                    'Ordered **deal → segment** for the "Acquisition" deal\'s team.',
                  ],
                  added: [
                    '<p>Ordered <strong>deal → segment</strong> for the &#34;Acquisition&#34; deal&#39;s team. Test change</p>',
                  ],
                },
              },
            },
          }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    const diff = screen.getByTestId('proposed-changes-description-diff');

    expect(diff).toHaveTextContent(
      'Ordered deal → segment for the "Acquisition" deal\'s team. Test change'
    );
    expect(diff).not.toHaveTextContent('&#34;');
    expect(diff).not.toHaveTextContent('**');
    expect(screen.queryByTestId('diff-removed')).not.toBeInTheDocument();
    expect(
      screen
        .getAllByTestId('diff-added')
        .map((node) => node.textContent)
        .join('')
    ).toBe('Test change');
  });

  it('keeps a single owner swap as removed and added chips, not a word diff', async () => {
    const {
      isDescriptionTaskType,
    } = require('../../../../utils/TaskActionUtils');
    isDescriptionTaskType.mockReturnValue(false);

    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          task={{
            ...MOCK_APPROVAL_TASK,
            payload: {
              proposedChanges: {
                owners: { removed: ['Data Team'], added: ['Data Platform'] },
              },
            },
          }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    expect(
      screen.queryByTestId('proposed-changes-owners-diff')
    ).not.toBeInTheDocument();
    expect(screen.getByText('Data Team')).toHaveClass(
      'task-proposed-changes-chip--removed'
    );
    expect(screen.getByText('Data Platform')).toHaveClass(
      'task-proposed-changes-chip--added'
    );
  });

  it('diffs a display name as plain text without reading it as markdown', async () => {
    const {
      isDescriptionTaskType,
    } = require('../../../../utils/TaskActionUtils');
    isDescriptionTaskType.mockReturnValue(false);

    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          task={{
            ...MOCK_APPROVAL_TASK,
            payload: {
              proposedChanges: {
                displayName: { removed: ['Orders'], added: ['# of Orders'] },
              },
            },
          }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    expect(
      screen.getByTestId('proposed-changes-displayName-diff')
    ).toHaveTextContent('# of Orders');
  });

  it('shows a rich-text custom property as readable text, not raw editor HTML', async () => {
    const {
      isDescriptionTaskType,
    } = require('../../../../utils/TaskActionUtils');
    isDescriptionTaskType.mockReturnValue(false);

    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          task={{
            ...MOCK_APPROVAL_TASK,
            payload: {
              proposedChanges: {
                'extension.notes': {
                  removed: ['<p>Reviewed by <strong>finance</strong></p>'],
                  added: ['<p>Reviewed by the team&#39;s lead</p>'],
                },
              },
            },
          }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    expect(screen.getByText('Reviewed by finance')).toHaveClass(
      'task-proposed-changes-chip--removed'
    );
    expect(screen.getByText("Reviewed by the team's lead")).toHaveClass(
      'task-proposed-changes-chip--added'
    );
  });

  it('reads a nested column description as rich text', async () => {
    const {
      isDescriptionTaskType,
    } = require('../../../../utils/TaskActionUtils');
    isDescriptionTaskType.mockReturnValue(false);

    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          task={{
            ...MOCK_APPROVAL_TASK,
            payload: {
              proposedChanges: {
                'columns.customer_id.description': {
                  removed: ['Customer **id** of the buyer account'],
                  added: [
                    '<p>Customer <strong>id</strong> of the buyer&#39;s main account</p>',
                  ],
                },
              },
            },
          }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    const diff = screen.getByTestId(
      'proposed-changes-columns.customer_id.description-diff'
    );

    expect(diff).toHaveTextContent("Customer id of the buyer's main account");
    expect(diff).not.toHaveTextContent('<strong>');
    expect(screen.queryByTestId('diff-removed')).not.toBeInTheDocument();
  });

  it('shows a rewritten description as whole removed and added blocks of readable text', async () => {
    const {
      isDescriptionTaskType,
    } = require('../../../../utils/TaskActionUtils');
    isDescriptionTaskType.mockReturnValue(false);

    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          task={{
            ...MOCK_APPROVAL_TASK,
            payload: {
              proposedChanges: {
                description: {
                  removed: [
                    'The **interest rate** a lender charges on a loan, as an annual percentage.',
                  ],
                  added: [
                    '<p>The annual cost of borrowing on a loan&#39;s outstanding principal.</p>',
                  ],
                },
              },
            },
          }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    expect(
      screen.queryByTestId('proposed-changes-description-diff')
    ).not.toBeInTheDocument();
    expect(
      screen.getByText(
        'The interest rate a lender charges on a loan, as an annual percentage.'
      )
    ).toHaveClass('task-proposed-changes-chip--removed');
    expect(
      screen.getByText(
        "The annual cost of borrowing on a loan's outstanding principal."
      )
    ).toHaveClass('task-proposed-changes-chip--added');
  });

  it('renders schema-driven payload details for custom tasks', async () => {
    const {
      getResolvedTaskFormSchema,
    } = require('../../../../utils/TaskFormSchemaUtils');

    getResolvedTaskFormSchema.mockResolvedValueOnce({
      name: 'CustomTask',
      taskType: TaskEntityType.CustomTask,
      taskCategory: TaskCategory.Custom,
      formSchema: {
        type: 'object',
        properties: {
          targetField: { type: 'string', title: 'Target Field' },
          proposedText: { type: 'string', title: 'Proposed Text' },
          reviewNotes: { type: 'string', title: 'Review Notes' },
        },
      },
      uiSchema: {
        'ui:handler': {
          type: 'descriptionUpdate',
          fieldPathField: 'targetField',
          valueField: 'proposedText',
        },
        'ui:resolution': {
          mode: 'payload',
        },
        targetField: { 'ui:widget': 'hidden' },
        reviewNotes: { 'ui:widget': 'textarea' },
      },
    });

    await act(async () => {
      render(<TaskTabNew {...mockProps} task={MOCK_CUSTOM_TASK} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(screen.getByTestId('task-payload-details')).toBeInTheDocument();
    expect(screen.getByText('Custom description proposal')).toBeInTheDocument();
    expect(screen.getByText('Needs final verification')).toBeInTheDocument();
  });

  it('keeps the current task form when an older schema response lands last', async () => {
    const {
      getResolvedTaskFormSchema,
    } = require('../../../../utils/TaskFormSchemaUtils');
    const schemaWithTitle = (title: string) => ({
      name: title,
      taskType: TaskEntityType.CustomTask,
      taskCategory: TaskCategory.Custom,
      formSchema: {
        type: 'object',
        properties: { reviewNotes: { type: 'string', title } },
      },
      uiSchema: {},
    });
    const pending: Array<(schema: unknown) => void> = [];
    getResolvedTaskFormSchema.mockImplementation(
      () => new Promise((resolve) => pending.push(resolve))
    );
    const nextTask = {
      ...MOCK_CUSTOM_TASK,
      id: 'custom-task-next',
      payload: { ...MOCK_CUSTOM_TASK.payload },
    };

    const { rerender } = render(
      <TaskTabNew {...mockProps} task={MOCK_CUSTOM_TASK} />,
      { wrapper: MemoryRouter }
    );
    rerender(<TaskTabNew {...mockProps} task={nextTask} />);

    await act(async () => {
      pending[1](schemaWithTitle('Current Task Notes'));
    });
    await act(async () => {
      pending[0](schemaWithTitle('Previous Task Notes'));
    });

    expect(await screen.findByText('Current Task Notes')).toBeInTheDocument();
    expect(screen.queryByText('Previous Task Notes')).not.toBeInTheDocument();
  });

  it('submits schema-driven payload when resolving a custom task', async () => {
    const { useAuth } = require('../../../../hooks/authHooks');
    const {
      getResolvedTaskFormSchema,
    } = require('../../../../utils/TaskFormSchemaUtils');
    const { resolveTask } = require('../../../../rest/tasksAPI');

    useAuth.mockReturnValue({ isAdminUser: true });
    getResolvedTaskFormSchema.mockResolvedValueOnce({
      name: 'CustomTask',
      taskType: TaskEntityType.CustomTask,
      taskCategory: TaskCategory.Custom,
      formSchema: {
        type: 'object',
        properties: {
          targetField: { type: 'string', title: 'Target Field' },
          proposedText: { type: 'string', title: 'Proposed Text' },
          reviewNotes: { type: 'string', title: 'Review Notes' },
        },
      },
      uiSchema: {
        'ui:handler': {
          type: 'descriptionUpdate',
          fieldPathField: 'targetField',
          valueField: 'proposedText',
        },
        'ui:resolution': {
          mode: 'payload',
        },
      },
    });

    await act(async () => {
      render(<TaskTabNew {...mockProps} task={MOCK_CUSTOM_TASK} />, {
        wrapper: MemoryRouter,
      });
    });

    await act(async () => {
      fireEvent.click(screen.getByTestId('edit-accept-task-action-primary'));
    });

    await waitFor(() => {
      expect(resolveTask).toHaveBeenCalledWith(MOCK_CUSTOM_TASK.id, {
        resolutionType: 'Approved',
        newValue: undefined,
        payload: {
          targetField: 'description',
          proposedText: 'Custom description proposal',
          reviewNotes: 'Needs final verification',
        },
      });
    });

    expect(mockShowSuccessToast).toHaveBeenCalledWith(
      'message.vote-recorded-waiting-for-other-approvers'
    );
  });

  it('keeps workflow-driven tasks actionable outside the Open status', async () => {
    const { useAuth } = require('../../../../hooks/authHooks');
    const {
      getResolvedTaskFormSchema,
    } = require('../../../../utils/TaskFormSchemaUtils');

    useAuth.mockReturnValue({ isAdminUser: true });
    getResolvedTaskFormSchema.mockResolvedValueOnce({
      name: 'CustomTask',
      taskType: TaskEntityType.CustomTask,
      taskCategory: TaskCategory.Custom,
      formSchema: {
        type: 'object',
        properties: {},
      },
      uiSchema: {
        'ui:handler': {
          type: 'custom',
        },
      },
    });

    await act(async () => {
      render(<TaskTabNew {...mockProps} task={MOCK_WORKFLOW_TASK} />, {
        wrapper: MemoryRouter,
      });
    });

    expect(
      screen.getByTestId('workflow-task-action-primary')
    ).toBeInTheDocument();
    expect(screen.getByTestId('comments-input-field')).toBeInTheDocument();
  });

  describe('a transition that needs a comment', () => {
    const transition = (
      id: string,
      resolutionType: TaskResolutionType,
      targetTaskStatus: TaskEntityStatus
    ) => ({
      id,
      label: id,
      targetStageId: id,
      targetTaskStatus,
      resolutionType,
      requiresComment: true,
    });
    const APPROVE = transition(
      'approve',
      TaskResolutionType.Approved,
      TaskEntityStatus.Approved
    );
    const REJECT = transition(
      'reject',
      TaskResolutionType.Rejected,
      TaskEntityStatus.Rejected
    );

    const renderWorkflowTask = async (
      availableTransitions: Task['availableTransitions']
    ) => {
      const { useAuth } = require('../../../../hooks/authHooks');
      useAuth.mockReturnValue({ isAdminUser: true });

      await act(async () => {
        render(
          <TaskTabNew
            {...mockProps}
            task={{ ...MOCK_WORKFLOW_TASK, availableTransitions }}
          />,
          { wrapper: MemoryRouter }
        );
      });
    };

    const pressOk = () =>
      act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'label.ok' }));
      });

    it('is not submitted until a comment is written', async () => {
      const { resolveTask } = require('../../../../rest/tasksAPI');
      await renderWorkflowTask([REJECT]);

      await act(async () => {
        fireEvent.click(screen.getByTestId('workflow-task-action-primary'));
      });
      await pressOk();

      expect(resolveTask).not.toHaveBeenCalled();
      expect(mockShowErrorToast).toHaveBeenCalledWith(
        'message.field-text-is-required'
      );

      fireEvent.change(screen.getByTestId('transition-comment'), {
        target: { value: '<p></p>' },
      });
      await pressOk();

      expect(resolveTask).not.toHaveBeenCalled();

      fireEvent.change(screen.getByTestId('transition-comment'), {
        target: { value: '<p>Not a real change</p>' },
      });
      await pressOk();

      await waitFor(() =>
        expect(resolveTask).toHaveBeenCalledWith(
          MOCK_WORKFLOW_TASK.id,
          expect.objectContaining({
            transitionId: 'reject',
            resolutionType: TaskResolutionType.Rejected,
            comment: '<p>Not a real change</p>',
          })
        )
      );
      await waitFor(() =>
        expect(
          screen.queryByRole('button', { name: 'label.ok' })
        ).not.toBeInTheDocument()
      );
    });

    it('keeps the form open when the resolution fails', async () => {
      const { resolveTask } = require('../../../../rest/tasksAPI');
      resolveTask.mockRejectedValueOnce(new Error('boom'));
      await renderWorkflowTask([REJECT]);

      await act(async () => {
        fireEvent.click(screen.getByTestId('workflow-task-action-primary'));
      });
      fireEvent.change(screen.getByTestId('transition-comment'), {
        target: { value: '<p>Not a real change</p>' },
      });
      await pressOk();

      await waitFor(() => expect(mockShowErrorToast).toHaveBeenCalled());

      expect(
        screen.getByRole('button', { name: 'label.ok' })
      ).toBeInTheDocument();
    });

    // The edit modal's Reject used to resolve straight away, with no comment.
    it("opens the reject's form from the modal's Reject instead of rejecting", async () => {
      const { resolveTask } = require('../../../../rest/tasksAPI');
      await renderWorkflowTask([APPROVE, REJECT]);

      await act(async () => {
        fireEvent.click(screen.getByTestId('workflow-task-action-primary'));
      });
      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'label.reject' }));
      });

      expect(resolveTask).not.toHaveBeenCalled();
      expect(
        screen.queryByRole('button', { name: 'label.reject' })
      ).not.toBeInTheDocument();

      await pressOk();

      expect(resolveTask).not.toHaveBeenCalled();
    });
  });

  it('leads an assigned incident with Resolve, not its return to New', async () => {
    const { useAuth } = require('../../../../hooks/authHooks');
    useAuth.mockReturnValue({ isAdminUser: true });
    const transition = (id: string, label: string, targetStageId: string) => ({
      id,
      label,
      targetStageId,
      targetTaskStatus: TaskEntityStatus.InProgress,
    });

    await act(async () => {
      render(
        <TaskTabNew
          {...mockProps}
          entityType={EntityType.TEST_CASE}
          task={{
            ...MOCK_INCIDENT_TASK,
            workflowStageId: 'assigned',
            availableTransitions: [
              transition('new', 'New', 'new'),
              transition('ack', 'Acknowledge', 'ack'),
              transition('reassign', 'Reassign', 'assigned'),
              transition('resolve', 'Resolve', 'resolved'),
            ],
          }}
        />,
        { wrapper: MemoryRouter }
      );
    });

    expect(
      screen.getByTestId('workflow-task-action-primary')
    ).toHaveTextContent('Resolve');
  });

  const buildAssignees = (count: number) =>
    Array.from({ length: count }, (_, index) => ({
      id: `assignee-${index}`,
      type: 'user',
      name: `assignee-${index}`,
      displayName: `Assignee ${index}`,
      deleted: false,
    }));

  const renderDataAccessTaskWithAssignees = async (assigneeCount: number) => {
    const {
      getResolvedTaskFormSchema,
    } = require('../../../../utils/TaskFormSchemaUtils');
    getResolvedTaskFormSchema.mockResolvedValue({
      name: 'DataAccessTask',
      taskType: TaskEntityType.CustomTask,
      taskCategory: TaskCategory.DataAccess,
      formSchema: {
        type: 'object',
        properties: {
          reason: { type: 'string', title: 'Reason' },
        },
      },
      uiSchema: {},
    });

    const dataAccessTask: Task = {
      ...MOCK_WORKFLOW_TASK,
      category: TaskCategory.DataAccess,
      assignees: buildAssignees(assigneeCount),
    };

    await act(async () => {
      render(<TaskTabNew {...mockProps} task={dataAccessTask} />, {
        wrapper: MemoryRouter,
      });
    });
  };

  it('should not render the show-more toggle when assignees fit the collapsed view', async () => {
    await renderDataAccessTaskWithAssignees(5);

    expect(screen.getByText('label.assignee-plural')).toBeInTheDocument();
    expect(screen.queryByText('label.show-more')).not.toBeInTheDocument();
    expect(screen.queryByText('label.show-less')).not.toBeInTheDocument();
  });

  it('should clamp assignees and toggle the full list via show-more/show-less', async () => {
    await renderDataAccessTaskWithAssignees(8);

    const collapsedChips = screen.getAllByText('ProfilePicture').length;

    expect(screen.getByText('label.show-more')).toBeInTheDocument();
    expect(screen.queryByText('label.show-less')).not.toBeInTheDocument();

    await act(async () => {
      fireEvent.click(screen.getByText('label.show-more'));
    });

    expect(screen.getByText('label.show-less')).toBeInTheDocument();
    expect(screen.queryByText('label.show-more')).not.toBeInTheDocument();
    expect(screen.getAllByText('ProfilePicture').length).toBe(
      collapsedChips + 3
    );

    await act(async () => {
      fireEvent.click(screen.getByText('label.show-less'));
    });

    expect(screen.getByText('label.show-more')).toBeInTheDocument();
    expect(screen.getAllByText('ProfilePicture').length).toBe(collapsedChips);
  });

  const renderDataAccessTaskWithAccessType = async (accessType: AccessType) => {
    const {
      getResolvedTaskFormSchema,
    } = require('../../../../utils/TaskFormSchemaUtils');
    getResolvedTaskFormSchema.mockResolvedValue({
      name: 'DataAccessTask',
      taskType: TaskEntityType.CustomTask,
      taskCategory: TaskCategory.DataAccess,
      formSchema: {
        type: 'object',
        properties: {
          accessType: { type: 'string', title: 'Access Type' },
          columns: {
            type: 'array',
            items: { type: 'string' },
            title: 'Columns Requested',
          },
        },
      },
      uiSchema: { 'ui:order': ['accessType', 'columns'] },
    });

    const dataAccessTask: Task = {
      ...MOCK_WORKFLOW_TASK,
      category: TaskCategory.DataAccess,
      payload: {
        accessType,
        columns: ['sample_data.ecommerce_db.shopify."dim.shop".shop_id'],
      },
    };

    await act(async () => {
      render(<TaskTabNew {...mockProps} task={dataAccessTask} />, {
        wrapper: MemoryRouter,
      });
    });
  };

  it('should render the columns field in the read-only form for column-level access', async () => {
    await renderDataAccessTaskWithAccessType(AccessType.ColumnLevel);

    expect(screen.getByText('Access Type')).toBeInTheDocument();
    expect(screen.getByText('Columns Requested')).toBeInTheDocument();
  });

  it('should hide the columns field in the read-only form for non-column-level access', async () => {
    await renderDataAccessTaskWithAccessType(AccessType.FullAccess);

    expect(screen.getByText('Access Type')).toBeInTheDocument();
    expect(screen.queryByText('Columns Requested')).not.toBeInTheDocument();
  });

  it('resolves workflow-driven tasks using transition ids', async () => {
    const { useAuth } = require('../../../../hooks/authHooks');
    const {
      getResolvedTaskFormSchema,
    } = require('../../../../utils/TaskFormSchemaUtils');
    const { resolveTask } = require('../../../../rest/tasksAPI');

    useAuth.mockReturnValue({ isAdminUser: true });
    getResolvedTaskFormSchema.mockResolvedValueOnce({
      name: 'CustomTask',
      taskType: TaskEntityType.CustomTask,
      taskCategory: TaskCategory.Custom,
      formSchema: {
        type: 'object',
        properties: {},
      },
      uiSchema: {
        'ui:handler': {
          type: 'custom',
        },
        'ui:resolution': {
          mode: 'payload',
        },
      },
    });

    await act(async () => {
      render(<TaskTabNew {...mockProps} task={MOCK_WORKFLOW_TASK} />, {
        wrapper: MemoryRouter,
      });
    });

    await act(async () => {
      fireEvent.click(screen.getByTestId('workflow-task-action-primary'));
    });

    await waitFor(() => {
      expect(resolveTask).toHaveBeenCalledWith(MOCK_WORKFLOW_TASK.id, {
        transitionId: 'startProgress',
        resolutionType: 'Approved',
        comment: undefined,
        newValue: undefined,
        payload: {
          targetField: 'description',
          proposedText: 'Custom description proposal',
          reviewNotes: 'Needs final verification',
        },
      });
    });
  });

  it.each([true, false])(
    'restricts native ontology resolution to assigned reviewers (assigned: %s)',
    async (assigned) => {
      const { useAuth } = require('../../../../hooks/authHooks');
      const { resolveTask } = require('../../../../rest/tasksAPI');
      useAuth.mockReturnValue({ isAdminUser: true });
      const task: Task = {
        ...MOCK_TASK,
        type: TaskEntityType.RequestApproval,
        category: TaskCategory.Approval,
        about: { id: 'release-id', type: 'ontologyRelease' },
        assignees: assigned
          ? [{ id: 'test-user-id', type: 'user', name: 'test-user' }]
          : [],
        ontologyReview: {
          entityId: 'release-id',
          entityVersion: 0.2,
          ontologyId: 'ontology-id',
          author: 'author',
          contentDigest: 'a'.repeat(64),
        },
        payload: { proposedChanges: { description: 'Captured release' } },
        availableTransitions: [
          {
            id: 'approve',
            label: 'Approve',
            resolutionType: TaskResolutionType.Approved,
            targetStageId: 'approved',
            targetTaskStatus: TaskEntityStatus.Approved,
          },
        ],
      };
      (APIClient.get as jest.Mock).mockImplementation(async (path: string) => ({
        data: path.endsWith('/diff')
          ? { data: [], paging: { total: 0 } }
          : { id: 'release-id', version: 0.2, name: 'Release' },
      }));
      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <TaskTabNew {...mockProps} task={task} />
          </MemoryRouter>
        );
      });

      // OpenMetadata has no review panel; the release is reviewed in Collate.
      expect(
        screen.queryByTestId('ontology-review-panel')
      ).not.toBeInTheDocument();

      if (!assigned) {
        expect(
          screen.queryByTestId('workflow-task-action-primary')
        ).not.toBeInTheDocument();
        expect(resolveTask).not.toHaveBeenCalled();

        return;
      }

      await waitFor(() =>
        expect(screen.getByTestId('workflow-task-action-primary')).toBeEnabled()
      );

      await act(async () => {
        fireEvent.click(screen.getByTestId('workflow-task-action-primary'));
      });

      await waitFor(() =>
        expect(resolveTask).toHaveBeenCalledWith(task.id, {
          transitionId: 'approve',
          resolutionType: TaskResolutionType.Approved,
          comment: undefined,
        })
      );
    }
  );

  it('keeps release approval hidden until a review panel reports the release loaded', async () => {
    const { useAuth } = require('../../../../hooks/authHooks');
    useAuth.mockReturnValue({ isAdminUser: true });
    let reportReady: OntologyReviewPanelProps['onReadyChange'] | undefined;
    const ReviewPanel = ({ onReadyChange }: OntologyReviewPanelProps) => {
      reportReady = onReadyChange;

      return <div data-testid="ontology-review-panel" />;
    };
    const getReviewPanel = jest
      .spyOn(ontologyExplorerClassBase, 'getReviewPanel')
      .mockReturnValue(ReviewPanel);
    const task: Task = {
      ...MOCK_TASK,
      type: TaskEntityType.RequestApproval,
      category: TaskCategory.Approval,
      about: { id: 'release-id', type: 'ontologyRelease' },
      assignees: [{ id: 'test-user-id', type: 'user', name: 'test-user' }],
      availableTransitions: [
        {
          id: 'approve',
          label: 'Approve',
          resolutionType: TaskResolutionType.Approved,
          targetStageId: 'approved',
          targetTaskStatus: TaskEntityStatus.Approved,
        },
      ],
    };
    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TaskTabNew {...mockProps} task={task} />
        </MemoryRouter>
      );
    });

    expect(screen.getByTestId('ontology-review-panel')).toBeInTheDocument();
    expect(screen.getByTestId('workflow-task-action-primary')).toBeDisabled();

    act(() => reportReady?.(true));

    expect(screen.getByTestId('workflow-task-action-primary')).toBeEnabled();

    getReviewPanel.mockRestore();
  });

  describe('multi-approver vote', () => {
    const APPROVE_TRANSITION = {
      id: 'approve',
      label: 'Approve',
      resolutionType: TaskResolutionType.Approved,
      targetStageId: 'approved',
      targetTaskStatus: TaskEntityStatus.Approved,
    };

    const STEWARDS = { id: 'stewards-id', type: 'team', name: 'stewards' };
    const OTHER = { id: 'other-id', type: 'user', name: 'other' };

    const renderApproval = async (
      reviewVotes: Task['reviewVotes'],
      availableTransitions: Task['availableTransitions'] = [APPROVE_TRANSITION],
      assignees: Task['assignees'] = [
        { id: 'test-user-id', type: 'user', name: 'test-user' },
        OTHER,
      ]
    ) => {
      const { useAuth } = require('../../../../hooks/authHooks');
      useAuth.mockReturnValue({ isAdminUser: false });
      const task: Task = {
        ...MOCK_TASK,
        type: TaskEntityType.RequestApproval,
        category: TaskCategory.Approval,
        about: { id: 'dp-id', type: 'dataProduct' },
        workflowStageId: 'review',
        assignees,
        availableTransitions,
        reviewVotes,
      };
      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <TaskTabNew {...mockProps} task={task} />
          </MemoryRouter>
        );
      });
    };

    const vote = (stage: string) => ({
      voter: { id: 'test-user-id', type: 'user', name: 'test-user' },
      assignee: { id: 'test-user-id', type: 'user', name: 'test-user' },
      decision: ReviewVoteDecision.Approved,
      stage,
      timestamp: 1,
    });

    it('offers Approve to an assignee who has not voted in this stage', async () => {
      await renderApproval([vote('draft')]);

      expect(
        screen.getByTestId('workflow-task-action-primary')
      ).toBeInTheDocument();
      expect(screen.queryByTestId('task-review-votes')).not.toBeInTheDocument();
    });

    it("keeps the stage's other transitions for a team member who voted", async () => {
      const {
        useApplicationStore,
      } = require('../../../../hooks/useApplicationStore');
      useApplicationStore.mockImplementation(() => ({
        currentUser: {
          id: 'test-user-id',
          name: 'test-user',
          teams: [STEWARDS],
        },
      }));
      await renderApproval(
        [vote('review')],
        [
          APPROVE_TRANSITION,
          {
            id: 'reassign',
            label: 'Reassign',
            targetStageId: 'assigned',
            targetTaskStatus: TaskEntityStatus.Open,
          },
        ],
        // A team entry survives the vote; only the voter's own entry is dropped.
        [STEWARDS, OTHER]
      );

      expect(
        screen.getByTestId('workflow-task-action-primary')
      ).toHaveTextContent('Reassign');

      useApplicationStore.mockImplementation(() => ({
        currentUser: { id: 'test-user-id', name: 'test-user', teams: [] },
      }));
    });

    describe('batch approval', () => {
      const REASSIGN = {
        id: 'reassign',
        label: 'Reassign',
        targetStageId: 'assigned',
        targetTaskStatus: TaskEntityStatus.Open,
      };

      const renderBatch = async (
        availableTransitions: Task['availableTransitions']
      ) => {
        const { useAuth } = require('../../../../hooks/authHooks');
        useAuth.mockReturnValue({ isAdminUser: false });
        await act(async () => {
          renderWithQueryClient(
            <MemoryRouter>
              <TaskTabNew
                {...mockProps}
                task={{
                  ...MOCK_TASK,
                  type: TaskEntityType.BatchApproval,
                  category: TaskCategory.Approval,
                  about: { id: 'wf-id', type: 'workflowDefinition' },
                  assignees: [
                    { id: 'test-user-id', type: 'user', name: 'test-user' },
                  ],
                  availableTransitions,
                }}
              />
            </MemoryRouter>
          );
        });
      };

      // Its items are decided one by one in the inbox, so the task tab must
      // never approve or reject the whole batch.
      it('keeps only the non-decision transitions', async () => {
        await renderBatch([APPROVE_TRANSITION, REASSIGN]);

        expect(
          screen.getByTestId('workflow-task-action-primary')
        ).toHaveTextContent('Reassign');
      });

      it('offers no whole-task action at all when only decisions remain', async () => {
        await renderBatch([APPROVE_TRANSITION]);

        expect(
          screen.queryByTestId('workflow-task-action-primary')
        ).not.toBeInTheDocument();
        expect(
          screen.queryByTestId('edit-accept-task-dropdown')
        ).not.toBeInTheDocument();
      });

      it('never falls back to the legacy accept action without transitions', async () => {
        await renderBatch([]);

        expect(
          screen.queryByTestId('edit-accept-task-dropdown')
        ).not.toBeInTheDocument();
        expect(
          screen.queryByTestId('workflow-task-action-primary')
        ).not.toBeInTheDocument();
      });
    });

    it('shows the counted vote instead of Approve once the assignee voted', async () => {
      // The server drops the voter's own assignee entry after a non-final vote.
      await renderApproval([vote('review')], [APPROVE_TRANSITION], [OTHER]);

      expect(
        screen.queryByTestId('workflow-task-action-primary')
      ).not.toBeInTheDocument();
      expect(screen.getByTestId('task-review-votes')).toHaveTextContent(
        'message.user-approved-task'
      );
      expect(
        screen.getByTestId('task-review-votes-waiting')
      ).toBeInTheDocument();
    });
  });

  it('does not fall back to legacy approval while a native workflow is starting', async () => {
    const { useAuth } = require('../../../../hooks/authHooks');
    useAuth.mockReturnValue({ isAdminUser: true });
    const task: Task = {
      ...MOCK_TASK,
      type: TaskEntityType.RequestApproval,
      category: TaskCategory.Approval,
      about: { id: 'release-id', type: 'ontologyRelease' },
      availableTransitions: [],
    };
    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <TaskTabNew {...mockProps} task={task} />
        </MemoryRouter>
      );
    });

    expect(screen.queryByTestId('task-cta-buttons')).not.toBeInTheDocument();
  });

  describe('task comments', () => {
    // The card re-renders, so assert against the props it was last handed rather
    // than a render count.
    const lastCommentCardProps = () =>
      mockCommentCardProps[mockCommentCardProps.length - 1];

    const MOCK_TASK_WITH_COMMENT: Task = {
      ...MOCK_TASK,
      comments: [
        {
          id: 'comment-1',
          message: 'A comment on the incident',
          createdAt: 1735732800000,
          author: { id: 'user-1', type: 'user', name: 'alice' },
        },
      ],
    };

    const renderWithComment = async () => {
      await act(async () => {
        render(<TaskTabNew {...mockProps} task={MOCK_TASK_WITH_COMMENT} />, {
          wrapper: MemoryRouter,
        });
      });
    };

    it('should pass the comment through to the card', async () => {
      await renderWithComment();

      expect(lastCommentCardProps()).toEqual(
        expect.objectContaining({
          reply: expect.objectContaining({
            author: expect.objectContaining({ name: 'alice' }),
            createdAt: 1735732800000,
            message: 'A comment on the incident',
          }),
        })
      );
    });

    it('should deny edit and delete to a non-author, non-admin user', async () => {
      await renderWithComment();

      expect(lastCommentCardProps()).toEqual(
        expect.objectContaining({ canDelete: false, canEdit: false })
      );
    });

    it('should let an admin delete but not edit someone elses comment', async () => {
      const {
        useApplicationStore,
      } = require('../../../../hooks/useApplicationStore');
      useApplicationStore.mockReturnValue({
        currentUser: {
          id: 'admin-id',
          name: 'an-admin',
          isAdmin: true,
          teams: [],
        },
      });

      await renderWithComment();

      expect(lastCommentCardProps()).toEqual(
        expect.objectContaining({ canDelete: true, canEdit: false })
      );
    });

    it('should omit onReaction so the card hides its reactions footer', async () => {
      await renderWithComment();

      expect(lastCommentCardProps().onReaction).toBeUndefined();
    });

    it('should delete the comment and refetch the thread', async () => {
      const { deleteTaskComment } = require('../../../../rest/tasksAPI');
      await renderWithComment();

      mockFetchUpdatedTask.mockClear();

      await act(async () => {
        await (lastCommentCardProps().onDelete as () => Promise<void>)();
      });

      expect(deleteTaskComment).toHaveBeenCalledWith(
        MOCK_TASK_WITH_COMMENT.id,
        'comment-1'
      );
      expect(mockFetchUpdatedTask).toHaveBeenCalledWith(
        MOCK_TASK_WITH_COMMENT.id
      );
    });

    it('should toast and rethrow when deleting the comment fails', async () => {
      const { deleteTaskComment } = require('../../../../rest/tasksAPI');
      const failure = new Error('nope');
      deleteTaskComment.mockRejectedValueOnce(failure);
      await renderWithComment();

      // Rethrown on purpose: the card keeps its confirmation open only if the
      // callback it awaited actually rejects.
      await expect(
        (lastCommentCardProps().onDelete as () => Promise<void>)()
      ).rejects.toThrow('nope');

      expect(mockShowErrorToast).toHaveBeenCalledWith(failure);
    });

    it('should toast and rethrow when editing the comment fails', async () => {
      const { editTaskComment } = require('../../../../rest/tasksAPI');
      const failure = new Error('nope');
      editTaskComment.mockRejectedValueOnce(failure);
      await renderWithComment();

      await expect(
        (lastCommentCardProps().onEdit as (m: string) => Promise<void>)('x')
      ).rejects.toThrow('nope');

      expect(mockShowErrorToast).toHaveBeenCalledWith(failure);
    });

    it('should edit the comment and refetch the thread', async () => {
      const { editTaskComment } = require('../../../../rest/tasksAPI');
      await renderWithComment();

      mockFetchUpdatedTask.mockClear();

      await act(async () => {
        await (
          lastCommentCardProps().onEdit as (message: string) => Promise<void>
        )('an edited comment');
      });

      expect(editTaskComment).toHaveBeenCalledWith(
        MOCK_TASK_WITH_COMMENT.id,
        'comment-1',
        'an edited comment'
      );
      expect(mockFetchUpdatedTask).toHaveBeenCalledWith(
        MOCK_TASK_WITH_COMMENT.id
      );
    });
  });
});

describe('TaskTabNew resolving a workflow task with a form', () => {
  const CONSTRAINT = '{"constraintType":"UNIQUE","columns":["name"]}';
  const transition = (id: 'approve' | 'reject', extra = {}) => ({
    id,
    label: id === 'approve' ? 'Approve' : 'Reject',
    resolutionType:
      id === 'approve'
        ? TaskResolutionType.Approved
        : TaskResolutionType.Rejected,
    targetStageId: id,
    targetTaskStatus:
      id === 'approve' ? TaskEntityStatus.Approved : TaskEntityStatus.Rejected,
    requiresComment: true,
    ...extra,
  });
  const suggestion = (suggestionType: string, payload: object): Task => ({
    ...MOCK_WORKFLOW_TASK,
    type: TaskEntityType.Suggestion,
    category: TaskCategory.MetadataUpdate,
    payload: { suggestionType, ...payload } as Task['payload'],
  });
  const constraintTask = (id: 'approve' | 'reject', extra = {}) => ({
    ...suggestion('TableConstraint', {
      fieldPath: 'tableConstraints',
      suggestedValue: CONSTRAINT,
    }),
    availableTransitions: [transition(id, extra)],
  });
  const formSchema = (
    properties: Record<string, unknown>,
    transitionForms?: Record<string, unknown>
  ) => ({
    name: 'TableConstraintSuggestion',
    taskType: TaskEntityType.Suggestion,
    taskCategory: TaskCategory.MetadataUpdate,
    formSchema: { type: 'object', properties },
    uiSchema: {},
    transitionForms,
  });

  const submit = async (
    task: Task,
    schema: ReturnType<typeof formSchema>,
    filled: Record<string, unknown>
  ) => {
    const { useAuth } = require('../../../../hooks/authHooks');
    const {
      getResolvedTaskFormSchema,
    } = require('../../../../utils/TaskFormSchemaUtils');
    const { resolveTask } = require('../../../../rest/tasksAPI');

    useAuth.mockReturnValue({ isAdminUser: true });
    getResolvedTaskFormSchema.mockResolvedValue(schema);
    mockFilledPayload = filled;
    await act(async () => {
      render(<TaskTabNew {...mockProps} task={task} />, {
        wrapper: MemoryRouter,
      });
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('workflow-task-action-primary'));
    });
    await act(async () => {
      const fillButtons = await screen.findAllByTestId('fill-payload');
      fireEvent.click(fillButtons[fillButtons.length - 1]);
    });
    await act(async () => {
      fireEvent.click(screen.getByText('label.ok'));
    });

    return resolveTask as jest.Mock;
  };

  afterEach(() => {
    mockFilledPayload = undefined;
  });

  it('rejects a constraint suggestion with a comment sent once and no payload', async () => {
    const resolveTask = await submit(
      constraintTask('reject'),
      formSchema({ suggestedValue: { type: 'string' } }),
      {
        fieldPath: 'tableConstraints',
        suggestedValue: CONSTRAINT,
        newDescription: 'a default',
        comment: 'Not unique',
      }
    );

    await waitFor(() => expect(resolveTask).toHaveBeenCalledTimes(1));
    const [, body] = resolveTask.mock.calls[0];

    expect(body).toEqual({
      transitionId: 'reject',
      resolutionType: 'Rejected',
      comment: 'Not unique',
      newValue: CONSTRAINT,
    });
    expect(body.payload).toBeUndefined();
  });

  it('approves a constraint suggestion with a comment and only the keys its form declares', async () => {
    const resolveTask = await submit(
      constraintTask('approve', { formRef: 'approveForm' }),
      formSchema(
        { suggestedValue: { type: 'string' } },
        {
          approveForm: {
            formSchema: {
              type: 'object',
              properties: { reasoning: { type: 'string' } },
            },
          },
        }
      ),
      {
        fieldPath: 'tableConstraints',
        suggestedValue: CONSTRAINT,
        reasoning: 'Checked',
        newDescription: 'a default',
        comment: 'Looks right',
      }
    );

    await waitFor(() => expect(resolveTask).toHaveBeenCalledTimes(1));

    expect(resolveTask).toHaveBeenCalledWith(MOCK_WORKFLOW_TASK.id, {
      transitionId: 'approve',
      resolutionType: 'Approved',
      comment: 'Looks right',
      newValue: CONSTRAINT,
      payload: { reasoning: 'Checked' },
    });
  });

  it('keeps a comment in the payload when the transition form declares it', async () => {
    const resolveTask = await submit(
      constraintTask('reject', { formRef: 'rejectForm' }),
      formSchema(
        {},
        {
          rejectForm: {
            formSchema: {
              type: 'object',
              properties: {
                comment: { type: 'string' },
                reasoning: { type: 'string' },
              },
            },
          },
        }
      ),
      { comment: 'Not unique', reasoning: 'Seen', suggestedValue: CONSTRAINT }
    );

    await waitFor(() => expect(resolveTask).toHaveBeenCalledTimes(1));

    expect(resolveTask).toHaveBeenCalledWith(MOCK_WORKFLOW_TASK.id, {
      transitionId: 'reject',
      resolutionType: 'Rejected',
      comment: 'Not unique',
      newValue: CONSTRAINT,
      payload: { comment: 'Not unique', reasoning: 'Seen' },
    });
  });

  it.each([
    [
      'a description suggestion',
      suggestion('Description', {
        fieldPath: 'description',
        suggestedValue: 'A new description',
      }),
    ],
    [
      'a tag suggestion',
      suggestion('Tag', {
        fieldPath: 'columns.id.tags',
        suggestedValue: '[]',
      }),
    ],
  ])('sends %s the whole form data, as before', async (_name, base) => {
    const filled = {
      fieldPath: 'x',
      suggestedValue: 'filled',
      newDescription: 'a default',
      comment: 'Fine',
    };
    const resolveTask = await submit(
      { ...base, availableTransitions: [transition('reject')] },
      formSchema({ suggestedValue: { type: 'string' } }),
      filled
    );

    await waitFor(() => expect(resolveTask).toHaveBeenCalledTimes(1));

    expect(resolveTask).toHaveBeenCalledWith(MOCK_WORKFLOW_TASK.id, {
      transitionId: 'reject',
      resolutionType: 'Rejected',
      comment: 'Fine',
      newValue: expect.anything(),
      payload: filled,
    });
  });

  describe('with no transition to take', () => {
    const noTransitions = (): Task => ({
      ...suggestion('TableConstraint', {
        fieldPath: 'tableConstraints',
        suggestedValue: CONSTRAINT,
      }),
      status: TaskEntityStatus.Open,
      availableTransitions: [],
    });

    const renderWithNoTransitions = async () => {
      const { useAuth } = require('../../../../hooks/authHooks');
      const {
        getResolvedTaskFormSchema,
      } = require('../../../../utils/TaskFormSchemaUtils');

      useAuth.mockReturnValue({ isAdminUser: true });
      getResolvedTaskFormSchema.mockResolvedValue(
        formSchema({ suggestedValue: { type: 'string' } })
      );
      await act(async () => {
        render(<TaskTabNew {...mockProps} task={noTransitions()} />, {
          wrapper: MemoryRouter,
        });
      });
    };

    it('resolves a constraint suggestion through the resolve action with only the keys its form declares', async () => {
      const { resolveTask } = require('../../../../rest/tasksAPI');
      await renderWithNoTransitions();

      await act(async () => {
        fireEvent.click(screen.getByTestId('edit-accept-task-action-primary'));
      });

      await waitFor(() => expect(resolveTask).toHaveBeenCalledTimes(1));

      expect(resolveTask).toHaveBeenCalledWith(MOCK_WORKFLOW_TASK.id, {
        resolutionType: 'Approved',
        newValue: CONSTRAINT,
        payload: { suggestedValue: CONSTRAINT },
      });
    });

    it('resolves a constraint suggestion through the edit modal with only the keys its form declares', async () => {
      const { resolveTask } = require('../../../../rest/tasksAPI');
      mockFilledPayload = {
        fieldPath: 'tableConstraints',
        suggestedValue: CONSTRAINT,
        newDescription: 'a default',
      };
      await renderWithNoTransitions();

      const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
      await user.click(screen.getByTestId('edit-accept-task-action-trigger'));
      await user.click(await screen.findByTestId('task-action-menu-item-edit'));
      await act(async () => {
        const fillButtons = await screen.findAllByTestId('fill-payload');
        fireEvent.click(fillButtons[fillButtons.length - 1]);
      });
      await act(async () => {
        fireEvent.click(screen.getByText('label.ok'));
      });

      await waitFor(() => expect(resolveTask).toHaveBeenCalledTimes(1));

      expect(resolveTask).toHaveBeenCalledWith(MOCK_WORKFLOW_TASK.id, {
        resolutionType: 'Approved',
        newValue: CONSTRAINT,
        payload: { suggestedValue: CONSTRAINT },
      });
    });
  });
});
