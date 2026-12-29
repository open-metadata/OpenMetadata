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
 * The real Autocomplete behind a query builder multi-value control (the Jest
 * suite stubs it): scrolling to the end of the options must page in the rest
 * of the catalogue, not stop at the first page.
 */
import type {
  AsyncFetchListValuesResult,
  MultiSelectWidgetProps,
} from '@react-awesome-query-builder/ui';
import { useState } from 'react';
import { describe, expect, test, vi } from 'vitest';
import { render } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import OMMultiSelectWidget from './OMMultiSelectWidget';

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

// More than the 500 labels the widget caches, so the first pages leave the cache by the end of the list.
const NAMED_TOTAL = 600;

const fetchNamed = async (
  _search: string | null,
  offset = 0
): Promise<AsyncFetchListValuesResult> => ({
  values: Array.from(
    { length: Math.min(PAGE_SIZE, NAMED_TOTAL - offset) },
    (_, i) => {
      const n = String(offset + i).padStart(3, '0');

      return { value: `id-${n}`, title: `Name ${n}` };
    }
  ),
  hasMore: offset + PAGE_SIZE < NAMED_TOTAL,
});

const pagedOffsets = (asyncFetch: ReturnType<typeof vi.fn>) =>
  asyncFetch.mock.calls.flatMap(([, offset]) => (offset ? [offset] : []));

// Below the virtualization threshold the popover scrolls; past it the listbox does. Sizes alone cannot tell: the
// listbox inside the popover can overflow itself by a sub-pixel without being scrollable.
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

// Holds every later page until the test releases it, so a search can land while one is in flight.
const holdLaterPages = () => {
  let releasePages: () => void = () => undefined;
  const held = new Promise<void>((resolve) => {
    releasePages = resolve;
  });
  const asyncFetch = vi.fn(async (search: string | null, offset = 0) => {
    if (offset > 0) {
      await held;
    }

    return fetchPage(search, offset);
  });

  return { asyncFetch, releasePages: () => releasePages() };
};

// A pick has to reach `value`, so this holds it the way the query builder does.
const StatefulMultiSelect = ({
  asyncFetch,
}: {
  asyncFetch: ReturnType<typeof vi.fn>;
}) => {
  const [value, setValue] = useState<string[] | null>([]);
  const props = {
    value,
    setValue,
    placeholder: 'Select names',
    readonly: false,
    useAsyncSearch: true,
    asyncFetch,
  } as unknown as MultiSelectWidgetProps;

  return <OMMultiSelectWidget {...props} />;
};

const renderAsyncMultiSelect = async (
  asyncFetch: ReturnType<typeof vi.fn> = vi.fn(fetchPage),
  value: string[] = []
) => {
  const props = {
    value,
    setValue: vi.fn(),
    placeholder: 'Select tables',
    readonly: false,
    useAsyncSearch: true,
    asyncFetch,
  } as unknown as MultiSelectWidgetProps;

  await render(<OMMultiSelectWidget {...props} />);

  return asyncFetch;
};

describe('OMMultiSelectWidget async paging', () => {
  test('scrolling to the end pages in the rest of the catalogue, then stops', async () => {
    const asyncFetch = await renderAsyncMultiSelect();

    await userEvent.click(page.getByRole('combobox'));

    await expect
      .element(page.getByRole('option', { name: 'table-049' }))
      .toBeInTheDocument();

    for (const offset of [50, 100, 150]) {
      // Scroll on every poll: a scroll that lands while the previous page is still in flight is ignored.
      await expect
        .poll(() => {
          scrollOptionsToEnd();

          return pagedOffsets(asyncFetch).at(-1);
        })
        .toBe(offset);
    }

    scrollOptionsToEnd();

    await expect
      .element(page.getByRole('option', { name: 'table-159' }))
      .toBeVisible();
    expect(pagedOffsets(asyncFetch)).toEqual([50, 100, 150]);
  });

  test('pages through the typed search, not the default list', async () => {
    const asyncFetch = await renderAsyncMultiSelect();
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

  test('drops a page that lands after a new search replaced the list', async () => {
    const { asyncFetch, releasePages } = holdLaterPages();
    await renderAsyncMultiSelect(asyncFetch);
    const input = page.getByRole('combobox');

    await userEvent.click(input);

    await expect
      .element(page.getByRole('option', { name: 'table-049' }))
      .toBeInTheDocument();

    scrollOptionsToEnd();

    await expect.poll(() => pagedOffsets(asyncFetch)).toEqual([PAGE_SIZE]);

    await userEvent.fill(input, 'table-15');

    await expect
      .element(page.getByRole('option', { name: 'table-159' }))
      .toBeInTheDocument();

    releasePages();
    const latePage = asyncFetch.mock.calls.findIndex(
      ([, offset]) => offset === PAGE_SIZE
    );
    await asyncFetch.mock.results[latePage].value;
    // A round trip through the browser gives React time to commit whatever the late page set.
    await userEvent.hover(input);

    expect(page.getByRole('option', { name: 'table-050' }).query()).toBeNull();
    await expect
      .element(page.getByRole('option', { name: 'table-150' }))
      .toBeInTheDocument();
  });

  test('a picked value keeps its name after scrolling past the label cache', async () => {
    const asyncFetch = vi.fn(fetchNamed);
    await renderAsyncMultiSelect(asyncFetch, ['id-000']);

    await userEvent.click(page.getByRole('combobox'));

    await expect
      .element(page.getByTestId('autocomplete-selected-item'))
      .toHaveTextContent('Name 000');

    for (let offset = PAGE_SIZE; offset < NAMED_TOTAL; offset += PAGE_SIZE) {
      // Scroll on every poll: a scroll that lands while the previous page is still in flight is ignored.
      await expect
        .poll(() => {
          scrollOptionsToEnd();

          return pagedOffsets(asyncFetch).at(-1);
        })
        .toBe(offset);
    }

    await expect
      .element(page.getByRole('option', { name: 'Name 599' }))
      .toBeInTheDocument();
    await expect
      .element(page.getByTestId('autocomplete-selected-item'))
      .toHaveTextContent('Name 000');
  });

  test('a value picked from an evicted page keeps its name', async () => {
    const asyncFetch = vi.fn(fetchNamed);
    await render(<StatefulMultiSelect asyncFetch={asyncFetch} />);

    await userEvent.click(page.getByRole('combobox'));

    await expect
      .element(page.getByRole('option', { name: 'Name 049' }))
      .toBeInTheDocument();

    for (let offset = PAGE_SIZE; offset < NAMED_TOTAL; offset += PAGE_SIZE) {
      // Scroll on every poll: a scroll that lands while the previous page is still in flight is ignored.
      await expect
        .poll(() => {
          scrollOptionsToEnd();

          return pagedOffsets(asyncFetch).at(-1);
        })
        .toBe(offset);
    }

    await expect
      .element(page.getByRole('option', { name: 'Name 599' }))
      .toBeInTheDocument();

    // Back up to page 2, whose labels left the cache while the later pages loaded.
    const rowHeight = (
      page.getByRole('option').first().element() as HTMLElement
    ).getBoundingClientRect().height;
    scrollerOf(page.getByRole('listbox').element() as HTMLElement).scrollTop =
      rowHeight * 58;

    await userEvent.click(page.getByRole('option', { name: 'Name 060' }));

    await expect
      .element(page.getByTestId('autocomplete-selected-item'))
      .toHaveTextContent('Name 060');
  });
});

describe('OMMultiSelectWidget async search', () => {
  test('replaces the options with the loading state until the search answers', async () => {
    let answerSearch: () => void = () => undefined;
    const searched = new Promise<void>((resolve) => {
      answerSearch = resolve;
    });
    const asyncFetch = vi.fn(async (search: string | null, offset = 0) => {
      if (search) {
        await searched;
      }

      return fetchPage(search, offset);
    });
    await renderAsyncMultiSelect(asyncFetch);
    const input = page.getByRole('combobox');

    await userEvent.click(input);

    await expect
      .element(page.getByRole('option', { name: 'table-000' }))
      .toBeInTheDocument();

    await userEvent.fill(input, 'table-15');

    await expect.element(page.getByRole('status')).toBeInTheDocument();
    await expect
      .element(page.getByRole('option', { name: 'table-000' }))
      .not.toBeInTheDocument();

    answerSearch();

    await expect
      .element(page.getByRole('option', { name: 'table-150' }))
      .toBeInTheDocument();
    await expect.element(page.getByRole('status')).not.toBeInTheDocument();
  });
});
