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
 * Pictures in an article: added from a file to the text or to a suggestion, and refused with a
 * reason. The whole signed-in app is real; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import {
  articleBody,
  AUTOSAVE_WAIT,
  moveCursor,
  openArticle,
  pickMode,
} from '../../../../test/browser/app-mode/articlePage';
import { makeSuggestion } from '../../../../test/browser/fixtures/inlineReviews';
import { makeArticle } from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DENIED_EVERY_OPERATION,
} from '../../../../test/browser/fixtures/personas';
import { ADMIN_OWNER } from '../../../../test/browser/fixtures/user';
import { worker } from '../../../../test/browser/msw';
import { networkIdle } from '../../../../test/browser/network';
import { suiteTimeout } from '../../../../test/browser/timeouts';

const EMPTY_IMAGE =
  '<div data-type="file-attachment" data-url="" data-mimetype="image" data-is-image="true"></div>';
const ARTICLE = makeArticle(1, {
  displayName: 'PII Handling',
  description: `<p>Before.</p>${EMPTY_IMAGE}<p>After.</p>`,
  owners: [ADMIN_OWNER],
});
const ASSET_ID = '0b3c8a10-0000-4000-8000-000000000001';
const ASSET_URL = `/api/v1/attachments/${ASSET_ID}/download?direct=true`;
// A 1x1 PNG, so the uploaded image renders.
const PNG = Uint8Array.from(
  atob(
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=='
  ),
  (character) => character.charCodeAt(0)
);
const picture = () => new File([PNG], 'flow.png', { type: 'image/png' });

const serveUploads = () =>
  worker.use(
    http.post('/api/v1/attachments/upload', () =>
      HttpResponse.json({ id: ASSET_ID, url: ASSET_URL }, { status: 201 })
    ),
    http.get(
      `/api/v1/attachments/${ASSET_ID}/download`,
      () => new HttpResponse(PNG, { headers: { 'Content-Type': 'image/png' } })
    )
  );

/** Uploads are answered once `finish` is called. */
const holdUploads = () => {
  let finish = () => {};
  const uploaded = new Promise<void>((resolve) => {
    finish = resolve;
  });
  const serve = () => {
    serveUploads();
    worker.use(
      http.post('/api/v1/attachments/upload', async () => {
        await uploaded;

        return HttpResponse.json(
          { id: ASSET_ID, url: ASSET_URL },
          { status: 201 }
        );
      })
    );
  };

  return { finish, serve };
};

const refuseUploads = () =>
  worker.use(
    http.post('/api/v1/attachments/upload', () =>
      HttpResponse.json(
        { code: 500, message: 'Object storage is disabled' },
        { status: 500 }
      )
    )
  );

const dropOn = async (target: Locator) => {
  await expect.element(target).toBeVisible();

  const { left, top, width, height } = target.element().getBoundingClientRect();
  const dataTransfer = new DataTransfer();
  dataTransfer.items.add(picture());
  target.element().dispatchEvent(
    new DragEvent('drop', {
      bubbles: true,
      cancelable: true,
      clientX: left + width / 2,
      clientY: top + height / 2,
      dataTransfer,
    })
  );
};

const text = () => articleBody().first();
const images = () => text().getByTestId('image-container');

const addImageBlock = async () => {
  await userEvent.click(text().getByText('Before.'));
  await moveCursor('{End}');
  await userEvent.keyboard('{Enter}/image');

  await expect
    .element(page.getByRole('menuitem', { name: 'Image' }))
    .toBeVisible();

  await userEvent.keyboard('{Enter}');
};

describe('Pictures in an article', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  test('a file dropped on an empty image fills it', async () => {
    const { drafts } = await openArticle(ADMIN, ARTICLE, [], serveUploads);
    await dropOn(text().getByText('Drop an image'));

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toContain(`data-url="${ASSET_URL}"`);
    await expect.element(images()).toBeVisible();
    await expect
      .element(text().getByText('Drop an image'))
      .not.toBeInTheDocument();
    expect(drafts.saves.at(-1)?.content).toMatch(
      /^<p>Before\.<\/p><div [^>]*><\/div><p>After\.<\/p>$/
    );

    await networkIdle();
  });

  test('words copied with a picture of them are pasted as words', async () => {
    const { drafts } = await openArticle(ADMIN, ARTICLE, [], serveUploads);
    await userEvent.click(text().getByText('Before.'));
    await moveCursor('{End}');
    const clipboardData = new DataTransfer();
    clipboardData.setData('text/plain', ' Copied cells');
    clipboardData.items.add(picture());
    text()
      .element()
      .dispatchEvent(
        new ClipboardEvent('paste', {
          bubbles: true,
          cancelable: true,
          clipboardData,
        })
      );

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toContain('Copied cells');
    expect(drafts.saves.at(-1)?.content).not.toContain(ASSET_URL);

    await networkIdle();
  });

  test('words typed while a picture uploads are saved without the unfinished picture', async () => {
    const { finish, serve } = holdUploads();
    const { drafts } = await openArticle(ADMIN, ARTICLE, [], serve);
    await dropOn(text().getByText('Drop an image'));
    await userEvent.click(text().getByText('Before.'));
    await moveCursor('{End}');
    await userEvent.keyboard(' Now');

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toContain('Before. Now');
    expect(
      drafts.saves.filter(({ content }) => content.includes('data-uploading'))
    ).toEqual([]);

    finish();

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toContain(`data-url="${ASSET_URL}"`);

    await networkIdle();
  });

  test('a picture that is still uploading when suggesting starts is saved once it is there', async () => {
    const { finish, serve } = holdUploads();
    const { drafts } = await openArticle(ADMIN, ARTICLE, [], serve);
    await dropOn(text().getByText('Drop an image'));
    await pickMode('Suggesting');
    finish();

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toContain(`data-url="${ASSET_URL}"`);
    await expect.element(images()).toBeVisible();

    await networkIdle();
  });

  test('a suggestion accepted while a picture uploads leaves out the unfinished picture', async () => {
    const { finish, serve } = holdUploads();
    const { reviewed } = await openArticle(
      ADMIN,
      ARTICLE,
      [makeSuggestion(1, 'After.', 'Later.')],
      serve
    );
    await dropOn(text().getByText('Drop an image'));
    await userEvent.click(text().getByRole('button', { name: 'Accept' }));

    await expect.poll(() => reviewed.decisions.length).toBe(1);
    expect(reviewed.decisions[0].draft?.content).toContain('<p>Later.</p>');
    expect(reviewed.decisions[0].draft?.content).not.toContain(
      'data-uploading'
    );

    finish();

    await expect.element(images()).toBeVisible();

    await networkIdle();
  });

  test('without object storage it says why and leaves the words alone', async () => {
    await openArticle(ADMIN, ARTICLE, [], refuseUploads);
    await dropOn(text().getByText('Drop an image'));

    await expect
      .element(page.getByText('Object storage is disabled'))
      .toBeVisible();
    await expect.element(images()).not.toBeInTheDocument();
    await expect.element(text().getByText('Before.')).toBeVisible();
    await expect.element(text().getByText('After.')).toBeVisible();

    await networkIdle();
  });

  test('the description of a picture is written when editing, and only read when suggesting', async () => {
    await openArticle(ADMIN, ARTICLE);
    const description = text().getByRole('textbox', { name: 'Description' });

    await expect.element(description).not.toHaveAttribute('readonly');

    await pickMode('Suggesting');

    await expect.element(description).toHaveAttribute('readonly');
  });

  test('a picture can be suggested', async () => {
    const { reviewed } = await openArticle(ADMIN, ARTICLE, [], serveUploads);
    await pickMode('Suggesting');
    await addImageBlock();
    const newBlock = page.getByTestId('new-block');
    await userEvent.click(newBlock.getByTestId('add-image-container'));
    await userEvent.click(page.getByRole('tab', { name: 'Upload' }));
    await userEvent.upload(page.getByTestId('upload-file-input'), picture());

    await expect
      .element(newBlock.getByCSS('img[alt="flow.png"]'))
      .toBeVisible();

    await userEvent.click(newBlock.getByRole('button', { name: 'Suggest' }));

    await expect.poll(() => reviewed.creates.length).toBe(1);
    expect(reviewed.creates[0]).toMatchObject({
      replacement: expect.stringContaining(`data-url="${ASSET_URL}"`),
      replacementType: 'Blocks',
    });

    await networkIdle();
  });

  test('someone who may not edit suggests a picture by its address only', async () => {
    await openArticle(DENIED_EVERY_OPERATION, ARTICLE);
    await pickMode('Suggesting');
    await addImageBlock();
    await userEvent.click(
      page.getByTestId('new-block').getByTestId('add-image-container')
    );

    await expect.element(page.getByRole('tab', { name: 'Link' })).toBeVisible();
    await expect
      .element(page.getByRole('tab', { name: 'Upload' }))
      .not.toBeInTheDocument();
  });
});
