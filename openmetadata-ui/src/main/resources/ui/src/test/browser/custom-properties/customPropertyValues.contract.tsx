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
 * The per-entity value flows of playwright/e2e/Pages/CustomProperties.spec.ts:
 * set and update custom property values on an entity's Custom Properties tab,
 * and find, search and edit them in the Explore right panel. Real pages, real
 * editors; only the network is mocked. Each step asserts the `extension` the
 * page sends and what it shows after the round trip.
 *
 * One `CustomPropertyValues.<Type>.browser.test.tsx` per entity type calls
 * `describeCustomPropertyValues`, so Vitest runs the types in parallel.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { APICollection } from '../../../generated/entity/data/apiCollection';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import { APIServiceType } from '../../../generated/entity/services/apiService';
import {
  entityConfig,
  EntityLabel,
  EntityLike,
  mountEntityPage,
  PageConfig,
  servePickers,
} from '../entity-matrix/entityMatrix';
import { serviceConfigOf } from '../entity-matrix/serviceEntity.contract';
import {
  customProperty,
  FieldTypeName,
  serveEntityType,
  SPEC_CONFIG,
} from '../fixtures/customProperties';
import { UNTOUCHED } from '../fixtures/dataAssets';
import { DATA_PRODUCTS } from '../fixtures/domains';
import { EntityServer, serveEntity } from '../fixtures/entityPage';
import { serveEmptyLists } from '../fixtures/hierarchy';
import { ADMIN, servePersona } from '../fixtures/personas';
import { serveSearch } from '../fixtures/search';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { expectCardShows, setValue, VALUES } from './customPropertyEditors';

/** Data assets plus the service children whose pages carry custom properties. */
type ValuesLabel =
  | EntityLabel
  | 'Database'
  | 'DatabaseSchema'
  | 'ApiCollection'
  | 'GlossaryTerm'
  | 'DataProduct';

const makeApiCollection = (): APICollection => ({
  ...UNTOUCHED,
  id: '3d4b5c6e-0000-4000-8000-000000000102',
  name: 'pw_collection',
  fullyQualifiedName: 'pw_api_service.pw_collection',
  service: {
    id: '3d4b5c6e-0000-4000-8000-000000000101',
    type: 'apiService',
    name: 'pw_api_service',
    fullyQualifiedName: 'pw_api_service',
  },
  serviceType: APIServiceType.REST,
  domains: [],
  dataProducts: [],
});

/** An API collection's page; it lists its endpoints, none here. */
const API_COLLECTION: PageConfig = {
  url: `/apiCollection/${makeApiCollection().fullyQualifiedName}`,
  endpoint: 'apiCollections',
  make: makeApiCollection,
  serveExtras: () => serveEmptyLists(['/api/v1/apiEndpoints']),
};

const GLOSSARY_TERM = (): GlossaryTerm => ({
  id: '3d4b5c6e-0000-4000-8000-000000000202',
  name: 'pw_term',
  displayName: 'pw_term',
  fullyQualifiedName: 'pw_glossary.pw_term',
  description: 'A term with custom properties',
  glossary: {
    id: '3d4b5c6e-0000-4000-8000-000000000201',
    type: 'glossary',
    name: 'pw_glossary',
    fullyQualifiedName: 'pw_glossary',
  },
  entityStatus: EntityStatus.Approved,
  childrenCount: 0,
});

/**
 * Pages whose header is not `data-assets-header`, so `mountEntityPage`
 * cannot wait on it: they are mounted here and waited on by their name.
 */
const OWN_PAGES: Partial<Record<ValuesLabel, PageConfig>> = {
  GlossaryTerm: {
    url: `/glossary/${GLOSSARY_TERM().fullyQualifiedName}`,
    endpoint: 'glossaryTerms',
    make: GLOSSARY_TERM as () => EntityLike,
    // Its glossary in the list; no sibling terms or relation types.
    serveExtras: () =>
      worker.use(
        http.get('/api/v1/glossaries', () =>
          HttpResponse.json({
            data: [{ ...GLOSSARY_TERM().glossary, description: 'Glossary' }],
            paging: { total: 1 },
          })
        ),
        http.get('/api/v1/glossaryTerms', () => HttpResponse.json(EMPTY_LIST)),
        http.get('/api/v1/relationshipTypes', () =>
          HttpResponse.json(EMPTY_LIST)
        )
      ),
  },
  DataProduct: {
    url: `/dataProduct/${DATA_PRODUCTS[0].fullyQualifiedName}`,
    endpoint: 'dataProducts',
    make: () => DATA_PRODUCTS[0] as EntityLike,
    // Its ports: none.
    serveExtras: () =>
      worker.use(
        http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
          HttpResponse.json({
            entity: { id: DATA_PRODUCTS[0].id, type: 'dataProduct' },
            inputPorts: EMPTY_LIST,
            outputPorts: EMPTY_LIST,
          })
        )
      ),
  },
};

const mountPage = async (label: ValuesLabel, config: PageConfig) => {
  if (!OWN_PAGES[label]) {
    return mountEntityPage(config, ADMIN);
  }
  servePickers();
  const server = serveEntity(config.endpoint, config.make(), {
    ...ADMIN.user,
    type: 'user',
  });
  servePersona(ADMIN, () => server.current());
  config.serveExtras(server);
  await renderApp(config.url, ADMIN.user);

  await expect
    .element(page.getByTestId('entity-header-display-name'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return { server };
};

const configOf = (label: ValuesLabel): PageConfig => {
  const own = OWN_PAGES[label];
  if (own) {
    return own;
  }
  if (label === 'ApiCollection') {
    return API_COLLECTION;
  }

  return label === 'Database' || label === 'DatabaseSchema'
    ? serviceConfigOf(label)
    : entityConfig(label as EntityLabel);
};

/** The entity type each page's custom properties belong to, and its Explore tab. */
const EXPLORE: Partial<
  Record<ValuesLabel, { entityType: string; tab: string }>
> = {
  ApiCollection: { entityType: 'apiCollection', tab: 'apiCollection' },
  Database: { entityType: 'database', tab: 'database' },
  DatabaseSchema: { entityType: 'databaseSchema', tab: 'databaseSchema' },
  Table: { entityType: 'table', tab: 'tables' },
  ApiEndpoint: { entityType: 'apiEndpoint', tab: 'apiEndpoint' },
  StoredProcedure: { entityType: 'storedProcedure', tab: 'storedProcedure' },
  Dashboard: { entityType: 'dashboard', tab: 'dashboards' },
  Pipeline: { entityType: 'pipeline', tab: 'pipelines' },
  Topic: { entityType: 'topic', tab: 'topics' },
  MlModel: { entityType: 'mlmodel', tab: 'mlmodels' },
  Container: { entityType: 'container', tab: 'containers' },
  SearchIndex: { entityType: 'searchIndex', tab: 'searchIndexes' },
  DashboardDataModel: {
    entityType: 'dashboardDataModel',
    tab: 'dashboardDataModel',
  },
  Metric: { entityType: 'metric', tab: 'metric' },
  Chart: { entityType: 'chart', tab: 'charts' },
  GlossaryTerm: { entityType: 'glossaryTerm', tab: 'glossaries' },
  DataProduct: { entityType: 'dataProduct', tab: 'dataProducts' },
};

/** The property of `type` these flows edit, named as the spec names it. */
const propertyFor = (type: FieldTypeName) =>
  customProperty(type, `cp-${type}`, SPEC_CONFIG[type]);

const extensionOf = (server: EntityServer<EntityLike>) =>
  (server.current() as { extension?: Record<string, unknown> }).extension ?? {};

/** References carry extra fields (e.g. `deleted`); everything else is exact. */
const expectSaved = (actual: unknown, saved: unknown) =>
  typeof saved === 'object'
    ? expect(actual).toMatchObject(saved as object)
    : expect(actual).toEqual(saved);

const card = (name: string) => page.getByTestId(`custom-property-${name}-card`);

/** Sets `value` for `type` on its card and checks the PATCH and the card. */
const setOnCard = async (
  server: EntityServer<EntityLike>,
  type: FieldTypeName,
  step: 0 | 1
) => {
  const property = propertyFor(type);
  const { input, saved } = VALUES[type][step];
  const writes = server.patches.length;

  await setValue(card(property.name), property, input);

  await expect.poll(() => server.patches.length).toBe(writes + 1);

  expectSaved(extensionOf(server)[property.name], saved);
  await expectCardShows(card(property.name), type, input);
};

const panel = () => page.getByCSS('.entity-summary-panel-container');
const panelRow = (name: string) =>
  panel().getByTestId(`custom-property-${name}-row`);

/**
 * Describes the value flows for `label`. `types` are set on the tab (all of
 * them for Table, String elsewhere, as in the spec); `updated` are then
 * changed to their second value.
 */
export const describeCustomPropertyValues = (
  label: ValuesLabel,
  types: FieldTypeName[] = ['string'],
  updated: FieldTypeName[] = ['string']
) => {
  const config = configOf(label);
  const { entityType, tab } = EXPLORE[label] ?? { entityType: '', tab: '' };
  const properties = types.map(propertyFor);

  describe(`${label} custom property values`, suiteTimeout(120_000), () => {
    test(`set ${
      types.length > 1 ? 'every type' : types[0]
    }, then update ${updated.join(
      ' and '
    )} on the Custom Properties tab`, async () => {
      serveEntityType(entityType, properties);
      const { server } = await mountPage(label, config);
      await userEvent.click(page.getByTestId('custom_properties'));

      await expect
        .element(page.getByTestId('custom-properties-card'))
        .toBeVisible();

      for (const type of types) {
        await setOnCard(server, type, 0);
      }
      for (const type of updated) {
        await setOnCard(server, type, 1);
      }

      // One card per property, however often its value changed.
      for (const property of properties) {
        expect(
          document.querySelectorAll(
            `[data-testid="custom-property-${property.name}-card"]`
          )
        ).toHaveLength(1);
      }
    });

    test('Explore right panel: lists, searches, names and edits the properties', async () => {
      const [first] = properties;
      serveEntityType(entityType, properties);
      const entity: EntityLike & { fullyQualifiedName?: string } = {
        ...config.make(),
        entityType,
      } as EntityLike;
      const server = serveEntity<EntityLike>(config.endpoint, entity);
      config.serveExtras(server);
      // The page searches `dataAsset` before it settles on the tab's index.
      serveSearch({ [entityType]: [entity], dataAsset: [entity] });
      worker.use(
        // The panel's overview tab: lineage counts and data quality.
        http.get('/api/v1/lineage/getPaginationInfo', () =>
          HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
        ),
        http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
          HttpResponse.json(EMPTY_LIST)
        )
      );
      await renderApp(`/explore/${tab}`);
      const result = page.getByTestId(
        `table-data-card_${entity.fullyQualifiedName}`
      );

      await expect.element(result, { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.click(result);
      await userEvent.click(
        panel().getByRole('tab', { name: /custom propert(y|ies)/i })
      );
      const section = page.getByCSS('.custom-properties-section-container');

      await expect.element(section).toBeVisible();

      for (const property of properties) {
        await expect
          .element(panelRow(property.name).getByTestId('property-name'))
          .toHaveTextContent(property.name);
      }

      const search = section.getByTestId('searchbar');
      await userEvent.fill(search, first.name);

      await expect
        .poll(
          () =>
            section
              .getByTestId('custom-properties-list')
              .getByRole('listitem')
              .all().length
        )
        .toBe(1);

      const { input, saved } =
        VALUES[first.propertyType.name as FieldTypeName][0];
      await setValue(panelRow(first.name), first, input);

      await expect.poll(() => server.patches.length).toBe(1);

      expectSaved(extensionOf(server)[first.name], saved);

      await expect
        .element(panelRow(first.name).getByTestId('property-value'))
        .toHaveTextContent(input);

      await userEvent.clear(search);

      await expect
        .poll(
          () =>
            section
              .getByTestId('custom-properties-list')
              .getByRole('listitem')
              .all().length
        )
        .toBe(properties.length);
    });
  });
};
