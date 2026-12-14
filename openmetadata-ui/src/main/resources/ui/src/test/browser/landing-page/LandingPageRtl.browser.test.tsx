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
 * playwright/e2e/Features/RTL.spec.ts: under Hebrew the whole layout turns
 * right to left (the root's `dir` and `lang`, the sidebar on the right), the
 * landing page's widgets render translated, and following an asset still
 * lands it in the Following widget. The language is switched the way the
 * language selector does it, short of its page reload.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { queryClient } from '../../../queryClient';
import i18n from '../../../utils/i18next/LocalUtil';
import localUtilClassBase from '../../../utils/i18next/LocalUtilClassBase';
import { mountApp, serveShellChrome } from '../app-mode/appMode';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';
import {
  NO_HITS,
  openLandingPage,
  serveLandingPage,
  widgetCell,
} from './landingPage';

const HEBREW = 'he-HE';

/** Whether a search filters on the user's follows (`followers` term). */
const isFollowedSearch = (url: URL, userId: string) =>
  (url.searchParams.get('query_filter') ?? '').includes(
    JSON.stringify({ term: { followers: userId } })
  );

describe('RTL layout', suiteTimeout(150_000), () => {
  beforeEach(async () => {
    await localUtilClassBase.loadLocales(HEBREW);
    await i18n.changeLanguage(HEBREW);
  });

  // The language is module state; later files must start in English.
  afterEach(() => i18n.changeLanguage('en-US'));

  test('the landing page lays out right to left with translated widgets', async () => {
    serveShellChrome();
    serveLandingPage();
    // The card's connector split: two connectors, 12 assets.
    const aggregates: string[] = [];
    worker.use(
      http.post('/api/v1/search/aggregate', async ({ request }) => {
        const body = (await request.clone().json()) as { fieldName?: string };
        aggregates.push(body.fieldName ?? '');

        return HttpResponse.json({
          ...NO_HITS,
          aggregations: {
            'sterms#serviceType': {
              buckets: [
                { key: 'Mysql', doc_count: 7 },
                { key: 'Kafka', doc_count: 5 },
              ],
            },
          },
        });
      })
    );
    // The real shell (AppContainer, NavBar, sidebar), tall enough for every
    // widget's deferred slot to mount.
    await page.viewport(1440, 4000);
    await mountApp('/my-data', DefaultAppMode.Classic);

    await expect
      .element(page.getByTestId('home-landing-page'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect
      .element(page.getByTestId('domain-dropdown'))
      .toHaveTextContent('כל הדומיינים');

    // The page itself lays out right to left, and the sidebar sits on the right.
    expect(
      getComputedStyle(page.getByTestId('home-landing-page').element())
        .direction
    ).toBe('rtl');
    await expect
      .poll(
        () =>
          page.getByTestId('left-sidebar').element().getBoundingClientRect().x
      )
      .toBeGreaterThan(globalThis.innerWidth / 2);

    const dataEstate = widgetCell('KnowledgePanel.DataEstate');

    // The widgets are a lazy chunk the home page loads after it mounts, so the
    // first one waits for that load, as LandingPageDataEstate's does.
    await expect
      .element(dataEstate, { timeout: scaled(60_000) })
      .toHaveTextContent('נכסי הנתונים שלך');
    await expect
      .element(dataEstate.getByTestId('data-estate-total'))
      .toHaveTextContent('12');
    expect(aggregates).toContain('serviceType');
  });

  test('a followed asset shows in the Following widget', async () => {
    const { server } = await mountEntityPage(entityConfig('Table'), ADMIN);
    const follow = page.getByTestId('entity-follow-button');

    await userEvent.click(follow);

    await expect.poll(() => server.followed).toEqual([ADMIN.user.id]);
    await expect.element(follow).toHaveTextContent('בטל מעקב');

    await cleanup();
    queryClient.clear();
    const entity = server.current();
    serveLandingPage();
    worker.use(
      http.get('/api/v1/search/query', ({ request }) => {
        if (!isFollowedSearch(new URL(request.url), ADMIN.user.id)) {
          return undefined;
        }
        const hits = [
          {
            _id: entity.id,
            _source: { ...entity, entityType: EntityType.TABLE },
          },
        ];

        return HttpResponse.json({
          ...NO_HITS,
          hits: { total: { value: hits.length, relation: 'eq' }, hits },
        });
      })
    );
    await openLandingPage();

    await expect
      .element(
        widgetCell('KnowledgePanel.YoursAndFollowed').getByTestId(
          `followed-assets-${entity.displayName ?? entity.name}`
        )
      )
      .toBeVisible();
  });
});
