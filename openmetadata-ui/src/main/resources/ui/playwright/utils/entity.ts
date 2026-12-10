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
import { expect, Locator, Page, type Response } from '@playwright/test';
import { JSDOM } from 'jsdom';
import { isEmpty, lowerCase } from 'lodash';
import { ACTION_TIMEOUT } from '../constant/common';
import {
  BIG_ENTITY_DELETE_TIMEOUT,
  ENTITIES_WITHOUT_FOLLOWING_BUTTON,
  LIST_OF_FIELDS_TO_EDIT_NOT_TO_BE_PRESENT,
  LIST_OF_FIELDS_TO_EDIT_TO_BE_DISABLED,
} from '../constant/delete';
import { ES_RESERVED_CHARACTERS } from '../constant/entity';
import { SidebarItem } from '../constant/sidebar';
import {
  EntityTypeEndpoint,
  ENTITY_PATH,
} from '../support/entity/Entity.interface';
import { EntityClass } from '../support/entity/EntityClass';
import { EntityType } from '../support/entity/EntityDataClass.interface';
import { TableClass } from '../support/entity/TableClass';
import { TagClass } from '../support/tag/TagClass';
import {
  clickOutside,
  closeFirstPopupAlert,
  descriptionBox,
  getEntityTypeSearchIndexMapping,
  redirectToHomePage,
  resolveDescriptionBox,
  toastNotification,
  uuid,
} from './common';
import {
  customFormatDateTime,
  getCurrentMillis,
  getEpochMillisForFutureDays,
  pickDateInCorePicker,
} from './dateTime';
import { searchAndClickOnOption } from './explore';
import {
  applyGlossaryPicker,
  glossaryWidgetTrigger,
  openGlossaryPicker,
  pickGlossaryTerm,
  toggleGlossaryTermInPicker,
} from './glossaryPicker';
import { sidebarClick } from './sidebar';
import { clickUntilVisible, waitForResponseWithStatus } from './waitHelpers';

/**
 * Waits until no loader is left in `scope`: the whole page, or a widget's
 * locator (a popover, a dropdown) when only that widget's data matters.
 * Counting instead of `locator.waitFor()` keeps it non-strict, so several
 * loaders mounted at once (e.g. the lineage section and a picker) never throw.
 */
export const waitForAllLoadersToDisappear = async (
  scope: Page | Locator,
  dataTestId = 'loader',
  timeout = ACTION_TIMEOUT
) => {
  const loaders = scope.locator(`[data-testid="${dataTestId}"]`);

  await expect(loaders).toHaveCount(0, { timeout });
};

/**
 * The entity header shows its first six properties and hides the rest behind
 * "Show N more"; open it before asserting on a later property.
 */
export const expandHeaderProperties = async (page: Page) => {
  const toggle = page.getByTestId('header-properties-toggle');

  await toggle.click();
  await expect(toggle).toHaveAttribute('aria-expanded', 'true');
};

/**
 * Wait for the lazily-mounted entity-detail widgets to replace their Suspense
 * fallback.
 *
 * The right-panel widgets — tags, glossary terms, owners, domain — are behind
 * `React.lazy`, and while their chunk loads the boundary renders
 * `EntityDetailWidgetSkeleton`. That skeleton is *not* `data-testid="loader"`, so
 * `waitForAllLoadersToDisappear` returns straight past it and a test can reach
 * for something inside those widgets before they exist. Anything the widgets own
 * — `request-entity-tags`, for one — is simply absent until this clears, so the
 * click waits out the whole test timeout rather than racing by a few frames.
 */
export const waitForWidgetsToRender = async (
  page: Page,
  timeout = ACTION_TIMEOUT
) => {
  await expect(
    page.locator('[data-testid="entity-detail-widget-skeleton"]')
  ).toHaveCount(0, { timeout });
};

/**
 * Await a navigation's own "get by name" call and assert it actually returned
 * the entity.
 *
 * `waitForResponse` resolves on *any* response, 404 and 500 included, so used
 * bare it synchronises on "the server said something" rather than on "the page
 * has what the test needs". A missing or unauthorised entity then satisfies the
 * wait, the test walks on to the "<Entity> instance for <fqn> not found"
 * placeholder, and the next click waits out the entire test timeout — surfacing
 * as a bare `Test timeout of 60000ms exceeded` with no location, three
 * interactions away from the request that actually failed.
 *
 * Use this wherever a helper navigates somewhere and the rest of the test
 * assumes the destination loaded.
 */
export const expectNavigationResponseOk = async (
  responsePromise: Promise<Response>,
  what: string
): Promise<Response> => {
  const response = await responsePromise;

  expect(
    response.status(),
    `${what}: ${response.url()} returned ${response.status()} — the entity is missing, deleted, or not visible to this user`
  ).toBe(200);

  return response;
};

export const visitEntityPage = async (data: {
  page: Page;
  searchTerm: string;
  dataTestId: string;
}) => {
  const { page, searchTerm, dataTestId } = data;

  // This helper drives the global search box, which only exists inside the app.
  // Callers reaching here through TableClass.visitEntityPage's fallback branch
  // may not have navigated at all — the `page` fixture hands out a
  // browser.newPage(), which sits on about:blank — and that branch runs
  // precisely when direct navigation was not possible. Without a search box the
  // fill below waits until the enclosing timeout.
  //
  // Probe for the search box rather than inferring from page.url(): a URL check
  // only tells us whether this is a web page, not whether it is an app page
  // that renders the global header. Use .first() so the probe reports presence
  // rather than throwing on strict-mode ambiguity.
  //
  // Navigating inline rather than via redirectToHomePage: utils/common.ts
  // already imports from this module, so importing it back would be circular.
  const hasSearchBox = await page
    .getByTestId('searchBox')
    .first()
    .waitFor({ state: 'attached', timeout: 5_000 })
    .then(() => true)
    .catch(() => false);

  if (!hasSearchBox) {
    await page.goto('/my-data', { waitUntil: 'domcontentloaded' });
    await page.waitForURL('**/my-data', { waitUntil: 'domcontentloaded' });
  }

  await waitForAllLoadersToDisappear(page);

  const searchResponse = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/search/query') &&
      response.url().includes('index=dataAsset') &&
      response.url().includes('exclude_source_fields'),
    { timeout: ACTION_TIMEOUT }
  );
  await page.getByTestId('searchBox').fill(searchTerm);
  await searchResponse;

  // Adding a failsafe for the operation below to avoid a tooltip overlap issue.
  // A tooltip over the option can cause Playwright click failures
  // move the mouse away from the option first to get rid of the tooltip.
  await page.locator('body').hover({
    position: {
      x: 0,
      y: 0,
    },
  });
  await page.getByTestId(dataTestId).getByTestId('data-name').click();
  await waitForAllLoadersToDisappear(page);
  await page.getByTestId('searchBox').clear();
};

/**
 * Navigate straight to an entity's detail page by FQN instead of typing into
 * the global search box. This avoids depending on the search suggestion
 * request and on the entity being indexed in Elasticsearch yet, which is the
 * main source of flakiness in the entity suites. We wait on the entity's own
 * "get by name" call (which always fires on navigation), not on search.
 */
export const visitEntityPageByFqn = async (data: {
  page: Page;
  endpoint: EntityTypeEndpoint;
  fqn: string;
}) => {
  const { page, endpoint, fqn } = data;
  await waitForAllLoadersToDisappear(page);
  const routeSegment = ENTITY_PATH[endpoint as keyof typeof ENTITY_PATH];

  if (!routeSegment) {
    throw new Error(`No entity detail route mapped for endpoint "${endpoint}"`);
  }
  if (!fqn) {
    throw new Error(
      `Cannot visit ${endpoint} page without a fullyQualifiedName`
    );
  }

  const encodedFqn = encodeURIComponent(fqn);
  const entityDetailsResponse = page.waitForResponse(
    `/api/v1/${endpoint}/name/${encodedFqn}?**`
  );
  await page.goto(`/${routeSegment}/${encodedFqn}`, {
    waitUntil: 'domcontentloaded',
  });
  await expectNavigationResponseOk(
    entityDetailsResponse,
    `visit ${endpoint} ${fqn}`
  );

  await waitForAllLoadersToDisappear(page);
  await waitForWidgetsToRender(page);
};

export const addOwner = async ({
  page,
  owner,
  endpoint,
  type = 'Users',
  dataTestId,
  initiatorId = 'edit-owner',
}: {
  page: Page;
  owner: string;
  endpoint: EntityTypeEndpoint;
  type?: 'Teams' | 'Users';
  dataTestId?: string;
  initiatorId?: string;
}) => {
  await page.getByTestId(initiatorId).click();
  if (type === 'Users') {
    const userListResponse = page.waitForResponse(
      '/api/v1/search/query?q=*&index=user&*'
    );
    await page.getByRole('tab', { name: type }).click();
    await userListResponse;
  }
  await waitForAllLoadersToDisappear(page);

  const ownerSearchInput = page.getByTestId(
    `owner-select-${lowerCase(type)}-search-bar`
  );
  await expect
    .poll(
      async () => {
        const searchBarVisible = await ownerSearchInput
          .isVisible()
          .catch(() => false);
        if (!searchBarVisible) {
          await page.getByRole('tab', { name: type }).click();
        }

        return await ownerSearchInput.isVisible().catch(() => false);
      },
      {
        timeout: 60000,
        intervals: [500, 1000, 2000],
        message: `Timed out waiting for ${type} owner search input`,
      }
    )
    .toBe(true);
  await ownerSearchInput.scrollIntoViewIfNeeded();

  const searchUser = page.waitForResponse(
    `/api/v1/search/query?q=*${encodeURIComponent(owner)}*`
  );
  await ownerSearchInput.fill(owner);
  await searchUser;

  if (type === 'Teams') {
    const patchRequest = page.waitForResponse(`/api/v1/${endpoint}/*`);
    await page
      .locator('[data-testid="owner-option"]')
      .filter({ hasText: owner })
      .click();
    await patchRequest;
  } else {
    const ownerItem = page
      .locator('[data-testid="owner-option"]')
      .filter({ hasText: owner });

    await expect
      .poll(
        async () => {
          const visible = await ownerItem.isVisible().catch(() => false);
          if (visible) {
            return true;
          }

          const searchRetry = page.waitForResponse(
            (response) =>
              response.url().includes('/api/v1/search/query') &&
              response.url().includes(encodeURIComponent(owner))
          );
          await ownerSearchInput.fill('');
          await ownerSearchInput.fill(owner);
          await searchRetry;
          await waitForAllLoadersToDisappear(page);

          return await ownerItem.isVisible().catch(() => false);
        },
        {
          timeout: 60000,
          intervals: [2000, 3000, 5000],
          message: `Timed out waiting for owner ${owner} to appear`,
        }
      )
      .toBe(true);
    await ownerItem.click();
    const patchRequest = page.waitForResponse(`/api/v1/${endpoint}/*`);
    await page.getByTestId('selectable-list-update-btn').click();
    await patchRequest;
  }

  await expect(
    page.getByTestId(dataTestId ?? 'owner-link').getByTestId(`${owner}`)
  ).toBeVisible();
};

export const addOwnerWithoutValidation = async ({
  page,
  owner,
  type = 'Users',
  initiatorId = 'edit-owner',
}: {
  page: Page;
  owner: string;
  type?: 'Teams' | 'Users';
  initiatorId?: string;
}) => {
  await page.getByTestId(initiatorId).click();
  if (type === 'Users') {
    const usersTab = page.getByRole('tab', { name: type });
    const isTabAlreadySelected =
      (await usersTab.getAttribute('aria-selected')) === 'true';

    if (!isTabAlreadySelected) {
      // The call with size > 0 only fires after the tab click.
      const userListResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/search/query?q=&index=user') &&
          !response.url().includes('size=0') &&
          response.status() === 200
      );
      await usersTab.click();
      await expect(usersTab).toHaveAttribute('aria-selected', 'true');
      await userListResponse;
    }
  }

  await waitForAllLoadersToDisappear(page);

  const ownerSearchBar = await page
    .getByTestId(`owner-select-${lowerCase(type)}-search-bar`)
    .isVisible();

  if (!ownerSearchBar) {
    await page.getByRole('tab', { name: type }).click();
  }

  const searchUser = page.waitForResponse(
    `/api/v1/search/query?q=*${encodeURIComponent(owner)}*`
  );
  await page
    .getByTestId(`owner-select-${lowerCase(type)}-search-bar`)
    .fill(owner);
  await searchUser;

  // Scope the option to the open picker panel — some pages (e.g. the Data
  // Contract form) render more than one owner list, so a page-wide match is
  // ambiguous.
  const ownerOption = page
    .getByTestId(`owner-select-${lowerCase(type)}-panel`)
    .locator('[data-testid="owner-option"]')
    .filter({ hasText: owner });

  if (type === 'Teams') {
    await ownerOption.click();
  } else {
    await ownerOption.click();
    await page.getByTestId('selectable-list-update-btn').click();
  }
};

export const updateOwner = async ({
  page,
  owner,
  endpoint,
  type = 'Users',
  dataTestId,
}: {
  page: Page;
  owner: string;
  endpoint: EntityTypeEndpoint;
  type?: 'Teams' | 'Users';
  dataTestId?: string;
}) => {
  await page.getByTestId('edit-owner').click();
  await page.getByRole('tab', { name: type }).click();
  await waitForAllLoadersToDisappear(page);

  const searchUser = page.waitForResponse(
    `/api/v1/search/query?q=*${encodeURIComponent(owner)}*`
  );
  await page
    .getByTestId(`owner-select-${lowerCase(type)}-search-bar`)
    .fill(owner);
  await searchUser;

  if (type === 'Teams') {
    const patchRequest = page.waitForResponse(`/api/v1/${endpoint}/*`);
    await page
      .locator('[data-testid="owner-option"]')
      .filter({ hasText: owner })
      .click();
    await patchRequest;
  } else {
    await page
      .locator('[data-testid="owner-option"]')
      .filter({ hasText: owner })
      .click();

    const patchRequest = page.waitForResponse(`/api/v1/${endpoint}/*`);
    await page.getByTestId('selectable-list-update-btn').click();
    await patchRequest;
  }

  await expect(
    page.getByTestId(dataTestId ?? 'owner-link').getByTestId(`${owner}`)
  ).toBeVisible();
};

export const removeOwnersFromList = async ({
  page,
  endpoint,
  ownerNames,
  dataTestId,
}: {
  page: Page;
  endpoint: EntityTypeEndpoint;
  ownerNames: string[];
  dataTestId?: string;
}) => {
  await page.getByTestId('edit-owner').click();
  await waitForAllLoadersToDisappear(page);

  for (const ownerName of ownerNames) {
    const ownerItem = page
      .locator('[data-testid="owner-option"]')
      .filter({ hasText: ownerName });

    await ownerItem.click();
  }
  const patchRequest = page.waitForResponse(`/api/v1/${endpoint}/*`);
  await page.click('[data-testid="selectable-list-update-btn"]');
  await patchRequest;

  for (const ownerName of ownerNames) {
    await expect(
      page.getByTestId(dataTestId ?? 'owner-link').getByTestId(ownerName)
    ).not.toBeVisible();
  }
};

// Removes All Owners
export const removeOwner = async ({
  page,
  endpoint,
  ownerName,
  type = 'Users',
  dataTestId,
}: {
  page: Page;
  endpoint: EntityTypeEndpoint;
  ownerName: string;
  type?: 'Teams' | 'Users';
  dataTestId?: string;
}) => {
  await page.getByTestId('edit-owner').click();
  await waitForAllLoadersToDisappear(page);

  const patchRequest = page.waitForResponse(`/api/v1/${endpoint}/*`);
  if (type === 'Teams') {
    await expect(page.getByTestId('remove-owner').locator('svg')).toBeVisible();

    await page.getByTestId('remove-owner').locator('svg').click();
  } else {
    await page.click('[data-testid="clear-all-button"]');
    await page.click('[data-testid="selectable-list-update-btn"]');
  }

  await patchRequest;

  await page
    .getByTestId(dataTestId ?? 'owner-link')
    .getByTestId(ownerName)
    .waitFor({ state: 'hidden' });
};

export const openOwnerPicker = async (page: Page, trigger: Locator) => {
  // The trigger can be clicked while the page is still mounting its widgets
  // (lazy chunks, grid re-layout), which remounts the picker and throws the
  // open state away, so the popover never renders. Re-click until it does.
  await expect(async () => {
    await trigger.click();

    await expect(page.getByTestId('select-owner-tabs')).toBeVisible({
      timeout: 5000,
    });
  }).toPass({ timeout: 30000, intervals: [500, 1000, 2000] });
};

export const addMultiOwner = async (data: {
  page: Page;
  ownerNames: string | string[];
  activatorBtnDataTestId: string;
  endpoint: EntityTypeEndpoint;
  resultTestId?: string;
  isSelectableInsideForm?: boolean;
  type: 'Teams' | 'Users';
  clearAll?: boolean;
}) => {
  const {
    page,
    ownerNames,
    activatorBtnDataTestId,
    resultTestId = 'owner-link',
    isSelectableInsideForm = false,
    endpoint,
    type,
    clearAll = true,
  } = data;
  const isMultipleOwners = Array.isArray(ownerNames);
  const owners = isMultipleOwners ? ownerNames : [ownerNames];

  await openOwnerPicker(
    page,
    page.locator(`[data-testid="${activatorBtnDataTestId}"]`)
  );

  await waitForAllLoadersToDisappear(page.getByTestId('select-owner-tabs'));

  await page
    .locator("[data-testid='select-owner-tabs']")
    .getByRole('tab', { name: 'Users' })
    .click();

  await waitForAllLoadersToDisappear(page.getByTestId('select-owner-tabs'));

  const isClearButtonVisible = await page
    .getByTestId('select-owner-tabs')
    .locator('[data-testid="owner-select-users-panel"]')
    .getByTestId('clear-all-button')
    .isVisible();

  // If the user is not in the Users tab, switch to it
  if (!isClearButtonVisible) {
    await page
      .getByTestId('select-owner-tabs')
      .getByRole('tab', { name: 'Users' })
      .click();

    await waitForAllLoadersToDisappear(page.getByTestId('select-owner-tabs'));
  }

  if (clearAll && isMultipleOwners) {
    const clearButton = page
      .locator('[data-testid="owner-select-users-panel"]')
      .getByTestId('clear-all-button');

    await clearButton.click();

    await expect(page.getByTestId('select-owner-tabs')).toBeVisible();
  }

  for (const ownerName of owners) {
    await expect(
      page.locator('[data-testid="owner-select-users-search-bar"]')
    ).toBeVisible();

    const searchOwner = page.waitForResponse(
      'api/v1/search/query?q=*&index=user*'
    );
    await page.locator('[data-testid="owner-select-users-search-bar"]').clear();
    await page.fill('[data-testid="owner-select-users-search-bar"]', ownerName);
    await searchOwner;
    await waitForAllLoadersToDisappear(page.getByTestId('select-owner-tabs'));

    const ownerItem = page
      .locator('[data-testid="owner-option"]')
      .filter({ hasText: ownerName });
    await ownerItem.waitFor({ state: 'visible' });

    // Wait for the item to exist and be visible before clicking

    if (type === 'Teams') {
      if (isSelectableInsideForm) {
        await ownerItem.click();
      } else {
        const patchRequest = page.waitForResponse(`/api/v1/${endpoint}/*`);
        await ownerItem.click();
        await patchRequest;
      }
    } else {
      await ownerItem.click();
    }
  }

  if (isMultipleOwners) {
    const updateButton = page
      .locator('[data-testid="owner-select-users-panel"]')
      .getByTestId('selectable-list-update-btn');

    if (isSelectableInsideForm) {
      await updateButton.click();
    } else {
      const patchRequest = page.waitForResponse(`/api/v1/${endpoint}/*`);
      await updateButton.click();
      await patchRequest;

      await waitForAllLoadersToDisappear(page);

      await page
        .getByTestId('select-owner-tabs')
        .waitFor({ state: 'detached' });
    }
  }

  for (const name of owners) {
    await expect(
      page
        .locator(`[data-testid="${resultTestId}"]`)
        .getByTestId(name)
        .filter({ visible: true })
    ).not.toHaveCount(0);
  }
};

export const assignTier = async (
  page: Page,
  tier: string,
  endpoint: string,
  initiatorId = 'edit-tier'
) => {
  // Wait for the edit button to be visible and clickable
  const editButton = page.getByTestId(initiatorId);
  await editButton.waitFor({ state: 'visible' });
  await editButton.click();

  // Wait for all loaders to disappear
  await waitForAllLoadersToDisappear(page);

  const tierRow = page
    .getByTestId('drop-down-menu')
    .getByTestId(`Tier.${tier}`);
  await tierRow.waitFor({ state: 'visible' });

  // Set up response wait before clicking
  const patchRequest = page.waitForResponse(
    (response) =>
      response.url().includes(`/api/v1/${endpoint}`) &&
      response.request().method() === 'PATCH'
  );

  // Picking a tier saves it and closes the picker.
  await tierRow.click();

  // Wait for the PATCH request to complete and validate status
  const response = await patchRequest;
  expect(response.status()).toBe(200);

  // Wait for loaders to finish
  await waitForAllLoadersToDisappear(page);

  // Verify the tier was updated. The PATCH returns 200 but React Query's
  // entity-detail cache invalidation can lag under merge-queue load — the
  // `Tier` chip re-renders from the refetched entity, not from the PATCH
  // response. A retry-pass on Entity.spec (run 34324900183 chromium-23)
  // saw 18 resolutions to the previous value across the 15 s default,
  // then passed on retry #1. 30 s covers the observed p99.
  await expect(page.getByTestId('Tier')).toContainText(tier, {
    timeout: ACTION_TIMEOUT,
  });
};

export const removeTier = async (page: Page, endpoint: string) => {
  await page.getByTestId('edit-tier').click();
  await waitForAllLoadersToDisappear(page);
  const patchRequest = page.waitForResponse(
    (response) =>
      response.url().includes(`/api/v1/${endpoint}`) &&
      response.request().method() === 'PATCH'
  );
  await page
    .getByTestId('drop-down-menu')
    .getByTestId('clear-filter-btn')
    .click();

  const response = await patchRequest;
  expect(response.status()).toBe(200);

  await waitForAllLoadersToDisappear(page);

  await expect(page.getByTestId('Tier')).not.toBeAttached();
  await expect(page.getByTestId('edit-tier')).toHaveText('Add');
};

// The certification picker loads 50 at a time; searching reaches any certification.
export const searchCertification = async (page: Page, name: string) => {
  // A previous debounced query can finish after fill(). URLSearchParams has
  // already decoded URI encoding, leaving the query's Elasticsearch escapes.
  const query = `*${escapeESReservedCharacters(name)}*`;
  const searchResponse = page.waitForResponse((response) => {
    const url = new URL(response.url());

    return (
      url.pathname === '/api/v1/search/query' &&
      url.searchParams.get('index') === 'tag' &&
      url.searchParams.get('q') === query
    );
  });
  await page
    .getByTestId('drop-down-menu')
    .getByTestId('search-input')
    .fill(name);
  const response = await searchResponse;
  expect(response.status()).toBe(200);

  return response;
};

export const assignCertification = async (
  page: Page,
  certification: TagClass,
  endpoint: string
) => {
  const certificationResponse = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/search/query') &&
      response.url().includes('index=tag&')
  );
  await page.getByTestId('edit-certification').click();

  const tagsResponse = await certificationResponse;
  expect(tagsResponse.status()).toBe(200);

  const certificationMenu = page.getByTestId('drop-down-menu');
  await certificationMenu.waitFor({ state: 'visible' });
  const searchResponse = await searchCertification(
    page,
    certification.responseData.name
  );
  const hits: { _source: { fullyQualifiedName: string } }[] = (
    await searchResponse.json()
  ).hits.hits;
  expect(
    hits.map((hit) => hit._source.fullyQualifiedName),
    'Certification search did not return the requested tag'
  ).toContain(certification.responseData.fullyQualifiedName);

  const patchRequest = page.waitForResponse(
    (response) =>
      response.url().includes(`/api/v1/${endpoint}`) &&
      response.request().method() === 'PATCH'
  );
  // Picking a row commits it and closes the menu.
  await certificationMenu
    .getByTestId(certification.responseData.fullyQualifiedName)
    .click();

  const patchResponse = await patchRequest;
  expect(patchResponse.status()).toBe(200);
  await certificationMenu.waitFor({ state: 'hidden' });

  await expect(page.getByTestId('certification-label')).toContainText(
    certification.responseData.displayName
  );
};

export const removeCertification = async (page: Page, endpoint: string) => {
  await page.getByTestId('edit-certification').click();
  const certificationMenu = page.getByTestId('drop-down-menu');
  await certificationMenu.waitFor({ state: 'visible' });
  const patchRequest = page.waitForResponse(
    (response) =>
      response.url().includes(`/api/v1/${endpoint}`) &&
      response.request().method() === 'PATCH'
  );
  await certificationMenu.getByTestId('clear-filter-btn').click();

  const response = await patchRequest;
  expect(response.status()).toBe(200);
  await certificationMenu.waitFor({ state: 'hidden' });

  await expect(page.getByTestId('certification-value')).not.toBeAttached();
  await expect(page.getByTestId('edit-certification')).toHaveText('Add');
};

export const updateDescription = async (
  page: Page,
  description: string,
  isModal = false,
  validationContainerTestId = 'asset-description-container',
  endpoint?: EntityTypeEndpoint
) => {
  // The description widget is lazy-loaded behind a Suspense skeleton that is
  // not a [data-testid="loader"], so the generic loader wait does not cover it
  // -- on Metric in particular the edit affordance was looked for before the
  // widget had mounted.
  await waitForWidgetsToRender(page);

  const editDescriptionButton = page.getByTestId('edit-description');
  const editButton = page.getByTestId('edit-button');

  // Prefer the dedicated affordance and fall back to the generic one. These
  // must NOT be combined with .or(): a page carries one `edit-description` but
  // several `edit-button`s, so the union is ambiguous under strict mode where
  // each locator alone is not.
  try {
    await expect(editDescriptionButton).toBeVisible();
    await editDescriptionButton.click();
  } catch {
    await expect(editButton).toBeVisible();
    await editButton.click();
  }

  const descBox = await resolveDescriptionBox(page);

  await descBox.click();
  await descBox.clear();
  await descBox.fill(description);

  // Wait for save button and click
  const saveButton = page.getByTestId('save');
  await expect(saveButton).toBeVisible();
  await expect(saveButton).toBeEnabled();

  // Always wait for the PATCH request, not just when endpoint is provided
  const patchRequest = endpoint
    ? page.waitForResponse(`/api/v1/${endpoint}/*`)
    : page.waitForResponse(
        (response) =>
          response.request().method() === 'PATCH' && response.status() === 200
      );

  await saveButton.click();
  await patchRequest;
  if (isModal) {
    await page
      .locator('[role="dialog"].description-markdown-editor')
      .waitFor({ state: 'hidden' });
  }

  // CRITICAL: Wait for UI to update after save
  await waitForAllLoadersToDisappear(page);

  if (validationContainerTestId) {
    if (isEmpty(description)) {
      // Check for either "No description" or handle potential UI duplication issue
      const container = page.getByTestId(validationContainerTestId);
      const text = await container.textContent();

      expect(text).toMatch(/No description|Descriptiondescription/);
    } else {
      await expect(
        page.getByTestId(validationContainerTestId).getByRole('paragraph')
      ).toContainText(description);
    }
  }
};

export const updateDescriptionForChildren = async (
  page: Page,
  description: string,
  rowId: string,
  rowSelector: string,
  entityEndpoint: string
) => {
  const editButton = page
    .locator(`[${rowSelector}="${rowId}"]`)
    .getByTestId('description')
    .first()
    .getByTestId('edit-button');

  await expect(editButton).toBeVisible();

  // The edit-button is a hover-revealed icon whose position shifts as sibling
  // icons settle, so a single click can land without dispatching (target moves
  // between mousedown and mouseup) and the modal never opens. Retry until it does.
  const modal = page.getByTestId('editor');
  await clickUntilVisible(editButton, modal);

  // Wait for editor to be ready
  const modalEditor = modal.locator(descriptionBox);
  await expect(modalEditor).toBeVisible();
  await modalEditor.click();

  // Playwright's clear() and fill('') can be unreliable with ProseMirror's internal state.
  // Instead, select all text and delete it using keyboard events to ensure ProseMirror
  // accurately detects and processes the changes.
  await page.keyboard.press('ControlOrMeta+A');
  await page.keyboard.press('Backspace');

  if (description) {
    await modalEditor.fill(description);
  }

  // Wait for API response — use a function predicate so we only match the
  // write request (PUT/PATCH) and never accidentally resolve on a concurrent
  const updateRequest =
    entityEndpoint === 'tables' || entityEndpoint === 'dashboard/datamodels'
      ? page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/columns/name/') &&
            ['PUT', 'PATCH'].includes(response.request().method())
        )
      : page.waitForResponse(
          (response) =>
            response.url().includes(`/api/v1/${entityEndpoint}/`) &&
            ['PUT', 'PATCH'].includes(response.request().method())
        );

  const saveButton = page.getByTestId('save');
  await expect(saveButton).toBeVisible();
  await expect(saveButton).toBeEnabled();
  await saveButton.click();
  const response = await updateRequest;
  expect(response.status()).toBe(200);

  // Wait for modal to close
  await expect(modal).not.toBeVisible();

  // CRITICAL: Wait for UI to update after API response
  // The modal closing doesn't guarantee the row has updated yet
  await waitForAllLoadersToDisappear(page);

  // Verify the description was updated in the UI
  // Use a generous timeout: parallel runs under CPU load can delay row re-renders
  // beyond Playwright's default 5 s, causing false failures on the remove step.
  if (isEmpty(description)) {
    await expect(
      page.locator(`[${rowSelector}="${rowId}"]`).getByTestId('description')
    ).toContainText('No Description', { timeout: 10000 });
  } else {
    // Compact schema rows can render plain text instead of a Markdown paragraph.
    await expect(
      page.locator(`[${rowSelector}="${rowId}"]`).getByTestId('description')
    ).toContainText(description);
  }
};

// Opens the ClassificationTagPicker; the outside-click handler can close the
// popover before the search input shows, so the open is retried.
export const openClassificationTagPicker = async (
  page: Page,
  trigger: Locator,
  timeout?: number
) => {
  await expect(trigger).toBeVisible();
  await expect(trigger).toBeEnabled();

  await clickUntilVisible(
    trigger,
    page.getByTestId('classification-tag-picker-search'),
    { force: 'onRetry', timeout }
  );
};

// Rows are keyed by FQN; callers that only know a display name match its exact text.
export const classificationTagPickerRow = (page: Page, tag: string) => {
  const popover = page.getByTestId('classification-tag-picker-popover');

  return tag.includes('.')
    ? popover.getByTestId(`tree-node-${tag}`)
    : popover
        .locator('[data-testid^="tree-node-"]')
        .filter({ has: page.getByText(tag, { exact: true }) });
};

// The search is debounced and a freshly created tag may not be indexed yet, so
// the search is re-typed until the row shows up.
export const searchClassificationTagPicker = async (
  page: Page,
  tag: string
) => {
  const searchBox = page.getByTestId('classification-tag-picker-search');
  const row = classificationTagPickerRow(page, tag);

  await expect
    .poll(
      async () => {
        // Refilling the same value is a no-op for the debounced search.
        await searchBox.clear();
        await searchBox.fill(tag);

        return row
          .waitFor({ state: 'visible', timeout: 5_000 })
          .then(() => true)
          .catch(() => false);
      },
      { timeout: 30_000 }
    )
    .toBe(true);

  return row;
};

export const isClassificationTagSelected = async (row: Locator) =>
  (await row.getAttribute('data-selected')) === 'true';

export const assignTag = async (
  page: Page,
  tag: string,
  action: 'Add' | 'Edit' = 'Add',
  endpoint?: string,
  parentId = 'KnowledgePanel.Tags',
  tagFqn?: string
) => {
  const tagButton = page
    .getByTestId(parentId)
    .getByTestId('tags-container')
    .getByTestId(action === 'Add' ? 'add-tag' : 'edit-button')
    .first();

  await openClassificationTagPicker(page, tagButton);

  const searchTags = page.waitForResponse(
    `/api/v1/search/query?q=*${encodeURIComponent(
      escapeESReservedCharacters(tag)
    )}*`
  );

  await page.getByTestId('classification-tag-picker-search').fill(tag);

  await searchTags;

  await page
    .getByTestId(`tree-node-${tagFqn ? `${tagFqn}` : tag}`)
    .first()
    .click();

  await page.getByTestId('update-btn').waitFor({ state: 'visible' });

  const patchRequest = endpoint
    ? page.waitForResponse(`/api/v1/${endpoint}/*`)
    : page.waitForResponse(
        (r) =>
          r.request().method() === 'PATCH' &&
          r.url().includes('/api/v1/') &&
          !r.url().includes('/api/v1/analytics')
      );

  await expect(page.getByTestId('update-btn')).toBeEnabled();

  await page.getByTestId('update-btn').click();

  await patchRequest;
  await expect(page.getByTestId('update-btn')).not.toBeVisible();

  await expect(
    page
      .getByTestId(parentId)
      .getByTestId('tags-container')
      .getByTestId(`tag-${tagFqn ? `${tagFqn}` : tag}`)
  ).toBeVisible();
};

export const assignTagToChildren = async ({
  page,
  tag,
  rowId,
  action = 'Add',
  rowSelector = 'data-row-key',
  entityEndpoint,
  pickerTimeout,
}: {
  page: Page;
  tag: string;
  rowId: string;
  action?: 'Add' | 'Edit';
  rowSelector?: string;
  entityEndpoint: string;
  pickerTimeout?: number;
}) => {
  const trigger = page
    .locator(`[${rowSelector}="${rowId}"]`)
    .getByTestId('tags-container')
    .getByTestId(action === 'Add' ? 'add-tag' : 'edit-button');

  await openClassificationTagPicker(page, trigger, pickerTimeout);

  const searchTags = page.waitForResponse(
    `/api/v1/search/query?q=*${encodeURIComponent(
      escapeESReservedCharacters(tag)
    )}*`
  );

  await page.getByTestId('classification-tag-picker-search').fill(tag);

  await searchTags;

  await page.getByTestId(`tree-node-${tag}`).click();

  await page.getByTestId('update-btn').waitFor({ state: 'visible' });

  const patchRequest =
    entityEndpoint === 'tables' || entityEndpoint === 'dashboard/datamodels'
      ? page.waitForResponse('/api/v1/columns/name/*')
      : page.waitForResponse(`/api/v1/${entityEndpoint}/*`);

  await expect(page.getByTestId('update-btn')).toBeEnabled();
  await page.getByTestId('update-btn').click();
  await patchRequest;
  await expect(page.getByTestId('update-btn')).not.toBeVisible();

  await expect(
    page
      .locator(`[${rowSelector}="${rowId}"]`)
      .getByTestId('tags-container')
      .getByTestId(`tag-${tag}`)
  ).toBeVisible();
};

export const removeTag = async (
  page: Page,
  tags: string[],
  endpoint?: string,
  parentId = 'KnowledgePanel.Tags',
  tagFqns?: string[]
) => {
  for (let i = 0; i < tags.length; i++) {
    const tag = tags[i];
    const fqn = tagFqns?.[i] ?? tag;

    const trigger = page
      .getByTestId(parentId)
      .getByTestId('tags-container')
      .getByTestId('edit-button');

    await openClassificationTagPicker(page, trigger);

    const searchResponse = page.waitForResponse(
      `/api/v1/search/query?q=*${encodeURIComponent(
        escapeESReservedCharacters(tag)
      )}*`
    );
    await page.getByTestId('classification-tag-picker-search').fill(tag);
    await searchResponse;

    await page.getByTestId(`tree-node-${fqn}`).click();

    await page.getByTestId('update-btn').waitFor({ state: 'visible' });

    const patchRequest = endpoint
      ? page.waitForResponse(`/api/v1/${endpoint}/*`)
      : page.waitForResponse(
          (r) =>
            r.request().method() === 'PATCH' &&
            r.url().includes('/api/v1/') &&
            !r.url().includes('/api/v1/analytics')
        );

    await expect(page.getByTestId('update-btn')).toBeEnabled();
    await page.getByTestId('update-btn').click();
    await patchRequest;
    await expect(page.getByTestId('update-btn')).not.toBeVisible();

    await expect(
      page
        .getByTestId(parentId)
        .getByTestId('tags-container')
        .getByTestId(`tag-${fqn}`)
    ).not.toBeVisible();
  }
};

export const removeTagsFromChildren = async ({
  page,
  rowId,
  tags,
  rowSelector = 'data-row-key',
  entityEndpoint,
  pickerTimeout,
}: {
  page: Page;
  tags: string[];
  rowId: string;
  rowSelector?: string;
  entityEndpoint: string;
  pickerTimeout?: number;
}) => {
  for (const tag of tags) {
    const trigger = page
      .locator(`[${rowSelector}="${rowId}"]`)
      .getByTestId('tags-container')
      .getByTestId('edit-button')
      .first();

    await openClassificationTagPicker(page, trigger, pickerTimeout);

    const searchResponse = page.waitForResponse(
      `/api/v1/search/query?q=*${encodeURIComponent(
        escapeESReservedCharacters(tag)
      )}*`
    );
    await page.getByTestId('classification-tag-picker-search').fill(tag);
    await searchResponse;

    await page.getByTestId(`tree-node-${tag}`).click();

    await page.getByTestId('update-btn').waitFor({ state: 'visible' });

    const patchRequest =
      entityEndpoint === 'tables' || entityEndpoint === 'dashboard/datamodels'
        ? page.waitForResponse('/api/v1/columns/name/*')
        : page.waitForResponse(`/api/v1/${entityEndpoint}/*`);

    await expect(page.getByTestId('update-btn')).toBeEnabled();
    await page.getByTestId('update-btn').click();
    await patchRequest;
    await expect(page.getByTestId('update-btn')).not.toBeVisible();

    await expect(
      page
        .locator(`[${rowSelector}="${rowId}"]`)
        .getByTestId('tags-container')
        .getByTestId(`tag-${tag}`)
    ).not.toBeVisible();
  }
};

type GlossaryTermOption = {
  displayName: string;
  name: string;
  fullyQualifiedName: string;
};

// Column-level tags are patched through the columns endpoint, not the entity's.
const childPatchUrl = (entityEndpoint: string) =>
  entityEndpoint === 'tables' || entityEndpoint === 'dashboard/datamodels'
    ? '/api/v1/columns/name/*'
    : `/api/v1/${entityEndpoint}/*`;

export const assignGlossaryTerm = async (
  page: Page,
  glossaryTerm: GlossaryTermOption,
  action: 'Add' | 'Edit' = 'Add',
  entityEndpoint: string
) => {
  await pickGlossaryTerm(
    page,
    glossaryWidgetTrigger(
      page.getByTestId('KnowledgePanel.GlossaryTerms'),
      action
    ),
    glossaryTerm,
    `/api/v1/${entityEndpoint}/*`
  );

  await expect(
    page
      .getByTestId('KnowledgePanel.GlossaryTerms')
      .getByTestId('glossary-container')
      .getByTestId(`tag-${glossaryTerm.fullyQualifiedName}`)
  ).toBeVisible();
};

export const openColumnDetailPanel = async ({
  page,
  rowSelector = 'data-row-key',
  columnId,
  columnNameTestId = 'column-name',
  entityType,
  entityEndpoint,
}: {
  page: Page;
  rowSelector?: string;
  columnId: string;
  columnNameTestId?: string;
  entityType?: EntityType;
  entityEndpoint?: string;
}) => {
  // Register before click so the listener is in place before the response fires.
  const apiResponsePromise = entityEndpoint
    ? page.waitForResponse(
        (response) =>
          (response.url().includes(`/api/v1/${entityEndpoint}/name/`) ||
            response.url().includes('/api/v1/columns/name/')) &&
          response.request().method() === 'GET'
      )
    : null;

  let clickTarget: Locator;

  if (entityType === 'MlModel') {
    clickTarget = page
      .locator(`[${rowSelector}="${columnId}"]`)
      .getByTestId(columnNameTestId)
      .first();
    await clickTarget.waitFor({ state: 'visible' });
  } else {
    const row = page.locator(`[${rowSelector}="${columnId}"]`).first();
    await row.waitFor({ state: 'visible' });

    const nameCell = row.getByTestId('column-name-cell');

    await nameCell.waitFor({ state: 'visible' });

    const columnNameElement = nameCell.getByTestId(columnNameTestId);

    clickTarget =
      (await columnNameElement.count()) > 0 ? columnNameElement : nameCell;
  }

  const panelContainer = page.locator('.column-detail-panel');

  // Rows keep reflowing for about a second after first paint: nested rows
  // auto-expand in an effect and description previews clamp once measured.
  // On a slow runner the row moves between mousedown and mouseup, so the
  // browser fires `click` on a common ancestor and the cell handler never
  // runs. Re-click until the panel opens, but only while it is closed: once
  // the drawer is up its mask covers the row and a click would close it.
  await expect(async () => {
    if (!(await panelContainer.isVisible())) {
      await clickTarget.click({ timeout: 5_000 });
    }
    await expect(panelContainer).toBeVisible({ timeout: 5_000 });
  }).toPass({ timeout: 30_000, intervals: [500, 1_000, 2_000] });

  if (apiResponsePromise) {
    const apiResponse = await apiResponsePromise;
    expect(apiResponse.status()).toBe(200);
  }

  // Wait for the panel content to be loaded
  await expect(panelContainer.getByTestId('entity-link')).toBeVisible();

  return panelContainer;
};

export const closeColumnDetailPanel = async (
  page: Page,
  entityUrl?: string
) => {
  // Snapshot the column URL. If the panel reopens (bug), it navigates back to this URL.
  const columnUrl = page.url();
  const panelContainer = page.locator('.column-detail-panel');
  await panelContainer.getByTestId('close-button').click();

  // 1. Immediate visibility check.
  await expect(page.locator('.column-detail-panel')).not.toBeVisible();
  // 2. Positive URL check: assert the URL has settled at the entity path, not bounced back.
  //    Callers should pass entityUrl (the FQN-less entity path) for the strongest guard.
  if (entityUrl) {
    await expect(page).toHaveURL(entityUrl);
  } else {
    await expect(page).not.toHaveURL(columnUrl);
  }
  // 3. After URL has settled, verify the panel is still not visible.
  await expect(page.locator('.column-detail-panel')).not.toBeVisible();
};

export const assignGlossaryTermToChildren = async ({
  page,
  glossaryTerm,
  action = 'Add',
  rowId,
  rowSelector = 'data-row-key',
  entityEndpoint,
}: {
  page: Page;
  glossaryTerm: GlossaryTermOption;
  rowId: string;
  action?: 'Add' | 'Edit';
  rowSelector?: string;
  entityEndpoint: string;
}) => {
  const rowLocator = page.locator(`[${rowSelector}="${rowId}"]`);
  await expect(rowLocator).toBeVisible();
  await rowLocator.scrollIntoViewIfNeeded();

  await pickGlossaryTerm(
    page,
    glossaryWidgetTrigger(rowLocator, action).first(),
    glossaryTerm,
    childPatchUrl(entityEndpoint)
  );

  await waitForAllLoadersToDisappear(page);

  await expect(
    rowLocator
      .getByTestId('glossary-container')
      .getByTestId(`tag-${glossaryTerm.fullyQualifiedName}`)
  ).toBeVisible();
};

export const removeGlossaryTerm = async (
  page: Page,
  glossaryTerms: GlossaryTermOption[]
) => {
  for (const tag of glossaryTerms) {
    await openGlossaryPicker(
      page,
      page
        .getByTestId('KnowledgePanel.GlossaryTerms')
        .getByTestId('glossary-container')
        .getByTestId('edit-button')
    );

    // The term is already ticked, so toggling it clears the selection.
    await toggleGlossaryTermInPicker(page, tag);
    await applyGlossaryPicker(page);

    await expect(
      page
        .getByTestId('KnowledgePanel.GlossaryTerms')
        .getByTestId('glossary-container')
        .getByTestId(`tag-${tag.fullyQualifiedName}`)
    ).not.toBeVisible();
  }
};

export const removeGlossaryTermFromChildren = async ({
  page,
  glossaryTerms,
  rowId,
  entityEndpoint,
  rowSelector = 'data-row-key',
}: {
  page: Page;
  glossaryTerms: GlossaryTermOption[];
  rowId: string;
  entityEndpoint: string;
  rowSelector?: string;
}) => {
  const rowLocator = page.locator(`[${rowSelector}="${rowId}"]`);

  for (const tag of glossaryTerms) {
    await openGlossaryPicker(
      page,
      rowLocator
        .getByTestId('glossary-container')
        .getByTestId('edit-button')
        .first()
    );

    // The term is already ticked, so toggling it clears the selection.
    await toggleGlossaryTermInPicker(page, tag);
    await applyGlossaryPicker(page, childPatchUrl(entityEndpoint));

    await expect(
      rowLocator
        .getByTestId('glossary-container')
        .getByTestId(`tag-${tag.fullyQualifiedName}`)
    ).not.toBeVisible();
  }
};
export const upVote = async (page: Page, endPoint: string) => {
  const patchRequest = page.waitForResponse(`/api/v1/${endPoint}/*/vote`);

  await page.getByTestId('up-vote-btn').click();
  await patchRequest;

  await expect(page.getByTestId('up-vote-count')).toContainText('1');
};

export const downVote = async (page: Page, endPoint: string) => {
  const patchRequest = page.waitForResponse(`/api/v1/${endPoint}/*/vote`);
  await page.getByTestId('down-vote-btn').click();
  await patchRequest;

  await expect(page.getByTestId('down-vote-count')).toContainText('1');
};

export const followEntity = async (
  page: Page,
  endpoint: EntityTypeEndpoint,
  verificationText = 'Unfollow'
) => {
  const followButton = page.getByTestId('entity-follow-button');

  await followButton.waitFor({ state: 'visible' });

  if ((await followButton.textContent())?.includes(verificationText)) {
    return;
  }

  const followResponse = page.waitForResponse((response) =>
    isFollowerMutationResponse(response, endpoint, 'PUT')
  );
  await followButton.click();
  await expectFollowerResponse(await followResponse);

  await expectFollowButtonState(page, verificationText);
};

export const unFollowEntity = async (
  page: Page,
  endpoint: EntityTypeEndpoint
) => {
  const followButton = page.getByTestId('entity-follow-button');

  await followButton.waitFor({ state: 'visible' });

  await expect(followButton).toContainText('Unfollow');

  const unFollowResponse = page.waitForResponse((response) =>
    isFollowerMutationResponse(response, endpoint, 'DELETE')
  );
  await followButton.click();
  await expectFollowerResponse(await unFollowResponse);

  await expectFollowButtonState(page, 'Follow');
};

const isFollowerMutationResponse = (
  response: Response,
  endpoint: EntityTypeEndpoint,
  method: 'DELETE' | 'PUT'
) => {
  const url = response.url();

  return (
    response.request().method() === method &&
    url.includes(`/api/v1/${endpoint}/`) &&
    url.includes('/followers')
  );
};

const expectFollowerResponse = async (response: Response) => {
  if (response.ok()) {
    return;
  }

  throw new Error(
    `Follower mutation failed with ${response.status()}: ${await response.text()}`
  );
};

const expectFollowButtonState = async (page: Page, expectedText: string) => {
  const followButton = page.getByTestId('entity-follow-button');

  try {
    await expect(followButton).toContainText(expectedText, { timeout: 5_000 });

    return;
  } catch {
    await page.reload();
    await waitForAllLoadersToDisappear(page).catch(() => undefined);
    await expect(page.getByTestId('entity-follow-button')).toContainText(
      expectedText,
      { timeout: ACTION_TIMEOUT }
    );
  }
};

// The landing page scrolls inside the core PageLayout's content region now;
// PageLayoutV1's `.page-layout-v1-*` scroll container only wraps the welcome
// screen. The nudge below resolves the scroller from this root at call time.
const LANDING_PAGE_SCROLL_CONTAINER = '[data-testid="home-landing-page"]';
// The standalone Following widget was folded into "Yours and followed", which
// shows either the owned or the followed assets, picked by a pill above the list.
const FOLLOWING_WIDGET_KEY = 'KnowledgePanel.YoursAndFollowed';
const FOLLOWING_WIDGET_BODY_SKELETON = 'topic-body-skeleton-yoursAndFollowed';
const FOLLOWED_ASSET_LIST = 'followed-assets';
const FOLLOWING_WIDGET_CARD = 'topic-card-yoursAndFollowed';
const FOLLOWING_FILTER_PILL = 'yours-and-followed-filter-following';

const revealFollowingWidget = async (page: Page): Promise<Locator> => {
  const followingWidgetPanel = page.getByTestId(FOLLOWING_WIDGET_KEY);
  // The grid cell is laid out (so "visible") even below the fold, but its
  // DeferredWidget mounts the card only once scrolled into view. Gate on the
  // card, or the skeleton check below passes vacuously on an unmounted widget.
  const followingWidgetCard = followingWidgetPanel.getByTestId(
    FOLLOWING_WIDGET_CARD
  );

  await expect
    .poll(
      async () => {
        if (await followingWidgetCard.isVisible().catch(() => false)) {
          return true;
        }

        if ((await followingWidgetPanel.count()) > 0) {
          await followingWidgetPanel
            .scrollIntoViewIfNeeded({ timeout: 1000 })
            .catch(() => undefined);
        }

        await page.evaluate((scrollContainerSelector) => {
          const root = document.querySelector(scrollContainerSelector);
          const scroller =
            root?.querySelector('[class*="overflow-y-auto"]') ?? root;
          scroller?.scrollBy({ top: 700, behavior: 'instant' });
        }, LANDING_PAGE_SCROLL_CONTAINER);

        return followingWidgetCard.isVisible().catch(() => false);
      },
      {
        timeout: 60_000,
        intervals: [500, 1_000, 2_000],
      }
    )
    .toBe(true);

  return followingWidgetPanel;
};

// Returns the followed-assets list, not the whole card, so callers resolve the
// asset in the followed list specifically.
const loadFollowingWidget = async (page: Page): Promise<Locator> => {
  await redirectToHomePage(page, false);
  await waitForAllLoadersToDisappear(page).catch(() => undefined);

  const followingWidgetPanel = await revealFollowingWidget(page);

  // The list itself is absent when nothing is followed, so gate on the card's
  // own loading state instead — otherwise the unfollow case would wait out a
  // list that is correctly missing.
  await expect(
    followingWidgetPanel.getByTestId(FOLLOWING_WIDGET_BODY_SKELETON)
  ).toBeHidden({ timeout: 60_000 });

  // The pills are absent on the empty state (nothing owned or followed), which
  // is a valid answer for the unfollow case; once the skeleton is gone the body
  // has settled, so checking presence here does not race the render.
  const followingPill = followingWidgetPanel.getByTestId(FOLLOWING_FILTER_PILL);
  if (await followingPill.isVisible()) {
    await followingPill.click();
  }

  return followingWidgetPanel.getByTestId(FOLLOWED_ASSET_LIST);
};

export const validateFollowedEntityToWidget = async (
  page: Page,
  entity: string | undefined,
  isFollowing: boolean
): Promise<Locator> => {
  const followingWidget = await loadFollowingWidget(page);

  if (!entity) {
    return followingWidget;
  }

  const followedEntity = followingWidget.getByTestId(
    `${FOLLOWED_ASSET_LIST}-${entity}`
  );

  if (isFollowing) {
    await expect(followedEntity).toBeVisible();
  } else {
    await expect(followedEntity).not.toBeVisible();
  }

  return followingWidget;
};

const announcementForm = async (
  page: Page,
  data: {
    title: string;
    startDate: string;
    endDate: string;
    description: string;
  },
  hideAlert = true
) => {
  await page.fill('#title', data.title);

  // Scoped to the announcement dialog, not the page: this form opens over an
  // entity page that has fields of its own.
  const announcementDialog = page
    .locator('[role="dialog"]')
    .filter({ has: page.locator('#announcement-submit') });

  // Both dates are the design system's DatePicker — a button opening a
  // calendar, not a text input — so each is driven through the shared picker
  // helper rather than filled.
  await pickDateInCorePicker(
    page,
    announcementDialog.getByTestId('startTime').getByRole('button'),
    data.startDate
  );
  await pickDateInCorePicker(
    page,
    announcementDialog.getByTestId('endTime').getByRole('button'),
    data.endDate
  );

  // The description is the design system's `TextArea`, not the block editor.
  // `data-testid` lands on the field wrapper, so the control is addressed by
  // its id — the same way `#title` and `#announcement-submit` are here.
  const announcementDescription = announcementDialog.locator('#description');

  await expect(announcementDescription).toHaveCount(1);
  await announcementDescription.fill(data.description);

  await page.locator('#announcement-submit').scrollIntoViewIfNeeded();
  const announcementSubmit = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/announcements') &&
      response.request().method() === 'POST'
  );
  await page.click('#announcement-submit');
  const announcementResponse = await announcementSubmit;
  const announcement: unknown = await announcementResponse.json();

  if (
    typeof announcement !== 'object' ||
    announcement === null ||
    !('id' in announcement) ||
    typeof announcement.id !== 'string'
  ) {
    throw new Error('Announcement creation response did not include an id');
  }

  await page
    .getByTestId('announcement-drawer')
    .getByRole('button', { name: 'Close' })
    .click();
  if (hideAlert) {
    await toastNotification(page, /Announcement created successfully/i);
  }

  return announcement.id;
};

export const createAnnouncement = async (
  page: Page,
  data: { title: string; description: string },
  hideAlert?: boolean,
  announcementContainerTestId = 'entity-header-announcements'
) => {
  await page.getByTestId('manage-button').click();
  await page.getByTestId('announcement-button').click();
  const startDate = customFormatDateTime(getCurrentMillis(), 'yyyy-MM-dd');
  const endDate = customFormatDateTime(
    getEpochMillisForFutureDays(5),
    'yyyy-MM-dd'
  );

  await expect(page.getByTestId('announcement-error')).toContainText(
    'No Announcements, Click on add announcement to add one.'
  );

  await page.getByTestId('add-announcement').click();

  await expect(page.getByTestId('add-announcement-dialog')).toContainText(
    'Add Announcement'
  );

  await announcementForm(page, { ...data, startDate, endDate }, hideAlert);
  // `load` waits on every asset and long-lived request, and on a loaded runner
  // can outlast the 60s navigation timeout; the loaders are the real signal.
  await page.reload({ waitUntil: 'domcontentloaded' });
  await waitForAllLoadersToDisappear(page);

  await expect(page.getByTestId(announcementContainerTestId)).toBeVisible();
  await expect(page.getByTestId(announcementContainerTestId)).toContainText(
    data.title
  );

  await expect(page.getByTestId(announcementContainerTestId)).toContainText(
    data.description
  );
};

export const deleteAnnouncement = async (page: Page) => {
  await page.getByTestId('manage-button').click();
  await page.getByTestId('announcement-button').click();

  const drawerAnnouncementCard = page.locator(
    '[data-testid="announcement-drawer"] [data-testid="announcement-card"]'
  );

  await expect(drawerAnnouncementCard).toBeVisible();

  // A late announcements refetch can re-render the card list and close the antd
  // Dropdown just after it opens, detaching the delete action so a single click
  // hangs until the test timeout. Reopen the menu when the action isn't visible
  // and retry until the click lands. Gate on the action's own visibility rather
  // than aria-expanded, which antd's Dropdown does not set.
  const deleteAction = page.getByTestId('announcement-delete-action');
  await expect(async () => {
    if (!(await deleteAction.isVisible())) {
      await drawerAnnouncementCard.getByTestId('announcement-actions').click();
    }
    await deleteAction.click({ timeout: 2000 });
  }).toPass({ timeout: 30000 });

  const deleteConfirm = page.getByTestId('announcement-delete-confirm');

  await expect(deleteConfirm).toContainText(
    'Are you sure you want to permanently delete this message?'
  );

  const deleteAnnouncementResponse = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/announcements/') &&
      response.request().method() === 'DELETE'
  );
  await deleteConfirm.getByTestId('save-button').click();
  await deleteAnnouncementResponse;

  await page.reload({ waitUntil: 'domcontentloaded' });
  await waitForAllLoadersToDisappear(page);
  await page.getByTestId('manage-button').click();
  await page.getByTestId('announcement-button').click();

  await expect(page.getByTestId('announcement-error')).toContainText(
    'No Announcements, Click on add announcement to add one.'
  );
};

export const editAnnouncement = async (
  page: Page,
  data: { title: string; description: string }
) => {
  // Open announcement drawer via manage button
  await page.getByTestId('manage-button').click();
  await page.getByTestId('announcement-button').click();

  // Wait for drawer to open and announcement cards to be visible
  await expect(page.getByTestId('announcement-drawer')).toBeVisible();

  // Target the announcement card specifically inside the drawer
  const drawerAnnouncementCard = page.locator(
    '[data-testid="announcement-drawer"] [data-testid="announcement-thread-body"] [data-testid="announcement-card"] [data-testid="main-message"]'
  );

  await expect(drawerAnnouncementCard).toBeVisible();

  // A late announcements refetch can re-render the card list and close the antd
  // Dropdown just after it opens, detaching the edit action so a single click
  // hangs until the test timeout. Reopen the menu when the action isn't visible
  // and retry until the click lands. Gate on the action's own visibility rather
  // than aria-expanded, which antd's Dropdown does not set.
  const editAction = page.getByTestId('announcement-edit-action');
  await expect(async () => {
    if (!(await editAction.isVisible())) {
      await drawerAnnouncementCard.getByTestId('announcement-actions').click();
    }
    await editAction.click({ timeout: 2000 });
  }).toPass({ timeout: 30000 });

  // Wait for the edit announcement modal to open
  await expect(page.getByTestId('edit-announcement-dialog')).toContainText(
    'Edit Announcement'
  );

  // Clear and fill the title field
  await page.fill('[data-testid="edit-announcement-dialog"] #title', '');
  await page.fill(
    '[data-testid="edit-announcement-dialog"] #title',
    data.title
  );

  // Clear and fill the description — core's `TextArea`, addressed by its id for
  // the same reason as the create path above.
  const editDescription = page
    .locator('[data-testid="edit-announcement-dialog"]')
    .locator('#description');

  await editDescription.fill('');
  await editDescription.fill(data.description);

  // Save the changes and wait for the API response
  const updateResponse = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/announcements/') &&
      response.request().method() === 'PATCH'
  );
  await page
    .getByTestId('edit-announcement-dialog')
    .getByTestId('announcement-submit')
    .click();
  await updateResponse;

  // Wait for modal to close
  await expect(
    page.locator('[data-testid="edit-announcement-dialog"]')
  ).not.toBeVisible();

  // Verify the changes were applied within the drawer
  await expect(drawerAnnouncementCard).toContainText(data.title);
  await expect(drawerAnnouncementCard).toContainText(data.description);

  // Close the announcement drawer
  await page
    .getByTestId('announcement-drawer')
    .getByRole('button', { name: 'Close' })
    .click();

  await expect(page.getByTestId('announcement-drawer')).not.toBeVisible();
};

export const createInactiveAnnouncement = async (
  page: Page,
  data: { title: string; description: string },
  hideAlert?: boolean
) => {
  await page.getByTestId('manage-button').click();
  await page.getByTestId('announcement-button').click();
  const startDate = customFormatDateTime(
    getEpochMillisForFutureDays(6),
    'yyyy-MM-dd'
  );
  const endDate = customFormatDateTime(
    getEpochMillisForFutureDays(11),
    'yyyy-MM-dd'
  );

  await page.getByTestId('add-announcement').click();

  await expect(page.getByTestId('add-announcement-dialog')).toContainText(
    'Add Announcement'
  );

  const announcementId = await announcementForm(
    page,
    { ...data, startDate, endDate },
    hideAlert
  );

  await page.getByTestId('manage-button').click();
  await page.getByTestId('announcement-button').click();

  const announcementDrawer = page.getByTestId('announcement-drawer');

  // The dates above are 6-11 days out, so this announcement is Scheduled, not
  // Expired. The old assertion used the "inactive announcements" divider, which
  // counted anything not currently active; the status tabs separate the two.
  await announcementDrawer.getByTestId('announcement-status-Scheduled').click();

  await expect(
    announcementDrawer
      .getByTestId('announcement-card')
      .filter({ hasText: data.title })
  ).toBeVisible();
  await page
    .getByTestId('announcement-drawer')
    .getByRole('button', { name: 'Close' })
    .click();

  return announcementId;
};

export const updateDisplayNameForEntity = async (
  page: Page,
  displayName: string,
  endPoint: string,
  isRemoved?: boolean
) => {
  await page.click('[data-testid="manage-button"]');
  await page.click('[data-testid="rename-button"]');

  await expect(page.locator('#name')).toBeDisabled();

  await expect(page.locator('#displayName')).toBeVisible();

  await page.locator('#displayName').clear();

  await page.fill('#displayName', displayName);
  const updateNameResponse = page.waitForResponse(`/api/v1/${endPoint}/*`);
  await page.click('[data-testid="save-button"]');
  await updateNameResponse;

  if (isRemoved) {
    await expect(
      page.locator('[data-testid="entity-header-display-name"]')
    ).not.toBeVisible();
  } else {
    await expect(
      page.locator('[data-testid="entity-header-display-name"]')
    ).toHaveText(displayName);
  }
};

export const updateDisplayNameForEntityChildren = async (
  page: Page,
  displayName: { oldDisplayName: string; newDisplayName: string },
  rowId: string,
  rowSelector = 'data-row-key'
) => {
  const row = page.locator(`[${rowSelector}="${rowId}"]`);

  // Rows reflow for about a second after first paint (nested rows auto-expand,
  // description previews clamp). A mouse click can straddle that shift, so
  // `click` fires on the name cell instead of the button and the cell handler
  // opens the column detail panel rather than this modal. Enter is no better:
  // the react-aria grid row handles Enter itself and cancels the button's
  // default activation while the table is still mounting. Dispatching the
  // click on the button runs its own handler wherever the row has moved.
  await row.getByTestId('edit-displayName-button').dispatchEvent('click');

  await expect(page.locator('#name')).toBeDisabled();

  await expect(page.locator('#displayName')).toBeVisible();

  await expect(page.locator('#displayName')).toHaveValue(
    displayName.oldDisplayName
  );

  await page.locator('#displayName').fill(displayName.newDisplayName);

  const updateRequest = waitForResponseWithStatus(
    page,
    (response) =>
      ['PUT', 'PATCH'].includes(response.request().method()) &&
      !response.url().includes('api/v1/analytics/web/events/collect'),
    200
  );

  await page.getByTestId('save-button').click();
  await updateRequest;

  if (displayName.newDisplayName === '') {
    await expect(row.getByTestId('column-display-name')).not.toBeAttached();
  } else {
    await expect(row.getByTestId('column-display-name')).toHaveText(
      displayName.newDisplayName
    );
  }
};

export const removeDisplayNameForEntityChildren = async (
  page: Page,
  displayName: string,
  rowId: string,
  rowSelector = 'data-row-key'
) =>
  updateDisplayNameForEntityChildren(
    page,
    { oldDisplayName: displayName, newDisplayName: '' },
    rowId,
    rowSelector
  );

export const checkForEditActions = async ({
  page,
  entityType,
  deleted = false,
}: {
  page: Page;
  entityType: string;
  deleted?: boolean;
}) => {
  for (const {
    containerSelector,
    elementSelector,
  } of LIST_OF_FIELDS_TO_EDIT_TO_BE_DISABLED) {
    if (
      elementSelector === '[data-testid="entity-follow-button"]' &&
      ENTITIES_WITHOUT_FOLLOWING_BUTTON.includes(entityType)
    ) {
      continue;
    }

    if (entityType.startsWith('services/')) {
      await page.getByRole('tab').nth(1).click();

      continue;
    }

    if (elementSelector === '[data-testid="entity-follow-button"]') {
      if (deleted) {
        await expect(page.locator(elementSelector)).not.toBeVisible();
      } else {
        await expect(page.locator(elementSelector)).toBeVisible();
      }

      continue;
    }

    if (deleted) {
      await expect(
        page.locator(`${containerSelector} ${elementSelector}`)
      ).toBeDisabled();
    } else {
      await expect(
        page.locator(`${containerSelector} ${elementSelector}`)
      ).toBeEnabled();
    }
  }

  for (const {
    containerSelector,
    elementSelector,
  } of LIST_OF_FIELDS_TO_EDIT_NOT_TO_BE_PRESENT) {
    if (!deleted) {
      await expect(
        page.locator(`${containerSelector} ${elementSelector}`)
      ).toBeVisible();
    } else {
      await expect(
        page.locator(`${containerSelector} ${elementSelector}`)
      ).toBeHidden();
    }
  }
};

export const checkLineageTabActions = async (page: Page, deleted?: boolean) => {
  const lineageApi = page.waitForResponse('/api/v1/lineage/getLineage?*');
  await page.click('[data-testid="lineage"]');
  await lineageApi;

  await waitForAllLoadersToDisappear(page);

  // Lineage is edited from each node's ⋮ menu, which a deleted entity hides.
  const nodeMenus = page
    .getByTestId('lineage-details')
    .getByTestId('lineage-node-menu');
  if (deleted) {
    await expect(nodeMenus).toHaveCount(0);
  } else {
    await expect(nodeMenus).not.toHaveCount(0);
  }
};

export const checkForTableSpecificFields = async (
  page: Page,
  deleted?: boolean
) => {
  const queryDataUrl = `/api/v1/search/query?q=*index=query*`;

  const queryApi = page.waitForResponse(queryDataUrl);
  // Click the table queries tab
  await page.click('[data-testid="table_queries"]');

  if (!deleted) {
    await queryApi;
    // Check if the add-query button is enabled
    const addQueryButton = page.locator('[data-testid="add-query-btn"]');

    await expect(addQueryButton).toBeEnabled();
  } else {
    // Check for the no data placeholder message
    const noDataPlaceholder = page
      .getByTestId('no-queries')
      .getByTestId('no-data-placeholder');

    await expect(noDataPlaceholder).toContainText(
      'Queries data is not available for deleted entities.'
    );
  }

  // Click the profiler tab
  await page.click('[data-testid="profiler"]');

  // Check the visibility of profiler buttons based on the deleted flag
  const addTableTestButton = page.locator(
    '[data-testid="profiler-add-table-test-btn"]'
  );
  const settingButton = page.locator('[data-testid="profiler-setting-btn"]');

  if (!deleted) {
    await expect(addTableTestButton).toBeVisible();
    await expect(settingButton).toBeVisible();
  } else {
    await expect(addTableTestButton).not.toBeVisible();
    await expect(settingButton).not.toBeVisible();
  }
};

export const deletedEntityCommonChecks = async ({
  page,
  endPoint,
  deleted,
}: {
  page: Page;
  endPoint: EntityTypeEndpoint;
  deleted?: boolean;
}) => {
  const isTableEntity = endPoint === EntityTypeEndpoint.Table;

  // Check if all the edit actions are available for the entity
  await checkForEditActions({
    page,
    entityType: endPoint,
    deleted,
  });

  if (isTableEntity) {
    await checkLineageTabActions(page, deleted);
  }

  if (isTableEntity) {
    await checkForTableSpecificFields(page, deleted);
  }

  await page.click('[data-testid="manage-button"]');

  if (deleted) {
    // only two menu options (restore and delete) should be present
    await expect(
      page.locator(
        '[data-testid="manage-dropdown-list-container"] [data-testid="announcement-button"]'
      )
    ).toBeHidden();
    await expect(
      page.locator(
        '[data-testid="manage-dropdown-list-container"] [data-testid="rename-button"]'
      )
    ).toBeHidden();
    await expect(
      page.locator(
        '[data-testid="manage-dropdown-list-container"] [data-testid="profiler-setting-button"]'
      )
    ).toBeHidden();
    await expect(
      page.locator(
        '[data-testid="manage-dropdown-list-container"] [data-testid="restore-button"]'
      )
    ).toBeVisible();
    await expect(
      page.locator(
        '[data-testid="manage-dropdown-list-container"] [data-testid="delete-button"]'
      )
    ).toBeVisible();
  } else {
    await expect(
      page.locator(
        '[data-testid="manage-dropdown-list-container"] [data-testid="announcement-button"]'
      )
    ).toBeVisible();
    await expect(
      page.locator(
        '[data-testid="manage-dropdown-list-container"] [data-testid="rename-button"]'
      )
    ).toBeVisible();

    if (
      [EntityTypeEndpoint.Database, EntityTypeEndpoint.DatabaseSchema].includes(
        endPoint
      )
    ) {
      await expect(
        page.locator(
          '[data-testid="manage-dropdown-list-container"] [data-testid="profiler-setting-button"]'
        )
      ).toBeVisible();
    }

    await expect(
      page.locator(
        '[data-testid="manage-dropdown-list-container"] [data-testid="delete-button"]'
      )
    ).toBeVisible();
  }

  await clickOutside(page);
};

// Restoring these revives a whole subtree, so the UI restores them in the background
// (ADR:2026-12-08-a-soft-deleted-hierarchy-is-restored-async-and-the-page-polls-when-its-socket-event-is-lost).
const isAsyncRestoreEndpoint = (endPoint?: EntityTypeEndpoint) =>
  endPoint === EntityTypeEndpoint.Database ||
  endPoint === EntityTypeEndpoint.DatabaseSchema ||
  Boolean(endPoint?.startsWith('services/'));

// The background job ends on a websocket event, or on the page's poll, which reads every 5 s.
const ASYNC_RESTORE_TIMEOUT = 60_000;

export const restoreEntity = async (
  page: Page,
  endPoint?: EntityTypeEndpoint
) => {
  const isAsyncRestore = isAsyncRestoreEndpoint(endPoint);
  await expect(page.locator('[data-testid="deleted-badge"]')).toBeVisible();

  // Dismiss any stale toast from previous operations (e.g., delete toast)
  await closeFirstPopupAlert(page);

  await page.click('[data-testid="manage-button"]');
  await page.click('[data-testid="restore-button"]');

  const restoreResponse = page.waitForResponse(
    (response) =>
      response.url().includes('/restore') &&
      response.request().method() === 'PUT'
  );
  // A small restore can end before an assertion polls, so record whether the badge ever showed.
  await page.evaluate(() => {
    const flags = window as Window & { sawRestoringBadge?: boolean };
    flags.sawRestoringBadge = false;
    new MutationObserver((_, observer) => {
      if (document.querySelector('[data-testid="restoring-badge"]')) {
        flags.sawRestoringBadge = true;
        observer.disconnect();
      }
    }).observe(document.body, { childList: true, subtree: true });
  });

  await page.click('button:has-text("Restore")');

  const response = await restoreResponse;

  if (isAsyncRestore) {
    expect(response.status()).toBe(202);
    expect(new URL(response.url()).searchParams.get('async')).toBe('true');
    await expect(page.getByTestId('restore-asset-modal')).toBeHidden();
  } else {
    expect(response.status()).toBe(200);
  }

  // No reload: an async restore must bring the page out of the deleted state on its own.
  await expect(page.locator('[data-testid="deleted-badge"]')).toBeHidden({
    timeout: isAsyncRestore ? ASYNC_RESTORE_TIMEOUT : undefined,
  });
  await expect(page.getByTestId('restoring-badge')).toBeHidden();
  if (isAsyncRestore) {
    const sawRestoringBadge = await page.evaluate(
      () =>
        (window as Window & { sawRestoringBadge?: boolean }).sawRestoringBadge
    );

    expect(sawRestoringBadge).toBe(true);
  }
};

export const softDeleteEntity = async (
  page: Page,
  entityName: string,
  endPoint: EntityTypeEndpoint,
  _displayName: string
) => {
  await deletedEntityCommonChecks({
    page,
    endPoint,
    deleted: false,
  });

  await clickOutside(page);

  await page.click('[data-testid="manage-button"]');
  await page.click('[data-testid="delete-button"]');

  await page.getByTestId('delete-modal').waitFor();

  const deleteResponse = page.waitForResponse(
    `/api/v1/${endPoint}/async/*?hardDelete=false&recursive=true`
  );
  await page.click('[data-testid="confirm-button"]');

  await deleteResponse;

  await toastNotification(
    page,
    /(deleted successfully!|Delete operation initiated)/,
    BIG_ENTITY_DELETE_TIMEOUT
  );

  await page.reload();
  await waitForAllLoadersToDisappear(page);
  // Retry mechanism for checking deleted badge
  await expect
    .poll(
      async () => {
        const isVisibleBeforeReload = await page
          .locator('[data-testid="deleted-badge"]')
          .isVisible();
        if (isVisibleBeforeReload) {
          return true;
        }

        await page.reload({ waitUntil: 'domcontentloaded' });
        await waitForAllLoadersToDisappear(page);

        return await page.locator('[data-testid="deleted-badge"]').isVisible();
      },
      {
        message: 'Waiting for deleted badge to be visible after soft delete',
        timeout: 120000,
        intervals: [5000, 10000, 15000],
      }
    )
    .toBeTruthy();

  await expect(page.locator('[data-testid="deleted-badge"]')).toHaveText(
    'Deleted'
  );

  await deletedEntityCommonChecks({
    page,
    endPoint,
    deleted: true,
  });

  await clickOutside(page);

  if (endPoint === EntityTypeEndpoint.Table) {
    await page.getByTestId('breadcrumb').getByRole('link').last().click();
    const deletedTableResponse = page.waitForResponse(
      '/api/v1/tables?*databaseSchema=*'
    );
    await page.click('[data-testid="show-deleted"]');
    await deletedTableResponse;
    const tableCount = page.locator(
      '[data-testid="table"] [data-testid="count"]'
    );

    await expect(tableCount).toContainText('1');

    await page.click(`[data-testid="${entityName}"]`);
  }

  await restoreEntity(page, endPoint);
  await page.reload();
  await waitForAllLoadersToDisappear(page);
  await deletedEntityCommonChecks({
    page,
    endPoint,
    deleted: false,
  });
};

export const hardDeleteEntity = async (
  page: Page,
  _entityName: string,
  endPoint: EntityTypeEndpoint
) => {
  await clickOutside(page);
  await page.click('[data-testid="manage-button"]');
  await page.getByTestId('delete-button').waitFor();
  await page.click('[data-testid="delete-button"]');

  await page.getByTestId('delete-modal').waitFor();

  await page.click('[data-testid="hard-delete"]');
  const deleteResponse = page.waitForResponse(
    `/api/v1/${endPoint}/async/*?hardDelete=true&recursive=true`
  );
  await page.click('[data-testid="confirm-button"]');
  await deleteResponse;

  await toastNotification(
    page,
    /(deleted successfully!|Delete operation initiated)/,
    BIG_ENTITY_DELETE_TIMEOUT
  );
};

export const escapeESReservedCharacters = (text?: string) => {
  const reUnescapedHtml = /[\\[\]#+=&|><!(){}^"~*?:/-]/g;
  const reHasUnescapedHtml = RegExp(reUnescapedHtml.source);

  const getReplacedChar = (char: string) => {
    return ES_RESERVED_CHARACTERS[char] ?? char;
  };

  return text && reHasUnescapedHtml.test(text)
    ? text.replace(reUnescapedHtml, getReplacedChar)
    : text ?? '';
};

export const getEncodedFqn = (fqn: string, spaceAsPlus = false) => {
  let uri = encodeURIComponent(fqn);

  if (spaceAsPlus) {
    uri = uri.replaceAll('%20', '+');
  }

  return uri;
};

export const getEntityDisplayName = (entity?: {
  name?: string;
  displayName?: string;
}) => {
  return entity?.displayName || entity?.name || '';
};

/**
 *
 * @param description HTML string
 * @returns Text from HTML string
 */
export const getTextFromHtmlString = (description?: string): string => {
  if (!description) {
    return '';
  }

  const dom = new JSDOM(description);

  return dom.window.document.body.textContent?.trim() ?? '';
};

export const getFirstRowColumnLink = (page: Page) => {
  return page
    .getByTestId('databaseSchema-tables')
    .locator('[data-testid="column-name"] a')
    .first();
};

export const generateEntityChildren = (entityName: string, count = 25) => {
  return Array.from({ length: count }, (_, i) => {
    const id = uuid();

    return {
      name: `pw-${entityName}-${i + 1}-${id}`,
      displayName: `pw-${entityName}-${i + 1}-${id}`,
    };
  });
};

export const checkItemNotExistsInQuickFilter = async (
  page: Page,
  filterLabel: string,
  filterValue: string
) => {
  await sidebarClick(page, SidebarItem.EXPLORE);
  await page.click(`[data-testid="search-dropdown-${filterLabel}"]`);
  const testId = filterValue.toLowerCase();

  // testId should not be present
  await expect(page.getByTestId(testId)).toBeHidden();

  await clickOutside(page);
};

export const checkExploreSearchFilter = async (
  page: Page,
  filterLabel: string,
  filterKey: string,
  filterValue: string,
  entity?: EntityClass,
  searchEntityType = false
) => {
  await sidebarClick(page, SidebarItem.EXPLORE);
  if (entity?.type && searchEntityType) {
    const entityTypeId = (
      getEntityTypeSearchIndexMapping(entity.type) ?? entity.type
    )
      .toLocaleLowerCase()
      .replaceAll(' ', '');
    const entitySearchResponse = page.waitForResponse(
      (req) =>
        req.url().includes('/api/v1/search/query') &&
        req.url().includes(`index=dataAsset`)
    );

    await page.getByTestId(`search-dropdown-Data Assets`).click();
    await page.fill('[data-testid="search-input"]', entityTypeId);
    await page.getByTestId(entityTypeId).click();
    await entitySearchResponse;
    // Immediate-apply commits on selection; legacy mode needs the Update click
    const typeUpdateButton = page.getByTestId('update-btn');
    if (await typeUpdateButton.isVisible().catch(() => false)) {
      await typeUpdateButton.click();
    }
    await page.keyboard.press('Escape');
  }
  const rawFilterValue = (filterValue ?? '').replaceAll(' ', '+').toLowerCase();
  const escapedValue = JSON.stringify(rawFilterValue).slice(1, -1);
  const filterValueForSearchURL = /["%]/.test(filterValue ?? '')
    ? escapedValue
    : rawFilterValue;

  // Use a predicate to check the response URL contains the correct filter
  const queryRes = page.waitForResponse(
    (response) => {
      const url = response.url();
      if (
        !url.includes('/api/v1/search/query') ||
        !url.includes('index=dataAsset')
      ) {
        return false;
      }

      // Check if the URL contains the filterKey in query_filter
      const urlObj = new URL(url);
      const queryFilter = urlObj.searchParams.get('query_filter');

      if (!queryFilter) {
        return false;
      }

      try {
        const filterObj = JSON.parse(queryFilter);
        const filterStr = JSON.stringify(filterObj);

        // Check if the filter contains both the filterKey and filterValue
        return (
          filterStr.includes(filterKey) &&
          filterStr.includes(filterValueForSearchURL)
        );
      } catch {
        // Fallback to simple string match if JSON parse fails
        return (
          queryFilter.includes(filterKey) &&
          queryFilter.includes(filterValueForSearchURL)
        );
      }
    },
    { timeout: ACTION_TIMEOUT }
  );

  // Arm the wait before selecting: immediate-apply fires the query on the
  // option click; legacy mode fires it on the Update click below.
  await page.getByTestId(`search-dropdown-${filterLabel}`).click();
  await searchAndClickOnOption(
    page,
    {
      label: filterLabel,
      key: filterKey,
      value: filterValue,
    },
    true
  );

  const filterUpdateButton = page.getByTestId('update-btn');
  if (await filterUpdateButton.isVisible().catch(() => false)) {
    await filterUpdateButton.click();
  }
  await queryRes;
  await waitForAllLoadersToDisappear(page);

  await expect(
    page.getByTestId(
      `table-data-card_${
        (entity as TableClass)?.entityResponseData?.fullyQualifiedName
      }`
    )
  ).toBeVisible();

  await page.click('[data-testid="clear-all-chips"]');

  await entity?.visitEntityPage(page);
};

export const getEntityDataTypeDisplayPatch = (entity: EntityClass) => {
  switch (entity.getType()) {
    case 'Table':
    case 'DashboardDataModel':
      return '/columns/0/dataTypeDisplay';
    case 'ApiEndpoint':
      return '/requestSchema/schemaFields/0/dataTypeDisplay';
    case 'Topic':
      return '/messageSchema/schemaFields/0/dataTypeDisplay';
    case 'Container':
      return '/dataModel/columns/0/dataTypeDisplay';
    case 'SearchIndex':
      return '/fields/0/dataTypeDisplay';

    default:
      return undefined;
  }
};
/**
 * Test utility for verifying copy link button functionality across different entity types.
 * Follows Playwright Developer Handbook guidelines for user-centric testing.
 *
 * This function tests the copy link feature by:
 * 1. Clicking the copy button
 * 2. Reading clipboard content via navigator.clipboard API
 * 3. Verifying the clipboard URL contains expected values
 *
 * Note: This requires the test to run in a secure context (HTTPS or localhost)
 *
 * @param page - Playwright Page object
 * @param buttonTestId - Test ID of the copy button ('copy-column-link-button' or 'copy-field-link-button')
 * @param containerTestId - Test ID of the container element to wait for
 * @param expectedUrlPath - Expected URL path segment (e.g., '/table/', '/container/')
 * @param entityFqn - Fully qualified name of the entity to verify in clipboard
 */
export const testCopyLinkButton = async ({
  page,
  buttonTestId,
  containerTestId,
  expectedUrlPath,
  entityFqn,
  rowName,
}: {
  page: Page;
  buttonTestId: 'copy-column-link-button' | 'copy-field-link-button';
  containerTestId: string;
  expectedUrlPath: string;
  entityFqn: string;
  rowName: string;
}) => {
  const container = page.getByTestId(containerTestId);
  await expect(container).toBeVisible();

  // Every column/field row renders its own copy button, so the caller has to say
  // which row it means. The names come from the fixture the test created, so
  // they are unique on the page.
  const copyButton = container
    .getByRole('row')
    .filter({ hasText: rowName })
    .getByTestId(buttonTestId);
  await expect(copyButton).toBeVisible();

  // Click copy button and get clipboard text
  const clipboardText = await copyAndGetClipboardText(page, copyButton);

  // Verify the clipboard text contains expected URL path and entity FQN
  expect(clipboardText).toContain(expectedUrlPath);
  expect(clipboardText).toContain(entityFqn);
};

/**
 * Clicks a copy button and returns the copied text from clipboard.
 * Handles clipboard interception internally - works across all environments.
 *
 * @param page - Playwright Page object
 * @param locator - Locator for the copy button to click
 * @returns The clipboard text content
 */
export const copyAndGetClipboardText = async (
  page: Page,
  locator: Locator
): Promise<string> => {
  // The real OS clipboard is unreliable in headless CI: writeText rejects while the
  // page is re-rendering and the execCommand fallback then fails, so a paste-back reads ''.
  // Capture the text the app hands to navigator.clipboard instead. Installed on the live
  // page (not via addInitScript) so the caller's page state is kept.
  await page.evaluate(() => {
    const store = window as unknown as { __pwCopiedText?: string };
    store.__pwCopiedText = '';
    Object.defineProperty(window, 'isSecureContext', {
      value: true,
      configurable: true,
    });
    Object.defineProperty(navigator, 'clipboard', {
      value: {
        writeText: async (text: string) => {
          store.__pwCopiedText = text;
        },
        readText: async () => store.__pwCopiedText ?? '',
      },
      configurable: true,
    });
  });

  // No force: actionability checks retry until the button actually receives the click.
  await locator.click();

  const readCopiedText = () =>
    page.evaluate(
      () =>
        (window as unknown as { __pwCopiedText?: string }).__pwCopiedText ?? ''
    );

  await expect.poll(readCopiedText).not.toBe('');

  return readCopiedText();
};

/**
 * Replaces navigator.clipboard with an in-memory implementation before any page
 * script runs. Required for grid components (e.g. BulkImport) that call
 * navigator.clipboard.writeText/readText directly, since the real OS clipboard
 * API is unreliable in AUT/headless CI even with clipboard permissions granted.
 *
 * @param page - Playwright Page object
 */
export const mockClipboardApi = async (page: Page): Promise<void> => {
  await page.addInitScript(() => {
    // The grid only calls navigator.clipboard when window.isSecureContext is true. On a
    // plain-HTTP AUT origin it is false, so the copy half falls through to execCommand and
    // writes to the real OS clipboard while the paste half reads this mock - the two never
    // agree and every paste yields an empty cell.
    Object.defineProperty(window, 'isSecureContext', {
      value: true,
      writable: true,
      configurable: true,
    });
    let clipboardData = '';
    Object.defineProperty(navigator, 'clipboard', {
      value: {
        writeText: async (text: string) => {
          clipboardData = text;
        },
        readText: async () => clipboardData,
      },
      writable: true,
      configurable: true,
    });
  });

  // addInitScript only applies to documents loaded after it is registered. Callers install
  // this mid-test, by which point the fixture has already navigated, so without a reload the
  // mock never runs and the grid silently uses the real clipboard.
  if (!page.url().startsWith('about:')) {
    await page.reload({ waitUntil: 'domcontentloaded' });
  }
};

/**
 * Validates the format and structure of a copied link URL.
 * Ensures URLs are properly formatted, contain all required components, and follow expected patterns.
 *
 * @param clipboardText - The text copied to clipboard
 * @param expectedEntityType - Expected entity type in URL (e.g., 'table', 'topic', 'container')
 * @param entityFqn - Fully qualified name of the entity
 * @param options - Optional validation options
 * @returns Validation result with details
 */
export const validateCopiedLinkFormat = ({
  clipboardText,
  expectedEntityType,
  entityFqn,
  options = {},
}: {
  clipboardText: string;
  expectedEntityType: string;
  entityFqn: string;
  options?: {
    allowedProtocols?: string[]; // Allowed protocols (default: ['http:', 'https:'])
  };
}) => {
  const { allowedProtocols = ['http:', 'https:'] } = options;

  // Parse the URL
  let url: URL;
  try {
    url = new URL(clipboardText);
  } catch (error) {
    throw new Error(`Invalid URL format: ${clipboardText}. Error: ${error}`);
  }

  // Validate protocol
  expect(allowedProtocols).toContain(url.protocol);

  // Validate hostname exists
  expect(url.hostname).toBeTruthy();

  // Validate path structure: should contain /{entityType}/{fqn}
  const pathPattern = new RegExp(`^/${expectedEntityType}/`);
  expect(url.pathname).toMatch(pathPattern);

  // Validate FQN is in the path
  expect(url.pathname).toContain(entityFqn);

  // Return parsed URL for additional assertions if needed
  return {
    url,
    protocol: url.protocol,
    hostname: url.hostname,
    pathname: url.pathname,
    fragment: url.hash,
    isValid: true,
  };
};

/**
 * Types the DELETE confirmation only when the delete modal renders a
 * confirmation text input. The current DeleteEntityModal and DeleteModal are
 * both input-less, so this guard is a safety net for any legacy flow that
 * still renders a confirmation input.
 */
export const fillDeleteConfirmationIfPresent = async (page: Page) => {
  await page.getByTestId('confirm-button').waitFor({ state: 'visible' });
  const confirmInput = page.getByTestId('confirmation-text-input');
  if (await confirmInput.isVisible()) {
    await confirmInput.fill('DELETE');
  }
};
