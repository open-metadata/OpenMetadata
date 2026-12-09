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
 * A table on a tag's Assets tab opens the entity summary panel, with the
 * tabs and the overview edits it has on Explore. The Assets tab searches
 * every index for the tag; that the index finds the tagged table is what
 * TagResourceIT and the search ITs own.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { USERS } from '../entity-matrix/entityMatrix';
import {
  CUSTOM_PROPERTIES,
  DATA_QUALITY,
  editDescription,
  editDomain,
  editGlossaryTerm,
  editOwners,
  editTag,
  editTier,
  LINEAGE,
  OVERVIEW,
  panel,
  PanelEntity,
  PANEL_ENTITIES,
  SCHEMA,
  selectHit,
  serveLineageTab,
} from '../explore-right-panel/exploreRightPanel.contract';
import { DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { GLOSSARY_TERMS } from '../fixtures/glossary';
import { ADMIN } from '../fixtures/personas';
import { PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { classificationOf, serveTagPage, tagOf } from './tagPage';

const CLASSIFICATION = classificationOf('PwPanelTags', 5);
const TAG = tagOf(CLASSIFICATION, 'PwPanelTag', 5);
const CONFIG = PANEL_ENTITIES.Table;
const TABLE = CONFIG.make() as PanelEntity;
const HIT = { ...TABLE, entityType: 'table' };

const openAssets = async () => {
  const tagServer = serveTagPage(TAG, CLASSIFICATION, ADMIN, [HIT]);
  const server = serveEntity<PanelEntity>(CONFIG.endpoint, TABLE);
  CONFIG.serveSchema?.();
  serveLineageTab(HIT);
  worker.use(
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );
  await renderApp(`/tag/${TAG.fullyQualifiedName}/assets`, ADMIN.user);

  await expect
    .element(page.getByTestId(`table-data-card_${TABLE.fullyQualifiedName}`), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return { server, tagServer };
};

describe('A tag’s Assets tab right panel', suiteTimeout(150_000), () => {
  // The Assets tab previews its first asset on load (AssetsTabs selects
  // `hits[0]`), so the panel is not asserted closed before the pick.
  test('lists what the tag is on, and opens the picked card in the panel', async () => {
    const { tagServer } = await openAssets();

    expect(
      tagServer.searches.some(
        (q) =>
          q.get('index') === 'all' &&
          (q.get('query_filter') ?? '').includes(TAG.fullyQualifiedName ?? '')
      )
    ).toBe(true);

    await selectHit(TABLE.fullyQualifiedName ?? '', TABLE.name);

    for (const tab of [
      OVERVIEW,
      SCHEMA,
      LINEAGE,
      DATA_QUALITY,
      CUSTOM_PROPERTIES,
    ]) {
      await expect.element(panel().getByTestId(tab)).toBeVisible();
    }

    await expect
      .element(panel().getByTestId(OVERVIEW))
      .toHaveAttribute('aria-selected', 'true');
    await expect
      .element(panel().getByTestId('entity-link'))
      .toHaveAttribute('href', `/table/${TABLE.fullyQualifiedName}`);
    await expect
      .element(panel().getByCSS('.description-section'))
      .toBeVisible();
  });

  test('edits the asset’s description, tags, tier, owners, domain and glossary terms', async () => {
    const { server } = await openAssets();
    await selectHit(TABLE.fullyQualifiedName ?? '', TABLE.name);

    await editDescription(server, 'Description edited from the tag page');
    await editTag(
      server,
      PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '',
      true
    );
    await editTier(server, 'Tier.Tier1');
    await editOwners(server, [USERS[0]]);
    await editDomain(server, DOMAINS[0], true);
    await editGlossaryTerm(server, GLOSSARY_TERMS[0], true);
  });
});
