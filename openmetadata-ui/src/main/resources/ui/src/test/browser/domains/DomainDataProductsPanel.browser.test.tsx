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
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { servePickers, USERS } from '../entity-matrix/entityMatrix';
import {
  editDescription,
  editOwners,
  editTag,
  editTier,
  OVERVIEW,
  panel,
  PanelEntity,
} from '../explore-right-panel/exploreRightPanel.contract';
import { UNTOUCHED } from '../fixtures/dataAssets';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const [DOMAIN] = DOMAINS;
const DATA_PRODUCT = { ...DATA_PRODUCTS[0], ...UNTOUCHED } as PanelEntity;

/**
 * Opens the domain's Data Products tab and the panel of its data product.
 * The card is clicked with a DOM event on the card itself, as the spec does:
 * a pointer click lands on the name link inside it and navigates away.
 */
const openPanel = async () => {
  // Its search hit carries the entity type the card opens the panel for.
  const hit = { ...DATA_PRODUCT, entityType: 'dataProduct' };
  servePickers({ dataProduct: [hit] });
  serveEntity('domains', DOMAIN);
  const server = serveEntity<PanelEntity>('dataProducts', DATA_PRODUCT);
  await renderApp(`/domain/${DOMAIN.fullyQualifiedName}/data_products`);
  const card = page.getByTestId(`explore-card-${DATA_PRODUCT.name}`);

  await expect.element(card, { timeout: scaled(60_000) }).toBeVisible();

  card.element().dispatchEvent(new MouseEvent('click', { bubbles: true }));

  await expect
    .element(panel().getByTestId('entity-link'))
    .toHaveTextContent(DATA_PRODUCT.displayName ?? '');

  return server;
};

const section = (name: string) => panel().getByCSS(`.${name}`);

describe(
  'A data product in its domain’s right panel',
  suiteTimeout(150_000),
  () => {
    test('opens on the overview, without the glossary terms section', async () => {
      await openPanel();

      await expect
        .element(panel().getByTestId(OVERVIEW))
        .toHaveAttribute('aria-selected', 'true');

      for (const name of [
        'description-section',
        'tags-section',
        'tier-section',
        'owners-section',
      ]) {
        await expect.element(section(name)).toBeVisible();
      }

      await expect
        .element(section('description-section'))
        .toHaveTextContent(DATA_PRODUCT.description ?? '');
      await expect
        .element(section('glossary-terms-section'))
        .not.toBeInTheDocument();
    });

    test('edits its description, tags, tier and owners from the overview', async () => {
      const server = await openPanel();

      await editDescription(server, 'Data product description from the domain');
      await editTag(
        server,
        PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '',
        true
      );
      await editTier(server, 'Tier.Tier1');
      await editOwners(server, [USERS[0]]);
    });
  }
);
