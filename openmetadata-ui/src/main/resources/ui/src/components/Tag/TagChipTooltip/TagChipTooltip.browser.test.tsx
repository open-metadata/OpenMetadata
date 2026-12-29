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
import { afterEach, describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { TagChipTooltip } from './TagChipTooltip';

describe('TagChipTooltip', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  test('a keyboard user tabs to the chip link and sees its tooltip, and the trigger raises no focus warnings', async () => {
    const warn = vi.spyOn(console, 'warn');
    renderWithApp(
      <>
        <button type="button">before</button>
        <TagChipTooltip title="Tier.Tier2 description">
          <a href="/tag/Tier.Tier2">Tier2</a>
        </TagChipTooltip>
      </>,
      { url: '/', path: '/' }
    );

    await userEvent.click(page.getByRole('button', { name: 'before' }));
    await userEvent.keyboard('{Tab}');

    await expect
      .element(page.getByRole('link', { name: 'Tier2' }))
      .toHaveFocus();
    await expect
      .element(page.getByRole('tooltip'))
      .toHaveTextContent('Tier.Tier2 description');

    await userEvent.keyboard('{Tab}');

    await expect.element(page.getByRole('tooltip')).not.toBeInTheDocument();
    expect(
      warn.mock.calls.filter(([message]) =>
        String(message).includes('<Focusable>')
      )
    ).toEqual([]);
  });
});
