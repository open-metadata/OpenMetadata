/*
 *  Copyright 2025 Collate.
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
import { expect, Request } from '@playwright/test';
import { get } from 'lodash';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { migratedTo } from '../../constant/migration';
import { GlobalSettingOptions } from '../../constant/settings';
import { SidebarItem } from '../../constant/sidebar';
import { ContainerClass } from '../../support/entity/ContainerClass';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { MetricClass } from '../../support/entity/MetricClass';
import { MlModelClass } from '../../support/entity/MlModelClass';
import { PipelineClass } from '../../support/entity/PipelineClass';
import { SearchIndexClass } from '../../support/entity/SearchIndexClass';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { performAdminLogin } from '../../utils/admin';
import {
  clickOutside,
  getApiContext,
  redirectToHomePage,
  selectOptionWithRetry,
  toastNotification,
} from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  applyPipelineFromModal,
  connectEdgeBetweenNodesViaAPI,
  fillLineageConfigForm,
  performCollapse,
  performExpand,
  performZoomOut,
  verifyColumnLayerActive,
  verifyExpandHandleHover,
  verifyNodePresent,
  verifyPipelineDataInDrawer,
  visitLineageTab,
} from '../../utils/lineage';
import { settingClick, sidebarClick } from '../../utils/sidebar';
import { test } from '../fixtures/pages';

test.describe.serial(
  'Lineage Settings Tests',
  PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
  () => {
    const table = new TableClass();
    const topic = new TopicClass();
    const dashboard = new DashboardClass();
    const mlModel = new MlModelClass();
    const searchIndex = new SearchIndexClass();
    const container = new ContainerClass();
    const metric = new MetricClass();
    const pipeline = new PipelineClass();

    test.beforeAll('setup lineage settings', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await Promise.all([
        table.create(apiContext),
        topic.create(apiContext),
        dashboard.create(apiContext),
        mlModel.create(apiContext),
        searchIndex.create(apiContext),
        container.create(apiContext),
        metric.create(apiContext),
        pipeline.create(apiContext),
      ]);

      await connectEdgeBetweenNodesViaAPI(
        apiContext,
        { id: table.entityResponseData.id, type: 'table' },
        { id: topic.entityResponseData.id, type: 'topic' }
      );
      await connectEdgeBetweenNodesViaAPI(
        apiContext,
        { id: topic.entityResponseData.id, type: 'topic' },
        { id: dashboard.entityResponseData.id, type: 'dashboard' }
      );
      await connectEdgeBetweenNodesViaAPI(
        apiContext,
        { id: dashboard.entityResponseData.id, type: 'dashboard' },
        { id: mlModel.entityResponseData.id, type: 'mlmodel' }
      );
      await connectEdgeBetweenNodesViaAPI(
        apiContext,
        { id: mlModel.entityResponseData.id, type: 'mlmodel' },
        { id: searchIndex.entityResponseData.id, type: 'searchIndex' }
      );
      await connectEdgeBetweenNodesViaAPI(
        apiContext,
        { id: searchIndex.entityResponseData.id, type: 'searchIndex' },
        { id: container.entityResponseData.id, type: 'container' }
      );
      await connectEdgeBetweenNodesViaAPI(
        apiContext,
        { id: container.entityResponseData.id, type: 'container' },
        { id: metric.entityResponseData.id, type: 'metric' }
      );
      await connectEdgeBetweenNodesViaAPI(
        apiContext,
        { id: metric.entityResponseData.id, type: 'metric' },
        { id: pipeline.entityResponseData.id, type: 'pipeline' }
      );

      await afterAction();
    });

    test.afterAll('cleanup', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await Promise.all([
        table.delete(apiContext),
        topic.delete(apiContext),
        dashboard.delete(apiContext),
        mlModel.delete(apiContext),
        searchIndex.delete(apiContext),
        container.delete(apiContext),
        metric.delete(apiContext),
        pipeline.delete(apiContext),
      ]);

      await afterAction();
    });

    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
    });

    test(
      'Saving the lineage config keeps the settings the form does not edit',
      migratedTo.split(
        'src/test/browser/settings/LineageSettings.browser.test.tsx',
        'SystemResourceIT#test_updateLineageSettings'
      ),
      async ({ page }) => {
        const { apiContext, afterAction } = await getApiContext(page);
        const settingsUrl = '/api/v1/system/settings/lineageSettings';
        const stored = await (await apiContext.get(settingsUrl)).json();
        // A value the form cannot produce, so only a save that keeps the field
        // can leave it in place.
        await apiContext.put('/api/v1/system/settings', {
          data: {
            config_type: 'lineageSettings',
            config_value: {
              ...stored.config_value,
              graphPerformanceConfig: {
                ...stored.config_value.graphPerformanceConfig,
                cacheTTLSeconds: 600,
              },
            },
          },
        });
        // An upgraded instance may store no graphPerformanceConfig, and the
        // server fills the schema defaults on write, so compare against what it kept.
        const seeded = await (await apiContext.get(settingsUrl)).json();
        const graphPerformanceConfig =
          seeded.config_value.graphPerformanceConfig;

        expect(graphPerformanceConfig.cacheTTLSeconds).toBe(600);

        try {
          // Compare against what the server returns, not what was sent: a
          // database upgraded from before 1.12 has no graphPerformanceConfig, so
          // the partial one sent above comes back with the schema defaults.
          const { graphPerformanceConfig } = (
            await (await apiContext.get(settingsUrl)).json()
          ).config_value;

          expect(graphPerformanceConfig.cacheTTLSeconds).toBe(600);

          await settingClick(page, GlobalSettingOptions.LINEAGE_CONFIG);
          await page.getByTestId('field-upstream').fill('2');
          const saveRes = page.waitForResponse(
            (response) =>
              response.url().endsWith('/api/v1/system/settings') &&
              response.request().method() === 'PUT'
          );
          await page.getByTestId('save-button').click();
          expect((await saveRes).ok()).toBeTruthy();

          const saved = await (await apiContext.get(settingsUrl)).json();

          expect(saved.config_value.upstreamDepth).toBe(2);
          expect(saved.config_value.graphPerformanceConfig).toEqual(
            graphPerformanceConfig
          );
        } finally {
          await apiContext.put('/api/v1/system/settings', { data: stored });
          await afterAction();
        }
      }
    );

    test(
      'Verify global lineage config',
      migratedTo.split(
        'src/test/browser/settings/LineageSettings.browser.test.tsx',
        'LineageResourceIT#testLineageDepth'
      ),
      async ({ page }) => {
        test.slow(true);

        await test.step('Lineage config should throw error if upstream depth is less than 0', async () => {
          await settingClick(page, GlobalSettingOptions.LINEAGE_CONFIG);

          await page.getByTestId('field-upstream').fill('-1');
          await page.getByTestId('field-downstream').fill('-1');
          await page.getByTestId('save-button').click();

          await expect(
            page.getByText('Upstream Depth size cannot be less than 0')
          ).toBeVisible();
          await expect(
            page.getByText('Downstream Depth size cannot be less than 0')
          ).toBeVisible();

          await page.getByTestId('field-upstream').fill('0');
          await page.getByTestId('field-downstream').fill('0');

          const saveRes = page.waitForResponse('/api/v1/system/settings');
          await page.getByTestId('save-button').click();
          await saveRes;

          await toastNotification(page, /Lineage Config updated successfully/);
        });

        await test.step('Update global lineage config and verify lineage for column layer', async () => {
          await settingClick(page, GlobalSettingOptions.LINEAGE_CONFIG);
          await fillLineageConfigForm(page, {
            upstreamDepth: 1,
            downstreamDepth: 1,
            layer: 'Column Level Lineage',
          });

          await topic.visitEntityPage(page);
          await visitLineageTab(page);
          await performZoomOut(page);
          await verifyNodePresent(page, table);
          await verifyNodePresent(page, dashboard);
          const mlModelFqn = get(
            mlModel,
            'entityResponseData.fullyQualifiedName'
          );
          const mlModelNode = page.locator(
            `[data-testid="lineage-node-${mlModelFqn}"]`
          );

          await expect(mlModelNode).not.toBeVisible();

          await verifyColumnLayerActive(page);
        });

        await test.step('Update global lineage config and verify lineage for entity layer', async () => {
          await settingClick(page, GlobalSettingOptions.LINEAGE_CONFIG);
          await fillLineageConfigForm(page, {
            upstreamDepth: 1,
            downstreamDepth: 1,
            layer: 'Entity Lineage',
          });

          await dashboard.visitEntityPage(page);
          await visitLineageTab(page);
          await performZoomOut(page);
          await verifyNodePresent(page, dashboard);
          await verifyNodePresent(page, mlModel);
          await verifyNodePresent(page, topic);

          const tableNode = page.locator(
            `[data-testid="lineage-node-${get(
              table,
              'entityResponseData.fullyQualifiedName'
            )}"]`
          );

          const searchIndexNode = page.locator(
            `[data-testid="lineage-node-${get(
              searchIndex,
              'entityResponseData.fullyQualifiedName'
            )}"]`
          );

          await expect(tableNode).not.toBeVisible();
          await expect(searchIndexNode).not.toBeVisible();
        });

        await test.step('Verify Upstream and Downstream expand collapse buttons', async () => {
          await redirectToHomePage(page);
          await dashboard.visitEntityPage(page);
          await visitLineageTab(page);
          const closeIcon = page.getByTestId('entity-panel-close-icon');
          if (await closeIcon.isVisible()) {
            await closeIcon.click();
          }
          await performZoomOut(page);
          await verifyNodePresent(page, topic);
          await verifyNodePresent(page, mlModel);

          await verifyExpandHandleHover(page, mlModel, false);
          await clickOutside(page);
          await verifyExpandHandleHover(page, topic, true);

          await performExpand(page, mlModel, false, searchIndex);
          await performExpand(page, searchIndex, false, container);
          await performExpand(page, container, false, metric);
          await performExpand(page, topic, true, table);

          await performZoomOut(page);

          await performCollapse(page, mlModel, false, [
            searchIndex,
            container,
            metric,
          ]);
          await performZoomOut(page);
          await performCollapse(page, dashboard, true, [table, topic]);
        });

        await test.step('Reset global lineage config and verify lineage', async () => {
          await settingClick(page, GlobalSettingOptions.LINEAGE_CONFIG);
          await fillLineageConfigForm(page, {
            upstreamDepth: 2,
            downstreamDepth: 2,
            layer: 'Entity Lineage',
          });

          await dashboard.visitEntityPage(page);
          await visitLineageTab(page);
          await performZoomOut(page);

          await verifyNodePresent(page, table);
          await verifyNodePresent(page, dashboard);
          await verifyNodePresent(page, mlModel);
          await verifyNodePresent(page, searchIndex);
          await verifyNodePresent(page, topic);
        });
      }
    );

    test(
      'Verify lineage time filter and tab switch reuse loaded graph',
      migratedTo.browser(
        'src/test/browser/settings/LineageSettings.browser.test.tsx'
      ),
      async ({ page }) => {
        await table.visitEntityPage(page);
        await visitLineageTab(page);
        await verifyNodePresent(page, table);

        const lineageTimeFilteredResponse = page.waitForResponse((response) => {
          const url = new URL(response.url());

          return (
            url.pathname.endsWith('/api/v1/lineage/getLineage') &&
            url.searchParams.has('startTime') &&
            url.searchParams.has('endTime')
          );
        });

        await page.getByTestId('lineage-time-filter').click();
        await page.getByRole('menuitemradio', { name: 'Last 7 days' }).click();

        const response = await lineageTimeFilteredResponse;
        const responseUrl = new URL(response.url());
        const startTime = responseUrl.searchParams.get('startTime');
        const endTime = responseUrl.searchParams.get('endTime');

        expect(Number(startTime)).toBeLessThan(Number(endTime));
        await expect(page.getByTestId('lineage-time-filter')).toContainText(
          'Last 7 days'
        );

        const isLineageFetchRequest = (request: Request) => {
          const url = new URL(request.url());

          return url.pathname.endsWith('/api/v1/lineage/getLineage');
        };

        const lineageTabPanel = page.getByRole('tabpanel', { name: 'Lineage' });

        await lineageTabPanel
          .getByRole('tab', { name: 'Impact Analysis' })
          .click();
        await expect(page).toHaveURL(/mode=impact_analysis/);
        await waitForAllLoadersToDisappear(page);

        const lineageFetchAfterViewSwitch = page
          .waitForRequest(isLineageFetchRequest, { timeout: 1000 })
          .then(() => true)
          .catch(() => false);

        await lineageTabPanel.getByRole('tab', { name: 'Lineage' }).click();
        await expect(page).not.toHaveURL(/mode=impact_analysis/);
        expect(await lineageFetchAfterViewSwitch).toBe(false);
      }
    );

    test(
      'Verify lineage settings for PipelineViewMode as Edge',
      migratedTo.browser(
        'src/test/browser/settings/LineageSettings.browser.test.tsx'
      ),
      async ({ page, dataStewardPage }) => {
        // Update setting to show pipeline as Edge
        await sidebarClick(page, SidebarItem.SETTINGS);
        await page.getByTestId('preferences').click();
        await page.getByTestId('preferences.lineageConfig').click();

        await selectOptionWithRetry(
          page.getByTestId('field-pipeline-view-mode').getByRole('button'),
          page.getByRole('option', { name: 'Edge', exact: true })
        );
        const lineageSettingUpdate = page.waitForResponse(
          '/api/v1/system/settings'
        );
        await page.getByTestId('save-button').click();
        await lineageSettingUpdate;

        await table.visitEntityPage(dataStewardPage);
        await visitLineageTab(dataStewardPage);

        // Select pipeline from Modal
        await applyPipelineFromModal(dataStewardPage, table, topic, pipeline);
        await waitForAllLoadersToDisappear(dataStewardPage);
        await verifyPipelineDataInDrawer(
          dataStewardPage,
          table,
          topic,
          pipeline,
          true
        );

        await pipeline.visitEntityPage(dataStewardPage);
        await visitLineageTab(dataStewardPage);

        await performZoomOut(dataStewardPage, 5);

        // Pipeline should be shown as Edge and not as Node
        await expect(
          dataStewardPage.getByTestId(
            `pipeline-label-${table.entityResponseData.fullyQualifiedName}-${topic.entityResponseData.fullyQualifiedName}`
          )
        ).toBeVisible({ timeout: 10000 });

        // update pipeline view mode to Node
        await selectOptionWithRetry(
          page.getByTestId('field-pipeline-view-mode').getByRole('button'),
          page.getByRole('option', { name: 'Node', exact: true })
        );
        const settingsUpdate = page.waitForResponse('/api/v1/system/settings');
        await page.getByTestId('save-button').click();
        await settingsUpdate;

        await dataStewardPage.reload({ waitUntil: 'domcontentloaded' });
        await waitForAllLoadersToDisappear(dataStewardPage);

        // Pipeline should be shown as Node and not as Edge
        await expect(
          dataStewardPage.getByTestId(
            `pipeline-label-${table.entityResponseData.fullyQualifiedName}-${topic.entityResponseData.fullyQualifiedName}`
          )
        ).not.toBeVisible();

        await expect(
          dataStewardPage.getByTestId(
            `lineage-node-${pipeline.entityResponseData.fullyQualifiedName}`
          )
        ).toBeVisible();
      }
    );

    // ADR:2026-12-02-lineage-architecture-layers-are-ordered-groups-matched-by-fqn-or-tag
    test(
      'Architecture Layer overlay tags nodes with their layer by FQN pattern or tag',
      migratedTo.browser(
        'src/test/browser/settings/LineageSettings.browser.test.tsx'
      ),
      async ({ page }) => {
        const { apiContext, afterAction } = await getApiContext(page);
        const settingsUrl = '/api/v1/system/settings/lineageSettings';
        const stored = await (await apiContext.get(settingsUrl)).json();
        const tableFqn = table.entityResponseData.fullyQualifiedName ?? '';
        const topicFqn = topic.entityResponseData.fullyQualifiedName ?? '';

        try {
          // The topic gets its layer from a tag, as dbt-tagged assets do.
          await topic.patch({
            apiContext,
            patchData: [
              {
                op: 'add',
                path: '/tags',
                value: [
                  {
                    tagFQN: 'PII.Sensitive',
                    source: 'Classification',
                    labelType: 'Manual',
                    state: 'Confirmed',
                  },
                ],
              },
            ],
          });
          // Lineage nodes come from the search index, which takes the tag a
          // moment later.
          await expect
            .poll(
              async () =>
                JSON.stringify(
                  await (
                    await apiContext.get(
                      `/api/v1/lineage/getLineage?fqn=${encodeURIComponent(
                        tableFqn
                      )}&type=table&upstreamDepth=0&downstreamDepth=1`
                    )
                  ).json()
                ).includes('PII.Sensitive'),
              { timeout: 30_000 }
            )
            .toBe(true);

          // The table feeds the topic, which sits two layers later: a skipped layer.
          await apiContext.put('/api/v1/system/settings', {
            data: {
              config_type: 'lineageSettings',
              config_value: {
                ...stored.config_value,
                architectureLayers: [
                  { name: 'bronze', fqnPatterns: [tableFqn] },
                  { name: 'silver', fqnPatterns: ['pw-no-such-asset.*'] },
                  { name: 'gold', tags: ['PII.Sensitive'] },
                ],
              },
            },
          });

          // The layers are read when the app loads.
          await redirectToHomePage(page);
          await table.visitEntityPage(page);
          await visitLineageTab(page);

          await page.getByTestId('lineage-layer-btn').click();
          const architectureLayer = page.getByTestId(
            'lineage-layer-architecture-btn'
          );
          await architectureLayer.click();
          await expect(architectureLayer).toHaveAttribute('data-selected');
          await clickOutside(page);

          await expect(
            page
              .getByTestId(`lineage-node-${tableFqn}`)
              .getByTestId('architecture-layer-tag')
          ).toHaveText('bronze');
          await expect(
            page
              .getByTestId(`lineage-node-${topicFqn}`)
              .getByTestId('architecture-layer-tag')
          ).toHaveText('gold');
        } finally {
          await apiContext.put('/api/v1/system/settings', { data: stored });
          await afterAction();
        }
      }
    );
  }
);
