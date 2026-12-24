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
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { useLineageFilterLink } from './useLineageFilterLink';

jest.mock('../../../hooks/useCustomLocation/useCustomLocation');

const OWNER = { key: 'ana', label: 'Ana' };
const LINKED = JSON.stringify({ ownerDisplayName: [OWNER] });
const ownersInBar = () =>
  useLineageStore
    .getState()
    .selectedQuickFilters.find(({ key }) => key === 'ownerDisplayName')?.value;

const renderAt = (link: string) =>
  renderHook(
    () => ({ isRead: useLineageFilterLink(), search: useLocation().search }),
    {
      wrapper: ({ children }: { children: ReactNode }) => (
        <MemoryRouter initialEntries={[link]}>{children}</MemoryRouter>
      ),
    }
  );
const filtersIn = (search: string) =>
  new URLSearchParams(search).get('filters');

describe('useLineageFilterLink', () => {
  beforeEach(() => {
    (useCustomLocation as jest.Mock).mockImplementation(() => useLocation());
    useLineageStore.getState().reset();
  });

  it('puts the filters of the link in the filter bar', async () => {
    const { result } = renderAt(`/?filters=${encodeURIComponent(LINKED)}`);
    await waitFor(() => expect(result.current.isRead).toBe(true));

    expect(ownersInBar()).toEqual([OWNER]);
  });

  it('writes a filter that is chosen to the link', async () => {
    const { result } = renderAt('/?mode=lineage');
    act(() =>
      useLineageStore
        .getState()
        .setSelectedQuickFilters([
          { key: 'ownerDisplayName', label: 'owners', value: [OWNER] },
        ])
    );

    await waitFor(() => expect(filtersIn(result.current.search)).toBe(LINKED));

    expect(result.current.search).toContain('mode=lineage');
  });

  it('takes the filters out of the link when they are cleared', async () => {
    const { result } = renderAt(`/?filters=${encodeURIComponent(LINKED)}`);
    await waitFor(() => expect(result.current.isRead).toBe(true));
    act(() => useLineageStore.getState().setSelectedQuickFilters([]));

    await waitFor(() => expect(filtersIn(result.current.search)).toBeNull());
  });

  it('opens a link whose filters were cut off', async () => {
    const { result } = renderAt('/?filters=%7B%22own');
    await waitFor(() => expect(result.current.isRead).toBe(true));

    expect(useLineageStore.getState().selectedQuickFilters).toEqual([]);
  });
});
