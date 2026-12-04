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
 * The real react-aria ComboBox behind a query builder value control (the Jest
 * suite stubs it): scrolling to the end of the options must page in the rest
 * of the catalogue, not stop at the first page.
 */
import type {
  AsyncFetchListValuesResult,
  SelectWidgetProps,
} from '@react-awesome-query-builder/ui';
import { describe, expect, test, vi } from 'vitest';
import { render } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import OMSelectWidget from './OMSelectWidget';

const PAGE_SIZE = 50;
const CATALOGUE = Array.from(
  { length: 160 },
  (_, i) => `table-${String(i).padStart(3, '0')}`
);

const fetchPage = async (
  search: string | null,
  offset = 0
): Promise<AsyncFetchListValuesResult> => {
  const matches = CATALOGUE.filter((name) => name.includes(search ?? ''));

  return {
    values: matches
      .slice(offset, offset + PAGE_SIZE)
      .map((name) => ({ value: name, title: name })),
    hasMore: offset + PAGE_SIZE < matches.length,
  };
};

const pagedOffsets = (asyncFetch: ReturnType<typeof vi.fn>) =>
  asyncFetch.mock.calls.flatMap(([, offset]) => (offset ? [offset] : []));

// Below the virtualization threshold the popover scrolls; past it the listbox does. Sizes alone cannot tell: the
// listbox inside the popover overflows itself by a sub-pixel without being scrollable.
const scrollerOf = (element: HTMLElement): HTMLElement =>
  getComputedStyle(element).overflowY === 'auto' || !element.parentElement
    ? element
    : scrollerOf(element.parentElement);

const scrollOptionsToEnd = () => {
  const scroller = scrollerOf(
    page.getByRole('listbox').element() as HTMLElement
  );
  scroller.scrollTop = scroller.scrollHeight;
};

const renderAsyncSelect = async () => {
  const asyncFetch = vi.fn(fetchPage);
  const props = {
    value: null,
    setValue: vi.fn(),
    placeholder: 'Select table',
    readonly: false,
    useAsyncSearch: true,
    asyncFetch,
    field: 'name',
  } as unknown as SelectWidgetProps;

  await render(<OMSelectWidget {...props} />);

  return asyncFetch;
};

describe('OMSelectWidget async paging', () => {
  test('scrolling to the end pages in the rest of the catalogue, then stops', async () => {
    const asyncFetch = await renderAsyncSelect();

    await userEvent.click(page.getByRole('combobox'));

    await expect
      .element(page.getByRole('option', { name: 'table-049' }))
      .toBeInTheDocument();

    for (const offset of [50, 100, 150]) {
      scrollOptionsToEnd();

      await expect.poll(() => pagedOffsets(asyncFetch).at(-1)).toBe(offset);
    }

    scrollOptionsToEnd();

    await expect
      .element(page.getByRole('option', { name: 'table-159' }))
      .toBeVisible();
    expect(pagedOffsets(asyncFetch)).toEqual([50, 100, 150]);
  });

  test('pages through the typed search, not the default list', async () => {
    const asyncFetch = await renderAsyncSelect();
    const input = page.getByRole('combobox');

    await userEvent.click(input);
    await userEvent.fill(input, 'table-1');

    await expect
      .element(page.getByRole('option', { name: 'table-149' }))
      .toBeInTheDocument();

    scrollOptionsToEnd();

    await expect
      .element(page.getByRole('option', { name: 'table-159' }))
      .toBeInTheDocument();
    expect(asyncFetch).toHaveBeenLastCalledWith('table-1', PAGE_SIZE);
    await expect
      .element(page.getByRole('option', { name: 'table-000' }))
      .not.toBeInTheDocument();
  });
});
