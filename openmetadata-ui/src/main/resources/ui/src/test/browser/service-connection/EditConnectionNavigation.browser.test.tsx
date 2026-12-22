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
 * playwright/e2e/Flow/EditConnectionNavigation.spec.ts: Back on the edit
 * connection form's first step asks before leaving, and Discard leaves on
 * the first attempt, back to the service page that sits behind the form in
 * history.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { serveEntity } from '../fixtures/entityPage';
import { makeDatabaseService } from '../fixtures/services';
import { EMPTY_LIST, worker } from '../msw';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const SERVICE = makeDatabaseService();
const SERVICE_URL = `/service/databaseServices/${SERVICE.name}`;

/** The stored Mysql service and what its page lists: nothing. */
const serve = () => {
  worker.use(
    http.get('/api/v1/databases', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/analytics/dataInsights/system/charts/listChartData', () =>
      HttpResponse.json({})
    ),
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {},
      })
    )
  );

  return serveEntity('services/databaseServices', {
    ...SERVICE,
    connection: {
      config: {
        type: 'Mysql',
        scheme: 'mysql+pymysql',
        username: 'pw_user',
        hostPort: 'mysql:3306',
      },
    },
  });
};

/**
 * Opens the service page, then the edit form by URL, so the service page is
 * behind the form in history (as the spec's two visits leave it). Opening the
 * form from the Connection tab instead re-serialises the config.
 */
const openEditConnection = async () => {
  await renderApp(SERVICE_URL);

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  globalThis.history.pushState(
    null,
    '',
    `${SERVICE_URL}/connection/edit-connection`
  );
  globalThis.dispatchEvent(new PopStateEvent('popstate'));

  await expect
    .element(page.getByTestId('previous-button'), { timeout: scaled(60_000) })
    .toBeVisible();
};

describe('Edit connection form navigation', suiteTimeout(120_000), () => {
  test('Discard on a Back prompt leaves the form on the first attempt', async () => {
    const server = serve();
    await openEditConnection();

    await userEvent.click(page.getByTestId('previous-button'));

    await expect
      .element(page.getByTestId('navigation-guard-modal'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('navigation-guard-discard'));

    // The edit route contains the service name too; check the form is gone.
    await expect.poll(currentUrl).not.toMatch(/edit-connection/);
    expect(currentUrl()).toMatch(new RegExp(`^${SERVICE_URL}`));
    await expect
      .element(page.getByTestId('navigation-guard-modal'))
      .not.toBeInTheDocument();
    expect(server.patches).toHaveLength(0);
  });
});
