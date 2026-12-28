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
 * The PNG export of a table's Lineage tab draws the edges. The canvas draws
 * them on a <canvas> outside `.react-flow__viewport`, so a DOM capture alone
 * leaves them out (#29124); the export paints them in its own overlay. Replaces
 * playwright/e2e/Features/LineageExportPNGSnapshot.spec.ts, which checked the
 * file size: this decodes the image and counts the edge stroke's pixels.
 */
import { HelmetProvider } from 'react-helmet-async';
import { afterEach, describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DocumentTitleProvider } from '../../../components/common/DocumentTitle/DocumentTitleProvider';
import { EntityExportModalProvider } from '../../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import { EXPORT_EDGE_RGB } from '../../../utils/CanvasUtils';
import { lineageTable, LINEAGE_ROOT, serveLineage } from '../fixtures/lineage';
import { renderApp, RenderAppOptions } from '../renderWithApp';
import { scaled } from '../timeouts';

const ROOT_FQN = LINEAGE_ROOT.fullyQualifiedName ?? '';
// The three edges paint about 3,800 pixels of drawEdgesForExport's colour; without them the nodes'
// own borders and icons account for a few dozen.
const MIN_EDGE_PIXELS = 1_000;

// AppRoot and AuthenticatedApp provide these; renderApp mounts below them.
const WITH_PROVIDERS: RenderAppOptions = {
  wrap: (app) => (
    <HelmetProvider>
      <DocumentTitleProvider>
        <EntityExportModalProvider>{app}</EntityExportModalProvider>
      </DocumentTitleProvider>
    </HelmetProvider>
  ),
};

/**
 * Records each file the page downloads (an `<a download>` it clicks, on a
 * blob URL it made) with its contents, and keeps the browser from saving it.
 */
const recordBlobDownloads = () => {
  const blobs = new Map<string, Blob>();
  const files: Array<{ name: string; blob?: Blob }> = [];
  const createObjectURL = URL.createObjectURL.bind(URL);
  vi.spyOn(URL, 'createObjectURL').mockImplementation((object) => {
    const url = createObjectURL(object);
    if (object instanceof Blob) {
      blobs.set(url, object);
    }

    return url;
  });
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
    this: HTMLAnchorElement
  ) {
    files.push({ name: this.download, blob: blobs.get(this.href) });
  });

  return files;
};

/** The number of pixels in the image whose colour is within 2 of `rgb`. */
const countPixels = async (png: Blob, rgb: readonly number[]) => {
  const bitmap = await createImageBitmap(png);
  const canvas = new OffscreenCanvas(bitmap.width, bitmap.height);
  const ctx = canvas.getContext('2d');
  ctx?.drawImage(bitmap, 0, 0);
  const data = ctx?.getImageData(0, 0, bitmap.width, bitmap.height).data ?? [];
  let count = 0;
  for (let i = 0; i < data.length; i += 4) {
    if (rgb.every((value, c) => Math.abs(data[i + c] - value) <= 2)) {
      count += 1;
    }
  }

  return count;
};

afterEach(() => {
  vi.restoreAllMocks();
});

describe('Lineage PNG export', () => {
  test(
    'the exported PNG includes the edges between the nodes',
    async () => {
      const upstream = lineageTable(1, 'pw_png_upstream');
      const downstream = [
        lineageTable(2, 'pw_png_orders'),
        lineageTable(3, 'pw_png_customers'),
      ];
      const calls = serveLineage({
        upstream: [{ doc: upstream, depth: 1 }],
        downstream: downstream.map((doc) => ({ doc, depth: 1 })),
      });
      const downloads = recordBlobDownloads();

      await renderApp(
        `/table/${encodeURIComponent(ROOT_FQN)}/lineage?fullscreen=true`,
        undefined,
        WITH_PROVIDERS
      );

      for (const doc of [upstream, ...downstream]) {
        await expect
          .element(page.getByTestId(`lineage-node-${doc.fullyQualifiedName}`), {
            timeout: scaled(60_000),
          })
          .toBeVisible();
      }

      expect(calls.canvas.length).toBeGreaterThan(0);

      await userEvent.click(page.getByTestId('export-button'));
      const modal = page.getByTestId('export-entity-modal');

      // The entity lineage export offers CSV first.
      await expect
        .element(modal.getByTestId('export-type-select'))
        .toHaveTextContent('CSV');

      await userEvent.click(
        modal.getByTestId('export-type-select').getByRole('button')
      );
      await userEvent.click(page.getByRole('option', { name: /PNG/ }));

      await expect
        .element(modal.getByTestId('export-type-select'))
        .toHaveTextContent('PNG');

      await userEvent.click(modal.getByTestId('submit-button'));

      await expect
        .poll(() => downloads, { timeout: scaled(60_000) })
        .toEqual([
          { name: expect.stringMatching(/\.png$/), blob: expect.any(Blob) },
        ]);

      const [{ blob }] = downloads;

      expect(blob?.type).toBe('image/png');
      // A PNG export must not start the CSV export job.
      expect(calls.exports).toHaveLength(0);

      expect(await countPixels(blob as Blob, EXPORT_EDGE_RGB)).toBeGreaterThan(
        MIN_EDGE_PIXELS
      );
    },
    scaled(120_000)
  );
});
