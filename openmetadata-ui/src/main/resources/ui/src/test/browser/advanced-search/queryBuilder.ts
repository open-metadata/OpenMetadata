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
 * User-level steps on the Explore page's advanced search modal (the
 * react-awesome-query-builder canvas), shared by the advanced search and
 * custom property browser tests. Each step confirms its own effect.
 */
import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { EntityStatus } from '../../../generated/entity/data/searchIndex';
import { User } from '../../../generated/entity/teams/user';
import '../entity-matrix/entityMatrix';
import { SearchCorpus, serveSearch, TermsBucket } from '../fixtures/search';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp, RenderAppOptions } from '../renderWithApp';
import { scaled } from '../timeouts';

export const modal = () => page.getByTestId('advanced-search-modal');
export const rule = (index: number) =>
  page.getByTestId(`query-builder-rule-${index}`);

/** Opens the modal from the Explore toolbar's Tools menu. */
export const openAdvancedSearch = async () => {
  await userEvent.click(page.getByRole('button', { name: 'Tools' }));
  await userEvent.click(
    page.getByRole('menuitemradio', { name: 'Advanced Search' })
  );

  await expect.element(modal()).toBeVisible();
};

/**
 * Whether the combobox's popup is open. Options are always looked up afresh
 * rather than inside the listbox the popup had a moment ago: it can re-open
 * under a click with a new id, and a locator pinned to the old id never
 * matches again.
 */
const isOpen = (input: Locator) =>
  input.element().getAttribute('aria-expanded') === 'true';

/** The modal's title: clicking it commits a combobox and closes its popup. */
const modalTitle = () =>
  modal().getByRole('heading', { includeHidden: true }).first();

/**
 * One attempt of `pickOption`: choose `label`, then leave the box. Returns
 * false when the popup never opened, so nothing was picked.
 */
const chooseOption = async (
  control: Locator,
  label: string,
  filter: boolean,
  leave: () => Locator
): Promise<boolean> => {
  const input = control.getByRole('combobox');

  if (filter) {
    await userEvent.fill(input, label);
  } else {
    await userEvent.click(input);
  }
  // ArrowDown opens the popup, or moves focus inside it when it is already
  // open; unlike the "Show options" toggle it can never close it.
  await userEvent.keyboard('{ArrowDown}');

  // A popup that never opens is a missed pick: report it, so pickOption
  // retries instead of failing here. Leave the box first so it reverts to its
  // committed value; typed filter text is not a pick.
  try {
    await expect.poll(() => isOpen(input)).toBe(true);
  } catch {
    await userEvent.click(leave());

    return false;
  }

  // Resolved at click time, so a popup that re-opens mid-click is followed.
  await userEvent.click(page.getByRole('option', { name: label, exact: true }));

  // Leave the box (click the dialog title): it then commits, showing the
  // option the rule holds rather than the text typed to filter the list, and
  // its popup can no longer cover the next control.
  await userEvent.click(leave());

  await expect.poll(() => isOpen(input)).toBe(false);

  return true;
};

/**
 * Picks `label` in the react-aria ComboBox inside `control`: types it as a
 * filter (or, with `filter: false`, opens the full list), clicks the option
 * and confirms the box, once left, shows it.
 *
 * The one sanctioned re-attempt in the browser tests: a click the popup
 * re-renders under can miss the option, and no event marks the popup settled
 * (waiting for network idle, a settled filter or a stable option node each
 * still missed 1-3 picks in 283 tests). So the box's own value confirms the
 * pick, and only a pick that did not stick is made again, never a blind replay.
 */
export const pickOption = async (
  control: Locator,
  label: string,
  {
    filter = true,
    leave = modalTitle,
  }: {
    filter?: boolean;
    /** Somewhere outside the box to click; the modal's title by default. */
    leave?: () => Locator;
  } = {}
) => {
  const input = control.getByRole('combobox');

  for (let attempt = 1; attempt <= 3; attempt++) {
    const picked = await chooseOption(control, label, filter, leave);
    if (picked && (input.element() as HTMLInputElement).value === label) {
      break;
    }
  }

  await expect.element(input).toHaveValue(label);
};

/** Picks `label` in a core Select (a button trigger, no text input). */
export const pickSelect = async (control: Locator, label: string) => {
  await userEvent.click(control.getByRole('button').first());
  await userEvent.click(page.getByRole('option', { name: label, exact: true }));

  await expect.element(control).toHaveTextContent(label);
};

/** The field select of rule `index` at `depth` (nested groups add levels). */
export const fieldSelect = (index: number, depth = 0) =>
  rule(index).getByTestId(
    depth
      ? `advanced-search-field-select-${depth}`
      : 'advanced-search-field-select'
  );

/**
 * Somewhere outside a box to click, so it commits and closes its popup. The
 * modal's title by default; a query builder outside the modal (such as a
 * form's conditions) passes its own.
 */
export interface LeaveOption {
  leave?: () => Locator;
}

/**
 * Picks a field, then (for nested groups such as Custom Properties) each
 * sub-level, starting at `from`.
 */
export const pickField = async (
  index: number,
  path: string[],
  from = 0,
  { leave }: LeaveOption = {}
) => {
  for (const [offset, label] of path.entries()) {
    await pickOption(fieldSelect(index, from + offset), label, { leave });
  }
};

export const pickOperator = (
  index: number,
  operator: string,
  { leave }: LeaveOption = {}
) =>
  pickOption(
    rule(index).getByTestId('advanced-search-operator-select'),
    operator,
    {
      filter: false,
      leave,
    }
  );

/** A quick filter option: its key, doc count and the `_source` its label is read from. */
export interface FieldBucket {
  key: string;
  count?: number;
  source?: Record<string, unknown>;
}

export interface Explore {
  /** Every search the page sent, in order. */
  searches: URLSearchParams[];
  /** Every aggregate (value suggestion) request, in order. */
  aggregates: URLSearchParams[];
  /** Every tab count (`/search/entityTypeCounts`) request, in order. */
  counts: URLSearchParams[];
}

/**
 * Serves what Explore and its advanced search call: the search itself
 * (`corpus`), value suggestions (`values`, filtered by the `value` regex the
 * widget sends, as a terms aggregation with an `include` would; every field
 * draws on the same values, so a test picks distinct ones per field) and the
 * custom property summary (`customProperties`). Explore opens its first
 * result in the summary panel, so the panel's reads are served too.
 *
 * With a search term Explore also asks for every tab's count: `counts` gives
 * the doc count per entity type, and `beforeCounts` runs before each answer
 * (await in it to hold the answer back; return false to fail it with a 503).
 * The open tab's badge shows its own results' total, so a test keeps that
 * tab's corpus the size of its count.
 *
 * `buckets` gives a field its own options instead of `values`: each with its
 * doc count and the `_source` its `top_hits` carries, which is where the
 * quick filters read an option's label (original casing). `aggregations`
 * answers the terms aggregations of every `/search/query` (Explore's tree and
 * its counts) and of the tree's `POST /search/aggregate` (the service level).
 */
export const serveExplore = ({
  corpus = {},
  values = [],
  customProperties = {},
  counts = {},
  beforeCounts,
  suggestFrom,
  buckets = {},
  aggregations,
  applyQueryFilter,
}: {
  corpus?: SearchCorpus;
  values?: string[];
  /** Suggest `values` only to a request for this index and field. */
  suggestFrom?: { index: string; field: string };
  customProperties?: Record<string, unknown[]>;
  counts?: Record<string, number>;
  beforeCounts?: () => boolean | Promise<boolean>;
  buckets?: Record<string, FieldBucket[]>;
  aggregations?: (params: URLSearchParams) => Record<string, TermsBucket[]>;
  /** Narrow search hits by each request's `query_filter` (see `serveSearch`). */
  applyQueryFilter?: boolean;
} = {}): Explore => {
  const explore: Explore = {
    searches: serveSearch(corpus, aggregations, { applyQueryFilter }),
    aggregates: [],
    counts: [],
  };
  const termsOf = (field: string, include: RegExp, suggests: boolean) =>
    buckets[field]
      ? buckets[field]
          .filter(({ key }) => include.test(key))
          .map(({ key, count = 1, source }) => ({
            key,
            doc_count: count,
            ...(source && {
              'top_hits#top': { hits: { hits: [{ _source: source }] } },
            }),
          }))
      : values
          .filter((key) => suggests && include.test(key))
          .map((key) => ({ key, doc_count: 1 }));

  worker.use(
    http.get('/api/v1/search/aggregate', ({ request }) => {
      const params = new URL(request.url).searchParams;
      explore.aggregates.push(params);
      const field = params.get('field') ?? '';
      const include = new RegExp(`^${params.get('value') ?? '.*'}$`, 'i');
      const suggests =
        !suggestFrom ||
        (params.get('index') === suggestFrom.index &&
          field === suggestFrom.field);

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {
          [`sterms#${field}`]: { buckets: termsOf(field, include, suggests) },
        },
      });
    }),
    // The tree's service level: the field and its filter come in the body.
    http.post('/api/v1/search/aggregate', async ({ request }) => {
      const body = (await request.json()) as Record<string, string>;
      const params = new URLSearchParams(body);
      explore.aggregates.push(params);
      const field = body.fieldName ?? '';

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {
          [`sterms#${field}`]: {
            buckets: aggregations?.(params)[field] ?? [],
          },
        },
      });
    }),
    http.get('/api/v1/search/entityTypeCounts', async ({ request }) => {
      explore.counts.push(new URL(request.url).searchParams);
      if (beforeCounts && !(await beforeCounts())) {
        return HttpResponse.json(
          { code: 503, message: 'Count unavailable' },
          { status: 503 }
        );
      }
      const buckets = Object.entries(counts).map(([key, docCount]) => ({
        key,
        doc_count: docCount,
      }));

      return HttpResponse.json({
        hits: {
          total: {
            value: buckets.reduce((sum, { doc_count }) => sum + doc_count, 0),
          },
          hits: [],
        },
        aggregations: { 'sterms#entityType': { buckets } },
      });
    }),
    http.get('/api/v1/metadata/types/customProperties', () =>
      HttpResponse.json(customProperties)
    ),
    // The Status field's values: every data asset type has every status.
    http.get('/api/v1/metadata/types/lifecycleStages', () =>
      HttpResponse.json({
        stages: Object.values(EntityStatus),
        entityTypes: ['table', 'topic', 'dashboard'].map((entityType) => ({
          entityType,
          stages: Object.values(EntityStatus),
          stageWorkflows: [],
          transitions: [],
        })),
      })
    ),
    // The summary panel on the first result: the entity, lineage and data quality.
    http.get('/api/v1/tables/name/:fqn', ({ params }) => {
      const doc = Object.values(corpus)
        .flat()
        .find((d) => d?.fullyQualifiedName === params.fqn);

      return doc
        ? HttpResponse.json(doc)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.get('/api/v1/lineage/getPaginationInfo', () =>
      HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
    ),
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );

  return explore;
};

/** Opens Explore (all data assets) and waits for its toolbar. */
export const openExplore = async (
  url = '/explore',
  user?: User,
  options?: RenderAppOptions
) => {
  const screen = await renderApp(url, user, options);

  await expect
    .element(page.getByRole('button', { name: 'Tools' }), {
      timeout: scaled(90_000),
    })
    .toBeVisible();

  return screen;
};

/**
 * Opens an Explore quick filter. Filters past the bar's cap wait under
 * "More filters"; picking one there adds it to the bar and opens it.
 */
export const openQuickFilter = async (
  testIdLabel: string,
  menuLabel = testIdLabel
) => {
  const trigger = page.getByTestId(`search-dropdown-${testIdLabel}`);
  const moreFilters = page.getByTestId('explore-more-filters');
  // Wait for the bar's filter triggers (browse and tab search show different
  // sets) before choosing: an instant check while Explore is still loading
  // would send an on-bar filter to the menu. Only filter buttons count; the
  // More filters trigger is a button too, and its label span has a
  // search-dropdown- id.
  await expect
    .poll(
      () =>
        document.querySelectorAll(
          '[data-testid="explore-quick-filters"] button[data-testid^="search-dropdown-"]'
        ).length
    )
    .toBeGreaterThan(0);
  if (trigger.query()) {
    await userEvent.click(trigger.first());

    return;
  }
  await userEvent.click(moreFilters);
  await userEvent.click(
    page.getByRole('menuitem', { name: menuLabel, exact: true })
  );
};

const valueCell = (index: number) =>
  rule(index).getByTestId('advanced-search-value');

/** Picks `value` among the suggestions the value combobox fetched for it. */
const pickSuggestion = async (scope: Locator, value: string) => {
  const input = scope.getByRole('combobox');
  await userEvent.fill(input, value);

  await expect.poll(() => isOpen(input)).toBe(true);
  // The list is filtered 300 ms after typing and shrinks around the option;
  // a click before then lands on an option that is still moving.
  await expect
    .poll(() => {
      const keys = page
        .getByRole('option')
        .elements()
        .map((option) => option.dataset.key?.toLowerCase() ?? '');

      return (
        keys.length > 0 &&
        keys.every((key) => key.includes(value.toLowerCase()))
      );
    })
    .toBe(true);

  await userEvent.click(page.getByCSS(`[role="option"][data-key="${value}"]`), {
    timeout: 10_000,
  });
};

/**
 * Fills rule `index`: its field, its operator and (unless the operator takes
 * none) its value — typed for text operators, picked from the suggestions
 * otherwise, and confirmed in the widget either way.
 */
export const fillRule = async (
  index: number,
  {
    field,
    operator,
    value,
    leave = modalTitle,
  }: { field: string; operator: string; value?: string } & LeaveOption
) => {
  await pickField(index, [field], 0, { leave });
  await pickOperator(index, operator, { leave });
  if (value === undefined) {
    return;
  }
  const cell = valueCell(index);
  const text = cell.getByTestId('advanced-search-value-text');
  const multi = cell.getByTestId('advanced-search-value-multiselect');

  if (text.query()) {
    await userEvent.fill(text, value);

    await expect.element(text).toHaveValue(value);
  } else if (multi.query()) {
    await pickSuggestion(multi, value);

    await expect
      .element(
        multi
          .getByTestId('autocomplete-selected-item')
          .filter({ hasText: value })
      )
      .toBeVisible();
  } else {
    await pickSuggestion(cell, value);
  }
  // Leave no popup open over the next control.
  await userEvent.click(leave());
};

/** The `query_filter` of the result search a `search` sent, parsed. */
export const queryFilterOf = (search: URLSearchParams) =>
  JSON.parse(search.get('query_filter') ?? '{}');

/** A results search (not a count): the one whose filter the results follow. */
export const isResultsSearch = (search: URLSearchParams) =>
  search.get('size') !== '0' && search.has('query_filter');

/**
 * Applies the advanced search and returns the `query_filter` of the results
 * search it triggered.
 */
export const applyAdvancedSearch = async (explore: Explore) => {
  const from = explore.searches.length;
  await userEvent.click(page.getByTestId('apply-btn'));

  await expect.element(modal()).not.toBeInTheDocument();
  await expect
    .poll(() => explore.searches.slice(from).some(isResultsSearch))
    .toBe(true);

  return queryFilterOf(
    explore.searches
      .slice(from)
      .filter(isResultsSearch)
      .at(-1) as URLSearchParams
  );
};

/** Clears the applied advanced search from the filter summary. */
export const clearAdvancedSearch = async () => {
  await userEvent.click(page.getByTestId('advance-search-clear-btn'));

  await expect
    .element(page.getByTestId('advance-search-filter-container'))
    .not.toBeInTheDocument();
};
