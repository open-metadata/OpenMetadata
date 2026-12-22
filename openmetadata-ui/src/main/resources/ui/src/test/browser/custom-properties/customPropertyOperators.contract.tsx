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
 * The "Dashboard CP Advanced Search" operator matrix of
 * playwright/e2e/Pages/CustomProperties.spec.ts: for each property type, each
 * operator either finds the dashboard carrying the value or leaves it out.
 * The page builds the query; a fake search server evaluates it (searchDsl.ts)
 * against the dashboard indexed as SearchIndexUtils.buildTypedPropertyEntries
 * writes it. That Elasticsearch answers the same queries the same way is
 * CustomPropertySearchIT's job: it replays operator-queries.json, and each
 * step here asserts the page sent exactly the recorded query, so the two
 * cannot drift. When the query builder changes on purpose, copy the filter a
 * failing step prints into that step's `queryFilter` in the JSON.
 *
 * One `CustomPropertyAdvancedSearch.Operators.<Group>.browser.test.tsx` per
 * group of types calls `describeOperators`, so Vitest runs them in parallel.
 */
import { http, HttpResponse } from 'msw';
// The queries CustomPropertySearchIT replays against Elasticsearch.
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import recorded from '../../../../../../../../../openmetadata-integration-tests/src/test/resources/custom-property-search/operator-queries.json';
import {
  applyAdvancedSearch,
  clearAdvancedSearch,
  Explore,
  modal,
  openAdvancedSearch,
  openExplore,
  pickField,
  pickOperator,
  pickOption,
  queryFilterOf,
  rule,
  serveExplore,
} from '../advanced-search/queryBuilder';
import {
  customProperty,
  FieldTypeName,
  summaryOf,
} from '../fixtures/customProperties';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { suiteTimeout } from '../timeouts';
import { matchesQuery } from './searchDsl';

type Value = string | number | { start: string | number; end: string | number };

interface Step {
  operator: string;
  value?: Value;
  /** Whether the dashboard is in the results. */
  found: boolean;
}

interface Case {
  title: string;
  type: FieldTypeName;
  config?: Parameters<typeof customProperty>[2];
  /** The `customPropertiesTyped` entries the server indexes for the value. */
  typed: Record<string, unknown>[];
  /** The field the rule picks below the property, for compound types. */
  sub?: string;
  steps: Step[];
}

const NAME = 'cpSearch';
const TOPIC = {
  id: '4e5f6a7b-0000-4000-8000-000000000201',
  name: 'pw_orders_topic',
  displayName: 'PwOrdersTopic',
  fullyQualifiedName: 'pw_kafka.pw_orders_topic',
  entityType: 'topic',
};

const TOPIC_2 = {
  ...TOPIC,
  id: '4e5f6a7b-0000-4000-8000-000000000202',
  name: 'pw_payments_topic',
  displayName: 'PwPaymentsTopic',
  fullyQualifiedName: 'pw_kafka.pw_payments_topic',
};

/** What the server indexes for a reference: one entry per referenced entity. */
const reference = (topic: typeof TOPIC) => ({
  refId: topic.id,
  refType: 'topic',
  refName: topic.name,
  refFqn: topic.fullyQualifiedName,
  stringValue: topic.displayName,
});

const typed = (values: Record<string, unknown>, name = NAME) => ({
  name,
  ...values,
});
const text = (value: string, name = NAME) =>
  typed({ stringValue: value, textValue: value }, name);

const nulls: Step[] = [
  { operator: 'Is null', found: false },
  { operator: 'Is not null', found: true },
];

const textOperators = (value: string, partial: string): Step[] => [
  { operator: '==', value, found: true },
  { operator: '!=', value, found: false },
  { operator: 'Contains', value: partial, found: true },
  { operator: 'Not contains', value, found: false },
  ...nulls,
];

const tableColumn = (column: string, value: string, partial: string): Case => ({
  title: `Table CP - ${column} column`,
  type: 'table-cp',
  config: { columns: ['Sr No', 'Name', 'Role'] },
  typed: [
    ['Sr No', '1'],
    ['Name', 'User1'],
    ['Role', 'Admin'],
    ['Sr No', '2'],
    ['Name', 'User2'],
    ['Role', 'Data Steward'],
  ].map(([c, v]) => text(v, `${NAME}.rows.${c}`)),
  sub: ` - ${column}`,
  steps: textOperators(value, partial),
});

export const CASES: Case[] = [
  {
    title: 'String',
    type: 'string',
    typed: [text('gsdgfsdg')],
    steps: textOperators('gsdgfsdg', 'gsd'),
  },
  {
    title: 'String with a numeric-like value',
    type: 'string',
    typed: [text('100')],
    steps: textOperators('100', '10'),
  },
  {
    title: 'Email',
    type: 'email',
    typed: [text('admin@open-metadata.org')],
    steps: textOperators('admin@open-metadata.org', 'open-metadata'),
  },
  {
    title: 'Markdown',
    type: 'markdown',
    typed: [text('<p>HEre</p><p>new desc</p>')],
    steps: [
      { operator: 'Contains', value: 'HEre', found: true },
      { operator: 'Not contains', value: 'HEre', found: false },
      ...nulls,
    ],
  },
  {
    title: 'SQL Query',
    type: 'sqlQuery',
    typed: [text('Select * from TABLE')],
    steps: [{ operator: 'Contains', value: 'Select', found: true }, ...nulls],
  },
  {
    title: 'Duration',
    type: 'duration',
    typed: [text('P1Y3M4D1H3M4S')],
    steps: [
      { operator: '==', value: 'P1Y3M4D1H3M4S', found: true },
      { operator: 'Contains', value: 'P1Y', found: true },
      ...nulls,
    ],
  },
  {
    title: 'Time',
    type: 'time-cp',
    config: 'HH:mm:ss',
    typed: [typed({ stringValue: '05:04:04' })],
    steps: [
      { operator: '==', value: '05:04:04', found: true },
      { operator: 'Contains', value: '5:04:0', found: true },
      ...nulls,
    ],
  },
  {
    title: 'Integer',
    type: 'integer',
    typed: [typed({ longValue: 65 })],
    steps: [
      { operator: '==', value: 65, found: true },
      { operator: '!=', value: 65, found: false },
      { operator: 'Between', value: { start: 60, end: 70 }, found: true },
      { operator: 'Not between', value: { start: 60, end: 70 }, found: false },
      ...nulls,
    ],
  },
  {
    title: 'Number',
    type: 'number',
    typed: [typed({ doubleValue: 55.7 })],
    steps: [
      { operator: '==', value: 55.7, found: true },
      { operator: '!=', value: 55.7, found: false },
      { operator: 'Between', value: { start: 50, end: 60 }, found: true },
      ...nulls,
    ],
  },
  {
    title: 'Timestamp',
    type: 'timestamp',
    typed: [typed({ longValue: 1358694736345 })],
    steps: [
      { operator: '==', value: 1358694736345, found: true },
      { operator: '!=', value: 1358694736345, found: false },
      ...nulls,
    ],
  },
  {
    title: 'Date',
    type: 'date-cp',
    config: 'dd-MM-yyyy',
    typed: [typed({ stringValue: '19-12-2025' })],
    steps: [
      { operator: '==', value: '2025-12-19', found: true },
      { operator: '!=', value: '2025-12-19', found: false },
      {
        operator: 'Between',
        value: { start: '2025-12-01', end: '2025-12-31' },
        found: true,
      },
      {
        operator: 'Not between',
        value: { start: '2025-12-01', end: '2025-12-31' },
        found: false,
      },
      ...nulls,
    ],
  },
  {
    title: 'DateTime',
    type: 'dateTime-cp',
    config: 'dd-MM-yyyy HH:mm:ss',
    typed: [typed({ stringValue: '12-12-2025 21:56:40' })],
    steps: [
      { operator: '==', value: '2025-12-12T21:56:40', found: true },
      { operator: '!=', value: '2025-12-12T21:56:40', found: false },
      {
        operator: 'Between',
        value: { start: '2025-12-01T00:00:00', end: '2025-12-31T23:59:59' },
        found: true,
      },
      {
        operator: 'Not between',
        value: { start: '2025-12-01T00:00:00', end: '2025-12-31T23:59:59' },
        found: false,
      },
      ...nulls,
    ],
  },
  {
    title: 'Enum',
    type: 'enum',
    config: { multiSelect: true, values: ['Option 1', 'Option 2'] },
    typed: [typed({ stringValue: 'Option 1' })],
    steps: [
      { operator: 'Equals', value: 'Option 1', found: true },
      { operator: 'Contains', value: 'Option 1', found: true },
      { operator: 'Not equals', value: 'Option 1', found: false },
      { operator: 'Not contains', value: 'Option 1', found: false },
      ...nulls,
    ],
  },
  {
    title: 'Entity Reference',
    type: 'entityReference',
    config: ['topic'],
    typed: [typed(reference(TOPIC))],
    steps: [
      { operator: '==', value: TOPIC.displayName, found: true },
      { operator: '!=', value: TOPIC.displayName, found: false },
      { operator: 'Contains', value: 'wOrd', found: true },
      { operator: 'Not contains', value: 'wOrd', found: false },
      { operator: 'Regular Expression', value: 'Pw.*rs.*', found: true },
      ...nulls,
    ],
  },
  {
    title: 'Entity Reference List',
    type: 'entityReferenceList',
    config: ['topic'],
    typed: [typed(reference(TOPIC)), typed(reference(TOPIC_2))],
    steps: [
      { operator: '==', value: TOPIC.displayName, found: true },
      { operator: '==', value: TOPIC_2.displayName, found: true },
      { operator: '!=', value: TOPIC_2.displayName, found: false },
      { operator: 'Contains', value: 'wOrd', found: true },
      { operator: 'Not contains', value: 'wOrd', found: false },
      { operator: 'Regular Expression', value: 'Pw.*rs.*', found: true },
      ...nulls,
    ],
  },
  {
    title: 'Time Interval end',
    type: 'timeInterval',
    typed: [typed({ start: 5555555555555, end: 3435345345359 })],
    sub: ' (End)',
    steps: [
      { operator: '==', value: 3435345345359, found: true },
      { operator: '!=', value: 3435345345359, found: false },
      {
        operator: 'Not between',
        value: { start: 3435345345357, end: 3435345345363 },
        found: false,
      },
      { operator: 'Is not null', found: true },
      { operator: 'Is null', found: false },
    ],
  },
  {
    title: 'Time Interval start',
    type: 'timeInterval',
    typed: [typed({ start: 5555555555555, end: 3435345345359 })],
    sub: ' (Start)',
    steps: [
      { operator: '==', value: 5555555555555, found: true },
      { operator: '!=', value: 5555555555555, found: false },
      {
        operator: 'Not between',
        value: { start: 5555555555553, end: 5555555555559 },
        found: false,
      },
      { operator: 'Is not null', found: true },
      { operator: 'Is null', found: false },
    ],
  },
  {
    title: 'Hyperlink URL and display text',
    type: 'hyperlink-cp',
    typed: [
      text('https://open-metadata.org', `${NAME}.url`),
      text('Test Link', `${NAME}.displayText`),
    ],
    sub: ' URL',
    steps: textOperators('https://open-metadata.org', 'open-metadata'),
  },
  {
    title: 'Hyperlink display text',
    type: 'hyperlink-cp',
    typed: [
      text('https://open-metadata.org', `${NAME}.url`),
      text('Test Link', `${NAME}.displayText`),
    ],
    sub: ' Display Text',
    steps: textOperators('Test Link', 'Test'),
  },
  tableColumn('Name', 'User1', 'User'),
  tableColumn('Role', 'Admin', 'Adm'),
  tableColumn('Sr No', '1', '1'),
];

const dashboardWith = (typedEntries: Record<string, unknown>[]) => ({
  id: '4e5f6a7b-0000-4000-8000-000000000101',
  name: 'pw_sales_dashboard',
  displayName: 'pw_sales_dashboard',
  fullyQualifiedName: 'pw_looker.pw_sales_dashboard',
  entityType: 'dashboard',
  service: {
    id: '4e5f6a7b-0000-4000-8000-000000000100',
    type: 'dashboardService',
    name: 'pw_looker',
  },
  customPropertiesTyped: typedEntries,
});

/** The dashboard, when the search has no filter or its filter matches it. */
const resultsOf = (
  params: URLSearchParams,
  dashboard: Record<string, unknown>
) =>
  !params.has('query_filter') || matchesQuery(queryFilterOf(params), dashboard)
    ? [dashboard]
    : [];

/**
 * Explore with one dashboard: a results search returns it only when its
 * `query_filter` matches the indexed document.
 */
const serve = (c: Case): Explore => {
  const dashboard = dashboardWith(c.typed);
  const explore = serveExplore({
    // An entity reference's picker suggests display names from an aggregation.
    values: [TOPIC.displayName, TOPIC_2.displayName],
    customProperties: {
      dashboard: [summaryOf(customProperty(c.type, NAME, c.config))],
    },
  });
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      explore.searches.push(params);
      const index = params.get('index') ?? '';
      const docs = index.startsWith('topic')
        ? [TOPIC]
        : resultsOf(params, dashboard);

      return HttpResponse.json({
        hits: {
          total: { value: docs.length },
          hits: docs.map((doc) => ({
            _index: index,
            _id: doc.id,
            _source: doc,
          })),
        },
        aggregations: {},
      });
    }),
    http.get('/api/v1/dashboards/name/:fqn', () => HttpResponse.json(dashboard))
  );

  return explore;
};

const valueCell = () => rule(0).getByTestId('advanced-search-value');

/** Date inputs take their value through the native setter, as a user's picker does. */
const setInput = async (input: HTMLInputElement, value: string | number) => {
  if (input.type.startsWith('date')) {
    Object.getOwnPropertyDescriptor(
      HTMLInputElement.prototype,
      'value'
    )?.set?.call(input, String(value));
    input.dispatchEvent(new Event('input', { bubbles: true }));
    input.dispatchEvent(new Event('change', { bubbles: true }));
  } else {
    await userEvent.fill(input, String(value));
  }
};

const multi = () =>
  valueCell().getByTestId('advanced-search-value-multiselect');

/** Picks `value` in a multiselect and confirms its chip. */
const pickMany = async (value: string) => {
  await userEvent.fill(multi().getByRole('combobox'), value);
  await userEvent.click(page.getByRole('option', { name: value, exact: true }));

  await expect
    .element(
      multi()
        .getByTestId('autocomplete-selected-item')
        .filter({ hasText: value })
    )
    .toBeVisible();

  // Leave no popup open over Apply.
  await userEvent.click(
    modal().getByRole('heading', { includeHidden: true }).first()
  );
};

const fillValue = async (step: Step) => {
  if (step.value === undefined) {
    return;
  }
  const inputs = valueCell().getByCSS('input').elements() as HTMLInputElement[];
  if (typeof step.value === 'object') {
    await setInput(inputs[0], step.value.start);
    await setInput(inputs[inputs.length - 1], step.value.end);
  } else if (multi().query()) {
    await pickMany(String(step.value));
  } else if (valueCell().getByRole('combobox').query()) {
    await pickOption(valueCell(), String(step.value));
  } else {
    await setInput(inputs[0], step.value);
  }
};

const card = () =>
  page.getByTestId('table-data-card_pw_looker.pw_sales_dashboard');

export const describeOperators = (titles: string[]) =>
  describe(
    'Dashboard custom properties in advanced search',
    suiteTimeout(300_000),
    () => {
      test.each(CASES.filter((c) => titles.includes(c.title)))(
        '$title: each operator finds or leaves out the dashboard',
        async (c) => {
          const explore = serve(c);
          await openExplore();

          const recordedSteps =
            recorded.find((r) => r.title === c.title)?.steps ?? [];

          expect(
            recordedSteps.map(({ operator, value, found }) => ({
              operator,
              value: value ?? null,
              found,
            })),
            `operator-queries.json steps for ${c.title}`
          ).toEqual(
            c.steps.map(({ operator, value, found }) => ({
              operator,
              value: value ?? null,
              found,
            }))
          );

          for (const [i, step] of c.steps.entries()) {
            await openAdvancedSearch();
            await pickField(0, [
              'Custom Properties',
              'Dashboard',
              `${NAME}${c.sub ?? ''}`,
            ]);
            await pickOperator(0, step.operator);
            await fillValue(step);
            const filter = await applyAdvancedSearch(explore);
            await networkIdle();

            if (step.found) {
              await expect.element(card()).toBeVisible();
            } else {
              expect(
                card().query(),
                `${step.operator} ${step.value ?? ''}`
              ).toBeNull();
            }

            expect(
              filter,
              `${c.title} ${step.operator}: the query CustomPropertySearchIT replays`
            ).toEqual(recordedSteps[i].queryFilter);

            await clearAdvancedSearch();
          }
        }
      );
    }
  );
