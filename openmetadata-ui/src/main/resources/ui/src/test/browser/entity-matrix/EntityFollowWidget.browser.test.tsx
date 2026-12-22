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
 * `Follow & Un-follow entity` of playwright/e2e/Pages/Entity.spec.ts: an asset
 * followed from its page shows in the home page's "Yours and followed" card,
 * and is gone from it once un-followed from the page again. The follow is the
 * page's real `PUT …/followers` (and `DELETE` to un-follow); the card's search
 * for the user's follows answers from the followers the entity holds. That a
 * follow reaches, and an un-follow leaves, the search document the card reads
 * is `EntityPageSearchIT`'s.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { EntityReference } from '../../../generated/type/entityReference';
import { queryClient } from '../../../queryClient';
import { ADMIN } from '../fixtures/personas';
import {
  NO_HITS,
  openLandingPage,
  serveLandingPage,
  widgetCell,
} from '../landing-page/landingPage';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  entityConfig,
  EntityLabel,
  EntityLike,
  header,
  mountEntityPage,
} from './entityMatrix';

/** The type each page's search document carries. */
const TYPES: Record<EntityLabel, EntityType> = {
  ApiEndpoint: EntityType.API_ENDPOINT,
  Table: EntityType.TABLE,
  StoredProcedure: EntityType.STORED_PROCEDURE,
  Dashboard: EntityType.DASHBOARD,
  Pipeline: EntityType.PIPELINE,
  Topic: EntityType.TOPIC,
  MlModel: EntityType.MLMODEL,
  Container: EntityType.CONTAINER,
  SearchIndex: EntityType.SEARCH_INDEX,
  DashboardDataModel: EntityType.DASHBOARD_DATA_MODEL,
  Metric: EntityType.METRIC,
  Chart: EntityType.CHART,
  Directory: EntityType.DIRECTORY,
  File: EntityType.FILE,
  Spreadsheet: EntityType.SPREADSHEET,
  Worksheet: EntityType.WORKSHEET,
};

const FOLLOWING = 'KnowledgePanel.YoursAndFollowed';
const FOLLOWED_TERM = JSON.stringify({ term: { followers: ADMIN.user.id } });

describe(
  'Follow and un-follow from the entity page',
  suiteTimeout(150_000),
  () => {
    test.each(Object.entries(TYPES) as [EntityLabel, EntityType][])(
      'a %s shows in the following widget only while followed',
      async (label, entityType) => {
        const config = entityConfig(label);
        const { server } = await mountEntityPage(config, ADMIN);
        const follow = page.getByTestId('entity-follow-button');
        const name = server.current().displayName ?? server.current().name;
        const followedSearches: URL[] = [];

        // The card's search for the user's follows, answered from the entity's
        // followers as the index holds them.
        const openHome = async () => {
          const searchesBefore = followedSearches.length;
          await cleanup();
          queryClient.clear();
          serveLandingPage();
          worker.use(
            http.get('/api/v1/search/query', ({ request }) => {
              const url = new URL(request.url);
              if (
                !(url.searchParams.get('query_filter') ?? '').includes(
                  FOLLOWED_TERM
                )
              ) {
                return undefined;
              }
              followedSearches.push(url);
              const entity: EntityLike & { followers?: EntityReference[] } =
                server.current();
              const hits = (entity.followers ?? []).some(
                (follower) => follower.id === ADMIN.user.id
              )
                ? [{ _id: entity.id, _source: { ...entity, entityType } }]
                : [];

              return HttpResponse.json({
                ...NO_HITS,
                hits: { total: { value: hits.length, relation: 'eq' }, hits },
              });
            })
          );
          await openLandingPage();

          // The card's chunk loads lazily after the page shell; the first
          // landing page in a worker loads it cold.
          await expect
            .element(widgetCell(FOLLOWING), { timeout: scaled(60_000) })
            .toBeVisible();
          // It asks for the user's follows once it has its own data hooks.
          await expect
            .poll(() => followedSearches.length, { timeout: scaled(30_000) })
            .toBeGreaterThan(searchesBefore);
        };

        await userEvent.click(follow);

        await expect.poll(() => server.followed).toEqual([ADMIN.user.id]);
        await expect.element(follow).toHaveTextContent('Unfollow');

        await openHome();

        await expect
          .element(widgetCell(FOLLOWING).getByTestId(`followed-assets-${name}`))
          .toBeVisible();

        // Back to the asset, on the same entity the server holds.
        await cleanup();
        queryClient.clear();
        await renderApp(config.url, ADMIN.user);

        await expect
          .element(header(), { timeout: scaled(60_000) })
          .toBeVisible();
        await expect.element(follow).toHaveTextContent('Unfollow');

        await userEvent.click(follow);

        await expect.poll(() => server.unfollowed).toEqual([ADMIN.user.id]);
        await expect.element(follow).toHaveTextContent(/^Follow/);

        await openHome();

        // The card asked again, and the answer left it with nothing followed.
        await expect
          .element(
            widgetCell(FOLLOWING).getByText('Nothing owned or followed yet')
          )
          .toBeVisible();
        await expect
          .element(widgetCell(FOLLOWING).getByTestId(`followed-assets-${name}`))
          .not.toBeInTheDocument();
      }
    );
  }
);
