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
 * Navigation inside the AI shell's Observability section: every route and
 * in-page tab keeps the user under `/observability/...` with the shell
 * sidebar, instead of falling back to the classic pages.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { makeAlert, serveAlerts } from '../fixtures/alerts';
import {
  makeBasicTestSuite,
  makeLogicalTestSuite,
  makeTestCase,
  serveTestCasePage,
  serveTestCases,
  serveTestSuites,
} from '../fixtures/dataQuality';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { mountApp, serveObservability, serveShellChrome } from './appMode';

const ALERT = makeAlert(1, { name: 'pw_ai_observability_alert' });

const sidebar = () => page.getByTestId('ask-sidebar');

beforeEach(() => {
  serveShellChrome();
  serveObservability();
});

const mountInAiMode = (url: string) => mountApp(url, DefaultAppMode.AI);

describe('AI mode › Observability navigation', suiteTimeout(150_000), () => {
  test('/observability redirects to the data quality page', async () => {
    await mountInAiMode('/observability');

    await expect
      .element(page.getByTestId('dq-filter-bar'), { timeout: scaled(60_000) })
      .toBeVisible();
    await expect.poll(currentUrl).toMatch(/^\/observability\/data-quality/);
  });

  test('the data quality tabs move between their pages inside the AI shell', async () => {
    const caseQueries = serveTestCases([]);
    const suiteQueries = serveTestSuites([]);
    await mountInAiMode('/observability/data-quality');

    const tab = (name: string) => page.getByRole('tab', { name, exact: true });

    await expect
      .element(tab('Summary'), { timeout: scaled(60_000) })
      .toBeVisible();

    await userEvent.click(tab('Test Cases'));

    await expect
      .poll(currentUrl)
      .toMatch(/^\/observability\/data-quality\/test-cases/);
    await expect.poll(() => caseQueries.length).toBeGreaterThan(0);
    await expect.element(sidebar()).toBeVisible();

    await userEvent.click(tab('Test Suites'));

    await expect
      .poll(currentUrl)
      .toMatch(/^\/observability\/data-quality\/test-suites/);
    await expect.poll(() => suiteQueries.length).toBeGreaterThan(0);

    await userEvent.click(tab('Summary'));

    await expect
      .poll(currentUrl)
      .toMatch(/^\/observability\/data-quality\/dashboard/);
    await expect.element(sidebar()).toBeVisible();
  });

  test('the test suite sub-tabs switch suite kind inside the AI shell', async () => {
    const suiteQueries = serveTestSuites([
      makeBasicTestSuite(),
      makeLogicalTestSuite(1),
    ]);
    serveTestCases([]);
    await mountInAiMode('/observability/data-quality/test-suites');

    const bundleSuites = page.getByTestId('bundle-suite-radio-btn');

    await expect
      .element(bundleSuites, { timeout: scaled(60_000) })
      .toBeVisible();

    await userEvent.click(bundleSuites);

    await expect
      .poll(currentUrl)
      .toMatch(/^\/observability\/data-quality\/test-suites\/bundle-suites/);
    await expect
      .poll(() => suiteQueries.at(-1)?.searchParams.get('testSuiteType'))
      .toBe('logical');
    await expect.element(sidebar()).toBeVisible();

    await userEvent.click(page.getByTestId('table-suite-radio-btn'));

    await expect
      .poll(currentUrl)
      .toMatch(/^\/observability\/data-quality\/test-suites\/table-suites/);
    await expect.element(sidebar()).toBeVisible();
  });

  test('Add Alert opens the alert drawer in place on the alerts page', async () => {
    serveAlerts([ALERT]);
    await mountInAiMode('/observability/alerts');

    const addAlert = page.getByTestId('add-alert-button');

    await expect.element(addAlert, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(addAlert);

    const dialog = page.getByRole('dialog');

    await expect.element(dialog.getByTestId('alert-name-input')).toBeVisible();
    await expect.element(dialog.getByTestId('source-select')).toBeVisible();

    expect(currentUrl()).toBe('/observability/alerts');

    await expect.element(sidebar()).toBeVisible();
  });

  test('the alerts page breadcrumb has no Home link', async () => {
    serveAlerts([ALERT]);
    await mountInAiMode('/observability/alerts');

    const breadcrumb = page.getByTestId('breadcrumb');

    await expect.element(breadcrumb, { timeout: scaled(60_000) }).toBeVisible();
    await expect
      .element(page.getByRole('link', { name: ALERT.displayName }))
      .toBeVisible();
    await expect
      .element(breadcrumb.getByLabelText('Home'))
      .not.toBeInTheDocument();
  });

  test('an alert detail URL renders the AI alert page inside the shell', async () => {
    serveAlerts([ALERT]);
    const url = `/observability/alert/${ALERT.fullyQualifiedName}/configuration`;
    await mountInAiMode(url);

    await expect
      .element(page.getByTestId('alert-details-ai-page'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect.element(sidebar()).toBeVisible();

    expect(currentUrl()).toBe(url);
  });

  test('the open incident chart opens the AI incident manager', async () => {
    serveTestCases([]);
    await mountInAiMode('/observability/data-quality/dashboard');

    const openIncidents = page.getByTestId(
      'incident-New-type-area-chart-widget-container'
    );

    await expect
      .element(openIncidents.getByRole('link'), { timeout: scaled(60_000) })
      .toBeVisible();

    await userEvent.click(openIncidents.getByRole('link'));

    await expect.poll(currentUrl).toMatch(/^\/observability\/incident-manager/);
    await expect.element(sidebar()).toBeVisible();
  });

  test('the test case Incident tab keeps the URL inside the AI shell', async () => {
    const testCase = makeTestCase(1);
    serveTestCasePage(testCase);
    await mountInAiMode(
      `/observability/test-case/${testCase.fullyQualifiedName}/test-case-results`
    );

    const incidentTab = page.getByTestId('incident');

    await expect
      .element(incidentTab, { timeout: scaled(60_000) })
      .toBeVisible();

    await userEvent.click(incidentTab);

    await expect
      .poll(currentUrl)
      .toBe(`/observability/test-case/${testCase.fullyQualifiedName}/issues`);
    await expect.element(sidebar()).toBeVisible();
  });
});
