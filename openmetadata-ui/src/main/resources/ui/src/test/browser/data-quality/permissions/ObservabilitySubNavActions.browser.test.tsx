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
 * The AI shell's Observability sub-panel quick actions. Add Bundle Suite is
 * gated on Create on test suites; Add Test Case is not, because test case
 * permission is resolved per table once the user picks one.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { queryClient } from '../../../../queryClient';
import { serveObservability } from '../../app-mode/appMode';
import {
  serveTestCases,
  serveTestSuites,
  TABLE_TESTS_VIEWER,
  TEST_SUITE_MANAGER,
} from '../../fixtures/dataQuality';
import { ADMIN, Persona, servePersona } from '../../fixtures/personas';
import { EMPTY_LIST, worker } from '../../msw';
import { networkIdle } from '../../network';
import { renderAiApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const addBundleSuite = () =>
  page.getByTestId('ask-sub-panel-item-add-bundle-suite');
const addTestCase = () => page.getByTestId('ask-sub-panel-item-add-test-case');

/**
 * Opens Data Quality as `persona` and waits for the sub-panel and the
 * user's permissions, so an absent item cannot pass on permissions that
 * have not arrived yet.
 */
const openDataQuality = async (persona: Persona) => {
  const permissionRequests: string[] = [];
  servePersona(persona);
  worker.use(
    http.get('/api/v1/permissions', ({ request }) => {
      permissionRequests.push(request.url);
    }),
    // The sidebar's task count.
    http.get('/api/v1/tasks/visible', () => HttpResponse.json(EMPTY_LIST))
  );
  serveObservability();
  serveTestCases([]);
  serveTestSuites([]);
  await renderAiApp('/observability/data-quality', persona.user);

  await expect
    .element(page.getByTestId('ask-sub-panel'), { timeout: scaled(60_000) })
    .toBeVisible();
  await expect.poll(() => permissionRequests.length).toBeGreaterThan(0);

  await networkIdle();

  await expect.element(addTestCase()).toBeVisible();
};

describe(
  'AI mode › Observability sub-panel quick actions',
  suiteTimeout(120_000),
  () => {
    beforeEach(() => {
      queryClient.clear();
    });

    test('a user who cannot create test suites gets Add Test Case but not Add Bundle Suite', async () => {
      await openDataQuality(TABLE_TESTS_VIEWER);

      await expect.element(addBundleSuite()).not.toBeInTheDocument();
    });

    test.each([
      ['an admin', ADMIN],
      ['a test suite manager', TEST_SUITE_MANAGER],
    ])('%s gets both quick actions', async (_, persona) => {
      await openDataQuality(persona);

      await expect.element(addBundleSuite()).toBeVisible();
    });
  }
);
