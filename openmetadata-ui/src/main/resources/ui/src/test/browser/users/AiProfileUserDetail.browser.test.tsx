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
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ActivityEvent } from '../../../generated/entity/activity/activityEvent';
import { Table } from '../../../generated/entity/data/table';
import { Operation } from '../../../generated/entity/policies/policy';
import { EntityReference } from '../../../generated/type/entityReference';
import { usePersonalSpaceStore } from '../../../hooks/usePersonalSpaceStore';
import { activityOf } from '../activity-feed/feedServer';
import { ADMIN, Persona, servePersona } from '../fixtures/personas';
import { makeTable } from '../fixtures/table';
import { person } from '../fixtures/users';
import { EMPTY_LIST, worker } from '../msw';
import {
  renderSettings,
  resetSettingsModalAfterEach,
} from '../settings/settingsModal';
import { scaled, suiteTimeout } from '../timeouts';

resetSettingsModalAfterEach();

const SUBJECT = person(1);
const SUBJECT_REF = {
  id: SUBJECT.id,
  type: 'user',
  name: SUBJECT.name,
  fullyQualifiedName: SUBJECT.fullyQualifiedName,
  displayName: SUBJECT.displayName,
};
/** A non-admin whose role grants view on everything and edit on nothing. */
const VIEWER: Persona = {
  user: person(2),
  allowed: [Operation.ViewAll],
};

const assetTable = (n: number, overrides: Partial<Table> = {}) =>
  makeTable({
    id: `8f6b4c2e-1d1a-4c55-9a43-2f4f0f2d9a${String(n).padStart(2, '0')}`,
    name: `pw_orders_${n}`,
    displayName: `PW Orders ${n}`,
    fullyQualifiedName: `sample_data.ecommerce_db.shopify.pw_orders_${n}`,
    ...overrides,
  });
const asDoc = (table: Table) => ({ ...table, entityType: 'table' });

/**
 * The search index behind the user's asset tabs: an owned query (nested
 * `owners.id`) gets `owned`, a followed query (`followers`) gets `followed`,
 * and `q` narrows either. Records every query.
 */
const serveAssetSearch = ({
  owned = [],
  followed = [],
}: {
  owned?: Table[];
  followed?: Table[];
}) => {
  const queries: URL[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      queries.push(url);
      const filter = url.searchParams.get('query_filter') ?? '';
      const term = (url.searchParams.get('q') ?? '')
        .replace(/\\/g, '')
        .replaceAll('*', '');
      const source = filter.includes('followers')
        ? followed
        : filter.includes('owners.id')
        ? owned
        : [];
      const hits = source.filter((t) => !term || t.name.includes(term));
      const size = Number(url.searchParams.get('size') ?? 10);

      return HttpResponse.json({
        hits: {
          total: { value: hits.length, relation: 'eq' },
          hits: hits.slice(0, size).map((t, i) => ({
            _index: 'table_search_index',
            _id: String(i),
            _source: asDoc(t),
          })),
        },
        aggregations: {},
      });
    }),
    // The summary panel the tab opens on its first or picked asset.
    http.get('/api/v1/tables/name/:fqn', ({ params }) => {
      const found = [...owned, ...followed].find(
        (t) => t.fullyQualifiedName === params.fqn
      );

      return found
        ? HttpResponse.json(found)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.get('/api/v1/lineage/getPaginationInfo', () =>
      HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
    ),
    // The owned tab's data-quality tile.
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );

  return queries;
};

const openUser = async (
  tab: string,
  persona: Persona = ADMIN,
  hash = `members/user/${SUBJECT.name}/${tab}`
) => {
  servePersona(persona);
  await renderSettings(hash, persona.user, { users: [SUBJECT] });

  await expect
    .element(page.getByTestId('members-user-detail'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();
};

/** A description change on a table, by `actor`, made just now. */
const eventOn = (
  n: number,
  description: string,
  actor: EntityReference
): ActivityEvent => {
  const table = assetTable(n);

  return activityOf(
    n,
    {
      id: table.id,
      type: 'table',
      name: table.name,
      fullyQualifiedName: table.fullyQualifiedName,
    },
    actor,
    { summary: description, newValue: description, timestamp: Date.now() }
  );
};

const assetCard = (table: Table) =>
  page.getByTestId(`user-asset-card-${table.fullyQualifiedName}`);

describe('Profile › Members › user detail', suiteTimeout(240_000), () => {
  test('the Activity tab lists the activity the user generated', async () => {
    const event = eventOn(1, 'Described by its owner', SUBJECT_REF);
    const requests: string[] = [];
    serveAssetSearch({});
    worker.use(
      http.get('/api/v1/activity/user/:id', ({ params }) => {
        requests.push(String(params.id));

        return HttpResponse.json({ data: [event], paging: { total: 1 } });
      })
    );
    await openUser('activity');

    const item = page
      .getByTestId('activity-feed-item')
      .filter({ hasText: 'Described by its owner' });

    await expect.element(item).toBeVisible();
    await expect.element(item).toHaveTextContent(SUBJECT.displayName ?? '');
    expect(requests).toContain(SUBJECT.id);
  });

  test('Mentions lists the activity that mentions the user', async () => {
    const author = person(5);
    const mention = eventOn(2, 'Mentioned on the user page', {
      id: author.id,
      type: 'user',
      name: author.name,
    });
    const mentionRequests: URL[] = [];
    serveAssetSearch({});
    worker.use(
      http.get('/api/v1/activity/mentions', ({ request }) => {
        mentionRequests.push(new URL(request.url));

        return HttpResponse.json({ data: [mention], paging: { total: 1 } });
      })
    );
    await openUser('activity');

    await userEvent.click(page.getByRole('tab', { name: /Mentions/ }));

    await expect
      .element(
        page
          .getByTestId('activity-feed-item')
          .filter({ hasText: 'Mentioned on the user page' })
      )
      .toBeVisible();
    expect(mentionRequests.at(-1)?.searchParams.get('userId')).toBe(SUBJECT.id);
  });

  test('Owned assets finds an owned asset by search and previews it', async () => {
    const owned = assetTable(1, { owners: [SUBJECT_REF] });
    const other = assetTable(2, { owners: [SUBJECT_REF] });
    const queries = serveAssetSearch({ owned: [owned, other] });
    await openUser('owned-assets');

    await expect.element(assetCard(owned)).toBeVisible();
    await expect.element(assetCard(other)).toBeVisible();

    await userEvent.fill(page.getByTestId('user-assets-search'), owned.name);

    await expect.element(assetCard(other)).not.toBeInTheDocument();
    await expect.element(assetCard(owned)).toBeVisible();

    const search = queries
      .filter((url) =>
        url.searchParams.get('query_filter')?.includes('owners.id')
      )
      .at(-1);

    expect(search?.searchParams.get('q')?.replace(/\\/g, '')).toContain(
      owned.name
    );
    expect(search?.searchParams.get('query_filter')).toContain(SUBJECT.id);

    await userEvent.click(assetCard(owned).getByTestId('user-asset-card-name'));

    await expect
      .element(page.getByTestId('user-assets-summary'))
      .toHaveTextContent(owned.displayName ?? '');
  });

  test('Following lists the assets the user follows and previews one', async () => {
    const followed = assetTable(3, { followers: [SUBJECT_REF] });
    const queries = serveAssetSearch({ followed: [followed] });
    await openUser('following');

    await expect.element(assetCard(followed)).toBeVisible();
    expect(
      queries.some((url) =>
        url.searchParams
          .get('query_filter')
          ?.includes(`"followers":"${SUBJECT.id}"`)
      )
    ).toBe(true);

    await userEvent.click(
      assetCard(followed).getByTestId('user-asset-card-name')
    );

    await expect
      .element(page.getByTestId('user-assets-summary'))
      .toHaveTextContent(followed.displayName ?? '');
  });

  test('a non-admin opens another user read-only and sees their assets', async () => {
    const owned = assetTable(4, { owners: [SUBJECT_REF] });
    serveAssetSearch({ owned: [owned] });
    await openUser(
      'owned-assets',
      VIEWER,
      `profile/${SUBJECT.name}/owned-assets`
    );

    await expect.element(assetCard(owned)).toBeVisible();
    await expect
      .element(page.getByTestId('profile-content-header'))
      .toHaveTextContent(`@${SUBJECT.name}`);

    await userEvent.click(page.getByTestId('user-detail-tab-overview'));

    await expect
      .element(page.getByTestId('profile-details-panel'))
      .toBeVisible();
    expect(page.getByTestId('user-detail-delete-button').query()).toBeNull();
    expect(page.getByTestId('preferred-name-edit').query()).toBeNull();
    expect(page.getByTestId('change-password-button').query()).toBeNull();
  });
});

describe('My Data & Following', suiteTimeout(240_000), () => {
  test('shows the signed-in user’s owned assets, and only the followed ones under Following', async () => {
    const me: Persona = { user: person(3), allowed: [Operation.ViewAll] };
    const meRef = { id: me.user.id, type: 'user', name: me.user.name };
    const owned = assetTable(5, { owners: [meRef] });
    const followed = assetTable(6, { followers: [meRef] });
    const queries = serveAssetSearch({ owned: [owned], followed: [followed] });
    servePersona(me);
    await renderSettings('profile', me.user);

    // The AI user menu's My Data item opens this panel; it has no hash.
    usePersonalSpaceStore.getState().open('my-data');
    const myData = page.getByTestId('my-data-page');

    await expect
      .element(
        myData.getByTestId(`user-asset-card-${owned.fullyQualifiedName}`)
      )
      .toBeVisible();

    await userEvent.click(myData.getByRole('tab', { name: 'Following' }));

    await expect
      .element(
        myData.getByTestId(`user-asset-card-${followed.fullyQualifiedName}`)
      )
      .toBeVisible();
    await expect
      .element(
        myData.getByTestId(`user-asset-card-${owned.fullyQualifiedName}`)
      )
      .not.toBeInTheDocument();
    expect(
      queries.some((url) =>
        url.searchParams
          .get('query_filter')
          ?.includes(`"followers":"${me.user.id}"`)
      )
    ).toBe(true);
  });
});
