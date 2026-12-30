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

import { APIRequestContext, expect, Page } from '@playwright/test';
import { DOMAIN_TAGS } from '../../../constant/config';
import { migratedTo } from '../../../constant/migration';
import { DatabaseServiceClass } from '../../../support/entity/service/DatabaseServiceClass';
import { ignoreClosedTarget } from '../../../support/fixtures/serverLoad';
import { performAdminLogin } from '../../../utils/admin';
import { uuid } from '../../../utils/common';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import { getAgentCard } from '../../../utils/serviceIngestion';
import { test } from '../../fixtures/pages';
import { enableAiAppMode } from '../../Utils/appMode';

const LIST_HOLD_MS = 10_000;
const IN_FLIGHT_ASSERT_MS = 3_000;

const serviceA = new DatabaseServiceClass();
const serviceB = new DatabaseServiceClass();
const agentA = `pw-agents-tab-a-${uuid()}`;
const agentB = `pw-agents-tab-b-${uuid()}`;

const createAgent = async (
  apiContext: APIRequestContext,
  service: DatabaseServiceClass,
  name: string
) => {
  const response = await apiContext.post(
    '/api/v1/services/ingestionPipelines',
    {
      data: {
        airflowConfig: { scheduleInterval: '0 0 * * *' },
        loggerLevel: 'INFO',
        name,
        pipelineType: 'metadata',
        service: { id: service.entityResponseData.id, type: 'databaseService' },
        sourceConfig: { config: { type: 'DatabaseMetadata' } },
      },
    }
  );

  expect(response.status()).toBe(201);
};

const withRunningStatus = (pipeline: { name: string }) => ({
  ...pipeline,
  pipelineStatuses: [
    {
      runId: `run-${pipeline.name}`,
      pipelineState: 'running',
      startDate: Date.now(),
      timestamp: Date.now(),
    },
  ],
});

const holdNextAgentList = async (page: Page) => {
  const hold = { armed: false };
  let markHeld: () => void = () => undefined;
  const held = new Promise<void>((resolve) => {
    markHeld = resolve;
  });

  await page.route('**/api/v1/services/ingestionPipelines/status', (route) =>
    route.fulfill({ json: { code: 200, platform: 'airflow' } })
  );
  await page.route(
    '**/api/v1/services/ingestionPipelines/progress/service/**',
    (route) => route.fulfill({ status: 204, body: '' })
  );
  await page.route('**/api/v1/services/ingestionPipelines?*', (route) =>
    ignoreClosedTarget(route, async () => {
      const shouldHold = hold.armed;
      hold.armed = false;
      const response = await route.fetch();
      const body = await response.json();

      if (shouldHold) {
        markHeld();
        await new Promise((resolve) => setTimeout(resolve, LIST_HOLD_MS));
      }

      await route.fulfill({
        response,
        json: { ...body, data: (body.data ?? []).map(withRunningStatus) },
      });
    })
  );

  return { hold, held };
};

const agentsTabUrl = (service: DatabaseServiceClass) =>
  `/connections/databaseServices/${encodeURIComponent(
    service.entityResponseData.fullyQualifiedName
  )}/agents`;

const openAgentsTab = async (page: Page) => {
  await page.goto(agentsTabUrl(serviceA), { waitUntil: 'domcontentloaded' });
  await waitForAllLoadersToDisappear(page);
  await expect(getAgentCard(page, agentA)).toBeVisible();
  await expect(page.getByTestId('deployment-summary-card')).toBeVisible();
};

test.describe(
  'AI mode service agents tab while the agent list reloads',
  { tag: [DOMAIN_TAGS.INTEGRATION] },
  () => {
    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await serviceA.create(apiContext);
      await serviceB.create(apiContext);
      await createAgent(apiContext, serviceA, agentA);
      await createAgent(apiContext, serviceB, agentB);
      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await serviceA.delete(apiContext);
      await serviceB.delete(apiContext);
      await afterAction();
    });

    test.beforeEach(async ({ page }) => {
      await enableAiAppMode(page);
    });

    test.afterEach(async ({ page }) => {
      await page.unrouteAll({ behavior: 'ignoreErrors' });
    });

    test(
      'keeps the agents and the summary card on screen while the list refreshes',
      migratedTo.browser(
        'src/pages/ServiceDetailsPage/ServiceAgentsRuns.browser.test.tsx'
      ),
      async ({ page }) => {
        test.slow();
        const { hold, held } = await holdNextAgentList(page);
        await openAgentsTab(page);

        await test.step('Refresh the list and hold the response', async () => {
          hold.armed = true;
          await page.getByTestId('agent-group-refresh').click();
          await held;
          await expect(page.getByTestId('agent-group-refresh')).toBeDisabled();
        });

        await test.step('The listed agents stay while the refresh is in flight', async () => {
          await expect(getAgentCard(page, agentA)).toBeVisible({
            timeout: IN_FLIGHT_ASSERT_MS,
          });
          await expect(page.getByTestId('deployment-summary-card')).toBeVisible(
            {
              timeout: IN_FLIGHT_ASSERT_MS,
            }
          );
          await expect(page.getByTestId('agent-group-skeleton')).toBeHidden({
            timeout: IN_FLIGHT_ASSERT_MS,
          });
        });

        await expect(page.getByTestId('agent-group-refresh')).toBeEnabled();
        await expect(getAgentCard(page, agentA)).toBeVisible();
      }
    );

    test(
      "shows the loading state, not the previous service's agents, when the page moves to another service",
      migratedTo.browser(
        'src/pages/ServiceDetailsPage/ServiceAgentsRuns.browser.test.tsx'
      ),
      async ({ page }) => {
        test.slow();
        const { hold, held } = await holdNextAgentList(page);
        await openAgentsTab(page);

        await test.step('Move to the second service in the same page', async () => {
          hold.armed = true;
          await page.evaluate((url) => {
            window.history.pushState({}, '', url);
            window.dispatchEvent(new PopStateEvent('popstate'));
          }, agentsTabUrl(serviceB));
          await held;
          await expect(page.getByTestId('agent-group-refresh')).toBeDisabled();
        });

        await test.step('The first service is not shown while the second loads', async () => {
          await expect(page.getByTestId('agent-group-skeleton')).toBeVisible({
            timeout: IN_FLIGHT_ASSERT_MS,
          });
          await expect(getAgentCard(page, agentA)).toBeHidden({
            timeout: IN_FLIGHT_ASSERT_MS,
          });
          await expect(page.getByTestId('deployment-summary-card')).toBeHidden({
            timeout: IN_FLIGHT_ASSERT_MS,
          });
        });

        await expect(getAgentCard(page, agentB)).toBeVisible();
        await expect(getAgentCard(page, agentA)).toBeHidden();
      }
    );
  }
);
