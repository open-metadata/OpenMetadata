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
 * playwright/e2e/Features/LandingPageWidgets/FollowingWidget.spec.ts: an
 * asset followed from its page shows in the home page's "Yours and followed"
 * card. The follow is the page's real `PUT …/followers`; the card's search
 * for the user's followed assets answers from what was followed. That a
 * follow reaches the search document is `EntityUpdateSearchDocIT`'s.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { queryClient } from '../../../queryClient';
import {
  entityConfig,
  EntityLabel,
  mountEntityPage,
} from '../entity-matrix/entityMatrix';
import { ADMIN } from '../fixtures/personas';
import { worker } from '../msw';
import { suiteTimeout } from '../timeouts';
import {
  NO_HITS,
  openLandingPage,
  serveLandingPage,
  widgetCell,
} from './landingPage';

/** Each asset type the spec follows, with the type its search document carries. */
const TYPES: [EntityLabel, EntityType][] = [
  ['Table', EntityType.TABLE],
  ['Dashboard', EntityType.DASHBOARD],
  ['Pipeline', EntityType.PIPELINE],
  ['Topic', EntityType.TOPIC],
  ['Container', EntityType.CONTAINER],
  ['MlModel', EntityType.MLMODEL],
  ['SearchIndex', EntityType.SEARCH_INDEX],
  ['ApiEndpoint', EntityType.API_ENDPOINT],
  ['DashboardDataModel', EntityType.DASHBOARD_DATA_MODEL],
  ['StoredProcedure', EntityType.STORED_PROCEDURE],
  ['Metric', EntityType.METRIC],
];

const FOLLOWING = 'KnowledgePanel.YoursAndFollowed';

/** Whether a search filters on the user's follows (`followers` term). */
const isFollowedSearch = (url: URL, userId: string) =>
  (url.searchParams.get('query_filter') ?? '').includes(
    JSON.stringify({ term: { followers: userId } })
  );

describe('Following widget', suiteTimeout(150_000), () => {
  test.each(TYPES)(
    'a followed %s shows in the following widget',
    async (label, entityType) => {
      const config = entityConfig(label);
      const { server } = await mountEntityPage(config, ADMIN);
      const follow = page.getByTestId('entity-follow-button');

      await userEvent.click(follow);

      await expect.poll(() => server.followed).toEqual([ADMIN.user.id]);
      await expect.element(follow).toHaveTextContent('Unfollow');

      await cleanup();
      queryClient.clear();
      const entity = server.current();
      serveLandingPage();
      worker.use(
        http.get('/api/v1/search/query', ({ request }) => {
          const url = new URL(request.url);
          if (!isFollowedSearch(url, ADMIN.user.id)) {
            return undefined;
          }
          const hits = server.followed.includes(ADMIN.user.id)
            ? [
                {
                  _id: entity.id,
                  _source: {
                    ...entity,
                    entityType,
                  },
                },
              ]
            : [];

          return HttpResponse.json({
            ...NO_HITS,
            hits: { total: { value: hits.length, relation: 'eq' }, hits },
          });
        })
      );
      await openLandingPage();

      const card = widgetCell(FOLLOWING);
      const name = entity.displayName ?? entity.name;

      await expect
        .element(card.getByTestId(`followed-assets-${name}`))
        .toBeVisible();
    }
  );
});
