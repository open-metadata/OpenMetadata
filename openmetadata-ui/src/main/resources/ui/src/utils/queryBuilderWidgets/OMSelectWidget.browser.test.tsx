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
import { useState } from 'react';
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

// -1 until a virtualized listbox does the scrolling, then how far down it sits.
const virtualizedScrollTop = () => {
  const listbox = page.getByRole('listbox').element() as HTMLElement;

  return getComputedStyle(listbox).overflowY === 'auto'
    ? listbox.scrollTop
    : -1;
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
const StatefulSelect = ({
  asyncFetch,
}: {
  asyncFetch: ReturnType<typeof vi.fn>;
}) => {
  const [value, setValue] = useState<string | null>(null);
  const props = {
    value,
    setValue,
    placeholder: 'Select table',
    readonly: false,
    useAsyncSearch: true,
    asyncFetch,
    field: 'name',
  } as unknown as SelectWidgetProps;

  return <OMSelectWidget {...props} />;
};

const renderAsyncSelect = async (
  asyncFetch: ReturnType<typeof vi.fn> = vi.fn(fetchPage)
) => {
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

  test('keeps its place when a page takes the list past 100 options', async () => {
    const asyncFetch = await renderAsyncSelect();

    await userEvent.click(page.getByRole('combobox'));

    await expect
      .element(page.getByRole('option', { name: 'table-049' }))
      .toBeInTheDocument();

    for (const offset of [50, 100]) {
      // Scroll on every poll: a scroll that lands while the previous page is still in flight is ignored.
      await expect
        .poll(() => {
          scrollOptionsToEnd();

          return pagedOffsets(asyncFetch).at(-1);
        })
        .toBe(offset);
    }

    // The page at offset 100 takes the list to 150 options, and a virtualized listbox takes over the scrolling.
    await expect.poll(virtualizedScrollTop).toBeGreaterThan(0);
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

  test('drops a page that lands after a new search replaced the list', async () => {
    const { asyncFetch, releasePages } = holdLaterPages();
    await renderAsyncSelect(asyncFetch);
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
    expect(pagedOffsets(asyncFetch)).toEqual([PAGE_SIZE]);
  });

  test('a value picked from a later page keeps its name after the list reopens', async () => {
    const asyncFetch = vi.fn(fetchPage);
    await render(<StatefulSelect asyncFetch={asyncFetch} />);
    const input = page.getByRole('combobox');

    await userEvent.click(input);

    await expect
      .element(page.getByRole('option', { name: 'table-049' }))
      .toBeInTheDocument();

    // Scroll on every poll: a scroll that lands while the previous page is still in flight is ignored.
    await expect
      .poll(() => {
        scrollOptionsToEnd();

        return pagedOffsets(asyncFetch).at(-1);
      })
      .toBe(PAGE_SIZE);

    await userEvent.click(page.getByRole('option', { name: 'table-060' }));

    await expect.element(input).toHaveValue('table-060');

    // Reopening goes back to the first page, which does not hold table-060.
    await userEvent.tab();
    await userEvent.click(input);

    await expect
      .element(page.getByRole('option', { name: 'table-000' }))
      .toBeInTheDocument();
    // React Aria echoes the picked label when the list reopens; that is not a search.
    expect(asyncFetch).not.toHaveBeenCalledWith('table-060');

    await userEvent.tab();

    await expect.element(input).toHaveValue('table-060');
  });
});

describe('OMSelectWidget async search', () => {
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
    await renderAsyncSelect(asyncFetch);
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
