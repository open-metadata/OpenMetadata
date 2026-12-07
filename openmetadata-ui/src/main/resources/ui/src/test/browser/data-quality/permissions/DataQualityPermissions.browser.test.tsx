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
 * Which Data Quality controls each persona gets: the table's Data Quality tab,
 * the test suites list and a bundle suite's page. Personas grant exactly what
 * their name says, so a control shown through one grant cannot pass through
 * another (the Playwright policies granted both table and test case rights).
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Operation } from '../../../../generated/entity/policies/policy';
import { queryClient } from '../../../../queryClient';
import {
  entityConfig,
  mountEntityPage,
} from '../../entity-matrix/entityMatrix';
import {
  makeBasicTestSuite,
  makeLogicalTestSuite,
  makeTestCase,
  serveDataQualityReport,
  serveTableProfile,
  serveTestCases,
  serveTestSuites,
  TABLE_TESTS_CREATOR,
  TABLE_TESTS_EDITOR,
  TABLE_TESTS_VIEWER,
  TEST_CASE_CREATOR,
  TEST_CASE_DELETER,
  TEST_CASE_EDITOR,
  TEST_CASE_VIEWER,
  TEST_SUITE_EDITOR,
  TEST_SUITE_MANAGER,
} from '../../fixtures/dataQuality';
import {
  ADMIN,
  DATA_CONSUMER,
  DATA_STEWARD,
  Persona,
  servePersona,
} from '../../fixtures/personas';
import { makeTable } from '../../fixtures/table';
import { networkIdle } from '../../network';
import { renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const TABLE_TEST = makeTestCase(1);
const BUNDLE = makeLogicalTestSuite(1, [TABLE_TEST]);
/** In its table's suite and in the bundle, as the server lists it. */
const TEST_CASE = {
  ...TABLE_TEST,
  testSuites: [...(TABLE_TEST.testSuites ?? []), BUNDLE],
};
const TABLE_SUITE = makeBasicTestSuite(makeTable(), {
  tests: [{ id: TEST_CASE.id ?? '', type: 'testCase' }],
});

/** The /data-quality routes and the test suite page need test suite view. */
const withSuiteView = (persona: Persona): Persona => ({
  ...persona,
  allowedOn: {
    ...persona.allowedOn,
    [ResourceEntity.TEST_SUITE]: [
      ...(persona.allowedOn?.[ResourceEntity.TEST_SUITE] ?? []),
      Operation.ViewBasic,
    ],
  },
});

const byTestId = (id: string) => page.getByTestId(id);

/** Present once the page has settled; absent controls are read after that. */
const expectShown = async (id: string, shown: boolean) => {
  if (shown) {
    await expect.element(byTestId(id)).toBeVisible();
  } else {
    expect(byTestId(id).query()).toBeNull();
  }
};

beforeEach(() => {
  queryClient.clear();
  serveDataQualityReport();
});

type RowActions = 'disabled' | { edit: boolean; delete: boolean };

describe('Table Data Quality tab', suiteTimeout(120_000), () => {
  test.each<{ persona: Persona; addTest: boolean; actions: RowActions }>([
    { persona: ADMIN, addTest: true, actions: { edit: true, delete: true } },
    { persona: DATA_CONSUMER, addTest: false, actions: 'disabled' },
    { persona: DATA_STEWARD, addTest: false, actions: 'disabled' },
    { persona: TEST_CASE_VIEWER, addTest: false, actions: 'disabled' },
    { persona: TEST_CASE_CREATOR, addTest: true, actions: 'disabled' },
    {
      persona: TEST_CASE_DELETER,
      addTest: false,
      actions: { edit: false, delete: true },
    },
    {
      persona: TEST_CASE_EDITOR,
      addTest: false,
      actions: { edit: true, delete: false },
    },
    { persona: TABLE_TESTS_CREATOR, addTest: true, actions: 'disabled' },
    {
      persona: TABLE_TESTS_EDITOR,
      addTest: false,
      actions: { edit: true, delete: false },
    },
  ])(
    '$persona.user.name: Add test $addTest, row actions $actions',
    async ({ persona, addTest, actions }) => {
      serveTestCases([TEST_CASE], persona);
      serveTableProfile();
      await mountEntityPage(entityConfig('Table'), persona);

      await userEvent.click(byTestId('profiler'));
      await userEvent.click(byTestId('data-quality'));

      await expect
        .element(byTestId(TEST_CASE.name), { timeout: scaled(30_000) })
        .toBeVisible();

      const dropdown = byTestId(`action-dropdown-${TEST_CASE.name}`);

      await expect.element(dropdown).toBeVisible();

      await networkIdle();

      await expectShown('profiler-add-table-test-btn', addTest);

      if (actions === 'disabled') {
        await expect.element(dropdown).toBeDisabled();

        return;
      }

      await userEvent.click(dropdown);

      for (const [item, allowed] of [
        ['edit', actions.edit],
        ['delete', actions.delete],
      ] as const) {
        const menuItem = byTestId(`${item}-${TEST_CASE.name}`);

        await expect.element(menuItem).toBeVisible();

        await (allowed
          ? expect.element(menuItem).not.toHaveAttribute('aria-disabled')
          : expect.element(menuItem).toHaveAttribute('aria-disabled', 'true'));
      }
    }
  );
});

describe('Test suites', suiteTimeout(120_000), () => {
  test.each<{ persona: Persona; addSuite: boolean }>([
    { persona: ADMIN, addSuite: true },
    { persona: DATA_CONSUMER, addSuite: false },
    { persona: withSuiteView(TEST_CASE_VIEWER), addSuite: false },
    { persona: TEST_SUITE_MANAGER, addSuite: true },
    { persona: TABLE_TESTS_VIEWER, addSuite: false },
  ])(
    '$persona.user.name on the suites list: Add suite $addSuite',
    async ({ persona, addSuite }) => {
      servePersona(persona);
      serveTestSuites([TABLE_SUITE, BUNDLE]);
      await renderApp('/data-quality/test-suites', persona.user);

      await expect
        .element(page.getByText(TABLE_SUITE.basicEntityReference?.name ?? ''), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      await expect.element(byTestId('table-suite-radio-btn')).toBeVisible();

      await networkIdle();

      await expectShown('add-test-suite-btn', addSuite);
    }
  );

  test.each<{
    persona: Persona;
    addTestCase: boolean;
    deleteSuite?: boolean;
  }>([
    { persona: ADMIN, addTestCase: true, deleteSuite: true },
    { persona: withSuiteView(TEST_CASE_VIEWER), addTestCase: false },
    { persona: TEST_SUITE_MANAGER, addTestCase: true },
    { persona: TEST_SUITE_EDITOR, addTestCase: true, deleteSuite: false },
  ])(
    '$persona.user.name on a bundle suite: Add test case $addTestCase, Delete $deleteSuite',
    async ({ persona, addTestCase, deleteSuite }) => {
      servePersona(persona);
      serveTestSuites([BUNDLE]);
      serveTestCases([TEST_CASE], persona);
      await renderApp(
        `/test-suites/${BUNDLE.fullyQualifiedName}`,
        persona.user
      );

      await expect
        .element(byTestId(TEST_CASE.name), { timeout: scaled(60_000) })
        .toBeVisible();

      await networkIdle();

      await expectShown('add-test-case-btn', addTestCase);

      if (deleteSuite !== undefined) {
        await userEvent.click(byTestId('manage-button'));

        await expect.element(byTestId('rename-button')).toBeVisible();

        await expectShown('delete-button', deleteSuite);
      }
    }
  );
});
