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
 * Page-behaviour proof for the AI-mode drive Files tab Name-sort fix (the
 * `useServiceDriveAssets` list fetch now forwards `sortBy`/`sortOrder`). Mirrors
 * `IngestionPipelineListSorting.browser.test.tsx`: the column shows
 * `displayName || name`, so the list request must carry `sortBy=displayName`,
 * and the rows must come back ordered by that label.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { File } from '../../../generated/entity/data/file';
import { many } from '../../../test/browser/fixtures/entities';
import { serveList } from '../../../test/browser/fixtures/paging';
import { networkIdle } from '../../../test/browser/network';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';
import { ServiceFilesTab } from './ServiceDriveAssetTabs';

const PAGE_SIZE = 15;
const COUNT = PAGE_SIZE + 2;

// `name` ascending is the reverse of `displayName` ascending, so a listing
// sorted on `name` is told apart from one sorted on what the cell shows.
const FILES = many(COUNT, (i): File => {
  const name = `file-${String(COUNT - i).padStart(2, '0')}.pdf`;

  return {
    id: `f-0000-4000-8000-${String(i).padStart(12, '0')}`,
    name,
    displayName: `Budget ${String(i).padStart(2, '0')}`,
    fullyQualifiedName: `drive-svc.${name}`,
  } as File;
});
const label = (file: File) => file.displayName || file.name;
const byLabel = (a: File, b: File) => label(a).localeCompare(label(b));

const rowLabels = () =>
  page
    .getByTestId(/^(file|spreadsheet)-/)
    .elements()
    .map((cell) => cell.textContent?.trim() ?? '');

const nameHeader = () =>
  page.getByRole('columnheader', { name: 'Name' }).first();

const open = async (url: string) => {
  const calls = serveList('/api/v1/drives/files', FILES);
  await renderWithApp(
    <ServiceFilesTab
      serviceFqn="drive-svc"
      showDeleted={false}
      onShowDeletedChange={() => undefined}
    />,
    { url, path: '/' }
  );

  await expect
    .element(page.getByTestId('data-models-table').first(), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return calls;
};

describe(
  'Service Files tab › Name column sorting',
  suiteTimeout(150_000),
  () => {
    test('sorts on the shown name by asking the server, in both directions', async () => {
      const calls = await open('/');

      // Initial load: no sort params sent.
      expect(calls.length).toBeGreaterThan(0);
      expect(calls[0].searchParams.get('sortBy')).toBeNull();
      expect(calls[0].searchParams.get('sortOrder')).toBeNull();

      // Ascending: click writes ?fileSort=asc and the list fetches with it.
      await userEvent.click(nameHeader());

      await expect
        .poll(() => calls[calls.length - 1].searchParams.get('sortOrder'))
        .toBe('asc');

      const ascCall = calls[calls.length - 1];

      expect(ascCall.searchParams.get('sortBy')).toBe('displayName');
      await expect
        .poll(rowLabels)
        .toEqual([...FILES].sort(byLabel).slice(0, PAGE_SIZE).map(label));

      // Descending.
      await userEvent.click(nameHeader());

      await expect
        .poll(() => calls[calls.length - 1].searchParams.get('sortOrder'))
        .toBe('desc');

      const descCall = calls[calls.length - 1];

      expect(descCall.searchParams.get('sortBy')).toBe('displayName');
      await expect
        .poll(rowLabels)
        .toEqual(
          [...FILES].sort(byLabel).reverse().slice(0, PAGE_SIZE).map(label)
        );
    });
  }
);
