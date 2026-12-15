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
 * playwright/e2e/Pages/ServiceListing.spec.ts: a Settings service list filters
 * by service type from its Type column and by name from its search bar. Either
 * one moves the list from the services API to a search of the category's own
 * index, with a query_filter that ORs the picked types and matches the term as
 * a wildcard on name and display name; the rows are what that search returns.
 * Real page; only the network is mocked, with a search that applies the filter
 * to the services it holds. That the index matches a display name is the
 * server's: the spec's display-name test stays in Playwright.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { GlobalSettingOptions } from '../../../constants/GlobalSettings.constants';
import { ADMIN, servePersona } from '../../../test/browser/fixtures/personas';
import { EMPTY_LIST, worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import { renderApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

interface IndexedService {
  id: string;
  name: string;
  displayName?: string;
  fullyQualifiedName: string;
  serviceType: string;
  deleted: boolean;
}

const service = (
  n: number,
  name: string,
  serviceType: string,
  displayName?: string
): IndexedService => ({
  id: `5c1d7e3a-0000-4000-8000-${String(n).padStart(12, '0')}`,
  name,
  displayName,
  fullyQualifiedName: name,
  serviceType,
  deleted: false,
});

const CLICKHOUSE = service(1, 'pw-clickhouse-service', 'Clickhouse');
const MYSQL = service(2, 'pw-mysql-service', 'Mysql');
const NAMED = service(3, 'pw-named-service', 'Mysql', 'pw-display-name');

/** Each Settings service list, the index it searches and a service it holds. */
const LISTS: Array<[GlobalSettingOptions, string, IndexedService]> = [
  [GlobalSettingOptions.DATABASES, 'databaseService', MYSQL],
  [
    GlobalSettingOptions.MESSAGING,
    'messagingService',
    service(11, 'pw-kafka-service', 'Kafka'),
  ],
  [
    GlobalSettingOptions.DASHBOARDS,
    'dashboardService',
    service(12, 'pw-looker-service', 'Looker'),
  ],
  [
    GlobalSettingOptions.PIPELINES,
    'pipelineService',
    service(13, 'pw-airflow-service', 'Airflow'),
  ],
  [
    GlobalSettingOptions.MLMODELS,
    'mlModelService',
    service(14, 'pw-mlflow-service', 'Mlflow'),
  ],
  [
    GlobalSettingOptions.STORAGES,
    'storageService',
    service(15, 'pw-s3-service', 'S3'),
  ],
  [
    GlobalSettingOptions.SEARCH,
    'searchService',
    service(16, 'pw-elastic-service', 'ElasticSearch'),
  ],
  [
    GlobalSettingOptions.APIS,
    'apiService',
    service(17, 'pw-rest-service', 'Rest'),
  ],
  [
    GlobalSettingOptions.DRIVES,
    'driveService',
    service(18, 'pw-drive-service', 'GoogleDrive'),
  ],
  [
    GlobalSettingOptions.METADATA,
    'metadataService',
    service(19, 'pw-amundsen-service', 'Amundsen'),
  ],
];

type Clause = Record<string, unknown>;

/** `*term*` on a keyword field: the value contains the term. */
const wildcardMatches = (pattern: string, value: string) =>
  value.includes(pattern.replace(/^\*|\*$/g, ''));

/** Whether `doc` matches one query clause of the shapes the page sends. */
const matches = (doc: IndexedService, clause: Clause): boolean => {
  if ('bool' in clause) {
    const { must = [], should = [] } = clause.bool as {
      must?: Clause[];
      should?: Clause[];
    };

    return (
      must.every((part) => matches(doc, part)) &&
      (should.length === 0 || should.some((part) => matches(doc, part)))
    );
  }
  if ('term' in clause) {
    const [[field, value]] = Object.entries(clause.term as Clause);

    return doc[field as keyof IndexedService] === value;
  }
  if ('wildcard' in clause) {
    const [[field, pattern]] = Object.entries(clause.wildcard as Clause);

    return wildcardMatches(
      String(pattern),
      String(doc[field.replace('.keyword', '') as keyof IndexedService] ?? '')
    );
  }

  return false;
};

/** Every search the page sent, with its parsed query_filter. */
interface Search {
  index: string;
  filter: Clause;
}

/**
 * The services API (an unfiltered list) and the search, which applies the
 * page's query_filter to the services in the index it names.
 */
const serveServices = (indexed: Record<string, IndexedService[]>) => {
  const searches: Search[] = [];
  servePersona(ADMIN);
  worker.use(
    http.get('/api/v1/services/:category', ({ params }) =>
      HttpResponse.json(
        String(params.category) === 'databaseServices'
          ? {
              data: indexed.databaseService ?? [],
              paging: { total: indexed.databaseService?.length ?? 0 },
            }
          : EMPTY_LIST
      )
    ),
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      const index = url.searchParams.get('index') ?? '';
      const filter = JSON.parse(
        url.searchParams.get('query_filter') ?? '{}'
      ) as { query?: Clause };
      searches.push({ index, filter: filter.query ?? {} });
      const hits = (indexed[index] ?? []).filter((doc) =>
        matches(doc, filter.query ?? { bool: {} })
      );

      return HttpResponse.json({
        hits: {
          total: { value: hits.length, relation: 'eq' },
          hits: hits.map((doc) => ({ _id: doc.id, _source: doc })),
        },
        aggregations: {},
      });
    })
  );

  return searches;
};

const openList = async (option: GlobalSettingOptions) => {
  await renderApp(`/settings/services/${option}`, ADMIN.user);

  await expect
    .element(page.getByTestId('services-container'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

const serviceRow = (name: string) => page.getByTestId(`service-name-${name}`);

const ROW_PREFIX = 'service-name-';

/** The services the list shows, by name. */
const shownRows = () =>
  Array.from(
    document.querySelectorAll(`[data-testid^="${ROW_PREFIX}"]`),
    (row) => row.getAttribute('data-testid')?.slice(ROW_PREFIX.length)
  );

const searchFor = (term: string) =>
  userEvent.fill(
    page.getByTestId('services-container').getByTestId('searchbar'),
    term
  );

/** Picks or unpicks `label` in the Type column filter, which applies it. */
const toggleType = async (label: string) => {
  await userEvent.click(page.getByTestId('filter-icon'));
  const dropdown = page.getByTestId('filter-dropdown');

  await expect.element(dropdown).toBeVisible();

  await userEvent.click(dropdown.getByText(label, { exact: true }));
};

/** The `should` parts of every bool clause in a search's `must`. */
const shouldPartsOf = (search: Search) =>
  ((search.filter.bool as { must?: Clause[] } | undefined)?.must ?? []).flatMap(
    (clause) => (clause.bool as { should?: Clause[] } | undefined)?.should ?? []
  );

/** The type clause and the name clause of a search's query_filter. */
const typesOf = (search: Search) =>
  shouldPartsOf(search)
    .filter((part) => 'term' in part)
    .map((part) => (part.term as { serviceType: string }).serviceType);

const wildcardsOf = (search: Search) =>
  shouldPartsOf(search).filter((part) => 'wildcard' in part);

const lastSearch = (searches: Search[]) => searches[searches.length - 1];

describe('Settings service lists', suiteTimeout(180_000), () => {
  test('the Type filter and the search narrow the databases list together', async () => {
    const searches = serveServices({
      databaseService: [CLICKHOUSE, MYSQL, NAMED],
    });
    await openList(GlobalSettingOptions.DATABASES);

    await expect.element(serviceRow(CLICKHOUSE.name)).toBeVisible();

    await toggleType('Clickhouse');

    await expect.poll(() => searches.length).toBe(1);
    expect(searches[0].index).toBe('databaseService');
    expect(typesOf(searches[0])).toEqual(['Clickhouse']);
    expect(wildcardsOf(searches[0])).toEqual([]);
    await expect.element(serviceRow(MYSQL.name)).not.toBeInTheDocument();
    await expect.element(serviceRow(CLICKHOUSE.name)).toBeVisible();

    await toggleType('Mysql');

    await expect
      .poll(() => typesOf(lastSearch(searches)))
      .toEqual(['Clickhouse', 'Mysql']);
    await expect.element(serviceRow(MYSQL.name)).toBeVisible();

    await searchFor(MYSQL.name);

    await expect
      .poll(() => wildcardsOf(lastSearch(searches)))
      .toContainEqual({ wildcard: { 'name.keyword': `*${MYSQL.name}*` } });
    expect(typesOf(lastSearch(searches))).toEqual(['Clickhouse', 'Mysql']);

    await toggleType('Clickhouse');

    await expect.poll(() => typesOf(lastSearch(searches))).toEqual(['Mysql']);
    expect(wildcardsOf(lastSearch(searches))).toContainEqual({
      wildcard: { 'name.keyword': `*${MYSQL.name}*` },
    });
    await expect.element(serviceRow(MYSQL.name)).toBeVisible();
    await expect.element(serviceRow(CLICKHOUSE.name)).not.toBeInTheDocument();
    await expect.element(serviceRow(NAMED.name)).not.toBeInTheDocument();
  });

  test('the search matches the term as a wildcard on name or display name', async () => {
    const searches = serveServices({
      databaseService: [CLICKHOUSE, MYSQL, NAMED],
    });
    await openList(GlobalSettingOptions.DATABASES);
    await searchFor(MYSQL.name);

    await expect.poll(() => searches.length).toBeGreaterThan(0);

    await networkIdle();

    expect(lastSearch(searches).filter).toEqual({
      bool: {
        must: [
          {
            bool: {
              should: [
                { wildcard: { 'name.keyword': `*${MYSQL.name}*` } },
                { wildcard: { 'displayName.keyword': `*${MYSQL.name}*` } },
              ],
              minimum_should_match: 1,
            },
          },
        ],
      },
    });
    // The unfiltered list also shows MySQL, so wait for it to give way to the
    // search's one row rather than checking MySQL is there.
    await expect.poll(shownRows).toEqual([MYSQL.name]);
  });

  test.each(LISTS)(
    'the %s list searches the %s index',
    async (option, index, held) => {
      // A second service the search term does not match: the Databases list
      // shows it unfiltered, so only a search that applied leaves `held` alone.
      const other = service(99, 'pw-other-service', held.serviceType);
      const searches = serveServices({ [index]: [held, other] });
      await openList(option);
      await searchFor(held.name);

      await expect.poll(() => searches.length).toBeGreaterThan(0);

      await networkIdle();

      expect(searches.map((search) => search.index)).toEqual(
        searches.map(() => index)
      );
      await expect.poll(shownRows).toEqual([held.name]);
    }
  );
});
