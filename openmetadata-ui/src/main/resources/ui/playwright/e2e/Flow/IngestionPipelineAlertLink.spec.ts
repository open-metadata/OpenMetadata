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
import { expect } from '@playwright/test';
import { DOMAIN_TAGS } from '../../constant/config';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { performAdminLogin } from '../../utils/admin';
import { uuid } from '../../utils/common';
import { getAgentCard } from '../../utils/serviceIngestion';
import {
  findWebhookRequestBody,
  startWebhookReceiver,
  stopWebhookReceiver,
} from '../../utils/webhook';
import { test } from '../fixtures/pages';
import { enableAiAppMode } from '../Utils/appMode';

const ALERT_DELIVERY_TIMEOUT = 120_000;

const escapeRegExp = (value: string) =>
  value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

const findServiceLink = (serviceFqn: string) => {
  const servicePath = `/service/databaseServices/${encodeURIComponent(
    serviceFqn
  )}/`;
  const linkPattern = new RegExp(
    `https?://[^\\s"'<>|\\\\]*${escapeRegExp(servicePath)}[^\\s"'<>|\\\\]*`
  );
  const body = findWebhookRequestBody((requestBody) =>
    linkPattern.test(requestBody)
  );

  return body?.match(linkPattern)?.[0] ?? '';
};

test(
  'an ingestion pipeline alert links to the service Agents tab',
  { tag: [DOMAIN_TAGS.OBSERVABILITY] },
  async ({ browser, page }) => {
    test.slow();
    const service = new DatabaseServiceClass();
    const agentName = `pw-alert-link-agent-${uuid()}`;
    const { apiContext, afterAction } = await performAdminLogin(browser);
    let alertId: string | undefined;

    try {
      const endpoint = await startWebhookReceiver();
      await service.create(apiContext);
      const serviceFqn = service.entityResponseData.fullyQualifiedName;

      await test.step('Create an ingestion pipeline alert and an agent', async () => {
        const alertResponse = await apiContext.post(
          '/api/v1/events/subscriptions',
          {
            data: {
              name: `pw-alert-link-${uuid()}`,
              alertType: 'Notification',
              resources: ['ingestionPipeline'],
              enabled: true,
              destinations: [
                { category: 'External', type: 'Slack', config: { endpoint } },
              ],
            },
          }
        );

        expect(alertResponse.status()).toBe(201);

        alertId = (await alertResponse.json()).id;

        const agentResponse = await apiContext.post(
          '/api/v1/services/ingestionPipelines',
          {
            data: {
              airflowConfig: { scheduleInterval: '0 0 * * *' },
              loggerLevel: 'INFO',
              name: agentName,
              pipelineType: 'metadata',
              service: {
                id: service.entityResponseData.id,
                type: 'databaseService',
              },
              sourceConfig: { config: { type: 'DatabaseMetadata' } },
            },
          }
        );

        expect(agentResponse.status()).toBe(201);
      });

      let alertLinkPath = '';

      await test.step('The alert is delivered with a link to the service', async () => {
        await expect
          .poll(() => findServiceLink(serviceFqn), {
            timeout: ALERT_DELIVERY_TIMEOUT,
          })
          .not.toBe('');

        alertLinkPath = new URL(findServiceLink(serviceFqn)).pathname;
      });

      await test.step('Classic mode: the alert link opens the Agents tab', async () => {
        await page.goto(alertLinkPath);

        await expect(page).toHaveURL(
          new RegExp(
            `/service/databaseServices/${escapeRegExp(
              encodeURIComponent(serviceFqn)
            )}/agents/metadata$`
          )
        );
        await expect(
          page.getByRole('tab', { name: /Agents/, selected: true })
        ).toBeVisible();
        await expect(getAgentCard(page, agentName)).toBeVisible();
      });

      await test.step('AI mode: the alert link opens the Agents tab', async () => {
        await enableAiAppMode(page);
        await page.goto(alertLinkPath);

        await expect(page).toHaveURL(
          new RegExp(
            `/connections/databaseServices/${escapeRegExp(
              encodeURIComponent(serviceFqn)
            )}/agents$`
          )
        );
        await expect(
          page.getByRole('tab', { name: /Agents/, selected: true })
        ).toBeVisible();
        await expect(getAgentCard(page, agentName)).toBeVisible();
      });
    } finally {
      if (alertId) {
        await apiContext.delete(
          `/api/v1/events/subscriptions/${alertId}?hardDelete=true`
        );
      }
      if (service.entityResponseData?.id) {
        await service.delete(apiContext);
      }
      await stopWebhookReceiver();
      await afterAction();
    }
  }
);
