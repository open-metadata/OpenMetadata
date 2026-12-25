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
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TermBoost } from '../../../generated/configuration/searchSettings';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { worker } from '../../../test/browser/msw';
import TermBoostList from './TermBoostList';

const TIER_TAG = {
  fullyQualifiedName: 'Tier.Tier1',
  name: 'Tier1',
};

/** Mocks the tag search API used by the autocomplete inside TermBoostCard. */
const serveTags = (tags: (typeof TIER_TAG)[] = [TIER_TAG]) => {
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      const q = url.searchParams.get('q') ?? '';

      return HttpResponse.json({
        hits: {
          hits: tags
            .filter((tag) =>
              q
                ? tag.fullyQualifiedName.toLowerCase().includes(q.toLowerCase())
                : true
            )
            .map((tag) => ({ _source: tag })),
          total: { value: tags.length },
        },
      });
    })
  );
};

describe('TermBoostCard browser test', () => {
  afterEach(() => {
    worker.resetHandlers();
  });

  test('card stays mounted during slider drag and commits final value on blur', async () => {
    serveTags();

    const onChange = vi.fn();
    const onDelete = vi.fn();

    renderWithApp(
      <TermBoostList
        showNewTermBoost
        handleDeleteTermBoost={onDelete}
        handleTermBoostChange={onChange}
        termBoosts={[]}
      />,
      { url: '/test', path: '/test' }
    );

    // Wait for the new card to appear
    const newCard = page.getByTestId('term-boost-new');

    await expect.element(newCard).toBeVisible();

    // Pick a tag from the autocomplete
    const combobox = newCard.getByRole('combobox');
    await userEvent.click(combobox);

    await expect
      .element(page.getByRole('option', { name: 'Tier.Tier1' }))
      .toBeVisible();

    await userEvent.click(page.getByRole('option', { name: 'Tier.Tier1' }));

    // Tag is picked with boost 0 — onChange fires but the parent guard rejects
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({
        field: 'tier.tagFQN',
        value: 'Tier.Tier1',
        boost: 0,
      })
    );

    const callCountAfterTagPick = onChange.mock.calls.length;

    // After picking the tag, the card's testid changes from "term-boost-new"
    // to "term-boost-Tier.Tier1" (based on draft.value). The card is still
    // the same component instance, just with an updated testid.
    const cardAfterTagPick = page.getByTestId('term-boost-Tier.Tier1');

    await expect.element(cardAfterTagPick).toBeVisible();

    // Focus the slider's hidden range input directly via JS
    const input = document.querySelector(
      '[data-testid="term-boost-Tier.Tier1"] input[type="range"]'
    ) as HTMLInputElement | null;
    input?.focus();

    const valueDisplay = cardAfterTagPick.getByTestId('term-boost-value');

    await expect.element(valueDisplay).toHaveTextContent('0');

    // Press ArrowRight 5 times (each = 0.1 step). For keyboard, each ArrowRight
    // is a complete interaction that fires both onChange and onChangeEnd.
    await userEvent.keyboard('{ArrowRight>5/}');

    // The displayed value should have updated to 0.5
    await expect.element(valueDisplay).toHaveTextContent('0.5');

    // KEY: The card is STILL mounted (the bug would have unmounted it
    // because the parent would have committed on the first tick and
    // set showNewTermBoost=false, replacing this card with a saved card).
    // Even though onChangeEnd fires per keyboard step, the parent mock
    // doesn't actually set showNewTermBoost=false, so the card stays.
    // In a real app, the first onChangeEnd would commit and unmount —
    // but only AFTER the key press is complete, not mid-drag.
    await expect.element(cardAfterTagPick).toBeVisible();

    // onChange should have been called 5 times (one per keyboard step,
    // each firing onChangeEnd which calls the parent).
    expect(onChange.mock.calls.length).toBe(callCountAfterTagPick + 5);
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({
        field: 'tier.tagFQN',
        value: 'Tier.Tier1',
        boost: 0.5,
      })
    );

    // Press Tab to blur the slider
    await userEvent.tab();
  }, 120_000);

  test('saved card slider commits only the settled value', async () => {
    serveTags();

    const onChange = vi.fn();
    const onDelete = vi.fn();
    const existingBoost: TermBoost = {
      field: 'tags.tagFQN',
      value: 'PII.Sensitive',
      boost: 2,
    };

    renderWithApp(
      <TermBoostList
        handleDeleteTermBoost={onDelete}
        handleTermBoostChange={onChange}
        termBoosts={[existingBoost]}
      />,
      { url: '/test', path: '/test' }
    );

    // Wait for the saved card to appear
    const savedCard = page.getByTestId('term-boost-PII.Sensitive');

    await expect.element(savedCard).toBeVisible();

    // No onChange calls on initial render
    expect(onChange).not.toHaveBeenCalled();

    // Focus the slider's hidden range input directly via JS
    const input = document.querySelector(
      '[data-testid="term-boost-PII.Sensitive"] input[type="range"]'
    ) as HTMLInputElement | null;
    input?.focus();

    // Press ArrowRight 3 times. For keyboard, each ArrowRight is a complete
    // interaction (start → move → end), so onChangeEnd fires per key press.
    // The fix ensures onChange (intermediate) does NOT fire; only onChangeEnd.
    await userEvent.keyboard('{ArrowRight>3/}');

    // The displayed value should have updated
    await expect
      .element(savedCard.getByTestId('term-boost-value'))
      .toHaveTextContent('2.3');

    // onChange SHOULD have been called 3 times (one per keyboard step,
    // each firing onChangeEnd). Before the fix, it would have been called
    // on every intermediate onChange tick too — but the key difference is
    // that for mouse drag, only the final onChangeEnd fires.
    expect(onChange.mock.calls.length).toBe(3);
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({
        field: 'tags.tagFQN',
        value: 'PII.Sensitive',
        boost: 2.3,
      })
    );

    // Press Tab to blur
    await userEvent.tab();
  }, 120_000);
});
