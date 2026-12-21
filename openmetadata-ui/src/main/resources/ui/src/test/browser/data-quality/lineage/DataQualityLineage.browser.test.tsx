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
 * The observability layer of the lineage canvas: a table node with a test
 * suite shows its execution summary, and each column its own counts.
 * Replaces Collate's Lineage/DataQualityLineage.spec.ts; what the summary
 * counts is the server's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { TestSummary } from '../../../../generated/tests/testCase';
import { LineageDoc, LINEAGE_ROOT, serveLineage } from '../../fixtures/lineage';
import { worker } from '../../msw';
import { renderApp } from '../../renderWithApp';
import { scaled } from '../../timeouts';

const TABLE_FQN = LINEAGE_ROOT.fullyQualifiedName ?? '';
const TEST_SUITE_ID = '7e570000-0000-4000-8000-0000000000f0';
const COLUMNS = ['address_id', 'city', 'zip'];

const ROOT: LineageDoc & { testSuite: { id: string; type: string } } = {
  id: LINEAGE_ROOT.id,
  type: 'table',
  name: LINEAGE_ROOT.name,
  fullyQualifiedName: TABLE_FQN,
  columns: COLUMNS.map((name) => ({
    name,
    fullyQualifiedName: `${TABLE_FQN}.${name}`,
  })),
  testSuite: { id: TEST_SUITE_ID, type: 'testSuite' },
};

const columnLink = (name: string) =>
  `<#E::table::${TABLE_FQN}::columns::${name}>`;

// Distinct counts per node, so a count shown on the wrong node fails.
const SUMMARY: TestSummary = {
  success: 4,
  aborted: 1,
  failed: 2,
  columnTestSummary: [
    { entityLink: columnLink('address_id'), success: 2, aborted: 0, failed: 1 },
    { entityLink: columnLink('city'), success: 1, aborted: 1, failed: 0 },
  ],
};

const serveExecutionSummary = () => {
  const calls: URL[] = [];
  worker.use(
    http.get(
      '/api/v1/dataQuality/testSuites/executionSummary',
      ({ request }) => {
        calls.push(new URL(request.url));

        return HttpResponse.json(SUMMARY);
      }
    )
  );

  return calls;
};

const exactly = (count: number) => new RegExp(`^${count}$`);

const expectCounts = async (
  scope: Locator,
  { success = 0, aborted = 0, failed = 0 }: TestSummary = {}
) => {
  await expect
    .element(scope.getByTestId('test-passed'))
    .toHaveTextContent(exactly(success));
  await expect
    .element(scope.getByTestId('test-aborted'))
    .toHaveTextContent(exactly(aborted));
  await expect
    .element(scope.getByTestId('test-failed'))
    .toHaveTextContent(exactly(failed));
};

describe('Data quality on the lineage canvas', () => {
  test(
    'the observability layer shows the table and column test counts from the suite summary',
    async () => {
      serveLineage({ root: ROOT });
      const summaryCalls = serveExecutionSummary();
      await renderApp(
        `/table/${encodeURIComponent(TABLE_FQN)}/lineage?fullscreen=true`
      );

      const tableNode = page.getByTestId(`lineage-node-${TABLE_FQN}`);

      await expect
        .element(tableNode, { timeout: scaled(60_000) })
        .toBeVisible();

      // Off by default: no counts until the layer is turned on.
      expect(tableNode.getByTestId('test-passed').query()).toBeNull();

      await userEvent.click(page.getByTestId('lineage-layer-btn'));
      await userEvent.click(
        page.getByTestId('lineage-layer-observability-btn')
      );
      await userEvent.keyboard('{Escape}');

      await expectCounts(tableNode, SUMMARY);

      expect(
        summaryCalls.map((url) => url.searchParams.get('testSuiteId'))
      ).toContain(TEST_SUITE_ID);

      await userEvent.click(
        tableNode.getByTestId('children-info-dropdown-btn')
      );

      for (const name of COLUMNS) {
        const columnSummary = SUMMARY.columnTestSummary?.find(
          ({ entityLink }) => entityLink === columnLink(name)
        );

        await expectCounts(
          page.getByTestId(`column-${TABLE_FQN}.${name}`),
          columnSummary
        );
      }
    },
    scaled(90_000)
  );
});
