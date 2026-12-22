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
 * task's own task tab (not the activity-feed drawer), its comments (#33112),
 * and the incident's status history, read a page at a time by cursor.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  TaskCategory,
  TaskType,
} from '../../../../generated/entity/tasks/task';
import { TestCaseFailureReasonType } from '../../../../generated/tests/resolved';
import { TestCaseStatus } from '../../../../generated/tests/testCase';
import {
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../../generated/tests/testCaseResolutionStatus';
import { queryClient } from '../../../../queryClient';
import {
  makeIncident,
  makeTestCase,
  serveTestCasePage,
} from '../../fixtures/dataQuality';
import { uid } from '../../fixtures/entities';
// Registers the `getByCSS` locator.
import '../../entity-matrix/entityMatrix';
import { worker } from '../../msw';
import { networkIdle } from '../../network';
import { renderApp } from '../../renderWithApp';
import { serveTasks, taskOf } from '../../tasks/taskServer';
import { scaled, suiteTimeout } from '../../timeouts';

/** The history page size the tab asks for (PAGE_SIZE_LARGE). */
const HISTORY_PAGE_SIZE = 50;

const TEST_CASE = makeTestCase(1, { status: TestCaseStatus.Failed });
const INCIDENT = makeIncident(TEST_CASE);
const STATE_ID = INCIDENT.stateId ?? '';
/** In task-first mode the incident task's id is the incident's stateId. */
const INCIDENT_TASK = taskOf(
  1,
  {
    id: TEST_CASE.id ?? '',
    type: 'testCase',
    name: TEST_CASE.name,
    fullyQualifiedName: TEST_CASE.fullyQualifiedName,
  },
  {
    id: STATE_ID,
    category: TaskCategory.Incident,
    type: TaskType.TestCaseResolution,
    payload: {},
  }
);

const taskTab = () => page.getByTestId('task-tab');
const header = () => page.getByTestId('incident-manager-task-header-container');

/** `serveMore` adds handlers that take precedence over the page's own. */
const openIncidentTab = async (serveMore?: () => void) => {
  queryClient.clear();
  serveTestCasePage(TEST_CASE, { incident: INCIDENT });
  // Registered after the test case page, so its task handlers answer.
  const tasks = serveTasks([INCIDENT_TASK]);
  serveMore?.();
  await renderApp(`/test-case/${TEST_CASE.fullyQualifiedName}/issues`);

  await expect.element(taskTab(), { timeout: scaled(60_000) }).toBeVisible();

  await networkIdle();

  return tasks;
};

const event = (index: number): TestCaseResolutionStatus => {
  const user = {
    id: uid('4e570000', index + 1),
    type: 'user',
    name: `history_event_${index}`,
    displayName: `History event ${index}`,
  };
  const isNewest = index === HISTORY_PAGE_SIZE + 1;

  return {
    id: uid('4157e000', index + 1),
    stateId: STATE_ID,
    testCaseReference: INCIDENT.testCaseReference,
    timestamp: index + 1,
    updatedAt: Date.UTC(2026, 0, index + 1),
    testCaseResolutionStatusType: isNewest
      ? TestCaseResolutionStatusTypes.Resolved
      : index === 0
      ? TestCaseResolutionStatusTypes.New
      : TestCaseResolutionStatusTypes.ACK,
    updatedBy: user,
    testCaseResolutionStatusDetails: {
      resolvedBy: user,
      testCaseFailureReason: TestCaseFailureReasonType.FalsePositive,
    },
  };
};

/** Newest first, one more than a page plus one, as the server lists them. */
const HISTORY = Array.from({ length: HISTORY_PAGE_SIZE + 2 }, (_, index) =>
  event(index)
).reverse();
const cursorOf = (status: TestCaseResolutionStatus) =>
  btoa(`${status.timestamp}|${status.id}`);
const CURSOR = cursorOf(HISTORY[HISTORY_PAGE_SIZE - 1]);

/**
 * GET …/testCaseIncidentStatus/stateId/:stateId paged by `limit` and the
 * `after` cursor of the page's last record. The older page answers only once
 * `releaseOlder` is called.
 */
const serveHistory = () => {
  let releaseOlder = () => {};
  const olderGate = new Promise<void>((resolve) => {
    releaseOlder = resolve;
  });
  const requests: URL[] = [];
  worker.use(
    http.get(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/:stateId',
      async ({ request }) => {
        const url = new URL(request.url);
        requests.push(url);
        const after = url.searchParams.get('after');
        const limit = Number(url.searchParams.get('limit') ?? HISTORY.length);
        if (after) {
          await olderGate;
        }
        const data = after
          ? HISTORY.slice(HISTORY_PAGE_SIZE)
          : HISTORY.slice(0, limit);

        return HttpResponse.json({
          data,
          paging: {
            total: HISTORY.length,
            after:
              !after && data.length < HISTORY.length
                ? cursorOf(data[data.length - 1])
                : undefined,
          },
        });
      }
    )
  );

  return { requests, releaseOlder };
};

/** The event numbers the timeline shows, oldest first. */
const historyLabels = () =>
  header()
    .getByTestId('task-resolution-steps')
    .getByText(/^By History event \d+ on/)
    .elements()
    .map((node) => Number(/event (\d+)/.exec(node.textContent ?? '')?.[1]));

const range = (from: number, to: number) =>
  Array.from({ length: to - from + 1 }, (_, i) => from + i);

describe('Test case Incident tab', suiteTimeout(120_000), () => {
  test('posts a comment on the incident task, then deletes it', async () => {
    const tasks = await openIncidentTab();
    const message = 'Incident tab comment';

    await userEvent.click(taskTab().getByTestId('comments-input-field'));
    const editor = taskTab()
      .getByTestId('editor-wrapper')
      .getByCSS('.ql-editor');

    await expect.element(editor).toBeVisible();

    await userEvent.click(editor);
    await userEvent.keyboard(message);
    await userEvent.click(taskTab().getByTestId('send-button'));

    await expect.poll(() => tasks.comments).toHaveLength(1);
    expect(tasks.comments[0].id).toBe(STATE_ID);

    const card = taskTab()
      .getByTestId('feed-reply-card')
      .filter({ hasText: message });

    await expect.element(card).toBeVisible();

    const commentId = tasks.current(STATE_ID).comments?.[0].id;
    await userEvent.click(card.getByTestId('conversation-actions'));
    await userEvent.click(page.getByRole('menuitem', { name: 'Delete' }));
    await userEvent.click(page.getByTestId('save-button'));

    await expect
      .poll(() => tasks.deletedComments)
      .toEqual([{ id: STATE_ID, commentId }]);
    await expect.element(card).not.toBeInTheDocument();
  });

  test('Load more fetches older history by cursor and keeps the latest status', async () => {
    let history = { requests: [] as URL[], releaseOlder: () => {} };
    await openIncidentTab(() => {
      history = serveHistory();
    });

    await expect.element(header()).toBeVisible();
    await expect.poll(historyLabels).toEqual(range(2, HISTORY_PAGE_SIZE + 1));
    await expect
      .element(header().getByTestId('failure-reason'))
      .toHaveTextContent('FalsePositive');

    const first = history.requests.at(-1)?.searchParams;

    expect(first?.get('limit')).toBe(String(HISTORY_PAGE_SIZE));
    expect(first?.has('after')).toBe(false);

    const loadMore = header().getByRole('button', { name: 'Load more' });
    try {
      await userEvent.click(loadMore);

      await expect
        .poll(() => history.requests.at(-1)?.searchParams.get('after'))
        .toBe(CURSOR);
      // While the older page loads, the button shows a spinner and is disabled.
      await expect
        .element(header().getByRole('button', { disabled: true }))
        .toBeVisible();
    } finally {
      // A failed step must not leave the held request hanging the next test.
      history.releaseOlder();
    }

    await expect.poll(historyLabels).toEqual(range(1, HISTORY_PAGE_SIZE + 1));
    await expect
      .element(
        header()
          .getByTestId('task-resolution-steps')
          .getByText('New', { exact: true })
      )
      .toBeVisible();
    await expect
      .element(header().getByTestId('failure-reason'))
      .toHaveTextContent('FalsePositive');
    await expect.element(loadMore).not.toBeInTheDocument();
  });
});
