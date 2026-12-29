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
import { act, renderHook } from '@testing-library/react';
import { ReactNode } from 'react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { useNameSort } from './useNameSort';

const renderNameSort = (initialEntry: string, urlKey?: string) => {
  const onSortChange = jest.fn();
  const wrapper = ({ children }: { children: ReactNode }) => (
    <MemoryRouter initialEntries={[initialEntry]}>{children}</MemoryRouter>
  );
  const view = renderHook(
    () => ({
      sort: useNameSort(onSortChange, urlKey),
      location: useLocation(),
    }),
    { wrapper }
  );

  return { ...view, onSortChange };
};

describe('useNameSort', () => {
  it('reads the order from the URL', () => {
    const { result } = renderNameSort('/service?nameSort=desc');

    expect(result.current.sort.nameSort).toBe('desc');
    expect(result.current.sort.nameColumnSortOrder).toBe('descend');
  });

  it('ignores an unknown value in the URL', () => {
    const { result } = renderNameSort('/service?nameSort=sideways');

    expect(result.current.sort.nameSort).toBeUndefined();
    expect(result.current.sort.nameColumnSortOrder).toBeNull();
  });

  it('writes a header sort to the URL and resets the page first', () => {
    const { result, onSortChange } = renderNameSort('/service');

    act(() => {
      result.current.sort.handleNameSortChange(
        {},
        {},
        { order: 'ascend' },
        { action: 'sort' }
      );
    });

    expect(onSortChange).toHaveBeenCalledTimes(1);
    expect(result.current.sort.nameSort).toBe('asc');
    expect(result.current.location.search).toContain('nameSort=asc');
  });

  it('clears the URL order when the sort is removed', () => {
    const { result } = renderNameSort('/service?nameSort=asc');

    act(() => {
      result.current.sort.handleNameSortChange(
        {},
        {},
        { order: null },
        { action: 'sort' }
      );
    });

    expect(result.current.sort.nameSort).toBeUndefined();
    expect(result.current.location.search).not.toContain('nameSort');
  });

  it('leaves the sort alone for paging and filter events', () => {
    const { result, onSortChange } = renderNameSort('/service?nameSort=asc');

    act(() => {
      result.current.sort.handleNameSortChange(
        {},
        {},
        { order: 'descend' },
        { action: 'filter' }
      );
    });

    expect(onSortChange).not.toHaveBeenCalled();
    expect(result.current.sort.nameSort).toBe('asc');
  });

  it('keeps separate lists on one page apart through their own URL key', () => {
    const { result } = renderNameSort(
      '/service?nameSort=asc&fileSort=desc',
      'fileSort'
    );

    expect(result.current.sort.nameSort).toBe('desc');
  });
});
