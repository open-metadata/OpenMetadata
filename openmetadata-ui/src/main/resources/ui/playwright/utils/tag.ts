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
import { APIRequestContext, expect, Locator, Page } from '@playwright/test';
import { get, isUndefined } from 'lodash';
import { ACTION_TIMEOUT } from '../constant/common';
import { PolicyRulesType } from '../support/access-control/PoliciesClass';
import { DashboardClass } from '../support/entity/DashboardClass';
import { EntityClass } from '../support/entity/EntityClass';
import { MlModelClass } from '../support/entity/MlModelClass';
import { PipelineClass } from '../support/entity/PipelineClass';
import { TableClass } from '../support/entity/TableClass';
import { TopicClass } from '../support/entity/TopicClass';
import { TagClass } from '../support/tag/TagClass';
import {
  getApiContext,
  NAME_MIN_MAX_LENGTH_VALIDATION_ERROR,
  NAME_VALIDATION_ERROR,
  redirectToHomePage,
  uuid,
} from './common';
import {
  escapeESReservedCharacters,
  openClassificationTagPicker,
  waitForAllLoadersToDisappear,
} from './entity';
import { searchAssetPickerUntilListed } from './waitHelpers';

export const TAG_INVALID_NAMES = {
  MIN_LENGTH: '   ',
  MAX_LENGTH: 'a'.repeat(257),
  WITH_SPECIAL_CHARS: 'ABC::DEF',
};

export const NEW_TAG = {
  name: `PlaywrightTag-${uuid()}`,
  displayName: `PlaywrightTag-${uuid()}`,
  renamedName: `PlaywrightTag-${uuid()}`,
  description: 'This is the PlaywrightTag',
  color: '#F14C75',
  icon: 'Cube01',
};

export const visitClassificationPage = async (
  page: Page,
  classificationName: string,
  classificationDisplayName: string
) => {
  await redirectToHomePage(page);
  const fetchTags = page.waitForResponse(
    (url) =>
      url.url().includes('/api/v1/tags') &&
      url.url().includes(`parent=${encodeURIComponent(classificationName)}`)
  );
  await page.goto(`/tags/${encodeURIComponent(classificationName)}`);

  const response = await fetchTags;
  expect(response.status()).toBe(200);

  await waitForAllLoadersToDisappear(page);

  const tagsContainer = page.getByTestId('tags-container');
  await expect(
    tagsContainer
      .getByTestId('table')
      .or(tagsContainer.getByText('Add the first tag'))
  ).toBeVisible();

  await waitForAllLoadersToDisappear(tagsContainer.locator('.table-container'));

  await expect(tagsContainer.getByTestId('header')).toContainText(
    classificationDisplayName
  );
};

// Other asset type that should not get from the search in explore, they are not added to the tag
type SearchableAsset = {
  entityResponseData: Pick<
    TableClass['entityResponseData'],
    'name' | 'displayName' | 'fullyQualifiedName'
  >;
};

type IndexedAsset = Pick<EntityClass, 'waitUntilSearchable'>;

export const addAssetsToTag = async (
  page: Page,
  assets: (SearchableAsset & IndexedAsset)[],
  tag: TagClass,
  otherAsset?: SearchableAsset[]
) => {
  const assetSelectionModal = page.getByTestId('asset-selection-modal');
  const searchBar = assetSelectionModal.getByTestId('searchbar');

  await tag.visitPage(page);

  await waitForAllLoadersToDisappear(page.getByTestId('tags-container'));

  await page.getByTestId('assets').click();
  const initialFetchResponse = page.waitForResponse(
    '/api/v1/search/query?q=&index=all&from=0&size=25&deleted=false**'
  );
  await page.getByTestId('data-classification-add-button').click();

  await initialFetchResponse;

  await expect(page.getByRole('dialog')).toBeVisible();

  if (!isUndefined(otherAsset)) {
    for (const asset of otherAsset) {
      const {
        name,
        fullyQualifiedName: fqn,
        displayName: entityDisplayName,
      } = asset.entityResponseData;
      const visibleName = entityDisplayName ?? name;
      const searchRes = page.waitForResponse(
        `/api/v1/search/query?q=${encodeURIComponent(
          visibleName
        )}&index=all&from=0&size=25&**`
      );
      await searchBar.fill(visibleName);
      await searchRes;

      await expect
        .poll(
          async () => {
            return assetSelectionModal
              .locator(`[data-testid="table-data-card_${fqn}"]`)
              .count();
          },
          {
            timeout: 45000,
          }
        )
        .toBe(0);
    }
  }

  for (const asset of assets) {
    const {
      name,
      fullyQualifiedName: fqn,
      displayName: entityDisplayName,
    } = asset.entityResponseData;
    const visibleName = entityDisplayName ?? name;

    const assetCard = assetSelectionModal.locator(
      `[data-testid="table-data-card_${fqn}"]`
    );
    await searchAssetPickerUntilListed(page, searchBar, visibleName, assetCard);

    await assetCard.getByTestId('asset-checkbox').click();

    await expect(
      assetSelectionModal.locator(
        `[data-testid="table-data-card_${fqn}"] [data-testid="entity-header-name"]`
      )
    ).toContainText(visibleName);
  }

  const assetsAddRes = page.waitForResponse(`/api/v1/tags/*/assets/add`);
  await page.getByTestId('save-btn').click();
  await assetsAddRes;

  // Search indexes the tagged assets after the call returns, while the asset
  // list and its filters were read right away; read them again once indexed.
  await waitForAssetsTagged(page, assets, tag, true);
  await page.reload({ waitUntil: 'domcontentloaded' });
  await waitForAllLoadersToDisappear(page);
};

const waitForAssetsTagged = async (
  page: Page,
  assets: IndexedAsset[],
  tag: TagClass,
  tagged: boolean
) => {
  const hasTag = {
    term: { 'tags.tagFQN': tag.responseData.fullyQualifiedName },
  };
  const query = tagged ? hasTag : { bool: { must_not: [hasTag] } };
  const { apiContext, afterAction } = await getApiContext(page);
  try {
    await Promise.all(
      assets.map((asset) => asset.waitUntilSearchable(apiContext, query))
    );
  } finally {
    await afterAction();
  }
};

export const removeAssetsFromTag = async (
  page: Page,
  assets: EntityClass[],
  tag: TagClass
) => {
  // `/api/v1/tags/name/*` also fires for the classification-page sidebar that
  // `tag.visitPage()` navigates through first, and even for other tag lookups
  // that the layout may issue. The bare glob consumed the wait on those
  // upstream calls, leaving the tag detail page's own fetch unwaited-for and
  // the test blocked further down when the loader was still detached. Match
  // the tag under test specifically so the wait cannot resolve early.
  const tagFqn = tag.responseData.fullyQualifiedName;
  const res = page.waitForResponse(
    (response) =>
      response.request().method() === 'GET' &&
      response.url().includes('/api/v1/tags/name/') &&
      decodeURIComponent(response.url()).includes(tagFqn ?? '')
  );
  await tag.visitPage(page);
  await res;

  await waitForAllLoadersToDisappear(page.getByTestId('tags-container'));

  await page.getByTestId('assets').click();
  for (const asset of assets) {
    const name = get(asset, 'entityResponseData.name') as string | undefined;
    const fqn = get(asset, 'entityResponseData.fullyQualifiedName') as
      | string
      | undefined;

    if (!name || !fqn) {
      throw new Error(
        `removeAssetsFromTag: asset missing entityResponseData.name or fullyQualifiedName. Got name=${name}, fqn=${fqn}`
      );
    }

    // Narrow to this card so the tag's asset tab (which under SharedInfra
    // can list every table/topic/dashboard on the shard) stays stable
    // while we toggle checkboxes one at a time. The tab wraps the search
    // value into `*<value>*`, so `q=<name>` alone won't appear — check
    // the name is anywhere in the URL instead.
    const searchRes = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/search/query') &&
        response.url().includes(name)
    );
    await page.getByTestId('searchbar').fill(name);
    await searchRes;
    // Response arrives before the list re-renders from N cards to 1;
    // wait for loaders to settle so .check() doesn't retry through
    // a repositioning target.
    await waitForAllLoadersToDisappear(page);

    await page
      .locator(`[data-testid="table-data-card_${fqn}"]`)
      .getByTestId('asset-checkbox')
      .click();
  }

  const assetsRemoveRes = page.waitForResponse(`/api/v1/tags/*/assets/remove`);

  await page.getByTestId('delete-all-button').click();
  await assetsRemoveRes;

  await waitForAssetsTagged(page, assets, tag, false);
  await page.reload();
  await waitForAllLoadersToDisappear(page.getByTestId('tags-container'));
  await checkAssetsCount(page, 0);
};

export const checkAssetsCount = async (page: Page, count: number) => {
  // After a reload the badge renders only once the assets search returns —
  // give it the same 30s the domain util allows instead of the default 15s.
  await expect(
    page.getByTestId('assets').getByTestId('filter-count')
  ).toContainText(count.toString(), { timeout: ACTION_TIMEOUT });
};

export const setupAssetsForTag = async (page: Page) => {
  const { afterAction, apiContext } = await getApiContext(page);
  const table = new TableClass();
  const topic = new TopicClass();
  const dashboard = new DashboardClass();
  const mlModel = new MlModelClass();
  const pipeline = new PipelineClass();
  await Promise.all([
    table.create(apiContext),
    topic.create(apiContext),
    dashboard.create(apiContext),
    mlModel.create(apiContext),
    pipeline.create(apiContext),
  ]);

  const assetCleanup = async () => {
    await Promise.all([
      table.delete(apiContext),
      topic.delete(apiContext),
      dashboard.delete(apiContext),
      mlModel.delete(apiContext),
      pipeline.delete(apiContext),
    ]);
    await afterAction();
  };

  return {
    assets: [table, topic, dashboard],
    otherAsset: [mlModel, pipeline],
    assetCleanup,
  };
};

export async function submitForm(page: Page) {
  await page.getByRole('button', { name: 'Save' }).scrollIntoViewIfNeeded();
  await page.getByRole('button', { name: 'Save' }).click();
}

export async function validateForm(page: Page) {
  // submit form without any data to trigger validation
  await submitForm(page);

  // error messages
  await expect(page.getByText('Name is required')).toBeVisible();

  await expect(page.getByText('Description is required')).toBeVisible();

  const nameTextbox = page.getByTestId('name').getByRole('textbox');
  await page.getByTestId('name').scrollIntoViewIfNeeded();

  // max length validation (> 256 characters)
  await nameTextbox.clear();
  await nameTextbox.fill(TAG_INVALID_NAMES.MAX_LENGTH);

  await expect(
    page.getByText(NAME_MIN_MAX_LENGTH_VALIDATION_ERROR)
  ).toBeVisible();

  // entityName forbidden character validation
  await nameTextbox.clear();
  await nameTextbox.fill(TAG_INVALID_NAMES.WITH_SPECIAL_CHARS);

  await expect(page.getByText(NAME_VALIDATION_ERROR)).toBeVisible();

  // whitespace-only validation (after non-required errors so 'Name is required' freshly transitions in)
  await nameTextbox.clear();
  await nameTextbox.fill(TAG_INVALID_NAMES.MIN_LENGTH);

  await expect(page.getByText('Name is required')).toBeVisible();
}

export const addTagToTableColumn = async (
  page: Page,
  {
    tagName,
    tagFqn,
    tagDisplayName,
    columnNumber,
    rowName,
  }: {
    tagName: string;
    tagFqn: string;
    tagDisplayName: string;
    columnNumber: number;
    rowName: string;
  }
) => {
  const trigger: Locator = page.locator(
    `[data-testid="classification-tags-${columnNumber}"] [data-testid="add-tag"]`
  );

  await openClassificationTagPicker(page, trigger);

  const searchTagResponse = page.waitForResponse(
    `/api/v1/search/query?q=*${encodeURIComponent(
      escapeESReservedCharacters(tagName)
    )}*`
  );
  await page.getByTestId('classification-tag-picker-search').fill(tagName);
  await searchTagResponse;

  await page.getByTestId(`tree-node-${tagFqn}`).click();

  await page.getByTestId('update-btn').waitFor({ state: 'visible' });
  const saveAssociatedTag = page.waitForResponse(`/api/v1/columns/name/**`);
  await expect(page.getByTestId('update-btn')).toBeEnabled();
  await page.getByTestId('update-btn').click();
  await saveAssociatedTag;

  await expect(page.getByTestId('update-btn')).not.toBeVisible();

  await expect(
    page.getByRole('row', { name: rowName }).getByTestId('tags-container')
  ).toContainText(tagDisplayName);

  await expect(
    page.locator(
      `[data-testid="classification-tags-${columnNumber}"] [data-testid="tags-container"] [data-testid="tag-${tagFqn}"]`
    )
  ).toBeVisible();
};

export const LIMITED_USER_RULES: PolicyRulesType[] = [
  {
    name: 'limitedUserEditTagRole',
    resources: [
      'apiCollection',
      'apiEndpoint',
      'apiService',
      'app',
      'appMarketPlaceDefinition',
      'bot',
      'chart',
      'classification',
      'container',
      'dashboardDataModel',
      'dashboardService',
      'database',
      'databaseSchema',
      'databaseService',
      'dataInsightChart',
      'dataInsightCustomChart',
      'dataInsightDashboard',
      'dataProduct',
      'document',
      'domain',
      'entityReportData',
      'eventsubscription',
      'feed',
      'glossary',
      'glossaryTerm',
      'ingestionPipeline',
      'kpi',
      'messagingService',
      'metadataService',
      'metric',
      'mlmodel',
      'mlmodelService',
      'page',
      'persona',
      'pipeline',
      'pipelineService',
      'policy',
      'query',
      'report',
      'role',
      'searchIndex',
      'searchService',
      'storageService',
      'storedProcedure',
      'suggestion',
      'tag',
      'team',
      'testCase',
      'testCaseResolutionStatus',
      'testCaseResult',
      'testConnectionDefinition',
      'testDefinition',
      'testSuite',
      'type',
      'user',
      'webAnalyticEvent',
      'workflow',
      'workflowDefinition',
      'workflowInstance',
      'workflowInstanceState',
    ],
    operations: ['EditTags'],
    effect: 'deny',
  },
];

export const setTagDisabled = async (
  apiContext: APIRequestContext,
  tagId: string,
  disabled: boolean
) => {
  await apiContext.patch(`/api/v1/tags/${tagId}`, {
    data: [{ op: disabled ? 'add' : 'remove', path: '/disabled', value: true }],
    headers: { 'Content-Type': 'application/json-patch+json' },
  });
};

export const setClassificationDisabled = async (
  apiContext: APIRequestContext,
  classificationName: string,
  disabled: boolean
) => {
  const response = await apiContext.get(
    `/api/v1/classifications/name/${encodeURIComponent(classificationName)}`
  );
  const classification = await response.json();

  await apiContext.patch(`/api/v1/classifications/${classification.id}`, {
    data: [{ op: disabled ? 'add' : 'remove', path: '/disabled', value: true }],
    headers: { 'Content-Type': 'application/json-patch+json' },
  });
};

export const getTagByFqn = async (
  apiContext: APIRequestContext,
  tagFqn: string
) => {
  const response = await apiContext.get(
    `/api/v1/tags/name/${encodeURIComponent(tagFqn)}`
  );

  return await response.json();
};

export const setTagDisabledByFqn = async (
  apiContext: APIRequestContext,
  tagFqn: string,
  disabled: boolean
) => {
  const tag = await getTagByFqn(apiContext, tagFqn);
  await setTagDisabled(apiContext, tag.id, disabled);
};

export const verifyEntityTypeFilterInTagAssets = async (
  page: Page,
  assets: EntityClass[]
) => {
  await page.getByTestId('asset-filter-button').click();
  await page.getByRole('menuitemcheckbox', { name: 'Entity Type' }).click();
  await expect(page.getByRole('button', { name: 'Entity Type' })).toBeVisible();
  await page.getByRole('button', { name: 'Entity Type' }).click();
  const entityTypeMenu = page.getByTestId('drop-down-menu');
  await entityTypeMenu.getByTestId('table').click();
  await entityTypeMenu.getByTestId('topic').click();
  await entityTypeMenu.getByTestId('dashboard').click();
  const filterResponse = page.waitForResponse('/api/v1/search/query?q=*');
  await page.getByTestId('update-btn').click();
  await filterResponse;

  // Narrow the list to one specific asset per iteration before checking it —
  // the picker's search shows every table/topic/dashboard on the shard, and
  // toggling one checkbox reflows the list enough that the next target
  // scrolls under the pointer and `.check()` retries until the test times
  // out. Mirrors `addAssetsToDataProduct` in utils/domain.ts.
  for (const asset of assets) {
    const name = get(asset, 'entityResponseData.name') as string | undefined;
    const fqn = get(asset, 'entityResponseData.fullyQualifiedName') as
      | string
      | undefined;

    if (!name || !fqn) {
      throw new Error(
        `verifyEntityTypeFilterInTagAssets: asset missing entityResponseData.name or fullyQualifiedName. Got name=${name}, fqn=${fqn}`
      );
    }

    // The asset tab wraps the search value into `*<value>*` (see
    // AssetsTabs.component.tsx line ~538), so `q=<name>` alone won't
    // appear in the URL — check the name is anywhere in the URL instead.
    // Unique per fixture (uuid-based), no false positives.
    const searchRes = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/search/query') &&
        response.url().includes(name)
    );
    await page.getByTestId('searchbar').fill(name);
    await searchRes;
    // Response arrives before the list re-renders from N to 1 card;
    // wait for loaders so .check() doesn't retry through a
    // repositioning target.
    await waitForAllLoadersToDisappear(page);

    await page
      .locator(`[data-testid="table-data-card_${fqn}"]`)
      .getByTestId('asset-checkbox')
      .click();
  }

  const clearResponse = page.waitForResponse('/api/v1/search/query?q=*');
  await page.getByTestId('searchbar').clear();
  await page.getByText('Clear').click();
  await clearResponse;
};
