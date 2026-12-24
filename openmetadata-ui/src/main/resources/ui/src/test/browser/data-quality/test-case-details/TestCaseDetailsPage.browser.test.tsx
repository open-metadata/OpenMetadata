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
 * The test case details page. AI mode (`/observability/test-case/:fqn`)
 * renders the app-mode page, which the Playwright specs it replaces open;
 * the version history is the classic page's (`/test-case/:fqn/versions/:v`).
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TestCase, TestCaseStatus } from '../../../../generated/tests/testCase';
import { TestCaseResolutionStatusTypes } from '../../../../generated/tests/testCaseResolutionStatus';
import { TestDataType } from '../../../../generated/tests/testDefinition';
import { TaskCategory, TaskEntityType } from '../../../../rest/tasksAPI';
import {
  makeBasicTestSuite,
  makeIncident,
  makeLogicalTestSuite,
  makeSuitePipeline,
  makeTestCase,
  makeTestCaseResult,
  serveTestCasePage,
  TestCasePageOptions,
} from '../../fixtures/dataQuality';
import { serveSearch } from '../../fixtures/paging';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../../fixtures/personas';
import { makeTable } from '../../fixtures/table';
import { EMPTY_LIST, worker } from '../../msw';
import { networkIdle } from '../../network';
import { currentUrl, renderAiApp, renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const byTestId = (id: string) => page.getByTestId(id);

const rectOf = (id: string) => {
  const element = byTestId(id).element();

  return element.getBoundingClientRect();
};

const TABLE_SUITE = makeBasicTestSuite();
const BUNDLE_SUITE = makeLogicalTestSuite(1);

/** A table row count test between 12 and 34, in a table suite and a bundle suite. */
const ROW_COUNT_TEST = makeTestCase(1, {
  testSuites: [TABLE_SUITE, BUNDLE_SUITE],
  parameterValues: [
    { name: 'minValue', value: '12' },
    { name: 'maxValue', value: '34' },
  ],
  dataQualityDimension: {
    id: '0d1e0000-0000-4000-8000-000000000001',
    type: 'dataQualityDimension',
    name: 'Integrity',
  },
  testCaseResult: makeTestCaseResult(Date.now(), TestCaseStatus.Success, {
    result: 'Found rowCount=20 vs. the expected range 12 to 34',
  }),
});

const ROW_COUNT_DEFINITION: TestCasePageOptions['testDefinition'] = {
  parameterDefinition: [
    { name: 'minValue', displayName: 'Min', dataType: TestDataType.Int },
    { name: 'maxValue', displayName: 'Max', dataType: TestDataType.Int },
  ],
};

/** The page as the user opens it: AI mode, on the results tab. */
const openDetails = async (
  testCase: TestCase,
  options: TestCasePageOptions = {},
  persona: Persona = ADMIN,
  ownedPipeline = false
) => {
  servePersona(persona, ({ resource }) => ({
    owners:
      ownedPipeline && resource === 'ingestionPipeline'
        ? [{ id: persona.user.id, type: 'user' }]
        : [],
  }));
  const server = serveTestCasePage(testCase, {
    testDefinition: ROW_COUNT_DEFINITION,
    ...options,
  });
  await renderAiApp(
    `/observability/test-case/${testCase.fullyQualifiedName}/test-case-results`,
    persona.user
  );

  await expect
    .element(byTestId('test-case-rail'), { timeout: scaled(60_000) })
    .toBeVisible();

  return server;
};

const runNow = () => byTestId('run-test-case-button');

/** The task POST /tasks creates for a new incident; not the resolved one's id. */
const NEW_INCIDENT_TASK_ID = '7a5c0000-0000-4000-8000-000000000002';

/** Run now is disabled, and its reason is reachable by keyboard. */
const expectRunNowDisabledWith = async (reason: string) => {
  await expect.element(runNow()).toBeDisabled();

  // The core Tooltip wraps a disabled button in a focusable span: that span is
  // the trigger. Reached by Tab: React Aria opens a tooltip on keyboard focus
  // only, and programmatic focus after an earlier test's clicks counts as
  // pointer focus.
  const trigger = runNow().element().parentElement as HTMLElement;
  trigger.focus();
  await userEvent.keyboard('{Shift>}{Tab}{/Shift}{Tab}');

  expect(document.activeElement).toBe(trigger);
  // The design-system focus ring, not Chromium's default 1px `auto` outline.
  expect(getComputedStyle(trigger)).toMatchObject({
    outlineStyle: 'solid',
    outlineWidth: '2px',
    outlineOffset: '2px',
  });

  await expect.element(page.getByRole('tooltip')).toHaveTextContent(reason);
};

describe('Test case details page', suiteTimeout(180_000), () => {
  test('lists the test suites the test case belongs to, above the tags', async () => {
    await openDetails(ROW_COUNT_TEST);

    const suites = byTestId('test-suites-container');
    const tableSuiteLink = suites.getByTestId(
      `test-suite-link-${TABLE_SUITE.fullyQualifiedName}`
    );
    const bundleSuiteLink = suites.getByTestId(
      `test-suite-link-${BUNDLE_SUITE.fullyQualifiedName}`
    );

    await expect
      .element(tableSuiteLink)
      .toHaveAccessibleName(`Table ${TABLE_SUITE.basicEntityReference?.name}`);
    await expect
      .element(bundleSuiteLink)
      .toHaveAccessibleName(`Bundle Suite ${BUNDLE_SUITE.displayName}`);
    expect(tableSuiteLink.element().getAttribute('href')).toMatch(
      /\/profiler\/data-quality$/
    );
    expect(bundleSuiteLink.element().getAttribute('href')).toMatch(
      new RegExp(`/test-suites/${BUNDLE_SUITE.fullyQualifiedName}$`)
    );

    // Only the name is the link: the row's icon does not navigate.
    const detailsUrl = currentUrl();
    const tableSuiteIcon = tableSuiteLink
      .element()
      .closest('li')
      ?.querySelector('svg');
    await userEvent.click(tableSuiteIcon as Element);

    expect(currentUrl()).toBe(detailsUrl);

    expect(rectOf('test-suites-container').top).toBeLessThan(
      rectOf('tags-container').top
    );

    // The panel collapses like the tags panel.
    await userEvent.click(suites.getByTestId('expand-collapse-icon'));

    await expect.element(bundleSuiteLink).not.toBeInTheDocument();
  });

  test('renders the frame with the result history leading the main column and the rail beside it', async () => {
    await openDetails(ROW_COUNT_TEST);

    await expect.element(byTestId('entity-page-header')).toBeVisible();
    await expect
      .element(page.getByRole('tab', { name: 'Test Case Results' }))
      .toBeVisible();
    await expect
      .element(page.getByRole('tab', { name: 'Incident' }))
      .toBeVisible();
    await expect
      .element(byTestId('test-case-result-tab-container'))
      .toBeVisible();
    await expect.element(byTestId('graph-container')).toBeVisible();

    const chart = rectOf('graph-container');

    expect(rectOf('test-case-rail').x).toBeGreaterThan(chart.x);
    // The configuration card sits in the rail, not above the chart.
    expect(rectOf('test-case-configuration-card').x).toBeGreaterThan(chart.x);
  });

  test('renders the configuration card from the test definition', async () => {
    await openDetails(ROW_COUNT_TEST);

    const card = byTestId('test-case-configuration-card');

    await expect
      .element(card.getByTestId('configuration-title'))
      .toHaveTextContent('Configuration');
    await expect
      .element(card.getByTestId('configuration-category'))
      .toHaveTextContent('Table test · Integrity');

    // Rows are labelled with the parameters' display names.
    const min = card.getByTestId('configuration-parameter-minValue');
    const max = card.getByTestId('configuration-parameter-maxValue');

    await expect.element(min).toHaveTextContent(/^Min\s*12$/);
    await expect.element(max).toHaveTextContent(/^Max\s*34$/);
  });

  test('insets the header card 8px less than the tab body, and aligns the last run banner with it', async () => {
    await openDetails(ROW_COUNT_TEST);

    await expect
      .element(byTestId('test-case-last-run-banner-success'))
      .toBeVisible();

    const header = rectOf('test-case-header-container');
    const grid = rectOf('test-case-result-tab-container');
    const banner = rectOf('test-case-last-run-banner-success');

    // AI padding standard: the header band sits 8px inside the shell and page
    // content 16px, so the header card extends 8px past the tab body.
    expect(Math.round(header.left)).toBe(Math.round(grid.left) - 8);
    expect(Math.round(header.right)).toBe(Math.round(grid.right) + 8);
    expect(Math.round(banner.left)).toBe(Math.round(grid.left));
    expect(Math.round(banner.right)).toBe(Math.round(grid.right));
  });

  test('acknowledges the incident from the failed run banner', async () => {
    const failed = makeTestCase(2, {
      status: TestCaseStatus.Failed,
      testCaseResult: makeTestCaseResult(Date.now(), TestCaseStatus.Failed, {
        result: 'Found rowCount=2 vs. the expected range 12 to 34',
      }),
    });
    const server = await openDetails(failed, {
      incident: makeIncident(failed),
    });

    const banner = byTestId('test-case-last-run-banner-failed');
    const strip = byTestId('test-case-last-run-incident');
    const status = strip.getByTestId('test-case-incident-status');
    const acknowledge = strip.getByTestId('acknowledge-incident-button');

    await expect
      .element(banner)
      .toHaveTextContent('Found rowCount=2 vs. the expected range 12 to 34');
    await expect.element(status).toHaveTextContent('New');

    await userEvent.click(acknowledge);

    await expect.element(status).toHaveTextContent('Acknowledged');

    expect(server.transitions).toEqual([{ transitionId: 'ack' }]);

    await expect.element(acknowledge).not.toBeInTheDocument();
    await expect
      .element(byTestId(`${failed.name}-status`))
      .toHaveTextContent(/Ack/);
  });

  test('keeps a long SQL query inside a block a keyboard user can scroll', async () => {
    const longSql = [
      'SELECT o.id',
      'FROM orders AS o',
      'WHERE 1 = 1',
      ...Array.from(
        { length: 117 },
        (_, index) => `  AND o.id <> ${index + 1}`
      ),
    ].join('\n');
    const sqlTest = makeTestCase(3, {
      testDefinition: {
        id: '7e5d0000-0000-4000-8000-000000000002',
        type: 'testDefinition',
        name: 'tableCustomSQLQuery',
        fullyQualifiedName: 'tableCustomSQLQuery',
      },
      parameterValues: [
        { name: 'sqlExpression', value: longSql },
        { name: 'strategy', value: 'ROWS' },
      ],
    });
    await openDetails(sqlTest, {
      testDefinition: {
        parameterDefinition: [
          {
            name: 'sqlExpression',
            displayName: 'SQL Expression',
            dataType: TestDataType.String,
          },
          { name: 'strategy', displayName: 'Strategy' },
        ],
      },
    });

    const sql = byTestId('test-case-configuration-card').getByRole('region', {
      name: 'SQL Query',
    });

    await expect.element(sql).toHaveTextContent(/SELECT o\.id/);

    const block = sql.element();

    // The block stops at 320px (max-h-80) and scrolls the rest of the query.
    expect(block.clientHeight).toBeLessThanOrEqual(320);
    expect(block.scrollHeight - block.clientHeight).toBeGreaterThan(0);

    (block as HTMLElement).focus();

    expect(document.activeElement).toBe(block);

    await userEvent.keyboard('{End}');

    // Keyboard scrolling animates, so wait for the block to reach its end.
    await expect
      .poll(() => block.scrollHeight - block.clientHeight - block.scrollTop)
      .toBeLessThanOrEqual(1);
  });

  test('says a test that has never run has no runs yet, and when its scheduled run is', async () => {
    const neverRun = makeTestCase(4, { testCaseResult: undefined });
    await openDetails(neverRun, {
      pipelines: [
        makeSuitePipeline(neverRun, {
          airflowConfig: { scheduleInterval: '0 * * * *' },
        }),
      ],
    });

    const history = byTestId('test-summary-container');

    await expect
      .element(history.getByTestId('test-summary-never-run'))
      .toHaveTextContent(/No runs recorded yet/);

    expect(history.getByTestId('run-summary-tiles').query()).toBeNull();
    expect(history.getByTestId('run-details-card').query()).toBeNull();

    const banner = byTestId('test-case-last-run-banner-not-run-yet');

    await expect
      .element(banner)
      .toHaveTextContent(
        /This test has not run yet\. Results will appear after its next scheduled run\./
      );
    await expect
      .element(banner.getByTestId('test-case-next-run'))
      .toHaveTextContent(/Next · in /);
  });

  test('names every rail button, and nests none in another', async () => {
    await openDetails(ROW_COUNT_TEST);

    const rail = byTestId('test-case-rail');

    await expect.element(rail.getByTestId('edit-description')).toBeVisible();

    const buttons = rail.getByRole('button').elements();

    expect(buttons.length).toBeGreaterThan(0);
    expect(rail.element().querySelectorAll('button button')).toHaveLength(0);

    for (const button of buttons) {
      await expect
        .element(page.elementLocator(button))
        .toHaveAccessibleName(/\S/);
    }
  });
});

describe('Run now on the test case details page', suiteTimeout(180_000), () => {
  test.each([
    {
      name: 'no pipeline is linked',
      pipelines: [],
      reason: 'No pipeline linked',
    },
    {
      name: 'the pipeline is not deployed',
      pipelines: [makeSuitePipeline(ROW_COUNT_TEST, { deployed: false })],
      reason: 'Pipeline is not deployed',
    },
    {
      name: 'the pipelines could not be read',
      pipelines: 'error' as const,
      reason: "Pipelines couldn't be loaded",
    },
  ])('is disabled when $name, and says why', async ({ pipelines, reason }) => {
    await openDetails(ROW_COUNT_TEST, { pipelines });

    await expectRunNowDisabledWith(reason);
  });

  test.each([
    { name: 'hidden from a data consumer', owned: false },
    {
      name: 'shown to a data consumer who owns the pipeline',
      owned: true,
    },
  ])('is $name', async ({ owned }) => {
    const pipeline = makeSuitePipeline(ROW_COUNT_TEST);
    await openDetails(
      ROW_COUNT_TEST,
      { pipelines: [pipeline] },
      DATA_CONSUMER,
      owned
    );

    await expect.element(byTestId('entity-page-header')).toBeVisible();

    if (owned) {
      await expect.element(runNow()).toBeEnabled();
    } else {
      // The button waits for the pipeline's permission, so it is absent only
      // once that answer is in.
      await networkIdle();

      expect(runNow().query()).toBeNull();
    }
  });
});

describe(
  'A resolved incident on the test case details page',
  suiteTimeout(180_000),
  () => {
    test('offers only Resolved and New; New creates a new incident task and the status reads New', async () => {
      const testCase = makeTestCase(6, {
        status: TestCaseStatus.Failed,
        testCaseResult: makeTestCaseResult(Date.now(), TestCaseStatus.Failed),
      });
      const resolved = makeIncident(
        testCase,
        TestCaseResolutionStatusTypes.Resolved
      );
      const newIncident = makeIncident(
        testCase,
        TestCaseResolutionStatusTypes.New,
        { id: NEW_INCIDENT_TASK_ID, stateId: NEW_INCIDENT_TASK_ID }
      );
      const createdTasks: unknown[] = [];
      servePersona(ADMIN);
      const server = serveTestCasePage(testCase, {
        testDefinition: ROW_COUNT_DEFINITION,
        incident: resolved,
      });
      worker.use(
        // The status modal lists users for the Assigned status's assignee.
        http.get('/api/v1/users', () => HttpResponse.json(EMPTY_LIST)),
        http.post('/api/v1/tasks', async ({ request }) => {
          createdTasks.push(await request.json());

          return HttpResponse.json(
            { id: NEW_INCIDENT_TASK_ID, name: 'TASK-00002' },
            { status: 201 }
          );
        }),
        http.get(
          '/api/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/:stateId',
          ({ params }) =>
            params.stateId === NEW_INCIDENT_TASK_ID
              ? HttpResponse.json({ data: [newIncident], paging: { total: 1 } })
              : undefined
        )
      );
      await renderApp(
        `/test-case/${testCase.fullyQualifiedName}/test-case-results`
      );

      const status = byTestId(`${testCase.name}-status`);

      await expect
        .element(status, { timeout: scaled(60_000) })
        .toHaveTextContent('Resolved');

      await userEvent.click(byTestId('edit-resolution-icon'));
      await userEvent.click(
        byTestId('test-case-resolution-status-type').getByRole('button')
      );

      await expect
        .poll(() =>
          page
            .getByRole('option')
            .elements()
            .map((option) => option.textContent)
        )
        .toEqual(['Resolved', 'New']);

      await userEvent.click(
        page.getByRole('option', { name: 'New', exact: true })
      );
      await userEvent.click(page.getByRole('button', { name: 'Save' }));

      await expect.element(status).toHaveTextContent('New');

      expect(createdTasks).toEqual([
        {
          name: `Incident: ${testCase.name}`,
          category: TaskCategory.Incident,
          type: TaskEntityType.TestCaseResolution,
          about: `<#E::testCase::${testCase.fullyQualifiedName}>`,
        },
      ]);
      // The resolved incident's task is left as it was: no transition reopens it.
      expect(server.transitions).toEqual([]);
    });
  }
);

describe('Test case version history', suiteTimeout(180_000), () => {
  test('rename, description and parameter edits each bump the version and show their diff', async () => {
    const testCase = makeTestCase(5, {
      parameterValues: [
        { name: 'minValue', value: '12' },
        { name: 'maxValue', value: '34' },
      ],
      testCaseResult: undefined,
      version: 0.1,
    });
    servePersona(ADMIN);
    // The parameter form's table picker.
    serveSearch('table', [makeTable()]);
    const server = serveTestCasePage(testCase, {
      testDefinition: ROW_COUNT_DEFINITION,
    });
    await renderApp(`/test-case/${testCase.fullyQualifiedName}`);

    const version = byTestId('version-button');
    const toggleVersionView = async () => {
      await userEvent.click(version);
      await networkIdle();
    };

    await expect
      .element(version, { timeout: scaled(60_000) })
      .toHaveTextContent('0.1');

    await userEvent.click(byTestId('manage-button'));
    await userEvent.click(byTestId('rename-button'));
    await userEvent.fill(
      byTestId('entity-name-modal').getByLabelText('Display Name'),
      'test-case-version-changed'
    );
    await userEvent.click(byTestId('save-button'));

    await expect.element(version).toHaveTextContent('0.2');

    await toggleVersionView();

    await expect
      .element(byTestId('entity-header-display-name').getByTestId('diff-added'))
      .toHaveTextContent('test-case-version-changed');

    await toggleVersionView();

    await userEvent.click(byTestId('edit-description'));
    await userEvent.fill(
      byTestId('editor').getByRole('textbox'),
      'test case description changed'
    );
    await userEvent.click(byTestId('save'));

    await expect.element(version).toHaveTextContent('0.3');

    await toggleVersionView();

    await expect
      .element(
        byTestId('asset-description-container')
          .getByTestId('markdown-parser')
          .getByTestId('diff-added')
      )
      .toHaveTextContent('test case description changed');

    await toggleVersionView();

    await userEvent.click(byTestId('edit-parameter-icon'));

    const form = byTestId('test-case-form-v1');
    await userEvent.fill(form.getByLabelText('Min', { exact: true }), '20');
    await userEvent.fill(form.getByLabelText('Max', { exact: true }), '40');
    await userEvent.click(byTestId('create-btn'));

    await expect.element(version).toHaveTextContent('0.4');

    await toggleVersionView();

    const min = byTestId('configuration-parameter-minValue');
    const max = byTestId('configuration-parameter-maxValue');

    await expect
      .element(min.getByTestId('diff-removed'))
      .toHaveTextContent('12');
    await expect.element(min.getByTestId('diff-added')).toHaveTextContent('20');
    await expect
      .element(max.getByTestId('diff-removed'))
      .toHaveTextContent('34');
    await expect.element(max.getByTestId('diff-added')).toHaveTextContent('40');
    // Each change reads whole: a character diff glued the digits together.
    await expect.element(min).toHaveTextContent(/12 → 20/);
    await expect.element(max).toHaveTextContent(/34 → 40/);

    expect(server.patches.map((ops) => ops.map(({ path }) => path))).toEqual([
      ['/displayName'],
      ['/description'],
      expect.arrayContaining([expect.stringMatching(/^\/parameterValues/)]),
    ]);
  });
});
