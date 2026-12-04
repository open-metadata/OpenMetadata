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
 * The Add Assets picker's quick filters on a data product and on a domain:
 * the "Add-Assets drawer quick filter - behaviour matrix" of
 * playwright/e2e/Pages/DataProductAndSubdomains.spec.ts and Domains.spec.ts.
 * The picker's search and facets are answered from the catalog by evaluating
 * the query it sends (data-products/dataProductPorts.tsx).
 */
import { expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  openDataProduct,
  runAssetDrawerQuickFilterMatrix,
  seededForQuickFilters,
  serveDataProductPorts,
  TIMEOUT,
} from '../data-products/dataProductPorts';
import { DOMAINS } from '../fixtures/domains';
import { renderApp } from '../renderWithApp';
import { serveDomainPages, waitForDomainHeader } from './domainPage';

const drawer = () => page.getByTestId('asset-selection-modal');

/** A data product's Add button opens the picker; a domain's opens a menu first. */
const openPicker = async (button: string, menuItem?: string) => {
  await userEvent.click(page.getByTestId(button));
  if (menuItem) {
    await userEvent.click(
      page.getByRole('menuitem', { name: menuItem, exact: true })
    );
  }

  await expect.element(drawer()).toBeVisible();
  await expect.element(drawer().getByTestId('asset-filters')).toBeVisible();
};

test(
  'a data product’s Add Assets picker filters by type and tier',
  TIMEOUT,
  async () => {
    const assets = seededForQuickFilters();
    const server = await openDataProduct({ catalog: assets.all }, 'assets');

    await runAssetDrawerQuickFilterMatrix(
      server,
      () => openPicker('data-product-details-add-button'),
      assets
    );
  }
);

test(
  'a domain’s Add Assets picker filters by type and tier',
  TIMEOUT,
  async () => {
    const assets = seededForQuickFilters();
    const server = serveDataProductPorts({ catalog: assets.all });
    serveDomainPages([DOMAINS[0]]);
    await renderApp(`/domain/${DOMAINS[0].fullyQualifiedName}/assets`);
    await waitForDomainHeader(DOMAINS[0]);

    await runAssetDrawerQuickFilterMatrix(
      server,
      () => openPicker('domain-details-add-button', 'Assets'),
      assets
    );
  }
);
