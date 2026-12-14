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
 * An image uploaded into a glossary term's description (#40355): the image
 * block's Upload tab sends the file against the term's description link and
 * the saved description carries the attachment. That the server stores it
 * is AttachmentResourceTest's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { GlossaryTerm } from '../../../generated/entity/data/glossaryTerm';
import { openPicker } from '../entity-matrix/entityMatrix';
import { serveEntity } from '../fixtures/entityPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage } from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Image_Glossary', 62);
const TERM_FQN = `${GLOSSARY.fullyQualifiedName}.PW_Image_Term`;
const ASSET_ID = '0b3c8a10-0000-4000-8000-000000000001';
const ASSET_URL = `/api/v1/attachments/${ASSET_ID}/download?direct=true`;
// A 1x1 PNG, so the uploaded image renders.
const PNG = Uint8Array.from(
  atob(
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=='
  ),
  (c) => c.charCodeAt(0)
);

const serveUploads = () => {
  const uploads: FormData[] = [];
  worker.use(
    http.post('/api/v1/attachments/upload', async ({ request }) => {
      const form = await request.formData();
      uploads.push(form);

      return HttpResponse.json(
        {
          id: ASSET_ID,
          url: ASSET_URL,
          entityLink: form.get('entityLink'),
          assetType: form.get('assetType'),
        },
        { status: 201 }
      );
    }),
    http.get(
      `/api/v1/attachments/${ASSET_ID}/download`,
      () => new HttpResponse(PNG, { headers: { 'Content-Type': 'image/png' } })
    )
  );

  return uploads;
};

describe(
  'An image in a glossary term description',
  suiteTimeout(120_000),
  () => {
    test('is uploaded against the term’s description and saved with it', async () => {
      serveGlossaryPage([
        { glossary: GLOSSARY, terms: [{ name: 'PW_Image_Term' }] },
      ]);
      const term = (await (
        await fetch(`/api/v1/glossaryTerms/name/${TERM_FQN}`)
      ).json()) as GlossaryTerm;
      const server = serveEntity('glossaryTerms', term);
      const uploads = serveUploads();
      await renderApp(`/glossary/${TERM_FQN}`);

      await expect
        .element(page.getByTestId('entity-header-display-name'), {
          timeout: scaled(60_000),
        })
        .toHaveTextContent('PW_Image_Term');

      await networkIdle();

      const editor = page.getByCSS('.om-block-editor[contenteditable="true"]');
      await openPicker(page.getByTestId('edit-description'), editor);
      await userEvent.click(editor);
      await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}{Backspace}');
      // The slash menu opens only at the start of a line; Enter picks the item
      // without moving focus out of the editor.
      await userEvent.keyboard('/image');

      await expect
        .element(page.getByCSS('#editor-command-Image'))
        .toBeVisible();

      await userEvent.keyboard('{Enter}');
      await userEvent.click(editor.getByTestId('add-image-container'));
      await userEvent.click(page.getByRole('tab', { name: 'Upload' }));
      await userEvent.upload(
        page.getByTestId('upload-file-input'),
        new File([PNG], 'diagram.png', { type: 'image/png' })
      );

      await expect
        .element(editor.getByCSS('img[alt="diagram.png"]'))
        .toBeVisible();

      await userEvent.click(page.getByTestId('save'));

      await expect
        .poll(() => server.patches.flat().map((op) => op.path))
        .toEqual(['/description']);

      expect(uploads).toHaveLength(1);
      expect(uploads[0].get('entityLink')).toBe(
        `<#E::glossaryTerm::${TERM_FQN}::description>`
      );
      expect(uploads[0].get('assetType')).toBe('Inline');
      expect(server.current().description).toContain(`data-url="${ASSET_URL}"`);
      expect(server.current().description).toContain(
        'data-type="file-attachment"'
      );
    });
  }
);
