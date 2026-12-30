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
 * Tags and glossary terms on a domain and a data product, edited from the
 * page's pickers, and a tag chosen in the Add Domain / Add Sub Domain form's
 * tag suggestion. Each write is checked against what the page sent and what
 * it shows after the round trip.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TagSource } from '../../../generated/type/tagLabel';
import {
  addUpdateRemoveGlossaryTerms,
  addUpdateRemoveTags,
  servePickers,
} from '../entity-matrix/entityMatrix';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  fillDomainForm,
  openDomainDrawer,
  serveDomainPages,
  serveEmptySearch,
  waitForDomainHeader,
} from './domainPage';

const [DOMAIN] = DOMAINS;
const [DATA_PRODUCT] = DATA_PRODUCTS;
const TAG = PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '';

const labels =
  (
    current: () => { tags?: { tagFQN: string; source: TagSource }[] },
    source: TagSource
  ) =>
  () =>
    (current().tags ?? [])
      .filter((t) => t.source === source)
      .map((t) => t.tagFQN);

const body = () => page.getByCSS('body');

/** Picks `TAG` in the form's tag suggestion and closes it. */
const suggestTag = async () => {
  const form = page.getByTestId('add-domain-form');
  await userEvent.click(form.getByTestId('tags-input'));
  await userEvent.fill(page.getByTestId('search-input'), 'Personal');
  await userEvent.click(page.getByTestId(TAG));
  await userEvent.keyboard('{Escape}');

  await expect
    .element(form.getByTestId('filter-chip').getByText('Personal'))
    .toBeVisible();
};

describe(
  'Domain and data product tags and glossary terms',
  suiteTimeout(240_000),
  () => {
    test.each([
      ['domain', 'domains', DOMAIN, `/domain/${DOMAIN.fullyQualifiedName}`],
      [
        'data product',
        'dataProducts',
        DATA_PRODUCT,
        `/dataProduct/${DATA_PRODUCT.fullyQualifiedName}`,
      ],
    ] as const)(
      'a %s’s tags and glossary terms are added, updated and removed',
      async (_, endpoint, entity, url) => {
        serveEmptySearch();
        servePickers();
        const server = serveEntity(endpoint, entity);
        // A data product's ports: none.
        worker.use(
          http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
            HttpResponse.json({
              entity: { id: entity.id, type: 'dataProduct' },
              inputPorts: { data: [], paging: { total: 0 } },
              outputPorts: { data: [], paging: { total: 0 } },
            })
          )
        );
        await renderApp(url);

        await expect
          .element(page.getByTestId('entity-header-name'), {
            timeout: scaled(60_000),
          })
          .toHaveTextContent(entity.name);

        await addUpdateRemoveTags(
          body,
          labels(server.current, TagSource.Classification)
        );
        await addUpdateRemoveGlossaryTerms(
          body,
          labels(server.current, TagSource.Glossary)
        );
      }
    );

    test('a tag picked in the Add Domain form is sent with the new domain', async () => {
      serveEmptySearch();
      servePickers();
      const { writes } = serveDomainPages([DOMAIN]);
      await renderApp('/domain');
      const add = page.getByTestId('add-domain');

      await expect.element(add, { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.click(add);
      await openDomainDrawer('Add Domain');

      await fillDomainForm('PW_Tagged');
      await suggestTag();
      await userEvent.click(page.getByRole('button', { name: 'Save' }));

      await expect
        .element(page.getByTestId('add-domain-form'))
        .not.toBeInTheDocument();

      expect(writes[0].body).toEqual(
        expect.objectContaining({
          name: 'PW_Tagged',
          tags: [expect.objectContaining({ tagFQN: TAG })],
        })
      );
    });

    test('a tag picked in the Add Sub Domain form is sent with the new subdomain', async () => {
      serveEmptySearch();
      servePickers();
      const { writes } = serveDomainPages([DOMAIN]);
      await renderApp(`/domain/${DOMAIN.fullyQualifiedName}`);
      await waitForDomainHeader(DOMAIN);
      await userEvent.click(page.getByTestId('domain-details-add-button'));
      await userEvent.click(
        page.getByRole('menuitem', { name: 'Sub Domains' })
      );
      await openDomainDrawer('Add Sub Domain');

      await fillDomainForm('PW_Tagged_Sub');
      await suggestTag();
      await userEvent.click(page.getByTestId('save-btn'));

      await expect.element(page.getByTestId('PW_Tagged_Sub')).toBeVisible();

      expect(writes[0].body).toEqual(
        expect.objectContaining({
          name: 'PW_Tagged_Sub',
          parent: DOMAIN.fullyQualifiedName,
          tags: [expect.objectContaining({ tagFQN: TAG })],
        })
      );
    });
  }
);
