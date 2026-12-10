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
 * Explore's Custom Properties quick filter: a popover query builder whose rows start at the entity type, applied to the
 * results through the URL's `customPropertyFilter`. Real page, real query builder; only the network is mocked. The fake
 * search server evaluates each results search's `query_filter` (searchDsl.ts) against tables indexed with
 * `customPropertiesTyped` entries, so a table card shows only when the filter the page sent matches it. That
 * Elasticsearch answers these clauses the same way is CustomPropertySearchIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { Table } from '../../../generated/entity/data/table';
import {
  Explore,
  isResultsSearch,
  openExplore,
  pickOption,
  queryFilterOf,
  serveExplore,
} from '../advanced-search/queryBuilder';
import { matchesQuery } from '../custom-properties/searchDsl';
import {
  customProperty,
  FieldTypeName,
  summaryOf,
} from '../fixtures/customProperties';
import { uid } from '../fixtures/entities';
import { makeTable } from '../fixtures/table';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { suiteTimeout } from '../timeouts';

type Typed = Record<string, unknown>;

const PROPERTIES: [FieldTypeName, string, unknown?][] = [
  ['email', 'data_steward'],
  ['string', 'region'],
  ['integer', 'retentionDays'],
  ['number', 'qualityScore'],
  ['enum', 'tier', { multiSelect: true, values: ['gold', 'silver'] }],
];

const text = (name: string, value: string): Typed => ({
  name,
  stringValue: value,
  textValue: value,
});

/** A table as the search index holds it: its typed custom property entries. */
const indexed = (i: number, name: string, typed: Typed[]) => ({
  ...makeTable({
    id: uid('5a6b7c8d', i),
    name,
    displayName: name,
    fullyQualifiedName: `demo.analytics.finance.${name}`,
    columns: [],
  }),
  entityType: 'table',
  customPropertiesTyped: typed,
});

const REVENUE = indexed(1, 'fct_revenue_daily', [
  text('data_steward', 'alice@brocc.com'),
  text('region', 'emea-west'),
  { name: 'retentionDays', longValue: 120 },
  { name: 'qualityScore', doubleValue: 9.5 },
  { name: 'tier', stringValue: 'gold' },
]);
const CUSTOMER = indexed(2, 'dim_customer', [
  text('data_steward', 'bob@brocc.com'),
  text('region', 'apac'),
  { name: 'retentionDays', longValue: 30 },
  { name: 'qualityScore', doubleValue: 7.25 },
  { name: 'tier', stringValue: 'silver' },
]);
const SESSIONS = indexed(3, 'web_sessions', [
  { name: 'retentionDays', longValue: 90 },
]);
const TABLES = [REVENUE, CUSTOMER, SESSIONS];

/**
 * Explore over TABLES: every results search returns the tables its `query_filter` matches, and the table custom
 * properties feed the builder's fields.
 */
const serve = (): Explore => {
  const explore = serveExplore({
    corpus: { table: TABLES as unknown as Table[] },
    customProperties: {
      table: PROPERTIES.map(([type, name, config]) =>
        summaryOf(
          customProperty(
            type,
            name,
            config as Parameters<typeof customProperty>[2]
          )
        )
      ),
    },
  });
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      explore.searches.push(params);
      const docs = params.has('query_filter')
        ? TABLES.filter((doc) => matchesQuery(queryFilterOf(params), doc))
        : TABLES;

      return HttpResponse.json({
        hits: {
          total: { value: docs.length },
          hits: docs.map((doc) => ({
            _index: params.get('index'),
            _id: doc.id,
            _source: doc,
          })),
        },
        aggregations: {},
      });
    })
  );

  return explore;
};

const trigger = () => page.getByTestId('search-dropdown-extension').first();
const panel = () => page.getByTestId('custom-property-quick-filter');
const rule = (index: number) =>
  panel().getByTestId(`query-builder-rule-${index}`);
const card = (table: { fullyQualifiedName?: string }) =>
  page.getByTestId(`table-data-card_${table.fullyQualifiedName}`);
const urlFilter = () =>
  new URLSearchParams(globalThis.location.search).get('customPropertyFilter');

/** The conjunction hint: plain text inside the popover, so clicking it commits a combobox without changing anything. */
const leave = () =>
  panel().getByText(/All conditions must match|Any condition can match/);

const pick = (control: Locator, label: string, filter = true) =>
  pickOption(control, label, { filter, leave });

const openFilter = async () => {
  await userEvent.click(trigger());

  await expect.element(panel()).toBeVisible();
  await expect.element(panel().getByTestId('query-builder')).toBeVisible();
};

interface Condition {
  entity?: string;
  property: string;
  operator: string;
  /** A text or number value, both bounds of a range, or an enum option to pick. */
  value?: string | number | [number, number] | { option: string };
}

const fillValue = async (index: number, value: Condition['value']) => {
  const cell = rule(index).getByTestId('advanced-search-value');
  if (value === undefined) {
    return;
  }
  if (Array.isArray(value)) {
    const [from, to] = cell.getByTestId('qb-number-input').all();
    await userEvent.fill(from, String(value[0]));
    await userEvent.fill(to, String(value[1]));
  } else if (typeof value === 'object') {
    const multi = cell.getByTestId('advanced-search-value-multiselect');
    await userEvent.fill(multi.getByRole('combobox'), value.option);
    await userEvent.click(
      page.getByRole('option', { name: value.option, exact: true })
    );

    await expect
      .element(
        multi
          .getByTestId('autocomplete-selected-item')
          .filter({ hasText: value.option })
      )
      .toBeVisible();

    await userEvent.click(leave());
  } else if (typeof value === 'number') {
    await userEvent.fill(cell.getByTestId('qb-number-input'), String(value));
  } else {
    const input = cell.getByTestId('advanced-search-value-text');
    await userEvent.fill(input, value);

    await expect.element(input).toHaveValue(value);
  }
};

/** Fills rule `index`: entity type, then property, operator and value. */
const fillCondition = async (
  index: number,
  { entity = 'Table', property, operator, value }: Condition
) => {
  await pick(rule(index).getByTestId('advanced-search-field-select'), entity);
  await pick(
    rule(index).getByTestId('advanced-search-field-select-1'),
    property
  );
  await pick(
    rule(index).getByTestId('advanced-search-operator-select'),
    operator,
    false
  );
  await fillValue(index, value);
};

const addCondition = async (index: number) => {
  await userEvent.click(panel().getByTestId('add-condition-button'));

  await expect.element(rule(index)).toBeVisible();
};

/** Applies the popover and returns the `query_filter` of the results search it triggered. */
const apply = async (explore: Explore) => {
  const from = explore.searches.length;
  await userEvent.click(page.getByTestId('update-btn'));

  await expect.element(panel()).not.toBeInTheDocument();
  await expect
    .poll(() => explore.searches.slice(from).some(isResultsSearch))
    .toBe(true);

  await networkIdle();

  return queryFilterOf(
    explore.searches
      .slice(from)
      .filter(isResultsSearch)
      .at(-1) as URLSearchParams
  );
};

const expectResults = async (shown: typeof TABLES) => {
  for (const table of TABLES) {
    if (shown.includes(table)) {
      await expect.element(card(table)).toBeVisible();
    } else {
      await expect.element(card(table)).not.toBeInTheDocument();
    }
  }
};

describe(
  'Explore Custom Properties quick filter',
  suiteTimeout(180_000),
  () => {
    test('opens on entity type and property, with no Custom Properties field control', async () => {
      serve();
      await openExplore('/explore/tables');
      await openFilter();

      // The root `extension` level is hidden: the first control offers the entity types.
      await pick(rule(0).getByTestId('advanced-search-field-select'), 'Table');

      await expect
        .element(rule(0).getByTestId('advanced-search-field-select-1'))
        .toBeVisible();
      await expect
        .element(panel().getByText('Custom Properties', { exact: true }))
        .not.toBeInTheDocument();
      await expect
        .element(panel().getByTestId('add-condition-button'))
        .toHaveTextContent('Add New Field');
    });

    test.each<{ title: string; condition: Condition; shown: typeof TABLES }>([
      {
        title: 'an email Is',
        condition: {
          property: 'data_steward',
          operator: 'Is',
          value: 'alice@brocc.com',
        },
        shown: [REVENUE],
      },
      {
        title: 'a string Contains',
        condition: { property: 'region', operator: 'Contains', value: 'emea' },
        shown: [REVENUE],
      },
      {
        title: 'an integer Between',
        condition: {
          property: 'retentionDays',
          operator: 'Between',
          value: [60, 100],
        },
        shown: [SESSIONS],
      },
      {
        title: 'a number Is',
        condition: { property: 'qualityScore', operator: 'Is', value: 7.25 },
        shown: [CUSTOMER],
      },
      {
        title: 'an enum Contains',
        condition: {
          property: 'tier',
          operator: 'Contains',
          value: { option: 'silver' },
        },
        shown: [CUSTOMER],
      },
      {
        title: 'a property Is Set',
        condition: { property: 'data_steward', operator: 'Is Set' },
        shown: [REVENUE, CUSTOMER],
      },
      {
        title: 'a property Is Not Set',
        condition: { property: 'data_steward', operator: 'Is Not Set' },
        shown: [SESSIONS],
      },
    ])('$title narrows the results', async ({ condition, shown }) => {
      const explore = serve();
      await openExplore('/explore/tables');
      await openFilter();
      await fillCondition(0, condition);
      const filter = await apply(explore);

      expect(JSON.stringify(filter)).toContain(
        `"customPropertiesTyped.name":"${condition.property}"`
      );
      expect(urlFilter()).not.toBeNull();

      await expectResults(shown);
    });

    test('AND keeps only tables matching every condition', async () => {
      const explore = serve();
      await openExplore('/explore/tables');
      await openFilter();
      await fillCondition(0, {
        property: 'retentionDays',
        operator: 'Between',
        value: [25, 150],
      });
      await addCondition(1);
      await fillCondition(1, {
        property: 'region',
        operator: 'Contains',
        value: 'apac',
      });
      await apply(explore);

      await expectResults([CUSTOMER]);

      // The browse tree's count search (sourceless, over every data asset) counts within the same filter.
      await expect
        .poll(() =>
          explore.searches.some(
            (params) =>
              params.get('index') === 'dataAsset' &&
              params.get('fetch_source') === 'false' &&
              params.get('query_filter')?.includes('customPropertiesTyped')
          )
        )
        .toBe(true);
    });

    test('OR keeps tables matching any condition', async () => {
      const explore = serve();
      await openExplore('/explore/tables');
      await openFilter();
      await fillCondition(0, {
        property: 'data_steward',
        operator: 'Is',
        value: 'alice@brocc.com',
      });
      await addCondition(1);
      await fillCondition(1, {
        property: 'retentionDays',
        operator: 'Is',
        value: 90,
      });
      await userEvent.click(
        panel().getByTestId('advanced-search-conjunction-or')
      );

      await expect
        .element(panel().getByText('Any condition can match'))
        .toBeVisible();

      const filter = await apply(explore);

      expect(JSON.stringify(filter)).toContain('"should"');

      await expectResults([REVENUE, SESSIONS]);

      await openFilter();

      // Both conditions and the "any" match come back from the URL.
      await expect.element(rule(1)).toBeVisible();
      await expect
        .element(panel().getByText('Any condition can match'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('update-btn'))
        .toHaveTextContent('Apply (2)');
    });

    test('Apply stays disabled while a condition is unfinished', async () => {
      serve();
      await openExplore('/explore/tables');
      await openFilter();
      await fillCondition(0, {
        property: 'data_steward',
        operator: 'Is',
        value: 'alice@brocc.com',
      });

      await expect.element(page.getByTestId('update-btn')).toBeEnabled();

      await addCondition(1);
      await pick(rule(1).getByTestId('advanced-search-field-select'), 'Table');
      await pick(
        rule(1).getByTestId('advanced-search-field-select-1'),
        'region'
      );

      await expect.element(page.getByTestId('update-btn')).toBeDisabled();
    });

    test('a filter matching nothing shows the adjust-filter empty state', async () => {
      const explore = serve();
      await openExplore('/explore/tables');
      await openFilter();
      await fillCondition(0, {
        property: 'data_steward',
        operator: 'Is',
        value: 'nobody@brocc.com',
      });
      await apply(explore);

      await expect.element(page.getByTestId('no-search-results')).toBeVisible();
    });

    test('three conditions combine, and removing one widens the results', async () => {
      const explore = serve();
      await openExplore('/explore/tables');
      await openFilter();
      await fillCondition(0, {
        property: 'data_steward',
        operator: 'Is Set',
      });
      await addCondition(1);
      await fillCondition(1, {
        property: 'qualityScore',
        operator: 'Between',
        value: [7, 10],
      });
      await addCondition(2);
      await fillCondition(2, {
        property: 'tier',
        operator: 'Contains',
        value: { option: 'gold' },
      });

      await expect
        .element(page.getByTestId('update-btn'))
        .toHaveTextContent('Apply (3)');

      await apply(explore);

      await expectResults([REVENUE]);

      await openFilter();

      // Each saved condition comes back from the URL.
      await expect.element(rule(2)).toBeVisible();
      await expect
        .element(page.getByTestId('update-btn'))
        .toHaveTextContent('Apply (3)');

      await userEvent.click(rule(2).getByTestId('delete-condition-button'));

      await expect.element(rule(2)).not.toBeInTheDocument();

      await apply(explore);

      await expectResults([REVENUE, CUSTOMER]);
    });

    test('a filter survives a remount at the same URL and reopens with its condition', async () => {
      const explore = serve();
      const screen = await openExplore('/explore/tables');
      await openFilter();
      await fillCondition(0, {
        property: 'data_steward',
        operator: 'Is',
        value: 'bob@brocc.com',
      });
      await apply(explore);
      const url = globalThis.location.pathname + globalThis.location.search;
      await screen.unmount();

      await openExplore(url);

      await expectResults([CUSTOMER]);

      await openFilter();

      await expect
        .element(
          rule(0)
            .getByTestId('advanced-search-field-select-1')
            .getByRole('combobox')
        )
        .toHaveValue('data_steward');
      await expect
        .element(rule(0).getByTestId('advanced-search-value-text'))
        .toHaveValue('bob@brocc.com');
    });

    test('Clear all removes the filter and brings every table back', async () => {
      const explore = serve();
      await openExplore('/explore/tables');
      await openFilter();
      await fillCondition(0, {
        property: 'region',
        operator: 'Contains',
        value: 'emea',
      });
      await apply(explore);

      await expectResults([REVENUE]);

      await openFilter();
      await userEvent.click(page.getByTestId('clear-filter-btn'));

      await expect.element(panel()).not.toBeInTheDocument();
      await expect.poll(urlFilter).toBeNull();

      await expectResults(TABLES);
    });

    test('shows the applied filter below the filters, edits it in the popover and clears it', async () => {
      const explore = serve();
      await openExplore('/explore/tables');
      await openFilter();
      await fillCondition(0, {
        property: 'region',
        operator: 'Contains',
        value: 'emea',
      });
      await apply(explore);
      const strip = page.getByTestId('custom-property-filter-container');

      await expect.element(strip).toHaveTextContent('Custom Properties');
      await expect
        .element(page.getByTestId('custom-property-filter-text'))
        .toHaveTextContent(/region.*emea/);

      await userEvent.click(page.getByTestId('custom-property-filter-btn'));

      await expect.element(panel()).toBeVisible();
      await expect
        .element(rule(0).getByTestId('advanced-search-value-text'))
        .toHaveValue('emea');

      await userEvent.click(page.getByTestId('close-btn'));
      await userEvent.click(page.getByTestId('custom-property-clear-btn'));

      await expect.poll(urlFilter).toBeNull();
      await expect.element(strip).not.toBeInTheDocument();

      await expectResults(TABLES);
    });

    test('Cancel discards the draft and leaves the results alone', async () => {
      const explore = serve();
      await openExplore('/explore/tables');
      await networkIdle();
      const searches = explore.searches.length;
      await openFilter();
      await fillCondition(0, {
        property: 'data_steward',
        operator: 'Is',
        value: 'alice@brocc.com',
      });
      await userEvent.click(page.getByTestId('close-btn'));

      await expect.element(panel()).not.toBeInTheDocument();

      await networkIdle();

      expect(urlFilter()).toBeNull();
      expect(explore.searches.slice(searches).some(isResultsSearch)).toBe(
        false
      );

      await expectResults(TABLES);
    });
  }
);
