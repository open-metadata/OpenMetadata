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
 * The table page: the Columns tab count, nested columns in the schema and
 * column profile tables, tags and glossary terms on a searched column, the
 * column link and detail panel, the dbt tab of a seed, the source URL button
 * and the open-task stat. Replaces the browser half of Features/Table.spec.ts.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, onTestFinished, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Column, Table } from '../../generated/entity/data/table';
import { queryClient } from '../../queryClient';
import {
  entityConfig,
  header,
  mountEntityPage,
  pickGlossaryTerm,
  toggleTag,
} from '../../test/browser/entity-matrix/entityMatrix';
import { UNTOUCHED } from '../../test/browser/fixtures/dataAssets';
import {
  serveDataQualityReport,
  serveTableProfile,
} from '../../test/browser/fixtures/dataQuality';
import { GLOSSARY_TERMS } from '../../test/browser/fixtures/glossary';
import { ADMIN } from '../../test/browser/fixtures/personas';
import {
  ALL_COLUMNS,
  makeColumn,
  makeTable,
  serveColumns,
  TABLE_FQN,
} from '../../test/browser/fixtures/table';
import { PERSONAL_DATA_PERSONAL } from '../../test/browser/fixtures/tags';
import { EMPTY_LIST, worker } from '../../test/browser/msw';
import { suiteTimeout } from '../../test/browser/timeouts';

const TABLE_URL = `/table/${encodeURIComponent(TABLE_FQN)}`;

const row = (fqn: string) => page.getByCSS(`[data-row-key="${fqn}"]`);
const detailPanel = () => page.getByCSS('.column-detail-panel');

/**
 * Opens the table page with `table` and `columns` served as the page reads
 * them. `config.url` is read on each (re)mount, so a test can point a reload
 * at another URL.
 */
const openTable = async (
  table: Partial<Table> = {},
  columns: Column[] = ALL_COLUMNS.slice(0, 15)
) => {
  const base = entityConfig('Table');
  let served: ReturnType<typeof serveColumns> | undefined;
  const fieldsAsked: string[][] = [];
  const config = {
    ...base,
    url: TABLE_URL,
    make: () => makeTable({ ...UNTOUCHED, columns, ...table }),
    serveExtras: (entity: Parameters<typeof base.serveExtras>[0]) => {
      base.serveExtras(entity);
      served = serveColumns('tables', columns);
      // The column detail panel lists the column's test cases: none.
      worker.use(
        http.get('/api/v1/dataQuality/testCases', () =>
          HttpResponse.json(EMPTY_LIST)
        ),
        // Records the read, then falls through to serveEntity's handler.
        http.get('/api/v1/tables/name/:fqn', ({ request }) => {
          fieldsAsked.push(
            (new URL(request.url).searchParams.get('fields') ?? '').split(',')
          );
        })
      );
    },
  };
  const entityPage = await mountEntityPage(config, ADMIN);

  return {
    ...entityPage,
    config,
    columns: served as ReturnType<typeof serveColumns>,
    fieldsAsked,
  };
};

const ADDRESS = makeColumn(1, {
  name: 'address',
  fullyQualifiedName: `${TABLE_FQN}.address`,
  children: [
    makeColumn(2, {
      name: 'city',
      fullyQualifiedName: `${TABLE_FQN}.address.city`,
    }),
  ],
});
// The server returns a flat column with an empty children array, list and
// PUT alike; the page must not read that as nested (#22790).
const FLAT = makeColumn(3, {
  name: 'location_id',
  fullyQualifiedName: `${TABLE_FQN}.location_id`,
  children: [],
});
const expandIcon = (fqn: string) => row(fqn).getByTestId('expand-icon');

beforeEach(() => {
  queryClient.clear();
});

describe('Table page', suiteTimeout(120_000), () => {
  test('the Columns tab shows how many columns the table has', async () => {
    await openTable({}, ALL_COLUMNS.slice(0, 7));

    await expect
      .element(page.getByRole('tab', { name: /Columns/ }))
      .toHaveTextContent('7');
  });

  test('only a nested column can expand, in the schema and the column profile', async () => {
    serveTableProfile();
    serveDataQualityReport();
    const entityPage = await openTable({}, [ADDRESS, FLAT]);

    await expect
      .element(expandIcon(ADDRESS.fullyQualifiedName ?? ''))
      .toBeVisible();
    await expect
      .element(expandIcon(FLAT.fullyQualifiedName ?? ''))
      .not.toBeInTheDocument();

    await userEvent.click(
      page.getByRole('tab', { name: 'Data Observability' })
    );
    const listed = entityPage.columns.lists.length;
    await userEvent.click(page.getByRole('tab', { name: 'Column Profile' }));

    // The column profile reads the table's columns itself.
    await expect
      .poll(() => entityPage.columns.lists.length)
      .toBeGreaterThan(listed);
    await expect
      .element(expandIcon(ADDRESS.fullyQualifiedName ?? ''))
      .toBeVisible();
    await expect
      .element(expandIcon(FLAT.fullyQualifiedName ?? ''))
      .not.toBeInTheDocument();
  });

  test('tagging a flat column does not give it an expand toggle', async () => {
    const { columns } = await openTable({}, [ADDRESS, FLAT]);
    const flat = FLAT.fullyQualifiedName ?? '';
    const tag = PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '';

    await toggleTag(row(flat), tag, true);

    await expect.element(row(flat).getByTestId(`tag-${tag}`)).toBeVisible();
    expect(columns.updates.at(-1)).toMatchObject({
      fqn: flat,
      body: { tags: [expect.objectContaining({ tagFQN: tag })] },
    });
    await expect.element(expandIcon(flat)).not.toBeInTheDocument();
  });

  describe('labels on a searched column', () => {
    const target = ALL_COLUMNS[1];
    const targetFqn = target.fullyQualifiedName ?? '';
    const columnAt = <C extends { fullyQualifiedName?: string }>(
      columns: C[]
    ) => columns.find((column) => column.fullyQualifiedName === targetFqn);

    const searchColumns = async (name: string) => {
      await userEvent.fill(
        page.getByTestId('search-bar-container').getByTestId('searchbar'),
        name
      );

      await expect.element(row(targetFqn)).toBeVisible();
      await expect
        .element(row(ALL_COLUMNS[0].fullyQualifiedName ?? ''))
        .not.toBeInTheDocument();
    };

    test('a tag added to a column shows on it in the column search, after a reload, and can be removed there', async () => {
      const entityPage = await openTable();
      const { columns } = entityPage;
      const tag = PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '';
      const chip = () => row(targetFqn).getByTestId(`tag-${tag}`);

      await toggleTag(row(targetFqn), tag, true);

      await expect.element(chip()).toBeVisible();

      await searchColumns(target.name);

      await expect.element(chip()).toBeVisible();
      expect(columns.searches.at(-1)?.get('q')).toBe(target.name);

      // The search is kept in the URL, so a reload runs it again.
      await entityPage.reload();

      await expect.element(chip()).toBeVisible();
      expect(columns.searches.at(-1)?.get('q')).toBe(target.name);

      await toggleTag(row(targetFqn), tag, false);

      await expect.element(chip()).not.toBeInTheDocument();
      expect(columnAt(columns.current())?.tags).toEqual([]);
    });

    test('a glossary term added to a column shows on it in the column search and can be removed there', async () => {
      const { columns } = await openTable();
      const [term] = GLOSSARY_TERMS;
      const termFqn = term.fullyQualifiedName ?? '';
      const glossaryCell = () =>
        row(targetFqn).getByTestId('glossary-container');
      const chip = () => glossaryCell().getByTestId(`tag-${termFqn}`);
      const editTerms = () =>
        glossaryCell()
          .getByTestId('add-tag')
          // Only one shows: add-tag with no terms, edit-button once there are.
          .or(glossaryCell().getByTestId('edit-button'));

      await pickGlossaryTerm(editTerms(), term, true);

      await expect.element(chip()).toBeVisible();

      await searchColumns(target.name);

      await expect.element(chip()).toBeVisible();

      await pickGlossaryTerm(editTerms(), term, false);

      await expect.element(chip()).not.toBeInTheDocument();
      expect(columnAt(columns.current())?.tags).toEqual([]);
    });
  });

  describe('column links and the detail panel', () => {
    // 51 columns, 15 a page: the last one is on page 4.
    const COLUMNS = Array.from({ length: 51 }, (_, i) => makeColumn(i + 1));
    const last = COLUMNS[50];
    const lastFqn = last.fullyQualifiedName ?? '';

    test('copying a searched column link does not open its panel; the link lands on its page with the panel open, and closing it keeps the table URL', async () => {
      const copy = vi
        .spyOn(navigator.clipboard, 'writeText')
        .mockResolvedValue(undefined);
      onTestFinished(() => copy.mockRestore());
      const entityPage = await openTable({ columns: COLUMNS }, COLUMNS);

      await userEvent.fill(
        page.getByTestId('search-bar-container').getByTestId('searchbar'),
        last.name
      );
      await userEvent.hover(row(lastFqn));
      await userEvent.click(
        row(lastFqn).getByTestId('copy-column-link-button')
      );

      await expect.poll(() => copy.mock.calls.length).toBe(1);
      await expect.element(row(lastFqn)).toBeVisible();
      await expect.element(detailPanel()).not.toBeInTheDocument();

      const copied = new URL(String(copy.mock.calls[0][0]));

      expect(copied.pathname).toBe(`/table/${lastFqn}`);

      // Record what the reopened page asks for; each handler falls through
      // to the column server.
      const columnReads: URL[] = [];
      const listOffsets: (string | null)[] = [];
      worker.use(
        http.get('/api/v1/columns/name/:fqn', ({ request }) => {
          columnReads.push(new URL(request.url));
        }),
        http.get('/api/v1/tables/name/:fqn/columns', ({ request }) => {
          listOffsets.push(new URL(request.url).searchParams.get('offset'));
        })
      );

      // Opened in a fresh page load, as pasting it in the address bar would.
      entityPage.config.url = copied.pathname;
      await entityPage.reload();

      await expect.element(detailPanel()).toHaveTextContent(last.name);
      await expect.poll(() => columnReads.length).toBeGreaterThan(0);
      expect(Object.fromEntries(columnReads[0].searchParams)).toMatchObject({
        entityType: 'table',
        fields: 'tags,customMetrics,extension,profile',
      });

      // The link lands on the page holding the column (page 4 of 15 rows),
      // without loading page 1 first, and scrolls its highlighted row into view.
      await expect.element(row(lastFqn)).toHaveClass('highlighted-row');
      await expect
        .element(page.getByTestId('page-indicator'))
        .toHaveTextContent(/Page 4 of/);
      expect(new URL(location.href).searchParams.get('currentPage')).toBe('4');
      expect(listOffsets).not.toContain('0');
      await expect
        .poll(() => {
          const { top, bottom } = row(lastFqn)
            .element()
            .getBoundingClientRect();

          return bottom > 0 && top < window.innerHeight;
        })
        .toBe(true);

      await userEvent.click(detailPanel().getByTestId('close-button'));

      await expect.element(detailPanel()).not.toBeInTheDocument();
      await expect.poll(() => location.pathname).toBe(TABLE_URL);
    });

    test('opening and closing the panel of a page-2 column keeps the list on page 2', async () => {
      await openTable({ columns: COLUMNS }, COLUMNS);
      const indicator = page.getByTestId('page-indicator');
      const pageTwo = COLUMNS[15];
      const pageTwoRow = row(pageTwo.fullyQualifiedName ?? '');

      await userEvent.click(page.getByTestId('next'));

      await expect.element(pageTwoRow).toBeVisible();
      await expect.element(indicator).toHaveTextContent(/Page 2 of/);

      await userEvent.click(pageTwoRow.getByTestId('column-name'));

      await expect.element(detailPanel()).toHaveTextContent(pageTwo.name);
      expect(new URL(location.href).searchParams.get('currentPage')).toBe('2');
      await expect.element(indicator).toHaveTextContent(/Page 2 of/);

      await userEvent.click(detailPanel().getByTestId('close-button'));

      await expect.element(detailPanel()).not.toBeInTheDocument();
      await expect.element(pageTwoRow).toBeVisible();
      await expect.element(indicator).toHaveTextContent(/Page 2 of/);
      expect(new URL(location.href).searchParams.get('currentPage')).toBe('2');
    });
  });

  test.each([
    [
      'its path',
      { path: 'seeds/sample_seed.csv' },
      () => page.getByText('seeds/sample_seed.csv'),
      'seeds/sample_seed.csv',
    ],
    [
      'its source project',
      { dbtSourceProject: 'test_dbt_project' },
      () => page.getByTestId('dbt-source-project-id'),
      'test_dbt_project',
    ],
  ])(
    'a dbt seed with only %s gets a dbt tab, with no SQL',
    async (_, dataModel, shown, text) => {
      await openTable({
        dataModel: {
          modelType: 'DBT',
          resourceType: 'seed',
          ...dataModel,
        } as Table['dataModel'],
      });

      await userEvent.click(page.getByTestId('dbt'));

      await expect.element(shown()).toHaveTextContent(text);
      await expect
        .element(
          page
            .getByRole('tabpanel', { name: 'dbt' })
            .getByTestId('no-data-placeholder')
        )
        .toBeVisible();
      await expect
        .element(page.getByTestId('query-line'))
        .not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('query-entity-copy-button'))
        .not.toBeInTheDocument();
    }
  );

  test('the source URL button opens the configured source in a new tab', async () => {
    const sourceUrl = 'https://example.com/table/source';
    await openTable({ sourceUrl });
    const button = header().getByTestId('source-url-button');

    await expect.element(button).toHaveAttribute('href', sourceUrl);
    await expect.element(button).toHaveAttribute('target', '_blank');
  });

  describe('query usage strip', () => {
    const usageSummary = {
      // The server sends a `date` field as `YYYY-MM-DD`; the model types it Date.
      date: '2026-12-15' as unknown as Date,
      dailyStats: { count: 128, percentileRank: 40 },
      weeklyStats: { count: 842, percentileRank: 68 },
      monthlyStats: { count: 3620, percentileRank: 71 },
    };
    const strip = () => header().getByTestId('table-usage-strip');

    test('shows the query counts, their date and the percentile, in place of the Usage property', async () => {
      const { fieldsAsked } = await openTable({ usageSummary });

      await expect
        .element(strip().getByTestId('usage-daily'))
        .toHaveTextContent('128');
      await expect
        .element(strip().getByTestId('usage-weekly'))
        .toHaveTextContent('842');
      await expect
        .element(strip().getByTestId('usage-monthly'))
        .toHaveTextContent('3,620');
      await expect
        .element(strip().getByTestId('usage-as-of'))
        .toHaveTextContent('Dec 15, 2026');
      await expect
        .element(strip().getByTestId('usage-percentile'))
        .toHaveTextContent('68th percentile');
      await expect
        .element(header().getByTestId('header-property-usage'))
        .not.toBeInTheDocument();
      expect(fieldsAsked[0]).toContain('usageSummary');
    });

    test('a vote keeps the strip, though it refetches the table', async () => {
      const { server, fieldsAsked } = await openTable({ usageSummary });

      await expect.element(strip()).toBeVisible();

      await userEvent.click(header().getByTestId('up-vote-btn'));

      await expect.poll(() => server.votes.length).toBe(1);
      await expect
        .poll(() => fieldsAsked.length)
        .toBeGreaterThanOrEqual(2);
      expect(fieldsAsked[fieldsAsked.length - 1]).toContain('usageSummary');
      await expect
        .element(strip().getByTestId('usage-weekly'))
        .toHaveTextContent('842');
    });

    test('is absent when the table has no usage recorded', async () => {
      await openTable();

      await expect.element(header()).toBeVisible();
      await expect.element(strip()).not.toBeInTheDocument();
    });
  });

  test('the open-task stat shows the count and opens the Tasks tab', async () => {
    worker.use(
      http.get('/api/v1/tasks/count', () =>
        HttpResponse.json({ open: 1, completed: 0, total: 1 })
      )
    );
    await openTable();
    const stat = header().getByTestId('open-task-stat');

    await expect.element(stat).toHaveTextContent('1');

    await userEvent.click(stat);

    await expect
      .poll(() => location.pathname)
      .toBe(`${TABLE_URL}/activity_feed/tasks`);
  });
});
