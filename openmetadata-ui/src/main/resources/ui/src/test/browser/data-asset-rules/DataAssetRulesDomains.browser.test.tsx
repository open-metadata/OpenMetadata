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
 * The domain parts of playwright/e2e/Features/DataAssetRules{Enabled,Disabled}.spec.ts:
 * a glossary term's domain picker, and the "Data Product Domain Validation"
 * rule on an asset's Data Product picker and on a Data Product's Add Assets
 * picker. The searches are answered like the server: a `query_filter` on
 * `domains.fullyQualifiedName` keeps only that domain's documents.
 *
 * That the server rejects a domain change its rule forbids, and accepts
 * cross-domain products and assets once the rule is off, is DataAssetRulesIT.
 */
import { ToastProvider } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { GlossaryTerm } from '../../../generated/entity/data/glossaryTerm';
import { Table } from '../../../generated/entity/data/table';
import { closeToasts } from '../customize-page/customizePage';
import {
  entityConfig,
  EntityLike,
  header,
  mountEntityPage,
  sentSearches,
  toggleDataProducts,
  toggleDomain,
} from '../entity-matrix/entityMatrix';
import { UNTOUCHED } from '../fixtures/dataAssets';
import { DATA_PRODUCTS, DOMAINS, serveDomains } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import {
  ServedEntityRule,
  serveEntity,
  serveEntityRules,
} from '../fixtures/entityPage';
import { ADMIN } from '../fixtures/personas';
import { makeTable } from '../fixtures/table';
import { glossaryOf, serveGlossaryPage } from '../glossary/glossaryPage';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp, RenderAppOptions } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { ALL_RULES_OFF, ALL_RULES_ON } from './dataAssetRules.contract';

const ref = (
  entity: {
    id: string;
    name: string;
    fullyQualifiedName?: string;
    displayName?: string;
  },
  type: string
) => ({
  id: entity.id,
  type,
  name: entity.name,
  fullyQualifiedName: entity.fullyQualifiedName,
  displayName: entity.displayName,
});

const domainOf = (doc: { domains?: { fullyQualifiedName?: string }[] }) =>
  (doc.domains ?? []).map((d) => d.fullyQualifiedName ?? '');

/** A `query_filter` that names a domain keeps only documents in it. */
const inFilter = (
  doc: { domains?: { fullyQualifiedName?: string }[] },
  filter: string | null
) =>
  !filter?.includes('domains.fullyQualifiedName') ||
  domainOf(doc).some((fqn) => filter.includes(fqn));

const withToasts: RenderAppOptions = {
  wrap: (app) => (
    <>
      <ToastProvider />
      {app}
    </>
  ),
};

afterEach(() => closeToasts());

const dataProductPicker = () => page.getByTestId('drop-down-menu');

const openDataProductPicker = async () => {
  const container = page
    .getByTestId('KnowledgePanel.DataProducts')
    .getByTestId('data-products-container');
  await userEvent.click(
    container
      .getByTestId('add-data-product')
      .or(container.getByTestId('edit-button'))
      .first()
  );

  await expect.element(dataProductPicker()).toBeVisible();
};

/** Serves the product search like the server, filtering by `query_filter`. */
const serveDomainScopedProducts = () => {
  const sent: URLSearchParams[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      if (params.get('index') !== 'dataProduct') {
        return undefined;
      }
      sent.push(params);
      const term = (params.get('q') ?? '').replace(/\*/g, '').toLowerCase();
      const docs = DATA_PRODUCTS.filter(
        (p) =>
          inFilter(p, params.get('query_filter')) &&
          [p.name, p.displayName ?? ''].some((v) =>
            v.toLowerCase().includes(term)
          )
      );

      return HttpResponse.json({
        hits: {
          total: { value: docs.length },
          hits: docs.map((doc) => ({ _source: doc, _id: doc.id })),
        },
        aggregations: {},
      });
    })
  );

  return sent;
};

/** Types `name` into the product picker and waits for that search's answer. */
const searchProducts = async (sent: URLSearchParams[], name: string) => {
  const from = sent.length;
  await userEvent.fill(dataProductPicker().getByTestId('search-input'), name);

  await expect
    .poll(() => sent.slice(from).some((q) => q.get('q')?.includes(name)), {
      timeout: 10_000,
    })
    .toBe(true);
};

const productOption = (product: (typeof DATA_PRODUCTS)[number]) =>
  dataProductPicker().getByTestId(product.fullyQualifiedName ?? '');

const TABLE = entityConfig('Table');

const mountTable = async (
  rules: ServedEntityRule[],
  table: Partial<Table> = {}
) => {
  const mounted = await mountEntityPage(
    { ...TABLE, make: () => ({ ...TABLE.make(), ...table } as EntityLike) },
    ADMIN,
    withToasts,
    rules
  );
  // The Data Product picker keeps its strict domain scope until the rules
  // have loaded; let them land before picking.
  await networkIdle();

  return mounted;
};

describe(
  'Data Product Domain Validation on an asset',
  suiteTimeout(90_000),
  () => {
    test(
      'rule on: the picker offers only Data Products of the asset domain',
      async () => {
        await mountTable(ALL_RULES_ON);
        const sent = serveDomainScopedProducts();
        await toggleDomain(DOMAINS[0]);

        // The picker scopes to the domain the page shows; wait for it.
        await expect
          .element(
            header().getByTestId(`domain-tag-${DOMAINS[0].fullyQualifiedName}`)
          )
          .toBeVisible();

        await openDataProductPicker();

        await searchProducts(sent, DATA_PRODUCTS[0].displayName ?? '');

        await expect.element(productOption(DATA_PRODUCTS[0])).toBeVisible();

        await searchProducts(sent, DATA_PRODUCTS[2].displayName ?? '');

        await expect
          .element(productOption(DATA_PRODUCTS[0]))
          .not.toBeInTheDocument();
        await expect
          .element(productOption(DATA_PRODUCTS[2]))
          .not.toBeInTheDocument();

        for (const query of sent) {
          expect(query.get('query_filter')).toContain(
            DOMAINS[0].fullyQualifiedName
          );
        }
      },
      scaled(120_000)
    );

    test(
      'rule on: a rejected domain change keeps the saved domain, in the header and the picker',
      async () => {
        const { server } = await mountTable(ALL_RULES_ON, {
          domains: [ref(DOMAINS[0], 'domain')],
          dataProducts: [ref(DATA_PRODUCTS[0], 'dataProduct')],
        });
        // The rule fails the move: the product stays in DOMAINS[0]. Shaped like
        // CatalogGenericExceptionMapper's answer to a RuleValidationException.
        const rejected: unknown[] = [];
        worker.use(
          http.patch('/api/v1/tables/:id', async ({ request }) => {
            rejected.push(await request.json());

            return HttpResponse.json(
              {
                code: 400,
                errorType: 'RULE_VIOLATION',
                message:
                  "Rule [Data Product Domain Validation] validation failed: Entity does not satisfy the rule. Rule context: Validates that Data Products assigned to an entity match the entity's domains.",
              },
              { status: 400 }
            );
          })
        );

        await toggleDomain(DOMAINS[1]);

        await expect.poll(() => rejected.length).toBe(1);
        await expect
          .element(page.getByText(/Data Product Domain Validation/).first())
          .toBeVisible();
        await expect
          .element(
            header().getByTestId(`domain-tag-${DOMAINS[0].fullyQualifiedName}`)
          )
          .toBeVisible();
        expect(server.current().domains?.[0].id).toBe(DOMAINS[0].id);

        await userEvent.click(page.getByTestId('add-domain'));
        for (const [domain, selected] of [
          [DOMAINS[0], 'true'],
          [DOMAINS[1], 'false'],
        ] as const) {
          await expect
            .element(page.getByTestId(`tree-node-${domain.fullyQualifiedName}`))
            .toHaveAttribute('data-selected', selected);
        }
      },
      scaled(120_000)
    );

    test(
      'rule off: a Data Product of another domain can be assigned',
      async () => {
        const { server } = await mountTable(ALL_RULES_OFF, {
          domains: [ref(DOMAINS[0], 'domain')],
        });
        const other = DATA_PRODUCTS[2];
        const from = sentSearches().length;
        await toggleDataProducts(server, [other]);

        await expect
          .poll(() => server.current().dataProducts?.map((p) => p.id))
          .toEqual([other.id]);
        await expect
          .element(
            page
              .getByTestId('KnowledgePanel.DataProducts')
              .getByTestId(`data-product-${other.fullyQualifiedName}`)
          )
          .toBeVisible();

        // Not scoped to the asset's domain, so the server lists every product.
        for (const query of sentSearches().slice(from)) {
          expect(query.get('query_filter') ?? '').not.toContain(
            DOMAINS[0].fullyQualifiedName
          );
        }
      },
      scaled(120_000)
    );
  }
);

// Glossary term page

const GLOSSARY = glossaryOf('PW_Rules_Glossary', 41);
const TERM_NAME = 'PW_Rules_Term';
const TERM_FQN = `${GLOSSARY.fullyQualifiedName}.${TERM_NAME}`;

const mountGlossaryTerm = async (rules: ServedEntityRule[]) => {
  serveGlossaryPage([{ glossary: GLOSSARY, terms: [{ name: TERM_NAME }] }]);
  // The term exactly as the glossary fixture serves it, now editable.
  const term = await fetch(
    `/api/v1/glossaryTerms/name/${encodeURIComponent(TERM_FQN)}`
  ).then((res) => res.json() as Promise<GlossaryTerm>);
  const server = serveEntity('glossaryTerms', term);
  serveEntityRules(rules);
  serveDomains();
  renderApp(`/glossary/${encodeURIComponent(TERM_FQN)}`, ADMIN.user);

  await expect
    .element(page.getByTestId('add-domain'), { timeout: scaled(60_000) })
    .toBeVisible();

  return server;
};

/**
 * Picks `domain` in the term's domain picker, opened from Add for the first
 * domain and from the edit button after that; `apply` for the multi-select
 * picker, which stages picks until Update.
 */
const pickTermDomain = async (
  domain: (typeof DOMAINS)[number],
  first: boolean,
  apply: boolean
) => {
  const search = page.getByTestId('domain-selectable-tree-search');
  await userEvent.click(page.getByTestId(first ? 'add-domain' : 'edit-domain'));
  await userEvent.fill(search, domain.name);
  // The search runs 300 ms after typing and replaces the tree with its hits;
  // wait for the other domain to leave so the click lands on the final node.
  for (const other of DOMAINS) {
    if (other !== domain) {
      await expect
        .element(page.getByTestId(`tree-node-${other.fullyQualifiedName}`))
        .not.toBeInTheDocument();
    }
  }
  await userEvent.click(
    page.getByTestId(`tree-node-${domain.fullyQualifiedName}`)
  );
  if (apply) {
    await userEvent.click(
      page
        .getByTestId('domain-selectable-tree-popover')
        .getByTestId('update-btn')
    );
  }

  await expect.element(search).not.toBeInTheDocument();
};

const termDomainChip = (domain: (typeof DOMAINS)[number]) =>
  page.getByTestId(`domain-tag-${domain.fullyQualifiedName}`);

const checkboxes = () =>
  page
    .getByTestId('domain-selectable-tree-popover')
    .elements()
    .flatMap((popover) => [
      ...popover.querySelectorAll('[data-testid^="checkbox-"]'),
    ]);

describe('Glossary term domains', suiteTimeout(90_000), () => {
  test(
    'rules on: one domain, a new pick replacing it',
    async () => {
      const server = await mountGlossaryTerm(ALL_RULES_ON);
      await userEvent.click(page.getByTestId('add-domain'));

      await expect
        .element(page.getByTestId('domain-selectable-tree-search'))
        .toBeVisible();
      expect(checkboxes()).toHaveLength(0);

      await userEvent.keyboard('{Escape}');

      await expect
        .element(page.getByTestId('domain-selectable-tree-search'))
        .not.toBeInTheDocument();

      for (const [i, domain] of DOMAINS.entries()) {
        await pickTermDomain(domain, i === 0, false);

        await expect
          .poll(() => server.current().domains?.map((d) => d.id))
          .toEqual([domain.id]);
        // The next pick opens from the chip the page shows for this answer.
        await expect.element(termDomainChip(domain)).toBeVisible();
      }

      await expect
        .element(
          page.getByTestId(`domain-tag-${DOMAINS[1].fullyQualifiedName}`)
        )
        .toBeVisible();
      await expect
        .element(
          page.getByTestId(`domain-tag-${DOMAINS[0].fullyQualifiedName}`)
        )
        .not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('show-all-domains'))
        .not.toBeInTheDocument();
    },
    scaled(120_000)
  );

  test(
    'rules off: several domains, each pick added',
    async () => {
      const server = await mountGlossaryTerm(ALL_RULES_OFF);
      await userEvent.click(page.getByTestId('add-domain'));

      await expect
        .element(page.getByTestId('domain-selectable-tree-search'))
        .toBeVisible();
      await expect.poll(() => checkboxes().length).toBeGreaterThan(0);

      await userEvent.click(page.getByTestId('close-btn'));

      await expect
        .element(page.getByTestId('domain-selectable-tree-search'))
        .not.toBeInTheDocument();

      for (const [i, domain] of DOMAINS.entries()) {
        await pickTermDomain(domain, i === 0, true);

        await expect
          .poll(() => server.current().domains?.map((d) => d.id))
          .toEqual(DOMAINS.slice(0, i + 1).map((d) => d.id));

        for (const picked of DOMAINS.slice(0, i + 1)) {
          await expect.element(termDomainChip(picked)).toBeVisible();
        }
      }
    },
    scaled(120_000)
  );
});

// A Data Product's Add Assets picker

const [PRODUCT] = DATA_PRODUCTS;

const assetIn = (name: string, domain: (typeof DOMAINS)[number], i: number) =>
  ({
    ...makeTable(UNTOUCHED),
    id: uid('5d1e7a20', i),
    name,
    displayName: name,
    fullyQualifiedName: `pw_database_service.pw_database.pw_schema.${name}`,
    entityType: 'table',
    domains: [ref(domain, 'domain')],
  } as Table & { entityType: string });

const SAME_DOMAIN_TABLE = assetIn('pw_rules_same_domain', DOMAINS[0], 1);
const OTHER_DOMAIN_TABLE = assetIn('pw_rules_other_domain', DOMAINS[1], 2);
const TABLES = [SAME_DOMAIN_TABLE, OTHER_DOMAIN_TABLE];

/**
 * Whether a query filter requires `dataProducts.fullyQualifiedName` (the
 * Assets tab's own listing) rather than excluding it (the picker's).
 */
const requiresProduct = (node: unknown, negated = false): boolean =>
  Boolean(node) &&
  typeof node === 'object' &&
  Object.entries(node as object).some(([key, value]) =>
    key === 'dataProducts.fullyQualifiedName'
      ? !negated
      : requiresProduct(value, negated || key === 'must_not')
  );

/**
 * The Data Product page with its Add Assets picker: every search is answered
 * from the two tables above, filtered by `q` and the `query_filter` domain.
 * Returns the searches and each `assets/add` body.
 */
const mountDataProduct = async (rules: ServedEntityRule[]) => {
  const searches: URLSearchParams[] = [];
  const added: { assets: { id: string }[] }[] = [];
  const inProduct = (doc: Table) =>
    added.some((body) => body.assets.some((asset) => asset.id === doc.id));
  serveEntityRules(rules);
  serveDomains();
  serveEntity('dataProducts', PRODUCT);
  worker.use(
    http.get('/api/v1/dataProducts/name/:fqn/portsView', () => {
      const none = { data: [], paging: { total: 0 } };

      return HttpResponse.json({
        entity: { id: PRODUCT.id, type: 'dataProduct' },
        inputPorts: none,
        outputPorts: none,
      });
    }),
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      searches.push(params);
      const term = (params.get('q') ?? '').replace(/\*/g, '').toLowerCase();
      const filter = params.get('query_filter');
      const ofProduct = filter ? requiresProduct(JSON.parse(filter)) : false;
      const docs = TABLES.filter(
        (doc) =>
          params.get('index') === 'all' &&
          inFilter(doc, filter) &&
          (!ofProduct || inProduct(doc)) &&
          doc.name.includes(term)
      );

      return HttpResponse.json({
        hits: {
          total: { value: docs.length, relation: 'eq' },
          hits: docs.map((doc) => ({
            _index: 'table_search_index',
            _id: doc.id,
            _source: doc,
          })),
        },
        aggregations: {},
      });
    }),
    // Re-read after a save to warn about assets that are output ports: none.
    http.get('/api/v1/dataProducts/name/:fqn/outputPorts', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    ),
    // DataProductResource answers a synchronous BulkOperationResult.
    http.put('/api/v1/dataProducts/:fqn/assets/add', async ({ request }) => {
      added.push((await request.json()) as (typeof added)[number]);

      return HttpResponse.json({
        status: 'success',
        numberOfRowsProcessed: 1,
        numberOfRowsPassed: 1,
        numberOfRowsFailed: 0,
      });
    }),
    // The summary panel the Assets tab opens on its first asset.
    http.get('/api/v1/tables/name/:fqn', ({ params }) =>
      HttpResponse.json(TABLES.find((t) => t.fullyQualifiedName === params.fqn))
    ),
    http.get('/api/v1/lineage/getPaginationInfo', () =>
      HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
    ),
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );
  renderApp(`/dataProduct/${PRODUCT.fullyQualifiedName}`, ADMIN.user);

  await expect
    .element(page.getByTestId('data-product-details-add-button'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return { searches, added };
};

const drawer = () => page.getByTestId('asset-selection-modal');
const card = (asset: Table) =>
  drawer().getByTestId(`table-data-card_${asset.fullyQualifiedName}`);

/** Types `name` into the picker's search and waits for its answer. */
const searchAssets = async (searches: URLSearchParams[], name: string) => {
  const from = searches.length;
  await userEvent.fill(drawer().getByTestId('searchbar'), name);

  await expect
    .poll(() => searches.slice(from).some((q) => q.get('q')?.includes(name)), {
      timeout: 10_000,
    })
    .toBe(true);
};

describe('Data Product Add Assets picker', suiteTimeout(90_000), () => {
  test(
    'rule on: only assets of the Data Product domain are offered',
    async () => {
      const { searches } = await mountDataProduct(ALL_RULES_ON);
      await userEvent.click(
        page.getByTestId('data-product-details-add-button')
      );

      await expect.element(drawer()).toBeVisible();

      await searchAssets(searches, SAME_DOMAIN_TABLE.name);

      await expect.element(card(SAME_DOMAIN_TABLE)).toBeVisible();

      await searchAssets(searches, OTHER_DOMAIN_TABLE.name);

      await expect.element(card(SAME_DOMAIN_TABLE)).not.toBeInTheDocument();
      await expect.element(card(OTHER_DOMAIN_TABLE)).not.toBeInTheDocument();
    },
    scaled(120_000)
  );

  test(
    'rule off: an asset of another domain is offered and added',
    async () => {
      const { searches, added } = await mountDataProduct(ALL_RULES_OFF);
      await userEvent.click(
        page.getByTestId('data-product-details-add-button')
      );
      await searchAssets(searches, OTHER_DOMAIN_TABLE.name);

      await expect.element(card(OTHER_DOMAIN_TABLE)).toBeVisible();

      await userEvent.click(
        card(OTHER_DOMAIN_TABLE).getByTestId('asset-checkbox')
      );
      await userEvent.click(drawer().getByTestId('save-btn'));

      await expect.poll(() => added).toHaveLength(1);
      expect(added[0]).toEqual({
        assets: [
          expect.objectContaining({
            id: OTHER_DOMAIN_TABLE.id,
            type: 'table',
          }),
        ],
      });
      await expect.element(drawer()).not.toBeInTheDocument();
      // The page moves to its Assets tab, which now lists the asset.
      await expect
        .element(
          page.getByTestId(
            `table-data-card_${OTHER_DOMAIN_TABLE.fullyQualifiedName}`
          )
        )
        .toBeVisible();
    },
    scaled(120_000)
  );
});
