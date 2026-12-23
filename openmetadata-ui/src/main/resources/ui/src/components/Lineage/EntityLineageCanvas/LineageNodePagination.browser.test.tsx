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
 * Column pagination inside lineage nodes, from
 * playwright/e2e/Pages/Lineage/LineageNodePagination.spec.ts. Two tables (21
 * and 22 columns) joined column to column; with the column layer on and each
 * node's "only columns with lineage" filter off, a node shows 10 columns a
 * page (its last page the last 10), and a column edge draws only while both
 * its columns are on screen. Hovering or selecting a column traces it across
 * pages, and the filter shows every column with lineage at once.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import {
  edgeBetween,
  LineageDoc,
  lineageTable,
  LINEAGE_ROOT,
  serveLineage,
} from '../../../test/browser/fixtures/lineage';
import { renderApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const names = (count: number) =>
  Array.from({ length: count }, (_, i) => `column_${i}`);

const withColumns = (doc: LineageDoc, count: number): LineageDoc => ({
  ...doc,
  columns: names(count).map((name) => ({
    name,
    fullyQualifiedName: `${doc.fullyQualifiedName}.${name}`,
  })),
});

const T1 = withColumns(
  {
    id: LINEAGE_ROOT.id,
    type: 'table',
    name: LINEAGE_ROOT.name,
    fullyQualifiedName: LINEAGE_ROOT.fullyQualifiedName ?? '',
  },
  21
);
const T2 = withColumns(lineageTable(57, 'orders_paged'), 22);

const col1 = (i: number) => `${T1.fullyQualifiedName}.column_${i}`;
const col2 = (i: number) => `${T2.fullyQualifiedName}.column_${i}`;

// [T1 column, T2 column] for every column edge, as the spec links them.
const LINKS: Array<[number, number]> = [
  [0, 0],
  [1, 1],
  [2, 2],
  [0, 15],
  [1, 16],
  [3, 17],
  [4, 17],
  [15, 15],
  [16, 16],
  [18, 17],
];

const TRACED = 'custom-node-header-column-tracing';

const node = (doc: LineageDoc) =>
  page.getByTestId(`lineage-node-${doc.fullyQualifiedName}`);
const column = (fqn: string) => page.getByTestId(`column-${fqn}`);
const edge = ([from, to]: [number, number]) =>
  page.getByTestId(`column-edge-${col1(from)}-${col2(to)}`);

/** On screen: rendered and not hidden by its page. */
const shown = (locator: Locator) => {
  const element = locator.query();

  return Boolean(element?.checkVisibility());
};

/** Polls until exactly `on` are shown and `off` are not. */
const expectShown = async (on: Locator[], off: Locator[]) => {
  await expect
    .poll(() => [on.map(shown), off.map(shown)])
    .toEqual([on.map(() => true), off.map(() => false)]);
};

const range = (from: number, to: number) =>
  Array.from({ length: to - from }, (_, i) => from + i);

/** Exactly `visible` of the node's `count` columns are shown. */
const expectPage = async (
  fqn: (i: number) => string,
  count: number,
  visible: number[]
) =>
  expectShown(
    visible.map((i) => column(fqn(i))),
    range(0, count)
      .filter((i) => !visible.includes(i))
      .map((i) => column(fqn(i)))
  );

const nextPage = (doc: LineageDoc) =>
  userEvent.click(node(doc).getByTestId('column-scroll-down'));

const toggleFilter = (doc: LineageDoc) =>
  userEvent.click(node(doc).getByTestId('lineage-filter-button'));

const pick = (links: Array<[number, number]>) =>
  links.map((link) => {
    const found = LINKS.find(([a, b]) => a === link[0] && b === link[1]);
    if (!found) {
      throw new Error(`No column edge ${link}`);
    }

    return found;
  });

const others = (links: Array<[number, number]>) =>
  LINKS.filter((link) => !pick(links).includes(link));

describe('Lineage node column pagination', suiteTimeout(150_000), () => {
  beforeEach(async () => {
    serveLineage({
      root: T1,
      downstream: [{ doc: T2, depth: 1 }],
      edges: [
        edgeBetween(T1, T2, {
          columns: LINKS.map(([from, to]) => ({
            fromColumns: [col1(from)],
            toColumn: col2(to),
          })),
        }),
      ],
    });
    await renderApp(
      `/table/${encodeURIComponent(T1.fullyQualifiedName)}/lineage`
    );

    await expect.element(node(T2), { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(page.getByTestId('lineage-layer-btn'));
    await userEvent.click(page.getByTestId('lineage-layer-column-btn'));
    await userEvent.keyboard('{Escape}');

    await expect.element(column(col1(0))).toBeVisible();

    // The column layer turns each node's filter on; the pages need it off.
    await toggleFilter(T1);
    await toggleFilter(T2);

    await expectPage(col1, 21, range(0, 10));
  }, scaled(120_000));

  test('each node pages its columns 10 at a time, the last page ending on the last column', async () => {
    await expectPage(col2, 22, range(0, 10));

    await nextPage(T1);

    await expectPage(col1, 21, range(10, 20));

    await nextPage(T2);

    await expectPage(col2, 22, range(10, 20));

    await nextPage(T1);

    await expectPage(col1, 21, range(11, 21));

    await nextPage(T2);

    await expectPage(col2, 22, range(12, 22));
  });

  test('a column edge draws only while both its columns are on screen', async () => {
    const firstPages: Array<[number, number]> = [
      [0, 0],
      [1, 1],
      [2, 2],
    ];

    await expectShown(pick(firstPages).map(edge), others(firstPages).map(edge));

    await nextPage(T2);

    const t2Second: Array<[number, number]> = [
      [0, 15],
      [1, 16],
      [3, 17],
      [4, 17],
    ];

    await expectShown(pick(t2Second).map(edge), others(t2Second).map(edge));

    await nextPage(T1);

    const bothSecond: Array<[number, number]> = [
      [15, 15],
      [16, 16],
      [18, 17],
    ];

    await expectShown(pick(bothSecond).map(edge), others(bothSecond).map(edge));
  });

  test('hovering a column traces it to its columns on other pages', async () => {
    await userEvent.hover(column(col1(0)));

    for (const fqn of [col1(0), col2(0), col2(15)]) {
      await expect.element(column(fqn)).toBeVisible();
      await expect.element(column(fqn)).toHaveClass(TRACED);
    }

    await expectShown(
      pick([
        [0, 0],
        [0, 15],
      ]).map(edge),
      []
    );
  });

  test('selecting a column traces it to its columns on other pages', async () => {
    await nextPage(T1);
    await nextPage(T2);
    await userEvent.click(column(col2(15)));

    for (const fqn of [col1(0), col1(15), col2(15)]) {
      await expect.element(column(fqn)).toBeVisible();
      await expect.element(column(fqn)).toHaveClass(TRACED);
    }

    await expectShown(
      pick([
        [0, 15],
        [15, 15],
      ]).map(edge),
      []
    );
  });

  test('the lineage filter shows every column with lineage and all their edges', async () => {
    const firstPages: Array<[number, number]> = [
      [0, 0],
      [1, 1],
      [2, 2],
    ];

    await expectShown(pick(firstPages).map(edge), others(firstPages).map(edge));

    await toggleFilter(T1);

    await expectShown(
      [0, 1, 2, 3, 4, 15, 16, 18].map((i) => column(col1(i))),
      [7, 9, 10].map((i) => column(col1(i)))
    );

    await toggleFilter(T2);

    await expectShown(
      [0, 1, 2, 15, 16, 17].map((i) => column(col2(i))),
      [3, 4, 8, 9, 10, 11].map((i) => column(col2(i)))
    );
    await expectShown(LINKS.map(edge), []);
  });
});
