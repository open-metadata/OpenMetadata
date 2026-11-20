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
import { join } from 'path';
import { DOMAIN_TAGS } from '../../constant/config';
import { BusinessProcessClass } from '../../support/entity/BusinessProcessClass';
import { TableClass } from '../../support/entity/TableClass';
import { performAdminLogin } from '../../utils/admin';
import { redirectToHomePage, toastNotification } from '../../utils/common';
import { test } from '../fixtures/pages';

const MIWG_FILE = join(
  __dirname,
  '../../test-data/business-process/miwg-a-1-0.bpmn'
);

const published = new BusinessProcessClass();
const duplicated = new BusinessProcessClass();
const removable = new BusinessProcessClass();
const table = new TableClass();
const createdByUi = new Set<string>();

const STORE_PROCESS = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/BPMNDI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" id="Defs_1" targetNamespace="urn:t">
  <bpmn:dataStore id="OrdersStore" name="Orders DB"/>
  <bpmn:process id="Process_1" isExecutable="false">
    <bpmn:startEvent id="Start_1" name="Order placed"><bpmn:outgoing>Flow_1</bpmn:outgoing></bpmn:startEvent>
    <bpmn:task id="Task_1" name="Store order"><bpmn:incoming>Flow_1</bpmn:incoming>
      <bpmn:dataOutputAssociation id="Output_1"><bpmn:targetRef>DataStoreRef_1</bpmn:targetRef></bpmn:dataOutputAssociation></bpmn:task>
    <bpmn:dataStoreReference id="DataStoreRef_1" name="Orders DB" dataStoreRef="OrdersStore"/>
    <bpmn:sequenceFlow id="Flow_1" sourceRef="Start_1" targetRef="Task_1"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="Diagram_1"><bpmndi:BPMNPlane id="Plane_1" bpmnElement="Process_1">
    <bpmndi:BPMNShape id="Start_1_di" bpmnElement="Start_1"><dc:Bounds x="100" y="100" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="Task_1_di" bpmnElement="Task_1"><dc:Bounds x="200" y="78" width="100" height="80"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="DataStoreRef_1_di" bpmnElement="DataStoreRef_1"><dc:Bounds x="235" y="230" width="50" height="50"/></bpmndi:BPMNShape>
    <bpmndi:BPMNEdge id="Flow_1_di" bpmnElement="Flow_1"><di:waypoint x="136" y="118"/><di:waypoint x="200" y="118"/></bpmndi:BPMNEdge>
  </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
</bpmn:definitions>`;

const seedDraft = async (
  apiContext: APIRequestContext,
  process: BusinessProcessClass,
  linkedTableId?: string
) => {
  const id = process.entityResponseData.id;
  const draft = await apiContext.put(`/api/v1/businessProcesses/${id}/draft`, {
    headers: { 'Content-Type': 'application/xml' },
    data: STORE_PROCESS,
  });
  expect(draft.ok()).toBeTruthy();
  const { sha256 } = (await draft.json()).draft;
  if (linkedTableId) {
    const linked = await apiContext.patch(
      `/api/v1/businessProcesses/${id}/links`,
      {
        headers: { 'Content-Type': 'application/json' },
        data: {
          add: [
            {
              elementId: 'DataStoreRef_1',
              entity: { id: linkedTableId, type: 'table' },
            },
          ],
        },
      }
    );
    expect(linked.ok()).toBeTruthy();
  }

  return sha256;
};

const openList = async (page: Page) => {
  const rows = page.waitForResponse('/api/v1/search/query?*');
  await page.goto('/business-processes');
  await rows;
};

const searchList = async (page: Page, text: string) => {
  const searched = page.waitForResponse('/api/v1/search/query?*');
  await page
    .getByTestId('business-process-search')
    .getByRole('textbox')
    .fill(text);
  await searched;
};

const rememberCreated = (page: Page) => {
  const match = /\/businessProcess\/([^/?#]+)/.exec(page.url());
  if (match) {
    createdByUi.add(decodeURIComponent(match[1]));
  }
};

test.describe(
  'Business process list',
  { tag: ['@Features', DOMAIN_TAGS.GOVERNANCE] },
  () => {
    test.beforeAll('Create the fixtures', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await Promise.all([
        published.create(apiContext),
        duplicated.create(apiContext),
        removable.create(apiContext),
        table.create(apiContext),
      ]);
      const sha256 = await seedDraft(
        apiContext,
        published,
        table.entityResponseData.id
      );
      await seedDraft(apiContext, duplicated, table.entityResponseData.id);
      const publish = await apiContext.put(
        `/api/v1/businessProcesses/${published.entityResponseData.id}/publish`,
        { headers: { 'If-Match': `"${sha256}"` } }
      );
      expect(publish.ok()).toBeTruthy();
      await afterAction();
    });

    test.afterAll('Delete the fixtures', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      for (const name of createdByUi) {
        const found = await apiContext.get(
          `/api/v1/businessProcesses/name/${encodeURIComponent(name)}`
        );
        if (found.ok()) {
          const { id } = await found.json();
          await apiContext.delete(
            `/api/v1/businessProcesses/${id}?hardDelete=true`
          );
        }
      }
      await Promise.all([
        published.delete(apiContext),
        duplicated.delete(apiContext),
        removable.delete(apiContext),
        table.delete(apiContext),
      ]);
      await afterAction();
    });

    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
    });

    test('import a MIWG reference file from the list and see its diagram', async ({
      page,
    }) => {
      await openList(page);
      await page.getByTestId('import-business-process').click();
      await page
        .getByTestId('business-process-import-input')
        .setInputFiles(MIWG_FILE);

      await expect(
        page.getByTestId('business-process-import-preview')
      ).toContainText('5');
      await page.getByTestId('business-process-import-submit').click();

      await expect(page.getByTestId('process-canvas')).toBeVisible();
      await expect(page).toHaveURL(/\/edit$/);
      rememberCreated(page);
      await expect(page.getByTestId('process-canvas')).toContainText('Task 1');
    });

    test('create a business process from a template', async ({ page }) => {
      await openList(page);
      await page.getByTestId('import-business-process').click();
      await page.getByTestId('business-process-template-orderToCash').click();

      await expect(page.getByTestId('process-canvas')).toBeVisible();
      rememberCreated(page);
    });

    test('duplicate a business process and see the copy as a draft', async ({
      page,
    }) => {
      await openList(page);
      await searchList(page, duplicated.entity.displayName);
      await page
        .getByTestId(`business-process-actions-${duplicated.entity.name}`)
        .click();
      const created = page.waitForResponse(
        (response) =>
          response.url().endsWith('/api/v1/businessProcesses') &&
          response.request().method() === 'POST'
      );
      await page.getByTestId('business-process-action-duplicate').click();
      createdByUi.add((await (await created).json()).fullyQualifiedName);

      await toastNotification(
        page,
        `Duplicated “${duplicated.entity.displayName}”`
      );
      const copy = page
        .getByRole('row')
        .filter({ hasText: `${duplicated.entity.displayName} (copy)` });

      await expect(copy).toBeVisible();
      await expect(copy).toContainText('Draft');
    });

    test('export a business process as .bpmn from the list and find its visible link', async ({
      page,
    }) => {
      await openList(page);
      await searchList(page, published.entity.displayName);
      await page
        .getByTestId(`business-process-actions-${published.entity.name}`)
        .click();

      const download = page.waitForEvent('download');
      await page.getByTestId('business-process-action-export').click();
      const stream = await (await download).createReadStream();
      const chunks: Buffer[] = [];
      for await (const chunk of stream) {
        chunks.push(Buffer.from(chunk));
      }
      const xml = Buffer.concat(chunks).toString('utf8');

      expect(xml).toContain('dataAsset');
      expect(xml).toContain(
        `fullyQualifiedName="${table.entityResponseData.fullyQualifiedName}"`
      );
    });

    test('delete a business process after confirming', async ({ page }) => {
      await openList(page);
      await searchList(page, removable.entity.displayName);
      await page
        .getByTestId(`business-process-actions-${removable.entity.name}`)
        .click();
      await page.getByTestId('business-process-action-delete').click();

      await expect(
        page.getByTestId('business-process-delete-dialog')
      ).toBeVisible();
      const deleted = page.waitForResponse(
        (response) =>
          response
            .url()
            .includes(
              `/api/v1/businessProcesses/${removable.entityResponseData.id}`
            ) && response.request().method() === 'DELETE'
      );
      await page.getByTestId('business-process-delete-confirm').click();
      expect((await deleted).ok()).toBeTruthy();

      await toastNotification(
        page,
        `Deleted “${removable.entity.displayName}”`
      );
      await expect(
        page.getByTestId(`business-process-row-${removable.entity.name}`)
      ).toHaveCount(0);
    });

    test('see a published business process in the Used in business processes widget of a table', async ({
      page,
    }) => {
      await table.visitEntityPage(page);

      const usage = page.getByTestId(
        `process-usage-${published.entityResponseData.id}`
      );

      await expect(page.getByTestId('processes-widget')).toContainText(
        'Used in business processes'
      );
      await expect(usage).toContainText(published.entity.displayName);
      await expect(usage).toContainText('Store order · Writes');
      await expect(
        page.getByTestId(`process-usage-${duplicated.entityResponseData.id}`)
      ).toHaveCount(0);

      await usage.getByRole('link').click();

      await expect(page.getByTestId('process-view')).toBeVisible();
      await expect(page.getByTestId('process-view-step')).toContainText(
        'Store order'
      );
      await expect(page.getByTestId('linked-data-legend')).toBeVisible();
    });
  }
);
