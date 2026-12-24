/*
 *  Copyright 2024 Collate.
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
import test, { APIRequestContext, expect } from '@playwright/test';
import { DataType, Table } from '../../../../src/generated/entity/data/table';
import { SidebarItem } from '../../../constant/sidebar';
import { TableClass } from '../../../support/entity/TableClass';
import { TopicClass } from '../../../support/entity/TopicClass';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { okJson } from '../../../utils/apiResponse';
import { getApiContext, redirectToHomePage, uuid } from '../../../utils/common';
import { goToAssetsTab, selectActiveGlossary } from '../../../utils/glossary';
import { waitForSearchIndexed } from '../../../utils/polling';
import { sidebarClick } from '../../../utils/sidebar';

test.use({
  storageState: 'playwright/.auth/admin.json',
});

/**
 * Asset Management Tests for Glossary Terms
 *
 * Adding assets from the term page is covered by Glossary.spec.ts
 * ("Rename Glossary Term and verify assets"); this file covers removing assets
 * (from one card's menu and in bulk) and the exact-name column match.
 */

const tagTopicWithTerm = async (
  apiContext: APIRequestContext,
  topic: TopicClass,
  glossaryTerm: GlossaryTerm
) =>
  okJson(
    await apiContext.patch(`/api/v1/topics/${topic.entityResponseData.id}`, {
      data: [
        {
          op: 'add',
          path: '/tags/0',
          value: {
            tagFQN: glossaryTerm.responseData.fullyQualifiedName,
            source: 'Glossary',
          },
        },
      ],
      headers: {
        'Content-Type': 'application/json-patch+json',
      },
    }),
    'Tag topic with the glossary term'
  );

const getStoredTagFqns = async (
  apiContext: APIRequestContext,
  topic: TopicClass
) => {
  const stored = await okJson<{ tags?: { tagFQN: string }[] }>(
    await apiContext.get(
      `/api/v1/topics/${topic.entityResponseData.id}?fields=tags`
    ),
    'Topic tags'
  );

  return stored.tags?.map(({ tagFQN }) => tagFQN) ?? [];
};

test.describe('Glossary Asset Operations', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('should remove asset from glossary term', async ({ page }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary = new Glossary();
    const glossaryTerm = new GlossaryTerm(glossary);
    const removedTopic = new TopicClass();
    const keptTopic = new TopicClass();
    const termFqn = () => glossaryTerm.responseData.fullyQualifiedName;
    const assetCard = (topic: TopicClass) =>
      page.getByTestId(
        `table-data-card_${topic.entityResponseData.fullyQualifiedName}`
      );

    try {
      await glossary.create(apiContext);
      await glossaryTerm.create(apiContext);
      await removedTopic.create(apiContext);
      await keptTopic.create(apiContext);
      await tagTopicWithTerm(apiContext, removedTopic, glossaryTerm);
      await tagTopicWithTerm(apiContext, keptTopic, glossaryTerm);

      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);
      await goToAssetsTab(page, glossaryTerm.data.displayName, 2);

      await page
        .getByTestId(
          `manage-button-${removedTopic.entityResponseData.fullyQualifiedName}`
        )
        .click();
      await page.getByTestId('delete-button').click();

      const removeResponse = page.waitForResponse(
        (response) =>
          response
            .url()
            .includes(
              `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}/assets/remove`
            ) && response.request().method() === 'PUT'
      );
      await page.getByRole('dialog').getByTestId('save-button').click();
      const response = await removeResponse;

      expect(response.status()).toBe(200);
      expect(
        response
          .request()
          .postDataJSON()
          .assets.map(({ id }: { id: string }) => id)
      ).toEqual([removedTopic.entityResponseData.id]);

      await page.reload();
      await page.getByRole('tab', { name: 'Assets', selected: true }).waitFor();

      await expect(
        page.getByTestId('assets').getByTestId('filter-count')
      ).toHaveText('1');
      await expect(assetCard(keptTopic)).toBeVisible();
      await expect(assetCard(removedTopic)).not.toBeVisible();

      expect(await getStoredTagFqns(apiContext, removedTopic)).not.toContain(
        termFqn()
      );
      expect(await getStoredTagFqns(apiContext, keptTopic)).toContain(
        termFqn()
      );
    } finally {
      await glossary.delete(apiContext);
      await removedTopic.delete(apiContext);
      await keptTopic.delete(apiContext);
      await afterAction();
    }
  });

  test('should bulk select and remove multiple assets', async ({ page }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary = new Glossary();
    const glossaryTerm = new GlossaryTerm(glossary);
    const topic1 = new TopicClass();
    const topic2 = new TopicClass();
    const topics = [topic1, topic2];

    try {
      await glossary.create(apiContext);
      await glossaryTerm.create(apiContext);
      await topic1.create(apiContext);
      await topic2.create(apiContext);

      for (const topic of topics) {
        await tagTopicWithTerm(apiContext, topic, glossaryTerm);
      }

      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);
      await goToAssetsTab(page, glossaryTerm.data.displayName, 2);

      for (const topic of topics) {
        await page
          .getByTestId(
            `table-data-card_${topic.entityResponseData.fullyQualifiedName}`
          )
          .getByTestId('asset-checkbox')
          .click();
      }

      const removeResponse = page.waitForResponse(
        (response) =>
          response
            .url()
            .includes(
              `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}/assets/remove`
            ) && response.request().method() === 'PUT'
      );
      await page.getByTestId('delete-all-button').click();

      expect((await removeResponse).status()).toBe(200);

      await page.reload();

      await expect(
        page.getByTestId('assets').getByTestId('filter-count')
      ).toHaveText('0');

      for (const topic of topics) {
        expect(await getStoredTagFqns(apiContext, topic)).not.toContain(
          glossaryTerm.responseData.fullyQualifiedName
        );
      }
    } finally {
      await glossary.delete(apiContext);
      await topic1.delete(apiContext);
      await topic2.delete(apiContext);
      await afterAction();
    }
  });

  test('should only assign the columns with the exact name when exact name is on', async ({
    page,
  }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary = new Glossary();
    const glossaryTerm = new GlossaryTerm(glossary);
    const tableEntity = new TableClass();
    const columnName = `pw_exact_${uuid()}`;
    const similarColumnName = `${columnName}_adjusted`;
    tableEntity.entity.columns.push(
      ...[columnName, similarColumnName].map((name) => ({
        name,
        dataType: DataType.Int,
        dataTypeDisplay: 'int',
      }))
    );

    try {
      await glossary.create(apiContext);
      await glossaryTerm.create(apiContext);
      await tableEntity.create(apiContext);

      const tableFqn = tableEntity.entityResponseData.fullyQualifiedName;
      const columnFqn = `${tableFqn}.${columnName}`;
      const similarColumnFqn = `${tableFqn}.${similarColumnName}`;
      await waitForSearchIndexed(apiContext, columnFqn, 'tableColumn');
      await waitForSearchIndexed(apiContext, similarColumnFqn, 'tableColumn');

      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);
      await goToAssetsTab(page, glossaryTerm.data.displayName);

      await page.getByTestId('glossary-term-add-button-menu').click();
      await page.getByRole('menuitem', { name: 'Assets' }).click();

      const modal = page.getByTestId('asset-selection-modal');
      const column = modal.getByTestId(`table-data-card_${columnFqn}`);
      const similarColumn = modal.getByTestId(
        `table-data-card_${similarColumnFqn}`
      );

      await modal.getByTestId('searchbar').fill(columnName);

      await expect(column).toBeVisible();
      await expect(similarColumn).toBeVisible();

      await modal.getByTestId('exact-name-toggle').click();

      await expect(similarColumn).toBeHidden();
      await expect(column).toBeVisible();

      const selectAll = modal.getByRole('checkbox', { name: 'Select All' });
      await modal.getByText('Select All').click();

      await expect(selectAll).toBeChecked();

      const addAssetsResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/assets/add') &&
          response.request().method() === 'PUT'
      );
      await page.getByTestId('save-btn').click();
      const response = await addAssetsResponse;

      expect(response.status()).toBe(200);
      expect(
        response
          .request()
          .postDataJSON()
          .assets.map(
            (asset: { fullyQualifiedName: string }) => asset.fullyQualifiedName
          )
      ).toEqual([columnFqn]);

      const table = await okJson<Table>(
        await apiContext.get(
          `/api/v1/tables/name/${encodeURIComponent(
            tableFqn ?? ''
          )}?fields=columns,tags`
        ),
        'Table with the assigned columns'
      );
      const assignedColumns = table.columns
        .filter(({ tags }) =>
          tags?.some(
            ({ tagFQN }) =>
              tagFQN === glossaryTerm.responseData.fullyQualifiedName
          )
        )
        .map(({ name }) => name);

      expect(assignedColumns).toEqual([columnName]);
    } finally {
      await glossary.delete(apiContext);
      await tableEntity.delete(apiContext);
      await afterAction();
    }
  });
});
