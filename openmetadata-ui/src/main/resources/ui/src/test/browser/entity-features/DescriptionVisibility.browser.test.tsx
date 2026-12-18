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
 * A long description on the domain, data product, glossary and glossary term
 * pages, and in a persona's custom tab Description widget on a table: where
 * the page truncates it behind Read more, and where the whole text scrolls
 * into view. Ported from playwright/e2e/Pages/DescriptionVisibility.spec.ts.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { Glossary } from '../../../generated/entity/data/glossary';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import { PageType } from '../../../generated/system/ui/page';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { getDefaultTabs } from '../../../utils/CustomizePage/CustomizePageDispatchUtils';
import {
  PERSONA,
  PERSONA_USER,
  serveDocStore,
} from '../customize-page/customizePage';
import {
  entityConfig,
  mountEntityPage,
  servePickers,
} from '../entity-matrix/entityMatrix';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN } from '../fixtures/personas';
import { ADMIN_USER } from '../fixtures/user';
import { glossaryOf, serveGlossaryPage } from '../glossary/glossaryPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';

const END_TEXT = 'Access is managed through role-based permissions';

/** Thirty paragraphs, the last one ending in END_TEXT: taller than any container. */
const LONG_DESCRIPTION = [
  ...Array.from(
    { length: 30 },
    (_, i) =>
      `<p>Paragraph ${
        i + 1
      }: this description spans many paragraphs and sections.</p>`
  ),
  `<p>${END_TEXT}. Contact the data team for access requests.</p>`,
].join('');

const container = () => page.getByTestId('asset-description-container');
const endText = (scope: Locator) => scope.getByText(END_TEXT);

const searchesNothing = () =>
  worker.use(
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {},
      })
    )
  );

const openDomain = async () => {
  const domain = { ...DOMAINS[0], description: LONG_DESCRIPTION };
  serveEntity('domains', domain);
  searchesNothing();
  await renderWithToasts(`/domain/${domain.fullyQualifiedName}`);

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(domain.name);
  // The description viewer is a lazy chunk; a worker's first mount loads it.
  await expect
    .element(endText(container()), { timeout: scaled(60_000) })
    .toBeInTheDocument();

  await networkIdle();
};

const openDataProduct = async () => {
  const product = { ...DATA_PRODUCTS[0], description: LONG_DESCRIPTION };
  const none = { data: [], paging: { total: 0 } };
  serveEntity('dataProducts', product);
  searchesNothing();
  worker.use(
    http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
      HttpResponse.json({
        entity: { id: product.id, type: 'dataProduct' },
        inputPorts: none,
        outputPorts: none,
      })
    )
  );
  await renderWithToasts(`/dataProduct/${product.fullyQualifiedName}`);

  await expect
    .element(page.getByTestId('entity-header-display-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(product.displayName ?? '');
  // The description viewer is a lazy chunk; a worker's first mount loads it.
  await expect
    .element(container().getByTestId('read-more-button'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();
};

const GLOSSARY: Glossary = {
  ...glossaryOf('PW_Glossary_LongDesc', 301),
  description: LONG_DESCRIPTION,
};

const TERM: GlossaryTerm = {
  id: uid('7c2e3fd1', 1),
  name: 'PW_Term_LongDesc',
  displayName: 'PW_Term_LongDesc',
  fullyQualifiedName: `${GLOSSARY.fullyQualifiedName}.PW_Term_LongDesc`,
  description: LONG_DESCRIPTION,
  entityStatus: EntityStatus.Approved,
  glossary: {
    id: GLOSSARY.id,
    type: 'glossary',
    name: GLOSSARY.name,
    fullyQualifiedName: GLOSSARY.fullyQualifiedName,
  },
  childrenCount: 0,
};

const openGlossaryPage = async (url: string) => {
  servePickers();
  worker.use(
    http.get('/api/v1/system/settings/glossarySettings', () =>
      HttpResponse.json({ config_type: 'glossarySettings', config_value: {} })
    )
  );
  serveGlossaryPage([{ glossary: GLOSSARY, terms: [] }]);
  serveEntity('glossaries', GLOSSARY);
  serveEntity('glossaryTerms', TERM);
  await renderWithToasts(url);

  await expect
    .element(page.getByTestId('entity-header-display-name'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
  // The description viewer is a lazy chunk; a worker's first mount loads it.
  await expect
    .element(container().getByTestId('read-more-button'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();
};

/** Read more shows the end of the text; Read less hides it again. */
const expandThenCollapse = async (scope: Locator) => {
  await expect.element(scope.getByTestId('read-more-button')).toBeVisible();
  await expect.element(endText(scope)).not.toBeInTheDocument();

  await userEvent.click(scope.getByTestId('read-more-button'));
  endText(scope).element().scrollIntoView();

  await expect.element(endText(scope)).toBeInViewport();

  await userEvent.click(scope.getByTestId('read-less-button'));

  await expect.element(endText(scope)).not.toBeInTheDocument();
  await expect.element(scope.getByTestId('read-more-button')).toBeVisible();
};

const PAGES = [
  ['Data Product', openDataProduct],
  [
    'Glossary',
    () => openGlossaryPage(`/glossary/${GLOSSARY.fullyQualifiedName}`),
  ],
  [
    'Glossary Term',
    () => openGlossaryPage(`/glossary/${TERM.fullyQualifiedName}`),
  ],
] as const;

describe('Long description visibility', suiteTimeout(150_000), () => {
  test('Domain: the whole description is in a scrollable container, its end out of view until scrolled to', async () => {
    await openDomain();

    await expect
      .element(container().getByTestId('viewer-container'))
      .toBeVisible();
    await expect
      .element(container().getByTestId('read-more-button'))
      .not.toBeInTheDocument();
    await expect.element(endText(container())).toBeInTheDocument();
    await expect.element(endText(container())).not.toBeInViewport();

    endText(container()).element().scrollIntoView();

    await expect.element(endText(container())).toBeInViewport();
  });

  test('Domain: the description thread button opens the activity feed drawer', async () => {
    await openDomain();
    worker.use(
      // The drawer's composer shows the signed-in user.
      http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER))
    );
    const threads: string[] = [];
    const record = ({ request }: { request: Request }) => {
      const url = new URL(request.url);
      if (url.pathname === '/api/v1/conversations') {
        threads.push(url.searchParams.get('entityLink') ?? '');
      }
    };
    worker.events.on('request:start', record);

    try {
      await userEvent.click(container().getByTestId('description-thread'));
      const drawer = page.getByCSS('.feed-drawer');

      await expect.element(drawer.getByCSS('#thread-panel')).toBeVisible();
      // The drawer lists the threads on the domain's description.
      await expect
        .poll(() => threads)
        .toContain(
          `<#E::domain::${DOMAINS[0].fullyQualifiedName}::description>`
        );

      await userEvent.click(drawer.getByRole('tab', { name: 'Conversations' }));
      await userEvent.click(drawer.getByTestId('closeDrawer'));

      await expect.element(drawer).not.toBeInTheDocument();
    } finally {
      worker.events.removeListener('request:start', record);
    }
  });

  test.each(PAGES)(
    '%s: the description is truncated behind Read more, which shows its end',
    async (_label, open) => {
      await open();

      await expandThenCollapse(container());
    }
  );

  test('a persona’s custom tab Description widget truncates a long table description and expands it', async () => {
    serveDocStore(PERSONA, {
      pages: [
        {
          pageType: PageType.Table,
          tabs: [
            ...getDefaultTabs(PageType.Table),
            {
              id: 'description_tab',
              name: 'Description Tab',
              displayName: 'Description Tab',
              editable: true,
              layout: [
                {
                  i: 'KnowledgePanel.Description-pw',
                  x: 0,
                  y: 0,
                  w: 6,
                  h: 6,
                  static: false,
                },
              ],
            },
          ],
        },
      ],
    });
    useApplicationStore.setState({
      selectedPersona: PERSONA_USER.defaultPersona,
    });
    const table = entityConfig('Table');
    await mountEntityPage(
      {
        ...table,
        make: () => ({ ...table.make(), description: LONG_DESCRIPTION }),
      },
      { ...ADMIN, user: PERSONA_USER }
    );

    await userEvent.click(page.getByRole('tab', { name: 'Description Tab' }));
    const widget = page.getByTestId(/^KnowledgePanel\.Description-/);

    await expandThenCollapse(widget);
  });
});
