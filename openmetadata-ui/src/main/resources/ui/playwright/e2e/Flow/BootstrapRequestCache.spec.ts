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

import { expect, Page, test } from '@playwright/test';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { authenticateAdminPage } from '../../utils/admin';
import { waitForPageLoaded } from '../../utils/polling';

type CachedBootstrapRequestName =
  | 'authenticationConfig'
  | 'authorizerConfig'
  | 'customUiThemePreference'
  | 'glossaryTermRelationSettings'
  | 'lineageSettings'
  | 'loginConfig'
  | 'rdfConfig'
  | 'searchSettings'
  | 'userProfile'
  | 'version';

type RequestCounts = Record<CachedBootstrapRequestName, number>;

const CACHE_STORAGE_PREFIX = 'openmetadata.bootstrapRequestCache:';

const REFETCHED_ON_RELOAD: CachedBootstrapRequestName[] = [
  'customUiThemePreference',
  'glossaryTermRelationSettings',
  'lineageSettings',
  'loginConfig',
  'searchSettings',
  'version',
];

const REQUEST_NAMES: CachedBootstrapRequestName[] = [
  'authenticationConfig',
  'authorizerConfig',
  'customUiThemePreference',
  'glossaryTermRelationSettings',
  'lineageSettings',
  'loginConfig',
  'rdfConfig',
  'searchSettings',
  'userProfile',
  'version',
];

const createRequestCounts = (): RequestCounts =>
  REQUEST_NAMES.reduce((counts, requestName) => {
    counts[requestName] = 0;

    return counts;
  }, {} as RequestCounts);

const getCachedBootstrapRequestName = (
  requestUrl: string
): CachedBootstrapRequestName | undefined => {
  const url = new URL(requestUrl);
  const { pathname, searchParams } = url;

  if (pathname === '/api/v1/system/config/auth') {
    return 'authenticationConfig';
  }
  if (pathname === '/api/v1/system/config/authorizer') {
    return 'authorizerConfig';
  }
  if (pathname === '/api/v1/system/config/customUiThemePreference') {
    return 'customUiThemePreference';
  }
  if (pathname === '/api/v1/system/config/loginConfig') {
    return 'loginConfig';
  }
  if (pathname === '/api/v1/system/config/rdf') {
    return 'rdfConfig';
  }
  if (pathname === '/api/v1/system/settings/glossaryTermRelationSettings') {
    return 'glossaryTermRelationSettings';
  }
  if (pathname === '/api/v1/system/settings/lineageSettings') {
    return 'lineageSettings';
  }
  if (pathname === '/api/v1/system/settings/searchSettings') {
    return 'searchSettings';
  }
  if (pathname === '/api/v1/system/version') {
    return 'version';
  }
  if (
    pathname.startsWith('/api/v1/users/name/') &&
    searchParams.get('fields') === 'profile'
  ) {
    return 'userProfile';
  }

  return undefined;
};

const getRequestsSeen = (counts: RequestCounts) =>
  REQUEST_NAMES.filter((requestName) => counts[requestName] > 0);

// Read on every load, so they mark the end of the bootstrap reads on a cached load as well. The
// theme is requested together with the RDF config, which the reload must not request again.
const READ_ON_EVERY_LOAD: CachedBootstrapRequestName[] = [
  'customUiThemePreference',
  'lineageSettings',
  'version',
];

const waitForAppReload = async (page: Page) => {
  const bootstrapResponses = READ_ON_EVERY_LOAD.map((requestName) =>
    page.waitForResponse(
      (response) =>
        response.request().method() === 'GET' &&
        getCachedBootstrapRequestName(response.url()) === requestName
    )
  );
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.waitForURL('**/my-data', {
    waitUntil: 'domcontentloaded',
  });
  await Promise.all(bootstrapResponses);
  await waitForPageLoaded(page);
};

test.describe('Bootstrap request cache', () => {
  test(
    'should not repeat cached bootstrap requests on page reload @basic',
    PLAYWRIGHT_BASIC_TEST_TAG_OBJ,
    async ({ page }) => {
      test.setTimeout(90_000);

      await authenticateAdminPage(page);
      await page.evaluate((prefix) => {
        Object.keys(window.sessionStorage).forEach((key) => {
          if (key.startsWith(prefix)) {
            window.sessionStorage.removeItem(key);
          }
        });
      }, CACHE_STORAGE_PREFIX);

      const firstLoadCounts = createRequestCounts();
      const reloadCounts = createRequestCounts();
      let activeCounts = firstLoadCounts;

      page.on('request', (request) => {
        if (request.method() !== 'GET') {
          return;
        }

        const requestName = getCachedBootstrapRequestName(request.url());
        if (requestName) {
          activeCounts[requestName] += 1;
        }
      });

      await waitForAppReload(page);

      const initiallySeenRequests = getRequestsSeen(firstLoadCounts);
      const cacheStorageKeys = await page.evaluate((prefix) => {
        return Object.keys(window.sessionStorage).filter((key) =>
          key.startsWith(prefix)
        );
      }, CACHE_STORAGE_PREFIX);

      expect(cacheStorageKeys.length).toBeGreaterThan(0);
      expect(initiallySeenRequests).toEqual(
        expect.arrayContaining([
          'authenticationConfig',
          'authorizerConfig',
          'customUiThemePreference',
          'lineageSettings',
          'rdfConfig',
          'version',
        ])
      );

      activeCounts = reloadCounts;
      await waitForAppReload(page);

      const repeatedRequests = initiallySeenRequests.filter(
        (requestName) =>
          !REFETCHED_ON_RELOAD.includes(requestName) &&
          reloadCounts[requestName] > 0
      );

      expect(repeatedRequests).toEqual([]);
      // Settings are shared within a page load only, so a reload shows changes made elsewhere.
      expect(reloadCounts.lineageSettings).toBeGreaterThan(0);
    }
  );
});
