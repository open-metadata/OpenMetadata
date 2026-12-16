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
 * playwright/e2e/Features/ContextCenterArchive.spec.ts "archive page
 * lazy-loads more rows on scroll within its own scroll container": the archive
 * lists the first page of soft-deleted files and, scrolled to the bottom of its
 * own container, asks for the next cursor and appends those rows.
 */
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { ContextFile } from '../../../generated/entity/data/contextFile';
// Registers the `getByCSS` locator.
import '../../../test/browser/entity-matrix/entityMatrix';
import { many, uid } from '../../../test/browser/fixtures/entities';
import { encodeCursor, serveList } from '../../../test/browser/fixtures/paging';
import { ADMIN, servePersona } from '../../../test/browser/fixtures/personas';
import { renderApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

/** More than two pages, so the second page also carries a cursor. */
const ARCHIVED = many(40, (index): ContextFile => {
  const name = `pw_archived_${index}.txt`;

  return {
    id: uid('a7c41fed', index),
    name,
    fullyQualifiedName: name,
    displayName: name,
    fileExtension: 'txt',
    deleted: true,
    updatedBy: ADMIN.user.name,
    updatedAt: 1_778_756_959_299 - index,
    version: 0.2,
  };
});

const shownRows = () =>
  page
    .getByTestId('archive-view')
    .getByCSS('[data-testid^="archive-row-"]')
    .elements().length;

describe('Context Center archive', suiteTimeout(90_000), () => {
  test(
    'lazy-loads more rows on scroll within its own scroll container',
    async () => {
      servePersona(ADMIN);
      const lists = serveList('/api/v1/contextCenter/drive/files', ARCHIVED);
      await page.viewport(1280, 720);
      await renderApp('/context-center/archive', ADMIN.user);

      await expect
        .element(page.getByTestId(`archive-row-${ARCHIVED[0].id}`), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      const [first] = lists;
      const limit = Number(first.searchParams.get('limit'));

      expect(first.searchParams.get('include')).toBe('deleted');
      expect(first.searchParams.has('after')).toBe(false);
      expect(limit).toBeLessThan(ARCHIVED.length / 2);
      expect(shownRows()).toBe(limit);

      const view = page.getByTestId('archive-view').element();
      // In the app the page fills a viewport-high root, so the archive list
      // is the element that scrolls; the test container has no height of its
      // own, so give it the viewport's.
      const archivePage = page
        .getByTestId('context-center-archive-page')
        .element() as HTMLElement;
      (archivePage.parentElement as HTMLElement).style.height = '100vh';

      await expect.poll(() => view.scrollHeight > view.clientHeight).toBe(true);

      view.scrollTop = view.scrollHeight;

      await expect.poll(shownRows).toBe(2 * limit);
      expect(lists).toHaveLength(2);
      expect(lists[1].searchParams.get('after')).toBe(encodeCursor(limit));
      expect(lists[1].searchParams.get('include')).toBe('deleted');
      await expect
        .element(page.getByTestId(`archive-row-${ARCHIVED[limit].id}`))
        .toBeInTheDocument();
    },
    scaled(90_000)
  );
});
