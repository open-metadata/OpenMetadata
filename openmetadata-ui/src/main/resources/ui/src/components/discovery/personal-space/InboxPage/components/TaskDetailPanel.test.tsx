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

import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { ComponentProps, ComponentType, ReactNode } from 'react';
import { OperationPermission } from '../../../../../context/PermissionProvider/PermissionProvider.interface';
import { Task } from '../../../../../generated/entity/tasks/task';
import { queryClient } from '../../../../../queryClient';
import APIClient from '../../../../../rest/axiosClient';
import {
  renderWithQueryClient,
  runQueryNotificationsSynchronously,
} from '../../../../../test/unit/test-utils';
import { getDerivedPermissionFlags } from '../../../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../../../utils/PermissionsUtils';

jest.mock('../../../../../rest/axiosClient', () => ({ get: jest.fn() }));
runQueryNotificationsSynchronously();

// Stable like the real client, so effects keyed on it do not re-run per render.
const mockQueryClient = { invalidateQueries: jest.fn() };

jest.mock('@tanstack/react-query', () => ({
  ...jest.requireActual('@tanstack/react-query'),
  useQueryClient: () => mockQueryClient,
}));

const mockGetTaskById = jest.fn();
const mockResolveTask = jest.fn();
const mockAddComment = jest.fn();
const mockSetEditorContent = jest.fn();
const mockEditComment = jest.fn();
const mockDeleteComment = jest.fn();
const mockShowErrorToast = jest.fn();
const mockGetEntityPermission = jest.fn();
const mockGetResolvedTaskFormSchema = jest.fn();

let mockCurrentUser: {
  id?: string;
  name?: string;
  isAdmin?: boolean;
  teams?: { id: string; type: string }[];
} = {
  name: 'bob',
};

// `TASK_ENTITY_TYPES` is built by indexing the `tasksAPI` enum mocked above, so
// stub the map directly rather than re-declaring every enum member.
// Clamping and its tooltip have their own suite; render the text as is.
jest.mock('./ClampedText', () => ({
  __esModule: true,
  default: ({ children }: { children: ReactNode }) => <>{children}</>,
}));

jest.mock('constants/Task.constant', () => ({
  INCIDENT_TASK_TYPES: new Set(['IncidentResolution', 'TestCaseResolution']),
  TASK_ENTITY_TYPES: {
    RequestApproval: 'message.request-approval-message',
    GlossaryApproval: 'message.request-approval-message',
    DataAccessRequest: 'message.data-access-request-message',
  },
}));

jest.mock('rest/tasksAPI', () => ({
  TaskEntityStatus: jest.requireActual('generated/entity/tasks/task')
    .TaskStatus,
  TaskEntityType: jest.requireActual('generated/entity/tasks/task').TaskType,
  getTask: (...args: unknown[]) => mockGetTaskById(...args),
  resolveTask: (...args: unknown[]) => mockResolveTask(...args),
  addTaskComment: (...a: unknown[]) => mockAddComment(...a),
  editTaskComment: (...a: unknown[]) => mockEditComment(...a),
  deleteTaskComment: (...a: unknown[]) => mockDeleteComment(...a),
  TaskResolutionType: {
    Approved: 'Approved',
    AutoApproved: 'AutoApproved',
    Rejected: 'Rejected',
    AutoRejected: 'AutoRejected',
  },
}));

// Boundary stub keeping the two behaviours the legacy resolve body depends on:
// approval tasks resolve to a sentinel, suggestion tasks to the applied value.
jest.mock('utils/TaskFormSchemaUtils', () => ({
  getResolvedTaskFormSchema: (...a: unknown[]) =>
    mockGetResolvedTaskFormSchema(...a),
  applyTaskFormSchemaDefaults: (payload: Record<string, unknown>) => payload,
  getEditableTaskPayload: (task: { payload?: Record<string, unknown> }) =>
    task.payload ?? {},
  getTaskFormHandlerConfig: (task: { type?: string }) =>
    task.type === 'DescriptionUpdate'
      ? { type: 'descriptionUpdate', valueField: 'newDescription' }
      : {
          type: 'approval',
          approvedValue: 'approved',
          rejectedValue: 'rejected',
        },
  getTaskResolutionNewValue: (
    _task: unknown,
    payload: Record<string, unknown>
  ) => payload.newDescription,
  shouldRequireTaskResolutionValue: () => false,
  getTaskTransitionFormSchema: jest.requireActual('utils/TaskFormSchemaUtils')
    .getTaskTransitionFormSchema,
  getTaskTransitionUiSchema: jest.requireActual('utils/TaskFormSchemaUtils')
    .getTaskTransitionUiSchema,
  hasRequiredTaskFormFields: jest.requireActual('utils/TaskFormSchemaUtils')
    .hasRequiredTaskFormFields,
}));

jest.mock('hooks/useApplicationStore', () => ({
  useApplicationStore: () => ({ currentUser: mockCurrentUser }),
}));

jest.mock('context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: () => ({
    getEntityPermission: mockGetEntityPermission,
  }),
}));

jest.mock('utils/FeedUtilsPure', () => ({
  MarkdownToHTMLConverter: { makeHtml: (m: string) => m },
  getFrontEndFormat: (m: string) => m,
  getFeedChangeFieldLabel: () => undefined,
}));

jest.mock('components/common/DeleteModal/DeleteModal', () => ({
  __esModule: true,
  default: ({ open, onDelete }: { open: boolean; onDelete: () => void }) =>
    open ? (
      <button data-testid="confirm-delete-task-comment" onClick={onDelete}>
        delete
      </button>
    ) : null,
}));

jest.mock('utils/ToastUtils', () => ({
  showErrorToast: (...args: unknown[]) => mockShowErrorToast(...args),
}));

// Tag the fallback so tests assert the permission-aware message reaches the toast.
jest.mock('utils/StringUtils', () => ({
  ...jest.requireActual('utils/StringUtils'),
  getPermissionErrorText: jest.fn(
    (_error: unknown, fallback: string) => `perm:${fallback}`
  ),
}));

jest.mock(
  'components/common/UserTeamSelectableList/UserTeamSelectableList.component',
  () => ({
    UserTeamSelectableList: ({
      children,
      onUpdate,
    }: {
      children?: ReactNode;
      onUpdate: (...args: unknown[]) => void;
    }) => (
      <div data-testid="user-team-picker">
        <button
          aria-label="picker-save"
          data-testid="picker-save"
          onClick={() =>
            onUpdate([
              {
                id: 'u2',
                type: 'user',
                name: 'bob',
                displayName: 'Bob',
                href: 'http://x/u2',
              },
            ])
          }
        />
        <button
          aria-label="picker-save-empty"
          data-testid="picker-save-empty"
          onClick={() => onUpdate([])}
        />
        {children}
      </div>
    ),
  })
);

// Spread the real module: the status badge pulls in `inbox.utils`, whose
// profiler constants need the day helpers at import time.
jest.mock('utils/date-time/DateTimeUtils', () => ({
  ...jest.requireActual('utils/date-time/DateTimeUtils'),
  getRelativeTime: (ts: number) => `time-${ts}`,
}));

jest.mock('utils/EntityNameUtils', () => ({
  getEntityName: (ref: { name?: string }) => ref?.name ?? '',
}));

const mockGetContributions = jest.fn().mockReturnValue([]);
// The provider holds one ExtensionPointRegistry instance for the app lifecycle
// and mutates it in place when plugins register, so the registry's identity
// never changes. Mirror that with a single stable object so a memo keyed on
// the registry cannot accidentally recompute per render and hide the
// stale-lookup bug — the bug only shows when the singleton's identity is fixed
// across renders, as it is in production.
const stableExtensionRegistry = { getContributions: mockGetContributions };
// The provider hands out a new `getContributions` wrapper each time plugins
// register (its `contributionsVersion` bump); tests reassign this object to
// simulate that bump — the new `getContributions` arrow gets a fresh identity,
// exactly as the real wrapper does after registration.
let mockApplicationsProvider = {
  extensionRegistry: stableExtensionRegistry,
  getContributions: (id: string) => mockGetContributions(id),
  contributionsReady: true,
};

jest.mock(
  'components/Settings/Applications/ApplicationsProvider/ApplicationsProvider',
  () => ({
    useApplicationsProvider: () => mockApplicationsProvider,
  })
);

// Expose what a plugin contribution changes: the stat tiles it supplies, and
// the summary rows and callout its describe() merges in.
jest.mock('./TaskAssetCard', () => ({
  __esModule: true,
  default: ({ StatTiles }: { StatTiles?: ComponentType }) => (
    <div data-testid="task-asset-card">{StatTiles && <StatTiles />}</div>
  ),
}));

// Its evidence fetch is covered by TaskAgentEvidence.test.tsx, and the panel showing it by
// test/browser/tasks/TaskAgentEvidence.browser.test.tsx.
jest.mock('./TaskAgentEvidence', () => ({
  __esModule: true,
  default: () => <div data-testid="task-agent-evidence" />,
}));

jest.mock('./TaskDetailSummary', () => ({
  __esModule: true,
  default: ({
    rows,
    callout,
  }: {
    rows: { key: string }[];
    callout?: { label: string };
  }) => (
    <div
      data-callout={callout?.label}
      data-rows={rows.map((row) => row.key).join(',')}
      data-testid="task-detail-summary"
    />
  ),
}));

let mockAbout: Record<string, unknown> | undefined;
jest.mock('./BatchApprovalItems', () => ({
  __esModule: true,
  default: ({
    canDecide,
    task,
  }: {
    canDecide: boolean;
    task: { id: string };
  }) => (
    <div
      data-can-decide={String(canDecide)}
      data-task-id={task.id}
      data-testid="batch-approval-items"
    />
  ),
}));

jest.mock('../useTaskAboutEntity', () => ({
  TASK_ABOUT_ENTITY_QUERY_KEY: 'about-entity',
  useTaskAboutEntity: () => ({ about: mockAbout, isLoading: false }),
}));

// The viewer's permissions on the incident's test case and table, by resource.
let mockEntityPermissions: Record<string, Partial<OperationPermission>> = {};
const mockUseEntityPermissions = jest.fn(
  (resource: string, _fqn: string, options?: { enabled?: boolean }) => {
    const permissions = {
      ...DEFAULT_ENTITY_PERMISSION,
      ...(options?.enabled === false ? {} : mockEntityPermissions[resource]),
    };

    return {
      permissions,
      isLoading: false,
      error: null,
      refresh: jest.fn(),
      ...getDerivedPermissionFlags(permissions, false),
    };
  }
);

jest.mock('hooks/useEntityPermissions/useEntityPermissions', () => ({
  useEntityPermissions: (
    ...args: Parameters<typeof mockUseEntityPermissions>
  ) => mockUseEntityPermissions(...args),
}));

jest.mock('./TaskActionCommentModal', () => ({
  __esModule: true,
  default: ({
    open,
    showRootCause,
    onConfirm,
    onCancel,
  }: {
    open?: boolean;
    showRootCause?: boolean;
    onConfirm: (...args: unknown[]) => void;
    onCancel?: (...args: unknown[]) => void;
  }) =>
    open ? (
      <div data-testid="comment-modal">
        {showRootCause && <span data-testid="modal-root-cause" />}
        <button
          aria-label="modal-confirm"
          data-testid="modal-confirm"
          onClick={() => onConfirm({ comment: 'a comment' })}
        />
        <button
          aria-label="modal-confirm-with-root-cause"
          data-testid="modal-confirm-with-root-cause"
          onClick={() =>
            onConfirm({ comment: 'a comment', rootCause: 'FalsePositive' })
          }
        />
        <button
          aria-label="modal-cancel"
          data-testid="modal-cancel"
          onClick={onCancel}
        />
      </div>
    ) : null,
}));

// The transition form modal is exercised through its onConfirm payload; the
// real `TaskPayloadSchemaFields` form has its own suite, so stub the modal to a
// confirm button that emits the form payload the test wants to send.
const mockFormConfirmPayload = jest.fn();
jest.mock('./TaskTransitionFormModal', () => ({
  __esModule: true,
  default: ({
    open,
    title,
    actionLabel,
    onConfirm,
    onCancel,
  }: {
    open?: boolean;
    title?: string;
    actionLabel?: string;
    onConfirm: (payload: unknown) => void;
    onCancel?: (...args: unknown[]) => void;
  }) =>
    open ? (
      <div data-testid="transition-form-modal">
        <span data-testid="transition-form-title">{title}</span>
        <span data-testid="transition-form-action-label">{actionLabel}</span>
        <button
          aria-label="transition-form-confirm"
          data-testid="transition-form-confirm"
          onClick={() => onConfirm(mockFormConfirmPayload())}
        />
        <button
          aria-label="transition-form-cancel"
          data-testid="transition-form-cancel"
          onClick={onCancel}
        />
      </div>
    ) : null,
}));

jest.mock('./TaskActivityTimeline', () => ({
  __esModule: true,
  default: () => <div data-testid="task-activity-timeline" />,
}));

jest.mock(
  'components/ActivityFeed/ActivityFeedEditor/ActivityFeedEditorNew',
  () => {
    const { forwardRef, useImperativeHandle } = jest.requireActual('react');

    return {
      __esModule: true,
      default: forwardRef(
        (
          { onSave }: { onSave?: (m: string) => void },
          ref: React.Ref<unknown>
        ) => {
          useImperativeHandle(ref, () => ({
            getEditorContent: () => '',
            clearEditorContent: jest.fn(),
            setEditorContent: mockSetEditorContent,
          }));

          return (
            <button
              data-testid="comment-editor"
              onClick={() => onSave?.('edited')}>
              editor
            </button>
          );
        }
      ),
    };
  }
);

jest.mock('components/common/Loader/Loader', () => ({
  __esModule: true,
  default: () => <div data-testid="loader" />,
}));

jest.mock('components/common/ProfilePicture/ProfilePicture', () => ({
  __esModule: true,
  default: ({ isAgent }: { isAgent?: boolean }) =>
    isAgent ? <span data-testid="agent-avatar" /> : <div />,
}));

jest.mock('components/common/RichTextEditor/RichTextEditorPreviewerV1', () => ({
  __esModule: true,
  default: () => <div />,
}));

jest.mock('@openmetadata/ui-core-components', () => ({
  Alert: jest.requireActual('@openmetadata/ui-core-components').Alert,
  Dot: () => <span />,
  BadgeWithDot: ({
    children,
    color,
    'data-testid': testId,
  }: {
    children?: ReactNode;
    color?: string;
    'data-testid'?: string;
  }) => (
    <span data-color={color} data-testid={testId}>
      {children}
    </span>
  ),
  Dropdown: {
    Root: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
    Popover: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
    Menu: ({
      children,
      onAction,
    }: {
      children?: ReactNode;
      onAction?: (key: string) => void;
    }) => (
      <div data-onaction={Boolean(onAction)} role="menu">
        {children}
      </div>
    ),
    Item: ({
      children,
      'data-testid': testId,
    }: {
      children?: ReactNode;
      'data-testid'?: string;
    }) => <div data-testid={testId}>{children}</div>,
  },
  Badge: ({
    children,
    color,
    'data-testid': testId,
  }: {
    children?: ReactNode;
    color?: string;
    'data-testid'?: string;
  }) => (
    <span data-color={color} data-testid={testId}>
      {children}
    </span>
  ),
  Box: ({
    children,
    onMouseEnter,
    onMouseLeave,
    ...rest
  }: {
    children?: ReactNode;
    onMouseEnter?: () => void;
    onMouseLeave?: () => void;
    'data-testid'?: string;
  }) => (
    <div
      data-testid={rest['data-testid']}
      role="presentation"
      onMouseEnter={onMouseEnter}
      onMouseLeave={onMouseLeave}>
      {children}
    </div>
  ),
  Skeleton: () => <div data-testid="skeleton" />,
  Button: ({
    children,
    onClick,
    onPress,
    isDisabled,
    'data-testid': testId,
  }: {
    children?: ReactNode;
    onClick?: (...args: unknown[]) => void;
    onPress?: (...args: unknown[]) => void;
    isDisabled?: boolean;
    'data-testid'?: string;
  }) => (
    <button
      data-testid={testId}
      disabled={isDisabled}
      onClick={onClick ?? onPress}>
      {children}
    </button>
  ),
  Typography: ({
    children,
    'data-testid': testId,
  }: {
    children?: ReactNode;
    'data-testid'?: string;
  }) => <span data-testid={testId}>{children}</span>,
  EmptyPlaceholder: ({
    title,
    description,
    actions,
    'data-testid': testId,
  }: {
    title?: ReactNode;
    description?: ReactNode;
    actions?: { key: string; label: ReactNode; onPress?: () => void }[];
    'data-testid'?: string;
  }) => (
    <div data-testid={testId}>
      <span>{title}</span>
      <span>{description}</span>
      {actions?.map(({ key, label, onPress }) => (
        <button key={key} onClick={onPress}>
          {label}
        </button>
      ))}
    </div>
  ),
  Tabs: Object.assign(
    ({ children }: { children?: ReactNode }) => <div>{children}</div>,
    {
      List: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
      Item: ({ label }: { label?: ReactNode }) => <span>{label}</span>,
      Panel: ({ children }: { children?: ReactNode }) => <div>{children}</div>,
    }
  ),
}));

jest.mock(
  '@openmetadata/ui-core-components/icons',
  () =>
    new Proxy(
      {},
      {
        get: (_target, name: string) =>
          name === '__esModule'
            ? false
            : (props: ComponentProps<'span'>) => <span {...props} />,
      }
    )
);

const mockT = jest.fn((key: string) => key);

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: mockT }),
}));

jest.mock('react-router-dom', () => ({
  Link: ({
    children,
    className,
    to,
    'data-testid': testId,
  }: {
    children?: ReactNode;
    className?: string;
    to?: string;
    'data-testid'?: string;
  }) => (
    <a className={className} data-testid={testId} href={to}>
      {children}
    </a>
  ),
}));

// Boundary stub for the routing layer: the panel only cares that a task with an
// about-entity links to it, and that an incident falls back to its test case.
jest.mock('utils/TaskNavigationUtils', () => ({
  ...jest.requireActual('utils/TaskNavigationUtils'),
  getTaskAboutPath: (
    task: { about?: { type?: string; fullyQualifiedName?: string } },
    incidentTestCaseFqn: string
  ) => {
    if (task.about?.fullyQualifiedName) {
      return `/${task.about?.type}/${task.about?.fullyQualifiedName}/activity_feed/tasks`;
    }

    return incidentTestCaseFqn.includes('.')
      ? `/test-case/${incidentTestCaseFqn}/issues`
      : '';
  },
}));

// Spread the real enums: the tier lookup behind the asset context reaches
// `TabSpecificField` at import time, which a bare stub would leave undefined.
jest.mock('enums/entity.enum', () => ({
  ...jest.requireActual('enums/entity.enum'),
  EntityType: { TEST_CASE: 'testCase' },
  EntityTabs: { ACTIVITY_FEED: 'activity_feed' },
}));

jest.mock(
  'components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.interface',
  () => ({
    ActivityFeedTabs: { TASKS: 'tasks' },
  })
);

jest.mock('pages/IncidentManager/IncidentManager.interface', () => ({
  TestCasePageTabs: { ISSUES: 'issues' },
}));

import TaskDetailPanel from './TaskDetailPanel';

const TASK = {
  id: 'task-1',
  taskId: '42',
  name: 'DAR-001',
  displayName: 'Access to Sales Table',
  status: 'Open',
  createdAt: 1000,
  createdBy: { id: 'u1', name: 'alice' },
  availableTransitions: [
    { id: 'approve', label: 'label.approve', resolutionType: 'Approved' },
    { id: 'reject', label: 'label.reject', resolutionType: 'Rejected' },
  ],
  comments: [],
};

// An approved access request stays open awaiting its grant, so its next
// transitions stay actionable; any other approved task is closed.
const DAR_TASK = { ...TASK, type: 'DataAccessRequest' };

beforeEach(() => {
  jest.clearAllMocks();
  mockGetContributions.mockReturnValue([]);
  mockApplicationsProvider = {
    extensionRegistry: stableExtensionRegistry,
    getContributions: (id: string) => mockGetContributions(id),
    contributionsReady: true,
  };
  mockCurrentUser = { name: 'bob' };
  mockAbout = undefined;
  mockEntityPermissions = {};
  mockGetTaskById.mockResolvedValue({ data: TASK });
  mockGetEntityPermission.mockResolvedValue({ ResolveTask: true });
  mockGetResolvedTaskFormSchema.mockResolvedValue(undefined);
});

describe('TaskDetailPanel', () => {
  it('renders the task header after loading', async () => {
    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    expect(screen.getByText('Access to Sales Table')).toBeInTheDocument();
    expect(screen.getByText('42')).toBeInTheDocument();
  });

  // A closed task reads as its outcome, led by whoever decided it.
  it('leads a closed task with its outcome', async () => {
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        status: 'Rejected',
        resolution: {
          resolvedBy: { id: 'u9', name: 'harsh', displayName: 'Harsh' },
          resolvedAt: 1000,
        },
      },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    expect(screen.getByText('message.task-outcome-by-on')).toBeInTheDocument();
  });

  // An AI agent's proposal reads as opened by the agent, not by the bot it writes as.
  it('names the AI agent that opened a proposal in the byline', async () => {
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        type: 'RequestApproval',
        createdBy: { id: 'bot', name: 'aiautomationapplicationbot' },
        payload: {
          proposal: { provider: 'automation', agent: 'Glossary Agent' },
        },
      },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    const byline = screen.getByTestId('task-byline');

    expect(within(byline).getByTestId('agent-avatar')).toBeInTheDocument();
    expect(byline).toHaveTextContent('message.task-opened-by');
    expect(mockT).toHaveBeenCalledWith(
      'message.task-opened-by',
      expect.objectContaining({ user: 'Glossary Agent' })
    );
  });

  it('falls back to the description when the name is only the taskId', async () => {
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        displayName: undefined,
        name: '42',
        description: 'Approval required for sales_table',
      },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    // The id appears once, as the header's id chip — never as the heading too.
    expect(screen.getAllByText('42')).toHaveLength(1);
    expect(
      screen.getAllByText('Approval required for sales_table').length
    ).toBeGreaterThan(0);
  });

  // Not the list row it falls back on: the server's task carries the status
  // the list needs to file a linked task under its tab.
  it('reports the full task once it loads', async () => {
    const onLoaded = jest.fn();
    const listRow = { ...TASK, status: 'Open' } as unknown as ComponentProps<
      typeof TaskDetailPanel
    >['fallbackTask'];
    mockGetTaskById.mockResolvedValue({
      data: { ...TASK, status: 'Rejected' },
    });

    await act(async () =>
      render(
        <TaskDetailPanel
          fallbackTask={listRow}
          taskId="task-1"
          onLoaded={onLoaded}
        />
      )
    );

    expect(onLoaded).toHaveBeenCalledWith(
      expect.objectContaining({ status: 'Rejected' })
    );
    expect(onLoaded).not.toHaveBeenCalledWith(listRow);
  });

  // Another surface (the incident page header) can change the open task and
  // hand the panel a newer copy; the panel reloads the full record.
  it('reloads the task when handed a newer copy of it', async () => {
    const loaded = { ...TASK, updatedAt: 1 };
    mockGetTaskById.mockResolvedValue({ data: loaded });
    const { rerender } = await act(async () =>
      render(
        <TaskDetailPanel
          fallbackTask={loaded as unknown as Task}
          taskId="task-1"
        />
      )
    );

    expect(mockGetTaskById).toHaveBeenCalledTimes(1);

    const newer = { ...loaded, updatedAt: 2 };
    mockGetTaskById.mockResolvedValue({ data: newer });
    await act(async () =>
      rerender(
        <TaskDetailPanel
          fallbackTask={newer as unknown as Task}
          taskId="task-1"
        />
      )
    );

    expect(mockGetTaskById).toHaveBeenCalledTimes(2);
    // Its timeline is read separately, so it has to be refreshed as well.
    expect(mockQueryClient.invalidateQueries).toHaveBeenCalledWith({
      queryKey: ['about-entity'],
    });
  });

  // Two header changes can land during one reload. The first answer is already
  // behind the second change, so the panel has to read again.
  it('reloads again when a reload answers with an outdated copy', async () => {
    const copyAt = (updatedAt: number, displayName: string) =>
      ({ ...TASK, displayName, updatedAt } as unknown as Task);
    const answers: Array<(task: Task) => void> = [];
    mockGetTaskById.mockResolvedValueOnce({ data: copyAt(1, 'Loaded') });
    const { rerender } = await act(async () =>
      render(
        <TaskDetailPanel fallbackTask={copyAt(1, 'Loaded')} taskId="task-1" />
      )
    );
    mockGetTaskById.mockImplementation(
      () =>
        new Promise((resolve) => {
          answers.push((data) => resolve({ data }));
        })
    );

    await act(async () =>
      rerender(
        <TaskDetailPanel fallbackTask={copyAt(2, 'First')} taskId="task-1" />
      )
    );
    await act(async () =>
      rerender(
        <TaskDetailPanel fallbackTask={copyAt(3, 'Second')} taskId="task-1" />
      )
    );
    // Every read in flight answers with the first change only.
    await act(async () => {
      answers.splice(0).forEach((answer) => answer(copyAt(2, 'First')));
    });
    await act(async () => {
      answers.splice(0).forEach((answer) => answer(copyAt(3, 'Second')));
    });

    expect(screen.getByText('Second')).toBeInTheDocument();
    expect(screen.queryByText('First')).not.toBeInTheDocument();
  });

  it('does not reload for a copy of the task it already has', async () => {
    const loaded = { ...TASK, updatedAt: 1 };
    mockGetTaskById.mockResolvedValue({ data: loaded });
    const { rerender } = await act(async () =>
      render(
        <TaskDetailPanel
          fallbackTask={loaded as unknown as Task}
          taskId="task-1"
        />
      )
    );

    await act(async () =>
      rerender(
        <TaskDetailPanel
          fallbackTask={{ ...loaded } as unknown as Task}
          taskId="task-1"
        />
      )
    );

    expect(mockGetTaskById).toHaveBeenCalledTimes(1);
  });

  it('fetches the task with the full field set', async () => {
    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    expect(mockGetTaskById).toHaveBeenCalledWith('task-1', {
      fields:
        'about,createdBy,reviewers,assignees,resolution,approvedBy,approvedAt,availableTransitions,payload,comments',
    });
  });

  it('resolves the task and notifies on Approve', async () => {
    const onResolved = jest.fn();
    mockResolveTask.mockResolvedValue({ ...TASK, status: 'Approved' });

    await act(async () =>
      render(<TaskDetailPanel taskId="task-1" onResolved={onResolved} />)
    );

    await act(async () => {
      fireEvent.click(screen.getByText('label.approve'));
    });

    expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
      transitionId: 'approve',
      resolutionType: 'Approved',
    });
    expect(onResolved).toHaveBeenCalledWith(
      expect.objectContaining({ status: 'Approved' })
    );
  });

  it('hides the action buttons after a transition is fired', async () => {
    // The workflow advances async, so the just-used transition must not stay
    // clickable — re-submitting it hits a workflow with no active task (500).
    mockResolveTask.mockResolvedValue({ ...TASK, status: 'Approved' });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    expect(screen.getByText('label.approve')).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(screen.getByText('label.approve'));
    });

    expect(screen.queryByText('label.approve')).not.toBeInTheDocument();
    expect(screen.queryByText('label.reject')).not.toBeInTheDocument();
  });

  it('shows the next stage actions once the workflow advances, without a reload', async () => {
    // Approve → the workflow moves the DAR to "awaiting grant". The panel polls
    // until the consumed transition is gone, then renders Mark as granted.
    jest.useFakeTimers();
    mockResolveTask.mockResolvedValue({ ...DAR_TASK, status: 'Approved' });
    mockGetTaskById
      // Initial load, then one poll that still echoes the consumed transition.
      .mockResolvedValueOnce({ data: TASK })
      .mockResolvedValueOnce({ data: TASK })
      .mockResolvedValue({
        data: {
          ...DAR_TASK,
          status: 'Approved',
          availableTransitions: [
            {
              id: 'markAsGranted',
              label: 'Mark as granted',
              resolutionType: 'Granted',
            },
          ],
        },
      });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    await act(async () => {
      fireEvent.click(screen.getByText('label.approve'));
    });

    // Actions stay hidden while the workflow is still echoing `approve`.
    await act(async () => {
      jest.advanceTimersByTime(1000);
    });

    expect(screen.queryByText('Mark as granted')).not.toBeInTheDocument();

    await act(async () => {
      jest.advanceTimersByTime(3000);
    });

    expect(screen.getByText('Mark as granted')).toBeInTheDocument();
    expect(screen.queryByText('label.approve')).not.toBeInTheDocument();

    jest.useRealTimers();
  });

  it('keeps a consumed transition hidden when the workflow never advances', async () => {
    // The poll gives up after its attempts; re-firing the consumed transition
    // would hit a workflow with no active task (500), so it must stay hidden.
    jest.useFakeTimers();
    mockResolveTask.mockResolvedValue({ ...DAR_TASK, status: 'Approved' });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    await act(async () => {
      fireEvent.click(screen.getByText('label.approve'));
    });

    // One tick per poll attempt (the intervals back off), so each re-read
    // settles before the next timer fires.
    for (let attempt = 0; attempt < 7; attempt++) {
      await act(async () => {
        jest.advanceTimersByTime(10_000);
      });
    }

    expect(screen.queryByText('label.approve')).not.toBeInTheDocument();
    // The untouched transition comes back once the sync window closes.
    expect(screen.getByText('label.reject')).toBeInTheDocument();

    jest.useRealTimers();
  });

  it('resolves the task and notifies on Reject', async () => {
    const onResolved = jest.fn();
    mockResolveTask.mockResolvedValue({ ...TASK, status: 'Rejected' });

    await act(async () =>
      render(<TaskDetailPanel taskId="task-1" onResolved={onResolved} />)
    );

    await act(async () => {
      fireEvent.click(screen.getByText('label.reject'));
    });

    expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
      transitionId: 'reject',
      resolutionType: 'Rejected',
    });
    expect(onResolved).toHaveBeenCalledWith(
      expect.objectContaining({ status: 'Rejected' })
    );
  });

  it('keeps an ontology review open when the workflow still needs another vote', async () => {
    const onResolved = jest.fn();
    const task = {
      ...TASK,
      type: 'RequestApproval',
      category: 'Approval',
      about: { id: 'release-id', type: 'ontologyRelease' },
      ontologyReview: {
        entityId: 'release-id',
        entityVersion: 0.2,
        ontologyId: 'ontology-id',
        author: 'author',
        contentDigest: 'a'.repeat(64),
      },
      availableTransitions: [
        {
          id: 'approve',
          label: 'Approve',
          resolutionType: 'Approved',
          targetTaskStatus: 'Approved',
        },
      ],
    };
    (APIClient.get as jest.Mock).mockImplementation(async (path: string) => ({
      data: path.endsWith('/diff')
        ? { data: [], paging: { total: 0 } }
        : { id: 'release-id', version: 0.2, name: 'Release' },
    }));
    mockGetTaskById.mockResolvedValue({ data: task });
    mockResolveTask.mockResolvedValue({ ...task, status: 'Open' });

    await act(async () =>
      renderWithQueryClient(
        <TaskDetailPanel taskId="task-1" onResolved={onResolved} />
      )
    );
    await act(async () => {
      fireEvent.click(await screen.findByTestId('task-approve'));
    });

    expect(onResolved).toHaveBeenCalledWith(
      expect.objectContaining({ status: 'Open' })
    );
    expect(
      screen.queryByText('message.task-outcome-by-on')
    ).not.toBeInTheDocument();
  });

  it('runs a non-approve/reject transition (e.g. Revoke) with its id and type', async () => {
    const onResolved = jest.fn();
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        availableTransitions: [
          { id: 'revoke', label: 'Revoke access', resolutionType: 'Revoked' },
        ],
      },
    });
    mockResolveTask.mockResolvedValue({ ...TASK, status: 'Closed' });

    await act(async () =>
      render(<TaskDetailPanel taskId="task-1" onResolved={onResolved} />)
    );

    // Non-approve/reject transitions get a stable `task-transition-<id>` testid
    // so e2e can target them (approve/reject keep their dedicated testids).
    const revokeButton = screen.getByTestId('task-transition-revoke');

    expect(revokeButton).toHaveTextContent('Revoke access');

    await act(async () => {
      fireEvent.click(revokeButton);
    });

    expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
      transitionId: 'revoke',
      resolutionType: 'Revoked',
    });
    expect(onResolved).toHaveBeenCalled();
  });

  it('falls back to default Approve/Reject actions when the task offers none', async () => {
    mockGetTaskById.mockResolvedValue({
      data: { ...TASK, availableTransitions: [] },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    expect(screen.getByText('label.approve')).toBeInTheDocument();
    expect(screen.getByText('label.reject')).toBeInTheDocument();
  });

  it('shows no action buttons for a closed/terminal task', async () => {
    // Terminal status with no server transitions must not fabricate approve/reject.
    mockGetTaskById.mockResolvedValue({
      data: { ...TASK, status: 'Rejected', availableTransitions: [] },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    expect(screen.queryByText('label.approve')).not.toBeInTheDocument();
    expect(screen.queryByText('label.reject')).not.toBeInTheDocument();
  });

  it('disables the other action while a transition is in flight', async () => {
    // A never-settling resolve keeps the panel in the loading state.
    mockResolveTask.mockReturnValue(new Promise(() => undefined));

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    await act(async () => {
      fireEvent.click(screen.getByText('label.approve'));
    });

    // Approve is busy, so Reject must be disabled to prevent a double action.
    expect(screen.getByText('label.reject').closest('button')).toBeDisabled();
  });

  it('shows an error toast when resolve fails', async () => {
    const err = new Error('boom');
    mockResolveTask.mockRejectedValue(err);

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    await act(async () => {
      fireEvent.click(screen.getByText('label.reject'));
    });

    // Fallback routed through getPermissionErrorText (tagged 'perm:' by the mock).
    expect(mockShowErrorToast).toHaveBeenCalledWith(
      err,
      'perm:message.something-went-wrong'
    );
  });

  it('says the task is not found only for a 404', async () => {
    mockGetTaskById.mockRejectedValue({ response: { status: 404 } });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    expect(screen.getByTestId('task-not-found')).toHaveTextContent(
      'label.no-task-found'
    );
    expect(
      screen.queryByText('message.something-went-wrong')
    ).not.toBeInTheDocument();
  });

  it('shows a load error with a retry, not "not found", for a server error', async () => {
    mockGetTaskById.mockRejectedValueOnce({ response: { status: 500 } });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    expect(
      screen.getByText('message.something-went-wrong')
    ).toBeInTheDocument();
    expect(screen.queryByText('label.no-task-found')).not.toBeInTheDocument();
    expect(mockShowErrorToast).not.toHaveBeenCalled();

    mockGetTaskById.mockResolvedValueOnce({ data: TASK });
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'label.reload' }));
    });

    expect(mockGetTaskById).toHaveBeenCalledTimes(2);
    expect(
      screen.queryByText('message.something-went-wrong')
    ).not.toBeInTheDocument();
  });

  it('shows an access placeholder for a 403', async () => {
    mockGetTaskById.mockRejectedValue({ response: { status: 403 } });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    expect(screen.getByText('label.access-denied')).toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: 'label.reload' })
    ).not.toBeInTheDocument();
    expect(screen.queryByText('label.no-task-found')).not.toBeInTheDocument();
  });

  it('opens the assignee picker for a reassign transition instead of firing', async () => {
    const onTaskUpdated = jest.fn();
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        availableTransitions: [
          {
            id: 'reassign',
            label: 'Reassign',
            targetStageId: 'assigned',
            targetTaskStatus: 'InProgress',
          },
        ],
      },
    });
    mockResolveTask.mockResolvedValue({ ...TASK, status: 'InProgress' });

    await act(async () =>
      render(<TaskDetailPanel taskId="task-1" onTaskUpdated={onTaskUpdated} />)
    );

    // The button is wrapped in the picker; clicking it must not fire the API.
    await act(async () => {
      fireEvent.click(screen.getByTestId('task-transition-reassign'));
    });

    expect(mockResolveTask).not.toHaveBeenCalled();

    // Picking an assignee fires the transition with the payload.
    await act(async () => {
      fireEvent.click(screen.getByTestId('picker-save'));
    });

    expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
      transitionId: 'reassign',
      resolutionType: undefined,
      payload: {
        assignees: [
          { id: 'u2', type: 'user', name: 'bob', displayName: 'Bob' },
        ],
      },
    });
    // Assignee changes notify onTaskUpdated so the list re-syncs visibility.
    expect(onTaskUpdated).toHaveBeenCalledWith(
      expect.objectContaining({ status: 'InProgress' })
    );
  });

  // A reassign keeps the incident in its Assigned stage, which goes on offering
  // it. Hiding it as already used would allow one reassign per visit.
  it('still offers reassign after a reassign', async () => {
    const assigned = {
      ...TASK,
      workflowStageId: 'assigned',
      availableTransitions: [
        { id: 'reassign', label: 'Reassign', targetStageId: 'assigned' },
      ],
    };
    mockGetTaskById.mockResolvedValue({ data: assigned });
    mockResolveTask.mockResolvedValue(assigned);
    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    for (const reassigns of [1, 2]) {
      await act(async () => {
        fireEvent.click(screen.getByTestId('task-transition-reassign'));
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('picker-save'));
      });

      expect(mockResolveTask).toHaveBeenCalledTimes(reassigns);
    }
  });

  it('does not fire an assign transition when the picker selection is empty', async () => {
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        availableTransitions: [
          { id: 'assign', label: 'Assign', targetStageId: 'assigned' },
        ],
      },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    await act(async () => {
      fireEvent.click(screen.getByTestId('picker-save-empty'));
    });

    expect(mockResolveTask).not.toHaveBeenCalled();
    // Empty selection (toggling the current assignee off) surfaces feedback
    // rather than silently no-op'ing.
    expect(mockShowErrorToast).toHaveBeenCalledWith(
      'message.field-text-is-required'
    );
  });

  // Clicking the current assignee clears the single-select picker; picking
  // them again changes nothing. Either way the task stays as it is.
  it.each([
    ['picks the same assignee again', 'picker-save'],
    ['clears the current assignee', 'picker-save-empty'],
  ])('says who is already assigned when the reassign %s', async (_, button) => {
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        assignees: [{ id: 'u2', type: 'user', name: 'bob' }],
        availableTransitions: [
          { id: 'reassign', label: 'Reassign', targetStageId: 'assigned' },
        ],
      },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));
    await act(async () => {
      fireEvent.click(screen.getByTestId(button));
    });

    expect(mockResolveTask).not.toHaveBeenCalled();
    expect(mockShowErrorToast).toHaveBeenCalledWith(
      'message.already-assigned-to-task'
    );
  });

  it('collects a comment before firing a requiresComment transition', async () => {
    const onResolved = jest.fn();
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        availableTransitions: [
          {
            id: 'approve',
            label: 'label.approve',
            resolutionType: 'Approved',
            requiresComment: true,
          },
        ],
      },
    });
    mockResolveTask.mockResolvedValue({ ...TASK, status: 'Approved' });

    await act(async () =>
      render(<TaskDetailPanel taskId="task-1" onResolved={onResolved} />)
    );

    await act(async () => {
      fireEvent.click(screen.getByText('label.approve'));
    });

    // The transition must not fire until the comment is collected.
    expect(mockResolveTask).not.toHaveBeenCalled();

    await act(async () => {
      fireEvent.click(screen.getByTestId('modal-confirm'));
    });

    expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
      transitionId: 'approve',
      resolutionType: 'Approved',
      comment: 'a comment',
    });
    expect(onResolved).toHaveBeenCalled();
  });

  it('sends the root cause as testCaseFailureReason for an incident resolve', async () => {
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        category: 'Incident',
        availableTransitions: [
          {
            id: 'resolve',
            label: 'Resolve',
            resolutionType: 'Completed',
            requiresComment: true,
          },
        ],
      },
    });
    mockResolveTask.mockResolvedValue({ ...TASK, status: 'Completed' });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    await act(async () => {
      fireEvent.click(screen.getByText('Resolve'));
    });

    // Incident tasks surface the Root Cause select in the modal.
    expect(screen.getByTestId('modal-root-cause')).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(screen.getByTestId('modal-confirm-with-root-cause'));
    });

    expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
      transitionId: 'resolve',
      resolutionType: 'Completed',
      comment: 'a comment',
      payload: { testCaseFailureReason: 'FalsePositive' },
    });
  });

  it('does not surface the root cause select for non-incident tasks', async () => {
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        category: 'Approval',
        availableTransitions: [
          {
            id: 'approve',
            label: 'label.approve',
            resolutionType: 'Approved',
            requiresComment: true,
          },
        ],
      },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    await act(async () => {
      fireEvent.click(screen.getByText('label.approve'));
    });

    expect(screen.queryByTestId('modal-root-cause')).not.toBeInTheDocument();
  });

  it('cancelling the comment modal fires nothing', async () => {
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        availableTransitions: [
          {
            id: 'approve',
            label: 'label.approve',
            resolutionType: 'Approved',
            requiresComment: true,
          },
        ],
      },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    await act(async () => {
      fireEvent.click(screen.getByText('label.approve'));
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('modal-cancel'));
    });

    expect(mockResolveTask).not.toHaveBeenCalled();
    expect(screen.queryByTestId('comment-modal')).not.toBeInTheDocument();
  });

  // The bug: a workflow transition whose form (`transitionForms[formRef]`)
  // declares required fields but is not `requiresComment` used to fire
  // immediately with no payload, silently losing the required data. The fix
  // opens the transition form modal instead, mirroring `TaskTabNew`.
  describe('transition form modal', () => {
    const FORM_TASK = {
      ...TASK,
      type: 'CustomTask',
      category: 'Custom',
      availableTransitions: [
        {
          id: 'approve',
          label: 'label.approve',
          resolutionType: 'Approved',
          formRef: 'approve',
          targetTaskStatus: 'Approved',
        },
      ],
    };
    const FORM_SCHEMA = {
      name: 'CustomTask',
      taskType: 'CustomTask',
      taskCategory: 'Custom',
      formSchema: { type: 'object', properties: {} },
      transitionForms: {
        approve: {
          formSchema: {
            type: 'object',
            required: ['targetField', 'proposedText'],
            properties: {
              targetField: { type: 'string' },
              proposedText: { type: 'string' },
            },
          },
          uiSchema: { 'ui:resolution': { mode: 'payload' } },
        },
      },
    };

    beforeEach(() => {
      mockGetTaskById.mockResolvedValue({ data: FORM_TASK });
      mockGetResolvedTaskFormSchema.mockResolvedValue(FORM_SCHEMA);
      mockResolveTask.mockResolvedValue({ ...FORM_TASK, status: 'Approved' });
      mockFormConfirmPayload.mockReturnValue({
        targetField: 'description',
        proposedText: 'updated by resolver',
      });
    });

    it('opens the form modal instead of firing for a transition with required form fields', async () => {
      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      await act(async () => {
        fireEvent.click(screen.getByText('label.approve'));
      });

      // The transition must NOT fire until the form is collected.
      expect(mockResolveTask).not.toHaveBeenCalled();
      expect(screen.getByTestId('transition-form-modal')).toBeInTheDocument();
    });

    it('opens the form modal, not the comment modal, when the transition also requires a comment', async () => {
      mockGetTaskById.mockResolvedValue({
        data: {
          ...FORM_TASK,
          availableTransitions: [
            { ...FORM_TASK.availableTransitions[0], requiresComment: true },
          ],
        },
      });
      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      await act(async () => {
        fireEvent.click(screen.getByText('label.approve'));
      });

      expect(screen.getByTestId('transition-form-modal')).toBeInTheDocument();
      expect(screen.queryByTestId('comment-modal')).not.toBeInTheDocument();
      expect(mockResolveTask).not.toHaveBeenCalled();
    });

    it('sends the form payload through the resolve body when the form is confirmed', async () => {
      const onResolved = jest.fn();
      await act(async () =>
        render(<TaskDetailPanel taskId="task-1" onResolved={onResolved} />)
      );

      await act(async () => {
        fireEvent.click(screen.getByText('label.approve'));
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('transition-form-confirm'));
      });

      expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
        transitionId: 'approve',
        resolutionType: 'Approved',
        payload: {
          targetField: 'description',
          proposedText: 'updated by resolver',
        },
      });
      expect(onResolved).toHaveBeenCalled();
    });

    it('cancelling the form modal fires nothing', async () => {
      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      await act(async () => {
        fireEvent.click(screen.getByText('label.approve'));
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('transition-form-cancel'));
      });

      expect(mockResolveTask).not.toHaveBeenCalled();
      expect(
        screen.queryByTestId('transition-form-modal')
      ).not.toBeInTheDocument();
    });

    // A transition whose form has no required fields keeps firing straight
    // through — the inbox does not gain a modal for every optional form (the
    // seeded DAR `approve` with an optional comment stays a one-click action).
    it('fires immediately when the transition form has no required fields', async () => {
      mockGetTaskById.mockResolvedValue({
        data: {
          ...TASK,
          type: 'DataAccessRequest',
          category: 'DataAccess',
          availableTransitions: [
            {
              id: 'approve',
              label: 'label.approve',
              resolutionType: 'Approved',
            },
          ],
        },
      });
      mockGetResolvedTaskFormSchema.mockResolvedValue({
        transitionForms: {
          approve: {
            formSchema: {
              type: 'object',
              properties: { comment: { type: 'string' } },
            },
          },
        },
      });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      await act(async () => {
        fireEvent.click(screen.getByText('label.approve'));
      });

      expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
        transitionId: 'approve',
        resolutionType: 'Approved',
      });
      expect(
        screen.queryByTestId('transition-form-modal')
      ).not.toBeInTheDocument();
    });

    it('fires one transition when clicked again while the form schema loads', async () => {
      mockGetTaskById.mockResolvedValue({
        data: {
          ...TASK,
          type: 'DataAccessRequest',
          category: 'DataAccess',
          availableTransitions: [
            {
              id: 'approve',
              label: 'label.approve',
              resolutionType: 'Approved',
            },
          ],
        },
      });
      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      let resolveSchema: () => void = () => undefined;
      mockGetResolvedTaskFormSchema.mockReturnValue(
        new Promise((resolve) => {
          resolveSchema = () => resolve(undefined);
        })
      );

      await act(async () => {
        fireEvent.click(screen.getByText('label.approve'));
      });
      await act(async () => {
        fireEvent.click(screen.getByText('label.approve'));
      });
      await act(async () => resolveSchema());

      expect(mockResolveTask).toHaveBeenCalledTimes(1);
    });

    // A failed schema lookup must not let a required-form transition fire
    // with no payload; the click reports the error and a later click retries.
    it('does not fire the transition when the form schema fetch fails', async () => {
      mockGetResolvedTaskFormSchema.mockReset();
      mockGetResolvedTaskFormSchema.mockRejectedValue(
        new Error('schema fetch failed')
      );

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));
      await act(async () => {
        fireEvent.click(screen.getByText('label.approve'));
      });

      expect(mockResolveTask).not.toHaveBeenCalled();
      expect(mockShowErrorToast).toHaveBeenCalled();

      mockGetResolvedTaskFormSchema.mockResolvedValue(FORM_SCHEMA);
      await act(async () => {
        fireEvent.click(screen.getByText('label.approve'));
      });

      expect(screen.getByTestId('transition-form-modal')).toBeInTheDocument();
    });
  });

  it('links only the asset name within the title', async () => {
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        about: {
          id: 'e1',
          type: 'table',
          name: 'Sales Table',
          fullyQualifiedName: 'svc.db.schema.sales',
        },
      },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    const link = screen.getByTestId('task-about-link');

    expect(link).toHaveAttribute(
      'href',
      '/table/svc.db.schema.sales/activity_feed/tasks'
    );
    expect(link).toHaveTextContent('Sales Table');
    // In the title's own font and colour, not Typography's 14px blue link.
    expect(link).toHaveClass('tw:[font:inherit]!', 'tw:text-inherit!');
  });

  it('highlights the whole trailing token when the asset name has a suffix', async () => {
    // The asset name is a prefix of the trailing token; the entire token is
    // highlighted, never a half-coloured word.
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        displayName: 'Request Access to dim_address_clean_changed',
        about: {
          id: 'e2',
          type: 'table',
          name: 'dim_address_clean',
          fullyQualifiedName: 'svc.db.schema.dim_address_clean',
        },
      },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    const link = screen.getByTestId('task-about-link');

    expect(link.textContent).toBe('dim_address_clean_changed');
    expect(link).toHaveAttribute(
      'href',
      '/table/svc.db.schema.dim_address_clean/activity_feed/tasks'
    );
  });

  it('links the test case for an incident task with no about, derived from the description', async () => {
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        displayName:
          'Test Case Incident - comments_table_column_count_to_equal_scby',
        category: 'Incident',
        about: undefined,
        description:
          'New incident for test case: mysql_sample.default.posts_db.Comments.comments_table_column_count_to_equal_scby',
      },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    const link = screen.getByTestId('task-about-link');

    expect(link).toHaveAttribute(
      'href',
      '/test-case/mysql_sample.default.posts_db.Comments.comments_table_column_count_to_equal_scby/issues'
    );
    // The server-written "Test Case Incident - …" is not used as the title;
    // the composed one is covered in taskTitle.utils.test.
    expect(link.textContent).toContain(
      'comments_table_column_count_to_equal_scby'
    );
    expect(link.textContent).not.toContain('Test Case Incident');
  });

  it('renders a plain title when the task has no about reference', async () => {
    mockGetTaskById.mockResolvedValue({
      data: { ...TASK, about: undefined },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    expect(screen.queryByTestId('task-about-link')).not.toBeInTheDocument();
    expect(screen.getByText('Access to Sales Table')).toBeInTheDocument();
  });

  it('links the whole title when the asset name is only a substring, not a trailing token', async () => {
    // A glossary term named "1" must not link the "1" inside "TASK-19586".
    mockGetTaskById.mockResolvedValue({
      data: {
        ...TASK,
        displayName: 'TASK-19586',
        about: {
          id: 'g1',
          type: 'glossaryTerm',
          name: '1',
          fullyQualifiedName: 'TeamGlow.1',
        },
      },
    });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    const link = screen.getByTestId('task-about-link');

    expect(link).toHaveAttribute(
      'href',
      '/glossaryTerm/TeamGlow.1/activity_feed/tasks'
    );
    expect(link).toHaveTextContent('TASK-19586');
    expect(screen.queryByText('(glossaryTerm)')).not.toBeInTheDocument();
  });

  describe('ResolveTask permission gate (self-approval guard)', () => {
    const DAR_TASK = { ...TASK, type: 'DataAccessRequest' };

    it('hides Approve/Reject on a DAR task when ResolveTask is denied (self-approval)', async () => {
      mockGetTaskById.mockResolvedValue({ data: DAR_TASK });
      mockGetEntityPermission.mockResolvedValue({ ResolveTask: false });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(mockGetEntityPermission).toHaveBeenCalledWith('task', 'task-1');
      expect(screen.queryByText('label.approve')).not.toBeInTheDocument();
      expect(screen.queryByText('label.reject')).not.toBeInTheDocument();
    });

    it('fails closed: hides Approve/Reject on a DAR task while the permission is still resolving', async () => {
      mockGetTaskById.mockResolvedValue({ data: DAR_TASK });
      // A never-settling permission fetch keeps canResolveTask at its default.
      mockGetEntityPermission.mockReturnValue(new Promise(() => undefined));

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(screen.queryByText('label.approve')).not.toBeInTheDocument();
      expect(screen.queryByText('label.reject')).not.toBeInTheDocument();
    });

    it('shows Approve/Reject on a DAR task when ResolveTask is allowed', async () => {
      mockGetTaskById.mockResolvedValue({ data: DAR_TASK });
      mockGetEntityPermission.mockResolvedValue({ ResolveTask: true });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(screen.getByText('label.approve')).toBeInTheDocument();
      expect(screen.getByText('label.reject')).toBeInTheDocument();
    });

    it('keeps a reassign transition on a DAR task even when ResolveTask is denied (gated by EditTask, not ResolveTask)', async () => {
      mockGetTaskById.mockResolvedValue({
        data: {
          ...DAR_TASK,
          availableTransitions: [
            { id: 'reassign', label: 'Reassign', targetStageId: 'assigned' },
            {
              id: 'approve',
              label: 'label.approve',
              resolutionType: 'Approved',
            },
          ],
        },
      });
      mockGetEntityPermission.mockResolvedValue({ ResolveTask: false });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(
        screen.getByTestId('task-transition-reassign')
      ).toBeInTheDocument();
      expect(screen.queryByText('label.approve')).not.toBeInTheDocument();
    });

    it('hides Approve/Reject on any task the viewer cannot resolve and says why', async () => {
      mockGetTaskById.mockResolvedValue({ data: TASK });
      mockGetEntityPermission.mockResolvedValue({ ResolveTask: false });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(mockGetEntityPermission).toHaveBeenCalledWith('task', 'task-1');
      expect(screen.queryByText('label.approve')).not.toBeInTheDocument();
      expect(screen.queryByText('label.reject')).not.toBeInTheDocument();
      expect(screen.getByTestId('task-resolve-denied-hint')).toHaveTextContent(
        'message.only-reviewers-can-approve-or-reject'
      );
    });

    it('explains the self-approval deny to the viewer who filed the task', async () => {
      mockCurrentUser = { name: 'alice', id: 'u1' };
      mockGetTaskById.mockResolvedValue({ data: DAR_TASK });
      mockGetEntityPermission.mockResolvedValue({ ResolveTask: false });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(screen.getByTestId('task-resolve-denied-hint')).toHaveTextContent(
        'message.no-permission-for-action'
      );
    });

    it('shows no hint while the permission is still resolving', async () => {
      mockGetEntityPermission.mockReturnValue(new Promise(() => undefined));

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(
        screen.queryByTestId('task-resolve-denied-hint')
      ).not.toBeInTheDocument();
    });

    describe('workflow approval decided by its assignees', () => {
      const APPROVAL_TASK = {
        ...TASK,
        type: 'RequestApproval',
        workflowInstanceId: 'wf-1',
        workflowStageId: 'review',
        assignees: [
          { id: 'u9', name: 'shailesh', type: 'user' },
          { id: 'team-1', name: 'stewards', type: 'team' },
        ],
      };

      it('hides Approve/Reject from a reviewer who is not an assignee, even with ResolveTask', async () => {
        mockCurrentUser = { name: 'bob', id: 'u2' };
        mockGetTaskById.mockResolvedValue({ data: APPROVAL_TASK });

        await act(async () => render(<TaskDetailPanel taskId="task-1" />));

        expect(screen.queryByText('label.approve')).not.toBeInTheDocument();
        expect(screen.queryByText('label.reject')).not.toBeInTheDocument();
        expect(
          screen.getByTestId('task-resolve-denied-hint')
        ).toHaveTextContent('message.only-assignees-can-approve-or-reject');
      });

      it('tells the requester who is not assigned that the task is not theirs to decide', async () => {
        mockCurrentUser = { name: 'alice', id: 'u1' };
        mockGetTaskById.mockResolvedValue({ data: APPROVAL_TASK });

        await act(async () => render(<TaskDetailPanel taskId="task-1" />));

        expect(
          screen.getByTestId('task-resolve-denied-hint')
        ).toHaveTextContent('message.only-assignees-can-approve-or-reject');
      });

      it('shows Approve/Reject to a member of an assigned team', async () => {
        mockCurrentUser = {
          name: 'bob',
          id: 'u2',
          teams: [{ id: 'team-1', type: 'team' }],
        };
        mockGetTaskById.mockResolvedValue({ data: APPROVAL_TASK });

        await act(async () => render(<TaskDetailPanel taskId="task-1" />));

        expect(screen.getByText('label.approve')).toBeInTheDocument();
        expect(screen.getByText('label.reject')).toBeInTheDocument();
      });

      it('replaces Approve/Reject with the counted votes once the assignee voted in this stage', async () => {
        mockCurrentUser = { name: 'shailesh', id: 'u9' };
        mockGetTaskById.mockResolvedValue({
          data: {
            ...APPROVAL_TASK,
            // The server drops the voter's own entry after a non-final vote.
            assignees: [{ id: 'team-1', name: 'stewards', type: 'team' }],
            reviewVotes: [
              {
                voter: { id: 'u9', name: 'shailesh', type: 'user' },
                assignee: { id: 'u9', name: 'shailesh', type: 'user' },
                decision: 'Approved',
                stage: 'review',
                timestamp: 1,
              },
            ],
          },
        });

        await act(async () => render(<TaskDetailPanel taskId="task-1" />));

        expect(screen.queryByText('label.approve')).not.toBeInTheDocument();
        expect(screen.queryByText('label.reject')).not.toBeInTheDocument();
        expect(screen.getByTestId('task-review-votes')).toHaveTextContent(
          'message.user-approved-task'
        );
        expect(
          screen.getByTestId('task-review-votes-waiting')
        ).toBeInTheDocument();
        expect(
          screen.queryByTestId('task-resolve-denied-hint')
        ).not.toBeInTheDocument();
      });

      it('keeps Approve/Reject when the assignee only voted in an earlier stage', async () => {
        mockCurrentUser = { name: 'shailesh', id: 'u9' };
        mockGetTaskById.mockResolvedValue({
          data: {
            ...APPROVAL_TASK,
            reviewVotes: [
              {
                voter: { id: 'u9', name: 'shailesh', type: 'user' },
                assignee: { id: 'u9', name: 'shailesh', type: 'user' },
                decision: 'Approved',
                stage: 'draft',
                timestamp: 1,
              },
            ],
          },
        });

        await act(async () => render(<TaskDetailPanel taskId="task-1" />));

        expect(screen.getByText('label.approve')).toBeInTheDocument();
        expect(
          screen.queryByTestId('task-review-votes')
        ).not.toBeInTheDocument();
      });
    });

    describe('incident task', () => {
      const renderIncident = async (
        resolveTask: boolean,
        overrides: Record<string, unknown> = {},
        listRow?: Task
      ) => {
        mockAbout = {
          testCase: { fullyQualifiedName: 'svc.db.schema.orders.row_count' },
          testCaseTableFqn: 'svc.db.schema.orders',
        };
        mockGetTaskById.mockResolvedValue({
          data: {
            ...TASK,
            type: 'TestCaseResolution',
            availableTransitions: [
              { id: 'ack', label: 'Acknowledge' },
              { id: 'assign', label: 'Assign' },
            ],
            ...overrides,
          },
        });
        mockGetEntityPermission.mockResolvedValue({ ResolveTask: resolveTask });

        await act(async () =>
          render(<TaskDetailPanel fallbackTask={listRow} taskId="task-1" />)
        );
      };

      it('shows no actions to a viewer who may neither resolve the task nor edit the incident', async () => {
        await renderIncident(false);

        expect(mockUseEntityPermissions).toHaveBeenCalledWith(
          'testCase',
          'svc.db.schema.orders.row_count',
          expect.objectContaining({ enabled: true })
        );
        expect(mockUseEntityPermissions).toHaveBeenCalledWith(
          'table',
          'svc.db.schema.orders',
          { enabled: true }
        );
        expect(screen.queryByTestId('task-transition-ack')).toBeNull();
        expect(screen.queryByTestId('task-transition-assign')).toBeNull();
        expect(
          screen.queryByTestId('task-resolve-denied-hint')
        ).not.toBeInTheDocument();
      });

      // checkPermissionsForResolveTask refuses the edit fallback to the filer.
      it('shows no actions to the incident’s creator, whatever they may edit', async () => {
        mockCurrentUser = { name: 'bob', id: 'u2' };
        mockEntityPermissions = { testCase: { EditAll: true } };
        await renderIncident(false, { createdBy: { id: 'u2', name: 'bob' } });

        expect(screen.queryByTestId('task-transition-ack')).toBeNull();
      });

      it('shows the actions to the creator when the task policy lets them resolve it', async () => {
        mockCurrentUser = { name: 'bob', id: 'u2' };
        await renderIncident(true, { createdBy: { id: 'u2', name: 'bob' } });

        expect(screen.getByTestId('task-transition-ack')).toBeInTheDocument();
      });

      it('asks for a fresh verdict on opening, once, however the task loads', async () => {
        const removeQueries = jest.spyOn(queryClient, 'removeQueries');
        removeQueries.mockClear();
        mockGetEntityPermission.mockClear();
        await renderIncident(
          true,
          { assignees: [{ id: 'u1', name: 'alice', type: 'user' }] },
          { ...TASK, type: 'TestCaseResolution' } as unknown as Task
        );

        expect(screen.getByTestId('task-transition-ack')).toBeInTheDocument();
        expect(removeQueries).toHaveBeenCalledTimes(1);
        expect(removeQueries).toHaveBeenCalledWith({
          queryKey: ['permissions', 'entityById', 'task', 'task-1'],
        });
      });

      it.each([
        [
          'someone else',
          { assignees: [{ id: 'u2', name: 'bob', type: 'user' }] },
        ],
        [
          'no one but keeps the assignee as reviewer',
          {
            assignees: [],
            reviewers: [{ id: 'u1', name: 'alice', type: 'user' }],
          },
        ],
      ])(
        'drops the actions once a reassign names %s',
        async (_, reassigned) => {
          const reassign = {
            id: 'reassign',
            label: 'Reassign',
            targetStageId: 'assigned',
          };
          const assigned = {
            assignees: [{ id: 'u1', name: 'alice', type: 'user' }],
            workflowStageId: 'assigned',
            availableTransitions: [
              reassign,
              { id: 'ack', label: 'Acknowledge' },
            ],
          };
          const removeQueries = jest.spyOn(queryClient, 'removeQueries');
          await renderIncident(true, assigned);

          expect(screen.getByTestId('task-transition-ack')).toBeInTheDocument();

          removeQueries.mockClear();

          mockGetEntityPermission.mockResolvedValue({ ResolveTask: false });
          mockResolveTask.mockResolvedValue({
            ...TASK,
            type: 'TestCaseResolution',
            ...assigned,
            ...reassigned,
          });
          await act(async () => {
            fireEvent.click(screen.getByTestId('picker-save'));
          });

          expect(removeQueries).toHaveBeenCalledWith({
            queryKey: ['permissions', 'entityById', 'task', 'task-1'],
          });
          expect(screen.queryByTestId('task-transition-ack')).toBeNull();
          expect(screen.queryByTestId('task-transition-reassign')).toBeNull();
        }
      );

      it('shows the actions to a viewer the task policy lets resolve it', async () => {
        await renderIncident(true);

        expect(screen.getByTestId('task-transition-ack')).toBeInTheDocument();
        expect(
          screen.getByTestId('task-transition-assign')
        ).toBeInTheDocument();
      });

      it.each([
        ['EditStatus on the test case', 'testCase', 'EditStatus'],
        ['EditTests on the test case', 'testCase', 'EditTests'],
        ['EditAll on the test case', 'testCase', 'EditAll'],
        ['EditTests on the table', 'table', 'EditTests'],
        ['EditAll on the table', 'table', 'EditAll'],
      ])(
        'shows the actions to a viewer with %s',
        async (_, resource, operation) => {
          mockEntityPermissions = { [resource]: { [operation]: true } };
          await renderIncident(false);

          expect(screen.getByTestId('task-transition-ack')).toBeInTheDocument();
          expect(
            screen.getByTestId('task-transition-assign')
          ).toBeInTheDocument();
        }
      );
    });
  });

  describe('status badge', () => {
    // An open task reads as what it is waiting on, not as the raw status: the
    // server models "nobody has it" and "it is yours to approve" both as Open.
    it('reads an unassigned open task as unassigned', async () => {
      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      const badge = screen.getByTestId('task-status-badge');

      expect(badge).toHaveTextContent('label.unassigned');
      expect(badge).toHaveAttribute('data-color', 'gray');
    });

    it('reads an open task assigned to the viewer as pending their approval', async () => {
      mockCurrentUser = { name: 'bob', id: 'u2' };
      mockGetTaskById.mockResolvedValue({
        data: { ...TASK, assignees: [{ id: 'u2', name: 'bob' }] },
      });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(screen.getByTestId('task-status-badge')).toHaveTextContent(
        'label.pending-approval'
      );
      expect(screen.getByTestId('task-status-badge')).toHaveAttribute(
        'data-color',
        'brand'
      );
    });

    // The design's meta row: status badge, then the id, then the type.
    it('leads the header with the status, then the id and the type', async () => {
      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      const badge = screen.getByTestId('task-status-badge');
      const type = screen.getByTestId('task-type-badge');

      expect(
        badge.compareDocumentPosition(type) & Node.DOCUMENT_POSITION_FOLLOWING
      ).toBeTruthy();
      expect(type).not.toHaveTextContent('·');
    });

    it('reads an open task assigned to someone else as assigned', async () => {
      mockGetTaskById.mockResolvedValue({
        data: { ...TASK, assignees: [{ id: 'u9', name: 'carol' }] },
      });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(screen.getByTestId('task-status-badge')).toHaveTextContent(
        'label.assigned'
      );
    });

    it('tones a rejected task red', async () => {
      mockGetTaskById.mockResolvedValue({
        data: { ...TASK, status: 'Rejected', availableTransitions: [] },
      });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      const badge = screen.getByTestId('task-status-badge');

      expect(badge).toHaveTextContent('label.rejected');
      expect(badge).toHaveAttribute('data-color', 'error');
    });

    it('tones a granted request green', async () => {
      mockGetTaskById.mockResolvedValue({
        data: { ...TASK, status: 'Granted', availableTransitions: [] },
      });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(screen.getByTestId('task-status-badge')).toHaveAttribute(
        'data-color',
        'success'
      );
    });
  });

  describe('plugin contributions (INBOX_TASK_PANELS)', () => {
    const contribution = (
      overrides: Partial<Record<string, unknown>>
    ): Record<string, unknown> => ({
      key: 'plugin',
      condition: () => true,
      ...overrides,
    });

    it('merges a matching describe() and swaps in its stat tiles', async () => {
      mockGetContributions.mockReturnValue([
        contribution({ key: 'other', condition: () => false }),
        contribution({
          describe: () => ({
            rows: [{ key: 'pluginRow' }],
            callout: { label: 'Plugin reason', text: 'why' },
          }),
          stats: () => <div data-testid="plugin-stat-tiles" />,
        }),
      ]);

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      const summary = screen.getByTestId('task-detail-summary');

      expect(summary.getAttribute('data-rows')).toMatch(/^pluginRow/);
      expect(summary).toHaveAttribute('data-callout', 'Plugin reason');
      expect(screen.getByTestId('plugin-stat-tiles')).toBeInTheDocument();
    });

    it('ignores a contribution whose condition does not match', async () => {
      mockGetContributions.mockReturnValue([
        contribution({
          condition: () => false,
          stats: () => <div data-testid="plugin-stat-tiles" />,
        }),
      ]);

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(screen.getByTestId('task-detail-summary')).toBeInTheDocument();
      expect(screen.queryByTestId('plugin-stat-tiles')).not.toBeInTheDocument();
    });

    // `component` is deprecated but still honoured, so a plugin built for the
    // old pane keeps rendering where the summary would.
    it('renders a deprecated component in place of the summary', async () => {
      mockGetContributions.mockReturnValue([
        contribution({
          component: () => <div data-testid="legacy-plugin-panel" />,
        }),
      ]);

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(screen.getByTestId('legacy-plugin-panel')).toBeInTheDocument();
      expect(
        screen.queryByTestId('task-detail-summary')
      ).not.toBeInTheDocument();
    });

    // A deep link can resolve its task before the provider's contribution
    // effect registers a plugin — the registry is a mutable singleton, so its
    // identity never changes when the contribution lands. The provider surfaces
    // a `getContributions` wrapper whose identity changes once
    // `contributionsVersion` bumps; the contribution memo must depend on that
    // wrapper so a contribution that lands after the task is in view still
    // renders. Regression for the stale `[extensionRegistry, task]` memo, which
    // computed against an empty registry on the first render and never
    // recomputed for that task.
    it('renders a contribution registered after the task loaded', async () => {
      const lateContribution = contribution({
        describe: () => ({ rows: [{ key: 'pluginRow' }] }),
        stats: () => <div data-testid="plugin-stat-tiles" />,
      });

      // Plugins have not registered yet — the deep link beats the provider's
      // contribution effect, so the panel first sees an empty registry.
      let renderUtils!: ReturnType<typeof render>;
      await act(async () => {
        renderUtils = render(<TaskDetailPanel taskId="task-1" />);
      });

      expect(screen.queryByTestId('plugin-stat-tiles')).not.toBeInTheDocument();

      // Plugins register: the provider bumps `contributionsVersion`, handing
      // out a new `getContributions` wrapper identity (now returning the
      // contribution). The task in view is unchanged — only the wrapper's
      // identity change can prompt the memo to re-evaluate.
      mockGetContributions.mockReturnValue([lateContribution]);
      mockApplicationsProvider = {
        extensionRegistry: stableExtensionRegistry,
        getContributions: (id: string) => mockGetContributions(id),
        contributionsReady: true,
      };

      await act(async () => {
        renderUtils.rerender(<TaskDetailPanel taskId="task-1" />);
      });

      expect(screen.getByTestId('plugin-stat-tiles')).toBeInTheDocument();
      expect(
        screen.getByTestId('task-detail-summary').getAttribute('data-rows')
      ).toMatch(/^pluginRow/);
    });
  });

  describe('legacy (non-workflow) tasks', () => {
    // No availableTransitions, so there is no transition id to name: the server
    // 400s on a fabricated one and the body must carry resolutionType + newValue.
    const LEGACY_APPROVAL_TASK = {
      ...TASK,
      type: 'RequestApproval',
      category: 'Approval',
      availableTransitions: [],
      payload: { proposedChanges: { owners: { added: ['bob'] } } },
    };

    // The list row carries no availableTransitions; acting on it before the
    // full task lands could take the legacy path for a workflow task.
    it('offers no actions until the full task has loaded', async () => {
      const pending: { resolve?: (value: { data: unknown }) => void } = {};
      mockGetTaskById.mockReturnValue(
        new Promise((resolve) => {
          pending.resolve = resolve;
        })
      );

      await act(async () =>
        render(
          <TaskDetailPanel
            fallbackTask={LEGACY_APPROVAL_TASK as never}
            taskId="task-1"
          />
        )
      );

      expect(screen.getByTestId('task-detail-panel')).toBeInTheDocument();
      expect(screen.queryByTestId('task-approve')).not.toBeInTheDocument();

      await act(async () => pending.resolve?.({ data: LEGACY_APPROVAL_TASK }));

      expect(screen.getByTestId('task-approve')).toBeInTheDocument();
    });

    // The list row has no assignees, payload or ontologyReview: rendering the body
    // from it flashed "Unassigned", a one-event timeline and, for an ontology
    // review, a "could not be loaded" error before the full task replaced them.
    it('renders only the header from the list row until the full task loads', async () => {
      const pending: { resolve?: (value: { data: unknown }) => void } = {};
      mockGetTaskById.mockReturnValue(
        new Promise((resolve) => {
          pending.resolve = resolve;
        })
      );

      await act(async () =>
        render(
          <TaskDetailPanel
            fallbackTask={{ ...LEGACY_APPROVAL_TASK, assignees: [] } as never}
            taskId="task-1"
          />
        )
      );

      expect(screen.getByTestId('task-detail-panel')).toBeInTheDocument();
      expect(screen.getByTestId('loader')).toBeInTheDocument();
      expect(
        screen.queryByTestId('task-detail-summary')
      ).not.toBeInTheDocument();
      expect(
        screen.queryByTestId('task-activity-timeline')
      ).not.toBeInTheDocument();
      expect(screen.queryByText('label.unassigned')).not.toBeInTheDocument();

      await act(async () => pending.resolve?.({ data: LEGACY_APPROVAL_TASK }));

      expect(screen.queryByTestId('loader')).not.toBeInTheDocument();
      expect(screen.getByTestId('task-detail-summary')).toBeInTheDocument();
      expect(screen.getByTestId('task-activity-timeline')).toBeInTheDocument();
    });

    // The placeholder already explains a failed first load; a toast would say it twice.
    it('shows why the task failed to load in place of the body, once, with a retry', async () => {
      mockGetTaskById.mockRejectedValueOnce({ response: { status: 500 } });

      await act(async () =>
        render(
          <TaskDetailPanel
            fallbackTask={LEGACY_APPROVAL_TASK as never}
            taskId="task-1"
          />
        )
      );

      expect(screen.getByTestId('task-detail-panel')).toBeInTheDocument();
      expect(
        screen.getByText('message.something-went-wrong')
      ).toBeInTheDocument();
      expect(mockShowErrorToast).not.toHaveBeenCalled();
      expect(screen.queryByTestId('loader')).not.toBeInTheDocument();
      expect(
        screen.queryByTestId('task-activity-timeline')
      ).not.toBeInTheDocument();

      mockGetTaskById.mockResolvedValueOnce({ data: LEGACY_APPROVAL_TASK });
      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'label.reload' }));
      });

      expect(screen.getByTestId('task-detail-summary')).toBeInTheDocument();
      expect(screen.getByTestId('task-activity-timeline')).toBeInTheDocument();
    });

    // Only the first load gates the actions; a reload after a comment must not
    // blank the buttons (or flip the status label) while it runs.
    it('keeps its actions while a comment reloads the task', async () => {
      mockGetTaskById.mockResolvedValueOnce({ data: LEGACY_APPROVAL_TASK });
      mockAddComment.mockResolvedValue({});

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(screen.getByTestId('task-approve')).toBeInTheDocument();

      const pending: { resolve?: (value: { data: unknown }) => void } = {};
      mockGetTaskById.mockReturnValueOnce(
        new Promise((resolve) => {
          pending.resolve = resolve;
        })
      );
      await act(async () => {
        fireEvent.click(screen.getByTestId('comment-editor'));
      });

      expect(mockGetTaskById).toHaveBeenCalledTimes(2);
      expect(screen.getByTestId('task-approve')).toBeInTheDocument();

      await act(async () => pending.resolve?.({ data: LEGACY_APPROVAL_TASK }));

      expect(screen.getByTestId('task-approve')).toBeInTheDocument();
    });

    // The panel rejects a refused comment, so the composer puts it back.
    it('keeps a refused comment in the composer', async () => {
      const refused = new Error('refused');
      mockGetTaskById.mockResolvedValue({ data: LEGACY_APPROVAL_TASK });
      mockAddComment.mockRejectedValueOnce(refused);

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));
      await act(async () => {
        fireEvent.click(screen.getByTestId('comment-editor'));
      });

      expect(mockShowErrorToast).toHaveBeenCalledWith(refused);
      expect(mockSetEditorContent).toHaveBeenCalledWith(
        expect.stringContaining('edited')
      );
    });

    it('resolves an approve without a transitionId, carrying newValue and the payload', async () => {
      mockGetTaskById.mockResolvedValue({ data: LEGACY_APPROVAL_TASK });
      mockResolveTask.mockResolvedValue({
        ...LEGACY_APPROVAL_TASK,
        status: 'Approved',
      });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));
      await act(async () => {
        fireEvent.click(screen.getByTestId('task-approve'));
      });

      expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
        resolutionType: 'Approved',
        newValue: 'approved',
        payload: { proposedChanges: { owners: { added: ['bob'] } } },
      });
    });

    it('resolves a reject with the rejected sentinel and no payload', async () => {
      mockGetTaskById.mockResolvedValue({ data: LEGACY_APPROVAL_TASK });
      mockResolveTask.mockResolvedValue({
        ...LEGACY_APPROVAL_TASK,
        status: 'Rejected',
      });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));
      await act(async () => {
        fireEvent.click(screen.getByTestId('task-reject'));
      });

      expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
        resolutionType: 'Rejected',
        newValue: 'rejected',
      });
    });

    it('applies the suggested value for a description task', async () => {
      mockGetTaskById.mockResolvedValue({
        data: {
          ...TASK,
          type: 'DescriptionUpdate',
          category: 'MetadataUpdate',
          availableTransitions: [],
          payload: { fieldPath: 'description', newDescription: 'the new one' },
        },
      });
      mockResolveTask.mockResolvedValue({ ...TASK, status: 'Approved' });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));
      await act(async () => {
        fireEvent.click(screen.getByTestId('task-approve'));
      });

      expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
        resolutionType: 'Approved',
        newValue: 'the new one',
        payload: { fieldPath: 'description', newDescription: 'the new one' },
      });
    });

    it('resolves the form schema for a typed task, legacy or workflow', async () => {
      mockGetTaskById.mockResolvedValue({ data: LEGACY_APPROVAL_TASK });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(mockGetResolvedTaskFormSchema).toHaveBeenCalledWith(
        'RequestApproval',
        'Approval',
        expect.objectContaining({
          // The legacy approval mock carries no stamped schema id; the panel
          // forwards `task?.taskFormSchemaId` (undefined here) and the raw
          // payload so Suggestion variants would disambiguate by suggestionType.
          taskFormSchemaId: undefined,
          payload: LEGACY_APPROVAL_TASK.payload,
        })
      );
    });

    // The fix fetches the schema for workflow-driven tasks too, so the
    // transition guard can see `transitionForms` (previously only legacy tasks
    // fetched it, so a workflow transition declaring required form fields was
    // resolved with no payload — silent data loss).
    it('fetches the form schema for a workflow-driven task so the transition guard can see it', async () => {
      mockGetTaskById.mockResolvedValue({
        data: {
          ...TASK,
          type: 'CustomTask',
          category: 'Custom',
          availableTransitions: [
            {
              id: 'approve',
              label: 'Approve',
              resolutionType: 'Approved',
              formRef: 'approve',
              targetTaskStatus: 'Approved',
            },
          ],
        },
      });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(mockGetResolvedTaskFormSchema).toHaveBeenCalledWith(
        'CustomTask',
        'Custom',
        expect.objectContaining({
          taskFormSchemaId: undefined,
          payload: undefined,
        })
      );
    });

    // A typeless task (the fixture's plain TASK) has no schema to fetch; the
    // panel gates nothing and renders actions straight away.
    it('skips the form schema fetch for a typeless workflow task', async () => {
      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(mockGetResolvedTaskFormSchema).not.toHaveBeenCalled();
    });

    it('does not poll for a consumed transition after a legacy resolve', async () => {
      mockGetTaskById.mockResolvedValue({ data: LEGACY_APPROVAL_TASK });
      mockResolveTask.mockResolvedValue({
        ...LEGACY_APPROVAL_TASK,
        status: 'Approved',
      });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));
      await act(async () => {
        fireEvent.click(screen.getByTestId('task-approve'));
      });

      // A legacy resolve is synchronous, so only the initial load hits the API.
      expect(mockGetTaskById).toHaveBeenCalledTimes(1);
    });

    it('offers no generic approve/reject on an incident without transitions', async () => {
      // Incidents need transitionId 'resolve' + Completed + a root cause.
      mockGetTaskById.mockResolvedValue({
        data: {
          ...TASK,
          type: 'TestCaseResolution',
          category: 'Incident',
          availableTransitions: [],
        },
      });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));

      expect(screen.queryByTestId('task-approve')).not.toBeInTheDocument();
      expect(screen.queryByTestId('task-reject')).not.toBeInTheDocument();
    });

    it('keeps the incident resolve transition when the workflow provides one', async () => {
      mockGetTaskById.mockResolvedValue({
        data: {
          ...TASK,
          type: 'TestCaseResolution',
          category: 'Incident',
          availableTransitions: [
            {
              id: 'resolve',
              label: 'Resolve',
              requiresComment: true,
              resolutionType: 'Completed',
            },
          ],
        },
      });
      mockResolveTask.mockResolvedValue({ ...TASK, status: 'Completed' });

      await act(async () => render(<TaskDetailPanel taskId="task-1" />));
      fireEvent.click(screen.getByTestId('task-transition-resolve'));

      // The modal also collects the root cause, stored as testCaseFailureReason.
      expect(screen.getByTestId('modal-root-cause')).toBeInTheDocument();

      await act(async () => {
        fireEvent.click(screen.getByTestId('modal-confirm-with-root-cause'));
      });

      expect(mockResolveTask).toHaveBeenCalledWith('task-1', {
        transitionId: 'resolve',
        resolutionType: 'Completed',
        comment: 'a comment',
        payload: { testCaseFailureReason: 'FalsePositive' },
      });
    });
  });
});

/**
 * What the panel shows for every task type the Triage queue holds, in every
 * state its workflow reaches: the type's badge, and, while it waits on the
 * viewer, the type's own approve and reject wording; once closed, the outcome
 * and no actions. The server side of these states is covered end to end by
 * InboxTaskMatrix.spec.ts on the Tag request.
 */
describe('TaskDetailPanel task matrix', () => {
  const VIEWER = { id: 'u-viewer', name: 'viewer' };
  const LEGACY_TRANSITIONS = [
    { id: 'approve', label: 'label.approve', resolutionType: 'Approved' },
    { id: 'reject', label: 'label.reject', resolutionType: 'Rejected' },
  ];

  const TYPE_CASES = [
    {
      type: 'TagUpdate',
      category: 'MetadataUpdate',
      badge: 'label.tag-request',
      approve: 'label.approve-entity',
      reject: 'label.reject',
    },
    {
      type: 'DescriptionUpdate',
      category: 'MetadataUpdate',
      badge: 'label.description',
      approve: 'label.approve',
      reject: 'label.reject',
    },
    {
      type: 'OwnershipUpdate',
      category: 'MetadataUpdate',
      badge: 'label.ownership',
      approve: 'label.assign-entity',
      reject: 'label.dismiss',
    },
    {
      type: 'TierUpdate',
      category: 'MetadataUpdate',
      badge: 'label.tier',
      approve: 'label.approve',
      reject: 'label.reject',
    },
    {
      type: 'DomainUpdate',
      category: 'MetadataUpdate',
      badge: 'label.domain',
      approve: 'label.approve',
      reject: 'label.reject',
    },
    {
      type: 'Suggestion',
      category: 'MetadataUpdate',
      badge: 'label.suggestion',
      approve: 'label.approve',
      reject: 'label.reject',
    },
    {
      type: 'RequestApproval',
      category: 'Approval',
      badge: 'label.approval',
      approve: 'label.approve',
      reject: 'label.reject',
    },
    {
      type: 'CustomTask',
      category: 'Custom',
      badge: 'label.custom-task',
      approve: 'label.approve',
      reject: 'label.reject',
    },
    {
      type: 'DataQualityReview',
      category: 'Review',
      badge: 'label.data-quality-review',
      approve: 'label.approve',
      reject: 'label.reject',
    },
    {
      type: 'PipelineReview',
      category: 'Review',
      badge: 'label.pipeline-review',
      approve: 'label.approve',
      reject: 'label.reject',
    },
    {
      type: 'GlossaryApproval',
      category: 'Approval',
      badge: 'label.glossary',
      approve: 'label.approve',
      reject: 'label.reject',
    },
  ];

  // Whole text, so `label.approve` cannot pass for `label.approve-entity`.
  const exactly = (text: string) => new RegExp(`^${text}$`);

  const renderTask = async (task: Record<string, unknown>) => {
    mockGetTaskById.mockResolvedValue({
      data: { ...TASK, assignees: [{ ...VIEWER, type: 'user' }], ...task },
    });
    await act(async () => render(<TaskDetailPanel taskId="task-1" />));
  };

  beforeEach(() => {
    mockCurrentUser = VIEWER;
  });

  describe.each(TYPE_CASES)(
    '$type',
    ({ type, category, badge, approve, reject }) => {
      it('waits on the viewer with the type’s own actions while open', async () => {
        await renderTask({
          type,
          category,
          status: 'Open',
          availableTransitions: LEGACY_TRANSITIONS,
        });

        expect(screen.getByTestId('task-type-badge')).toHaveTextContent(
          exactly(badge)
        );
        expect(screen.getByTestId('task-status-badge')).toHaveTextContent(
          exactly('label.pending-approval')
        );
        expect(screen.getByTestId('task-approve')).toHaveTextContent(
          exactly(approve)
        );
        expect(screen.getByTestId('task-reject')).toHaveTextContent(
          exactly(reject)
        );
      });

      it.each(['Approved', 'Rejected', 'Cancelled'])(
        'reads as %s once closed, with nothing left to do',
        async (status) => {
          await renderTask({
            type,
            category,
            status,
            availableTransitions: [],
          });

          expect(screen.getByTestId('task-type-badge')).toHaveTextContent(
            exactly(badge)
          );
          expect(screen.getByTestId('task-status-badge')).toHaveTextContent(
            exactly(`label.${status.toLowerCase()}`)
          );
          expect(screen.queryByTestId('task-approve')).not.toBeInTheDocument();
          expect(screen.queryByTestId('task-reject')).not.toBeInTheDocument();
        }
      );
    }
  );

  // An incident moves through its own transitions, never a generic approve or
  // reject.
  describe('IncidentResolution', () => {
    it.each([
      { status: 'Open', transitions: ['ack'] },
      { status: 'InProgress', transitions: ['resolve'] },
      { status: 'Completed', transitions: [] },
    ])('offers $transitions while $status', async ({ status, transitions }) => {
      await renderTask({
        type: 'IncidentResolution',
        category: 'Incident',
        status,
        availableTransitions: transitions.map((id) => ({
          id,
          label: `label.${id}`,
        })),
      });

      expect(screen.getByTestId('task-type-badge')).toHaveTextContent(
        exactly('label.incident')
      );

      for (const id of transitions) {
        expect(screen.getByTestId(`task-transition-${id}`)).toBeInTheDocument();
      }

      expect(screen.queryByTestId('task-approve')).not.toBeInTheDocument();
      expect(screen.queryByTestId('task-reject')).not.toBeInTheDocument();
    });

    it('reads as completed once resolved', async () => {
      await renderTask({
        type: 'IncidentResolution',
        category: 'Incident',
        status: 'Completed',
        availableTransitions: [],
      });

      expect(screen.getByTestId('task-status-badge')).toHaveTextContent(
        exactly('label.completed')
      );
    });
  });
});

describe('TaskDetailPanel for a batch approval', () => {
  const BATCH_TASK = {
    ...TASK,
    type: 'BatchApproval',
    about: {
      id: 'wf-1',
      type: 'workflowDefinition',
      name: 'CertifyTables',
      fullyQualifiedName: 'CertifyTables',
    },
    payload: { node: 'approveTables', runId: 'run-7' },
  };

  it('decides items in the batch panel, never the whole task from the header', async () => {
    mockGetTaskById.mockResolvedValue({ data: BATCH_TASK });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    expect(screen.getByTestId('batch-approval-items')).toHaveAttribute(
      'data-can-decide',
      'true'
    );
    expect(screen.queryByTestId('task-asset-card')).not.toBeInTheDocument();
    expect(screen.queryByTestId('task-approve')).not.toBeInTheDocument();
    expect(screen.queryByTestId('task-reject')).not.toBeInTheDocument();
  });

  it('keeps the batch read only for a viewer denied ResolveTask', async () => {
    mockGetTaskById.mockResolvedValue({ data: BATCH_TASK });
    mockGetEntityPermission.mockResolvedValue({ ResolveTask: false });

    await act(async () => render(<TaskDetailPanel taskId="task-1" />));

    expect(screen.getByTestId('batch-approval-items')).toHaveAttribute(
      'data-can-decide',
      'false'
    );
  });
});
