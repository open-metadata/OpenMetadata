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
 * A table's profiler: the column profile graphs and a test case's result graph
 * per role, and the table's profiler settings (`tableProfilerConfig`).
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { PAGE_SIZE_BASE } from '../../../../constants/constants';
import {
  Column,
  ColumnProfile,
  DataType,
  PartitionIntervalTypes,
  TableProfilerConfig,
} from '../../../../generated/entity/data/table';
import { TestCaseStatus } from '../../../../generated/tests/testCase';
import { queryClient } from '../../../../queryClient';
import {
  entityConfig,
  mountEntityPage,
  openPicker,
} from '../../entity-matrix/entityMatrix';
import {
  makeTestCase,
  serveDataQualityReport,
  serveTableProfile,
  serveTestCasePage,
} from '../../fixtures/dataQuality';
import {
  ADMIN,
  DATA_CONSUMER,
  DATA_STEWARD,
  Persona,
  servePersona,
} from '../../fixtures/personas';
import {
  ALL_COLUMNS,
  ColumnServer,
  makeColumn,
  makeTable,
  serveColumns,
  TABLE_FQN,
} from '../../fixtures/table';
import { EMPTY_LIST, worker } from '../../msw';
import { networkIdle } from '../../network';
import { renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const [EXCLUDED, PROFILED, PARTITION] = ALL_COLUMNS;
const PROFILE_TIMESTAMP = 1_700_000_000_000;

const COLUMN_PROFILE: ColumnProfile = {
  name: PROFILED.name,
  timestamp: PROFILE_TIMESTAMP,
  valuesCount: 100,
  nullCount: 0,
  uniqueCount: 50,
  uniqueProportion: 0.5,
  distinctCount: 50,
  distinctProportion: 0.5,
  min: 1,
  max: 100,
  mean: 50,
  sum: 5000,
};

const TEST_CASE = makeTestCase(1, {
  column: PROFILED.name,
  status: TestCaseStatus.Failed,
  testCaseResult: {
    // Inside the results tab's default date range, which the results list
    // is read for.
    timestamp: Date.now() - 60_000,
    testCaseStatus: TestCaseStatus.Failed,
    result: 'Found min=10001, max=27809 vs. the expected min=90001, max=96162.',
    testResultValue: [
      { name: 'minValueForMaxInCol', value: '10001' },
      { name: 'maxValueForMaxInCol', value: '27809' },
    ],
  },
});

const PERSONAS: [string, Persona][] = [
  ['an admin', ADMIN],
  ['a data consumer', DATA_CONSUMER],
  ['a data steward', DATA_STEWARD],
];

const byTestId = (id: string) => page.getByTestId(id);

/** Opens the table's profiler at `tab` (`column-profile`, `data-quality`). */
const openProfiler = (tab: string, persona: Persona) => {
  serveTableProfile();
  serveDataQualityReport();

  return mountEntityPage(
    {
      ...entityConfig('Table'),
      url: `/table/${encodeURIComponent(TABLE_FQN)}/profiler/${tab}`,
    },
    persona
  );
};

beforeEach(() => {
  queryClient.clear();
});

describe('Profiler › graphs by role', suiteTimeout(150_000), () => {
  test.each(PERSONAS)(
    "%s sees a column's profile graphs",
    async (_, persona) => {
      const columnProfiles: string[] = [];
      worker.use(
        http.get('/api/v1/tables/:fqn/columnProfile', ({ params }) => {
          columnProfiles.push(String(params.fqn));

          return HttpResponse.json({
            data: [COLUMN_PROFILE],
            paging: { total: 1 },
          });
        })
      );
      await openProfiler('column-profile', persona);

      await userEvent.click(
        page.getByRole('link', { name: PROFILED.name, exact: true })
      );

      for (const graph of ['count', 'proportion', 'math', 'sum']) {
        await expect
          .element(page.getByCSS(`#${graph}_graph`), {
            timeout: scaled(30_000),
          })
          .toBeVisible();
      }

      expect(columnProfiles).toContain(PROFILED.fullyQualifiedName);
    }
  );

  test.each(PERSONAS)(
    "%s sees a failed test case's last run and its graph",
    async (_, persona) => {
      servePersona(persona);
      serveTestCasePage(TEST_CASE);
      await renderApp(
        `/test-case/${TEST_CASE.fullyQualifiedName}/test-case-results`,
        persona.user
      );

      await expect
        .element(byTestId('test-case-last-run-banner-failed'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      await expect
        .element(page.getByCSS(`#${TEST_CASE.name}_graph`))
        .toBeVisible();
    }
  );
});

const CITY: Column = {
  name: 'city',
  fullyQualifiedName: `${TABLE_FQN}.address.city`,
  dataType: DataType.Varchar,
  dataTypeDisplay: 'varchar(50)',
  description: 'City the order ships to',
  tags: [],
};

const ADDRESS: Column = makeColumn(0, {
  name: 'address',
  fullyQualifiedName: `${TABLE_FQN}.address`,
  dataType: DataType.Struct,
  dataTypeDisplay: 'struct<city:varchar(50)>',
  children: [CITY],
});

/**
 * Opens a table whose columns are `columns` at `url`. The column profile tab
 * reads one page of columns, the table itself carries all of them. Returns
 * each column-list read's query and each column whose profile was read.
 */
const openColumnProfile = async (
  columns: Column[],
  query = '',
  profilesOf: (fqn: string) => Promise<ColumnProfile[]> = async () => []
) => {
  const table = makeTable({ columns });
  const profileReads: string[] = [];
  let columnServer: ColumnServer | undefined;
  serveTableProfile(table);
  serveDataQualityReport();
  worker.use(
    http.get('/api/v1/tables/:fqn/columnProfile', async ({ params }) => {
      profileReads.push(String(params.fqn));
      const data = await profilesOf(String(params.fqn));

      return HttpResponse.json({ data, paging: { total: data.length } });
    })
  );

  await mountEntityPage(
    {
      ...entityConfig('Table'),
      url: `/table/${encodeURIComponent(
        TABLE_FQN
      )}/profiler/column-profile${query}`,
      make: () => table,
      serveExtras: () => {
        worker.use(
          http.get('/api/v1/queries', () => HttpResponse.json(EMPTY_LIST))
        );
        columnServer = serveColumns('tables', columns);
      },
    },
    ADMIN
  );

  return { profileReads, columnLists: columnServer?.lists ?? [] };
};

const expectColumnCards = async (column: Column) => {
  await expect
    .element(byTestId('column-picker-menu-button'), {
      timeout: scaled(30_000),
    })
    .toHaveTextContent(column.name);
  await expect
    .element(page.getByText(column.description ?? '', { exact: true }))
    .toBeVisible();
  await expect.element(byTestId('column-test-total')).toBeVisible();
};

describe('Profiler › single column view', suiteTimeout(150_000), () => {
  test('a STRUCT child column shows its summary, test card and picker label', async () => {
    const { profileReads } = await openColumnProfile([
      ADDRESS,
      ...ALL_COLUMNS.slice(0, 3),
    ]);

    await userEvent.click(
      page.getByRole('row', { name: /address/ }).getByTestId('expand-icon')
    );
    await userEvent.click(
      page.getByRole('link', { name: 'city', exact: true })
    );

    await expectColumnCards(CITY);

    await expect.poll(() => profileReads).toContain(CITY.fullyQualifiedName);
  });

  test('a column past the first page of columns shows its summary and picker label', async () => {
    const offPage = ALL_COLUMNS[59];
    const { profileReads, columnLists } = await openColumnProfile(
      ALL_COLUMNS.slice(0, 60),
      `?activeColumnFqn=${encodeURIComponent(offPage.fullyQualifiedName ?? '')}`
    );

    await expectColumnCards(offPage);

    await expect.poll(() => profileReads).toContain(offPage.fullyQualifiedName);

    // The table loaded its first page only, which ends before column 60.
    await expect.poll(() => columnLists.length).toBeGreaterThan(0);

    const [firstList] = columnLists;

    expect(firstList.get('offset')).toBe('0');
    expect(firstList.get('limit')).toBe(String(PAGE_SIZE_BASE));
    expect(
      Number(firstList.get('offset')) + Number(firstList.get('limit'))
    ).toBeLessThanOrEqual(59);
  });
});

const profileFrom = (column: Column): ColumnProfile => ({
  ...COLUMN_PROFILE,
  name: column.name,
  executionSource: {
    databaseName: 'db',
    schemaName: 'schema',
    tableName: `${column.name}_source`,
  },
});

describe(
  'Profiler › column switch while loading',
  suiteTimeout(150_000),
  () => {
    test("a slower response for the previous column does not replace the selected column's profile", async () => {
      const [first, second] = ALL_COLUMNS;
      let releaseFirst: () => void = () => undefined;
      const firstHeld = new Promise<void>((resolve) => {
        releaseFirst = resolve;
      });
      const served: string[] = [];
      const { profileReads } = await openColumnProfile(
        ALL_COLUMNS.slice(0, 3),
        `?activeColumnFqn=${encodeURIComponent(
          first.fullyQualifiedName ?? ''
        )}`,
        async (fqn) => {
          if (fqn === first.fullyQualifiedName) {
            await firstHeld;
          }
          served.push(fqn);

          return [
            profileFrom(fqn === first.fullyQualifiedName ? first : second),
          ];
        }
      );
      const source = byTestId('latest-profile-execution-source');
      const secondItem = byTestId(
        `column-picker-menu-item-${second.fullyQualifiedName}`
      );

      // Released in finally so a failed assertion does not leave the request
      // held and stall networkIdle() in the tests after this one.
      try {
        await expect
          .poll(() => profileReads)
          .toContain(first.fullyQualifiedName);

        await openPicker(byTestId('column-picker-menu-button'), secondItem);
        await userEvent.click(secondItem);

        await expectColumnCards(second);

        await expect
          .element(source, { timeout: scaled(30_000) })
          .toHaveTextContent(`${second.name}_source`);
      } finally {
        releaseFirst();
      }

      await expect.poll(() => served).toContain(first.fullyQualifiedName);

      await networkIdle();

      await expect
        .element(byTestId('column-picker-menu-button'))
        .toHaveTextContent(second.name);
      await expect.element(source).toHaveTextContent(`${second.name}_source`);
      await expect
        .element(source)
        .not.toHaveTextContent(`${first.name}_source`);
    });
  }
);

describe(
  'Profiler › date range change while loading',
  suiteTimeout(150_000),
  () => {
    test("a slower response for the previous date range does not replace the table's profile", async () => {
      const DAY = 86_400_000;
      const previousStart = PROFILE_TIMESTAMP - 30 * DAY;
      const previousEnd = PROFILE_TIMESTAMP - 10 * DAY;
      const source = (tableName: string) => ({
        data: [
          {
            timestamp: PROFILE_TIMESTAMP,
            rowCount: 2,
            executionSource: {
              databaseName: 'db',
              schemaName: 'schema',
              tableName,
            },
          },
        ],
        paging: { total: 1 },
      });
      let releasePrevious: () => void = () => undefined;
      const previousHeld = new Promise<void>((resolve) => {
        releasePrevious = resolve;
      });
      const served: string[] = [];
      const reads: URLSearchParams[] = [];
      serveTableProfile();
      serveDataQualityReport();
      worker.use(
        http.get('/api/v1/tables/:fqn/tableProfile', async ({ request }) => {
          const params = new URL(request.url).searchParams;
          reads.push(params);
          const isPrevious = params.get('startTs') === String(previousStart);
          if (isPrevious) {
            await previousHeld;
          }
          served.push(isPrevious ? 'previous' : 'current');

          return HttpResponse.json(
            source(
              isPrevious ? 'previous_range_source' : 'current_range_source'
            )
          );
        })
      );
      await mountEntityPage(
        {
          ...entityConfig('Table'),
          url: `/table/${encodeURIComponent(
            TABLE_FQN
          )}/profiler/table-profile?startTs=${previousStart}&endTs=${previousEnd}&key=custom`,
        },
        ADMIN
      );

      const executionSource = byTestId('latest-profile-execution-source');
      const lastSevenDays = page.getByRole('menuitem', {
        name: 'Last 7 days',
      });

      // Released in finally so a failed assertion does not leave the request
      // held and stall networkIdle() in the tests after this one.
      try {
        await expect
          .poll(() => reads.map((params) => params.get('startTs')), {
            timeout: scaled(30_000),
          })
          .toContain(String(previousStart));

        await openPicker(byTestId('date-picker-menu'), lastSevenDays);
        await userEvent.click(lastSevenDays);

        await expect
          .element(executionSource, { timeout: scaled(30_000) })
          .toHaveTextContent('current_range_source');
      } finally {
        releasePrevious();
      }

      await expect.poll(() => served).toContain('previous');

      await networkIdle();

      await expect
        .element(executionSource)
        .toHaveTextContent('current_range_source');
      await expect
        .element(executionSource)
        .not.toHaveTextContent('previous_range_source');
    });
  }
);

/**
 * GET and PUT `/tables/:id/tableProfilerConfig` as the server keeps them: the
 * PUT replaces the stored config whole and the next GET returns it.
 */
const serveProfilerConfig = () => {
  let stored: TableProfilerConfig | undefined;
  const puts: TableProfilerConfig[] = [];
  worker.use(
    http.get('/api/v1/tables/:id/tableProfilerConfig', () =>
      HttpResponse.json({ ...makeTable(), tableProfilerConfig: stored })
    ),
    http.put('/api/v1/tables/:id/tableProfilerConfig', async ({ request }) => {
      stored = (await request.json()) as TableProfilerConfig;
      puts.push(stored);

      return HttpResponse.json({ ...makeTable(), tableProfilerConfig: stored });
    })
  );

  return puts;
};

const modal = () => byTestId('profiler-settings-modal');

const openSettings = async () => {
  await userEvent.click(byTestId('profiler-setting-btn'));

  await expect
    .element(modal().getByTestId('sample-data-count-input'))
    .toBeVisible();
};

const save = async (puts: TableProfilerConfig[], count: number) => {
  await userEvent.click(modal().getByRole('button', { name: 'Save' }));

  await expect.poll(() => puts).toHaveLength(count);
  await expect.element(modal()).not.toBeInTheDocument();
};

/**
 * Picks column `name` in the field `testId`. A pick can be lost without the
 * click failing: the field is left empty and the form will not save. So the
 * field confirms the pick, and only one that did not stick is made again.
 */
const pickColumn = async (testId: string, name: string) => {
  const field = modal().getByTestId(testId);
  const input = field.getByRole('combobox');
  const chip = field
    .getByTestId('autocomplete-selected-item')
    .getByText(name, { exact: true });
  const isPicked = () =>
    chip.query() !== null ||
    (input.element() as HTMLInputElement).value === name;

  await expect
    .poll(
      async () => {
        if (!isPicked()) {
          // Not the whole name: only a pick can then put it in the input.
          await userEvent.fill(input, name.slice(1));
          await userEvent.click(
            page.getByRole('option', { name, exact: true }),
            { timeout: scaled(2_000) }
          );
        }

        return isPicked();
      },
      {
        timeout: scaled(10_000),
        interval: 300,
        message: `${name} was not picked in ${testId}`,
      }
    )
    .toBe(true);
};

const SAVED_WITHOUT_SAMPLE: TableProfilerConfig = {
  excludeColumns: [EXCLUDED.name],
  profileQuery: 'select * from table',
  includeColumns: [{ columnName: PROFILED.name }],
  partitioning: {
    partitionColumnName: PARTITION.name,
    partitionIntervalType: PartitionIntervalTypes.ColumnValue,
    partitionValues: ['test'],
    enablePartitioning: true,
  },
  sampleDataCount: 100,
};

describe('Profiler › table settings', suiteTimeout(150_000), () => {
  test('saves sample, columns and partitioning, clears the sample, and keeps partitioning on a save without edits', async () => {
    const puts = serveProfilerConfig();
    await openProfiler('data-quality', ADMIN);
    await openSettings();

    const sliderInput = modal().getByTestId('slider-input');
    await userEvent.fill(sliderInput, '60');
    await userEvent.fill(modal().getByTestId('sample-data-count-input'), '100');
    await pickColumn('exclude-column-select', EXCLUDED.name);
    await userEvent.keyboard('{Escape}');
    await userEvent.click(modal().getByCSS('.cm-content'));
    await userEvent.keyboard('select * from table');
    await pickColumn('include-column-select', PROFILED.name);
    await userEvent.click(modal().getByTestId('enable-partition-switch'));
    await userEvent.click(
      modal().getByTestId('interval-type').getByRole('button')
    );
    await userEvent.click(
      page.getByRole('option', { name: 'COLUMN-VALUE', exact: true })
    );
    await pickColumn('column-name', PARTITION.name);
    await userEvent.fill(modal().getByTestId('partition-value'), 'test');
    await save(puts, 1);

    expect(puts[0]).toEqual({
      ...SAVED_WITHOUT_SAMPLE,
      profileSampleConfig: {
        sampleConfigType: 'STATIC',
        config: { profileSample: 60, profileSampleType: 'PERCENTAGE' },
      },
    });

    await openSettings();

    await expect
      .element(modal().getByTestId('slider-input'))
      .toHaveValue('60%');
    await expect
      .element(modal().getByTestId('partition-value'))
      .toHaveValue('test');

    await userEvent.click(modal().getByTestId('clear-slider-input'));

    await expect.element(modal().getByTestId('slider-input')).toHaveValue('');

    await save(puts, 2);

    expect(puts[1]).toEqual(SAVED_WITHOUT_SAMPLE);

    await openSettings();

    await expect.element(modal().getByTestId('profile-sample')).toBeVisible();
    await expect
      .element(modal().getByTestId('slider-input'))
      .not.toBeInTheDocument();
    await expect.element(modal().getByTestId('interval-type')).toBeVisible();

    await save(puts, 3);

    expect(puts[2]).toEqual(SAVED_WITHOUT_SAMPLE);
  });

  test('saves on Enter in a field', async () => {
    const puts = serveProfilerConfig();
    await openProfiler('data-quality', ADMIN);
    await openSettings();

    await userEvent.fill(modal().getByTestId('sample-data-count-input'), '100');
    await userEvent.keyboard('{Enter}');

    await expect.poll(() => puts).toHaveLength(1);

    expect(puts[0].sampleDataCount).toBe(100);

    await expect.element(modal()).not.toBeInTheDocument();
  });
});
