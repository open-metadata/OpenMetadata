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
/**
 * The Incident tab of a test case (`/test-case/<fqn>/issues`): the incident
 * task opens in the same task panel as the Inbox, with its comments (#33112)
 * and the incident's full status history as the activity timeline.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { ResolveTask } from '../../../../generated/api/tasks/resolveTask';
import { Operation } from '../../../../generated/entity/policies/policy';
import {
  TaskAvailableTransition,
  TaskCategory,
  TaskStatus,
  TaskType,
} from '../../../../generated/entity/tasks/task';
import { TestCaseStatus } from '../../../../generated/tests/testCase';
import {
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../../generated/tests/testCaseResolutionStatus';
import { permissionQueryKeys } from '../../../../hooks/useEntityPermissions/permissionQueryKeys';
import { queryClient } from '../../../../queryClient';
import {
  openOwnerPicker,
  servePickers,
  USERS,
} from '../../entity-matrix/entityMatrix';
import {
  makeIncident,
  makeTestCase,
  serveTestCasePage,
  TABLE_TESTS_EDITOR,
  TEST_CASE_EDITOR,
  TEST_CASE_VIEWER,
} from '../../fixtures/dataQuality';
import { uid } from '../../fixtures/entities';
import { permissionsFor, Persona, servePersona } from '../../fixtures/personas';
import { worker } from '../../msw';
import { networkIdle } from '../../network';
import { renderApp } from '../../renderWithApp';
import {
  serveTasks,
  taskOf,
  TaskServer,
  userRef,
} from '../../tasks/taskServer';
import { scaled, suiteTimeout } from '../../timeouts';

const TEST_CASE = makeTestCase(1, { status: TestCaseStatus.Failed });
const INCIDENT = makeIncident(TEST_CASE);
const STATE_ID = INCIDENT.stateId ?? '';
/** The incident workflow's transitions out of its New stage. */
const TRANSITIONS: TaskAvailableTransition[] = [
  {
    id: 'ack',
    label: 'Acknowledge',
    targetStageId: 'ack',
    targetTaskStatus: TaskStatus.InProgress,
  },
  {
    id: 'resolve',
    label: 'Resolve',
    targetStageId: 'resolved',
    targetTaskStatus: TaskStatus.Completed,
    requiresComment: true,
  },
];
/** In task-first mode the incident task's id is the incident's stateId. */
const TEST_CASE_REF = {
  id: TEST_CASE.id ?? '',
  type: 'testCase',
  name: TEST_CASE.name,
  fullyQualifiedName: TEST_CASE.fullyQualifiedName,
};
const INCIDENT_TASK = taskOf(1, TEST_CASE_REF, {
  id: STATE_ID,
  category: TaskCategory.Incident,
  type: TaskType.TestCaseResolution,
  payload: {},
  availableTransitions: TRANSITIONS,
});

const panel = () => page.getByTestId('task-detail-panel');
const timeline = () => panel().getByTestId('task-activity-timeline');

/**
 * `serveMore` adds handlers that take precedence over the page's own. Without a
 * `persona` the viewer is an admin.
 */
const openIncidentTab = async (
  serveMore?: (tasks: TaskServer) => void,
  incidentTask = INCIDENT_TASK,
  persona?: Persona
) => {
  queryClient.clear();
  // The server reports an incident by its newest record, filed under the task id.
  serveTestCasePage(TEST_CASE, {
    incident: { ...INCIDENT, stateId: incidentTask.id },
  });
  const tasks = serveTasks([incidentTask]);
  if (persona) {
    servePersona(persona);
  }
  serveMore?.(tasks);
  await renderApp(
    `/test-case/${TEST_CASE.fullyQualifiedName}/issues`,
    persona?.user
  );

  await expect.element(panel(), { timeout: scaled(60_000) }).toBeVisible();

  await networkIdle();

  return tasks;
};

const TEAM = {
  id: uid('7ea40000', 1),
  type: 'team',
  name: 'acme_cart_and_checkout',
  displayName: 'Acme Cart and Checkout',
};

const statusRecord = (
  index: number,
  type: TestCaseResolutionStatusTypes
): TestCaseResolutionStatus => {
  const user = {
    id: uid('4e570000', index + 1),
    type: 'user',
    name: `history_event_${index}`,
    displayName: `History event ${index}`,
  };

  return {
    id: uid('4157e000', index + 1),
    stateId: STATE_ID,
    testCaseReference: INCIDENT.testCaseReference,
    timestamp: index + 1,
    updatedAt: Date.UTC(2026, 0, index + 1),
    testCaseResolutionStatusType: type,
    updatedBy: user,
    testCaseResolutionStatusDetails:
      type === TestCaseResolutionStatusTypes.Assigned
        ? { assignee: TEAM }
        : undefined,
  };
};

/** Newest first, as the server lists them. */
const HISTORY = [
  statusRecord(0, TestCaseResolutionStatusTypes.New),
  statusRecord(1, TestCaseResolutionStatusTypes.Assigned),
  statusRecord(2, TestCaseResolutionStatusTypes.ACK),
].reverse();

/** GET …/testCaseIncidentStatus/stateId/:stateId, recording each request. */
const serveHistory = () => {
  const requests: URL[] = [];
  worker.use(
    http.get(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/:stateId',
      ({ request }) => {
        requests.push(new URL(request.url));

        return HttpResponse.json({
          data: HISTORY,
          paging: { total: HISTORY.length },
        });
      }
    )
  );

  return requests;
};

/**
 * POST /tasks/:id/resolve as the incident workflow answers it: the task takes
 * the transition's target status and has no transition left to offer.
 */
const serveIncidentTransitions = (tasks: TaskServer) => {
  const bodies: ResolveTask[] = [];
  worker.use(
    http.post('/api/v1/tasks/:id/resolve', async ({ params, request }) => {
      const body = (await request.json()) as ResolveTask;
      bodies.push(body);
      const transition = TRANSITIONS.find(({ id }) => id === body.transitionId);
      const current = tasks.current(String(params.id));
      const task = {
        ...current,
        status: transition?.targetTaskStatus ?? current.status,
        updatedAt: (current.updatedAt ?? 0) + 1,
        availableTransitions: [],
      };
      tasks.add(task);

      return HttpResponse.json(task);
    })
  );

  return bodies;
};

const resolveWithMissingData = async () => {
  await userEvent.click(panel().getByTestId('task-transition-resolve'));
  const modal = page
    .getByRole('dialog')
    .filter({ has: page.getByTestId('task-action-root-cause') });
  await userEvent.click(
    modal.getByTestId('task-action-root-cause').getByRole('button')
  );
  await userEvent.click(page.getByRole('option', { name: 'MissingData' }));
  await userEvent.click(
    modal.getByTestId('task-action-comment').getByRole('textbox')
  );
  await userEvent.keyboard('Rows went missing upstream');
  await userEvent.click(modal.getByTestId('task-action-comment-confirm'));
};

const lastListGroup = (tasks: TaskServer) =>
  tasks.lists.at(-1)?.get('statusGroup');

describe('Test case Incident tab', suiteTimeout(120_000), () => {
  test('posts a comment on the incident task, then deletes it', async () => {
    const tasks = await openIncidentTab();
    const message = 'Incident tab comment';
    const editor = panel()
      .getByTestId('inbox-comment-composer')
      .getByCSS('.ql-editor');

    await expect.element(editor).toBeVisible();

    await userEvent.click(editor);
    await userEvent.keyboard(message);
    await userEvent.click(panel().getByTestId('send-button'));

    await expect.poll(() => tasks.comments).toHaveLength(1);
    expect(tasks.comments[0].id).toBe(STATE_ID);

    const card = timeline()
      .getByTestId('task-comment-card')
      .filter({ hasText: message });

    await expect.element(card).toBeVisible();

    const commentId = tasks.current(STATE_ID).comments?.[0].id;
    await userEvent.hover(card);
    await userEvent.click(card.getByTestId('delete-task-comment'));
    await userEvent.click(
      page.getByTestId('delete-modal').getByTestId('confirm-button')
    );

    await expect
      .poll(() => tasks.deletedComments)
      .toEqual([{ id: STATE_ID, commentId }]);
    await expect.element(card).not.toBeInTheDocument();
  });

  test('shows the whole status history, oldest first, naming the assignee', async () => {
    let requests: URL[] = [];
    await openIncidentTab(() => {
      requests = serveHistory();
    });

    const events = timeline().getByTestId('task-timeline-event');

    await expect
      .poll(() => events.elements().map((node) => node.textContent ?? ''))
      .toEqual([
        expect.stringContaining('History event 0 opened this incident'),
        expect.stringContaining(
          'History event 1 assigned the incident to Acme Cart and Checkout'
        ),
        expect.stringContaining('History event 2 acknowledged the incident'),
      ]);

    const history = requests.at(-1)?.searchParams;

    expect(history?.has('limit')).toBe(false);
    expect(history?.has('after')).toBe(false);
  });

  // Before the upgrade the chain lives under the old state id. The upgrade
  // files a second New and a copy of the last step under the task id, and the
  // workflow files every later record there.
  test('a migrated incident shows each step once and acts under its task id', async () => {
    const migratedTask = {
      ...INCIDENT_TASK,
      id: uid('7a5c0000', 9),
      payload: { testCaseResolutionStatusId: STATE_ID },
    };
    const underTaskId = (
      index: number,
      type: TestCaseResolutionStatusTypes
    ) => ({
      ...statusRecord(index, type),
      stateId: migratedTask.id,
    });
    let bodies: ResolveTask[] = [];
    await openIncidentTab((server) => {
      bodies = serveIncidentTransitions(server);
      worker.use(
        http.get(
          '/api/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/:stateId',
          ({ params }) => {
            const before = [
              statusRecord(1, TestCaseResolutionStatusTypes.Assigned),
              statusRecord(0, TestCaseResolutionStatusTypes.New),
            ];
            const after = [
              ...(bodies.length
                ? [underTaskId(4, TestCaseResolutionStatusTypes.ACK)]
                : []),
              underTaskId(3, TestCaseResolutionStatusTypes.Assigned),
              underTaskId(2, TestCaseResolutionStatusTypes.New),
            ];
            const data = params.stateId === migratedTask.id ? after : before;

            return HttpResponse.json({ data, paging: { total: data.length } });
          }
        )
      );
    }, migratedTask);
    const events = () =>
      timeline()
        .getByTestId('task-timeline-event')
        .elements()
        .map((node) => node.textContent ?? '');
    const beforeUpgrade = [
      expect.stringContaining('History event 0 opened this incident'),
      expect.stringContaining(
        'History event 1 assigned the incident to Acme Cart and Checkout'
      ),
    ];

    await expect.poll(events).toEqual(beforeUpgrade);

    await userEvent.click(panel().getByTestId('task-transition-ack'));

    await expect
      .element(page.getByTestId(`${TEST_CASE.name}-status`))
      .toHaveTextContent('Ack');
    await expect
      .poll(events)
      .toEqual([
        ...beforeUpgrade,
        expect.stringContaining('History event 4 acknowledged the incident'),
      ]);
  });

  test('Resolve takes a root cause and a comment, then lists the incident as closed', async () => {
    let bodies: ResolveTask[] = [];
    const tasks = await openIncidentTab((server) => {
      bodies = serveIncidentTransitions(server);
    });
    // The closed list is not cached yet; loading it must not remount the panel.
    const panelNode = panel().element();

    await resolveWithMissingData();

    await expect.poll(() => bodies).toHaveLength(1);
    expect(bodies[0]).toMatchObject({
      transitionId: 'resolve',
      payload: { testCaseFailureReason: 'MissingData' },
    });
    expect(bodies[0].comment).toContain('Rows went missing upstream');

    await expect.poll(() => lastListGroup(tasks)).toBe('closed');
    await expect
      .element(page.getByTestId('closed-task'))
      .toHaveTextContent('1 Closed');
    await expect
      .element(page.getByTestId(`inbox-task-${STATE_ID}`))
      .toBeVisible();
    await expect.element(panel()).toBeVisible();
    expect(panelNode.isConnected).toBe(true);
  });

  test('Acknowledge keeps the incident on the open list and updates the header', async () => {
    let bodies: ResolveTask[] = [];
    const newStatus = statusRecord(0, TestCaseResolutionStatusTypes.New);
    const ackStatus = statusRecord(1, TestCaseResolutionStatusTypes.ACK);
    const tasks = await openIncidentTab((server) => {
      bodies = serveIncidentTransitions(server);
      worker.use(
        http.get(
          '/api/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/:stateId',
          () => {
            const statuses = bodies.length
              ? [ackStatus, newStatus]
              : [newStatus];

            return HttpResponse.json({
              data: statuses,
              paging: { total: statuses.length },
            });
          }
        )
      );
    });
    const headerStatus = page.getByTestId(`${TEST_CASE.name}-status`);

    await expect.element(headerStatus).toHaveTextContent('New');

    const listReads = tasks.lists.length;

    await userEvent.click(panel().getByTestId('task-transition-ack'));

    await expect.poll(() => bodies).toHaveLength(1);
    expect(bodies[0]).toMatchObject({ transitionId: 'ack' });

    await expect.poll(() => tasks.lists.length).toBeGreaterThan(listReads);
    expect(lastListGroup(tasks)).toBe('open');
    await expect
      .element(page.getByTestId('open-task'))
      .toHaveTextContent('1 Open');
    await expect.element(headerStatus).toHaveTextContent('Ack');
    await expect
      .element(page.getByTestId(`inbox-task-${STATE_ID}`))
      .toBeVisible();
  });

  // A severity edit changes the status record only, never the task.
  test('a severity change in the page header reaches the open task panel', async () => {
    await openIncidentTab();
    const severityTile = panel().getByTestId(/-severity$/);

    await expect.element(severityTile).toHaveTextContent('Severity 1');

    await userEvent.click(page.getByTestId('edit-severity-icon'));
    await userEvent.click(
      page.getByTestId('severity-select').getByRole('button')
    );
    await userEvent.click(page.getByRole('option', { name: 'Severity 3' }));
    await userEvent.click(page.getByRole('button', { name: 'Save' }));

    await expect.element(severityTile).toHaveTextContent('Severity 3');
  });

  test('an Ack from the page header reaches the open task panel', async () => {
    let bodies: ResolveTask[] = [];
    const newStatus = statusRecord(0, TestCaseResolutionStatusTypes.New);
    const ackStatus = statusRecord(1, TestCaseResolutionStatusTypes.ACK);
    await openIncidentTab((server) => {
      bodies = serveIncidentTransitions(server);
      worker.use(
        http.get(
          '/api/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/:stateId',
          () => {
            const statuses = bodies.length
              ? [ackStatus, newStatus]
              : [newStatus];

            return HttpResponse.json({
              data: statuses,
              paging: { total: statuses.length },
            });
          }
        )
      );
    });

    await expect
      .element(panel().getByTestId('task-transition-ack'))
      .toBeVisible();

    // The status modal lists users for its assignee picker.
    worker.use(
      http.get('/api/v1/users', () =>
        HttpResponse.json({ data: [], paging: { total: 0 } })
      )
    );
    await userEvent.click(page.getByTestId('edit-resolution-icon'));
    await userEvent.click(
      page.getByTestId('test-case-resolution-status-type').getByRole('button')
    );
    await userEvent.click(
      page.getByRole('option', { name: 'Ack', exact: true })
    );
    await userEvent.click(page.getByRole('button', { name: 'Save' }));

    await expect.poll(() => bodies).toHaveLength(1);
    expect(bodies[0]).toMatchObject({ transitionId: 'ack' });
    await expect
      .element(page.getByTestId(`${TEST_CASE.name}-status`))
      .toHaveTextContent('Ack');
    await expect
      .element(panel().getByTestId('task-transition-ack'))
      .not.toBeInTheDocument();
    await expect
      .element(timeline())
      .toHaveTextContent('acknowledged the incident');
  });

  test('the resolved incident stays selected when the closed list is already loaded', async () => {
    const earlierIncident = taskOf(2, TEST_CASE_REF, {
      category: TaskCategory.Incident,
      type: TaskType.TestCaseResolution,
      status: TaskStatus.Completed,
      payload: {},
    });
    const tasks = await openIncidentTab((server) => {
      server.add(earlierIncident);
      serveIncidentTransitions(server);
    });

    await userEvent.click(page.getByTestId('closed-task'));

    await expect
      .element(panel())
      .toHaveTextContent(earlierIncident.taskId ?? '');

    await userEvent.click(page.getByTestId('open-task'));

    await expect.element(panel()).toHaveTextContent(INCIDENT_TASK.taskId ?? '');

    await resolveWithMissingData();

    await expect.poll(() => lastListGroup(tasks)).toBe('closed');

    await networkIdle();

    await expect.element(panel()).toHaveTextContent(INCIDENT_TASK.taskId ?? '');
    await expect
      .element(panel())
      .not.toHaveTextContent(earlierIncident.taskId ?? '');
  });

  // The server resolves an incident for ResolveTask on the task, or for
  // EditStatus/EditTests/EditAll on the test case or EditTests/EditAll on its
  // table; that it refuses anyone else is TaskResourceIT's job.
  describe('incident actions follow the viewer’s permission', () => {
    const transition = (id: string) =>
      panel().getByTestId(`task-transition-${id}`);

    test('a user who can only view the test case gets none', async () => {
      await openIncidentTab(undefined, INCIDENT_TASK, TEST_CASE_VIEWER);

      // The composer renders once the full task has loaded, which is also
      // when the actions would.
      await expect
        .element(panel().getByTestId('inbox-comment-composer'))
        .toBeVisible();

      await networkIdle();

      await expect.element(transition('ack')).not.toBeInTheDocument();
      await expect.element(transition('resolve')).not.toBeInTheDocument();
    });

    test.each([
      ['edits the test case', TEST_CASE_EDITOR],
      ['edits the tests of its table', TABLE_TESTS_EDITOR],
    ])('a user who %s gets Acknowledge and Resolve', async (_, persona) => {
      await openIncidentTab(undefined, INCIDENT_TASK, persona);

      await expect.element(transition('ack')).toBeVisible();
      await expect.element(transition('resolve')).toBeVisible();
    });

    test('a viewer whose right was taken away since the last visit loses them', async () => {
      const key = permissionQueryKeys.entityById(ResourceEntity.TASK, STATE_ID);
      await openIncidentTab(
        // The answer the last visit left behind, still fresh in the cache.
        () => queryClient.setQueryData(key, { [Operation.ResolveTask]: true }),
        INCIDENT_TASK,
        TEST_CASE_VIEWER
      );

      await expect.element(panel()).toBeVisible();
      await expect
        .poll(() => queryClient.getQueryData(key))
        .toMatchObject({ [Operation.ResolveTask]: false });
      await expect.element(transition('ack')).not.toBeInTheDocument();
    });

    test('an assignee who hands the incident to someone else loses them', async () => {
      const viewer = TEST_CASE_VIEWER.user;
      const reassign: TaskAvailableTransition = {
        id: 'reassign',
        label: 'Reassign',
        targetStageId: 'assigned',
        targetTaskStatus: TaskStatus.InProgress,
      };
      const assigned = {
        ...INCIDENT_TASK,
        assignees: [userRef(viewer)],
        workflowStageId: 'assigned',
        // The header shows two actions as buttons and folds the rest away.
        availableTransitions: [reassign, TRANSITIONS[0]],
      };
      await openIncidentTab(
        (tasks) =>
          worker.use(
            // TaskAuthorPolicy: ResolveTask for the task's current assignees.
            http.get('/api/v1/permissions/task/:id', ({ params }) => {
              const isAssignee = tasks
                .current(String(params.id))
                .assignees?.some(({ id }) => id === viewer.id);

              return HttpResponse.json(
                permissionsFor(
                  {
                    ...TEST_CASE_VIEWER,
                    allowedOn: {
                      [ResourceEntity.TASK]: isAssignee
                        ? [Operation.ResolveTask]
                        : [],
                    },
                  },
                  ResourceEntity.TASK
                )
              );
            }),
            http.post(
              '/api/v1/tasks/:id/resolve',
              async ({ params, request }) => {
                const { payload } = (await request.json()) as ResolveTask;
                const current = tasks.current(String(params.id));
                const task = {
                  ...current,
                  assignees: payload?.assignees,
                  updatedAt: (current.updatedAt ?? 0) + 1,
                };
                tasks.add(task);

                return HttpResponse.json(task);
              }
            )
          ),
        assigned,
        TEST_CASE_VIEWER
      );

      await expect.element(transition('ack')).toBeVisible();

      servePickers();
      await openOwnerPicker('Users', 'task-transition-reassign');
      await userEvent.click(
        page
          .getByTestId('owner-option')
          .filter({ hasText: USERS[1].displayName })
      );

      await expect.element(transition('ack')).not.toBeInTheDocument();
      await expect.element(transition('reassign')).not.toBeInTheDocument();
      await expect.element(panel()).toBeVisible();
    });
  });
});
