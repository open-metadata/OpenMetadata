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
import { Button } from '@openmetadata/ui-core-components';
import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { scaled } from '../../../test/browser/timeouts';
import RichTextEditorPreviewNew from './RichTextEditorPreviewNew';

const LONG_COMMENT = Array.from(
  { length: 6 },
  () =>
    'The nightly orders load failed the row count check because the upstream extract arrived late and only partially.'
).join(' ');

// A state change rather than a rerender, so the previewer stays mounted with
// its measured state, as it does when a feed refreshes a comment.
const SwappingPreview = ({ next }: { next: string }) => {
  const [markdown, setMarkdown] = useState(LONG_COMMENT);

  return (
    <>
      <RichTextEditorPreviewNew markdown={markdown} />
      {markdown === next ? null : (
        <Button data-testid="swap-markdown" onPress={() => setMarkdown(next)}>
          swap
        </Button>
      )}
    </>
  );
};

const renderAndSwap = async (next: string) => {
  renderWithApp(<SwappingPreview next={next} />, { url: '/', path: '/' });

  await expect
    .element(page.getByTestId('read-more-button'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();

  await userEvent.click(page.getByTestId('swap-markdown'));

  await expect
    .element(page.getByTestId('swap-markdown'))
    .not.toBeInTheDocument();
};

describe('RichTextEditorPreviewNew show more', () => {
  it('can still expand a long comment after it arrives again as equivalent HTML', async () => {
    // The HTML form renders the same content as the markdown form, so the
    // clamped box keeps its size and nothing triggers a new measurement.
    await renderAndSwap(`<p>${LONG_COMMENT}</p>`);

    await expect.element(page.getByTestId('read-more-button')).toBeVisible();

    await userEvent.click(page.getByTestId('read-more-button'));

    await expect.element(page.getByTestId('read-less-button')).toBeVisible();
  });

  it('drops show more when the comment changes to one that fits', async () => {
    await renderAndSwap('Acknowledged.');

    await expect
      .element(page.getByTestId('read-more-button'))
      .not.toBeInTheDocument();
  });
});
