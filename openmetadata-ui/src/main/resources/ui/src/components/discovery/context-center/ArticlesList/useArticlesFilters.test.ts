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
import { EntityFields } from '../../../../enums/AdvancedSearch.enum';
import { EntityStatus } from '../../../../generated/entity/data/page';
import { useArticlesFilters } from './useArticlesFilters';

const useWithFilters = () => useArticlesFilters();

describe('useArticlesFilters', () => {
  const renderFiltered = () => {
    const { result } = renderHook(useWithFilters);
    act(() => {
      result.current.setView('mine');
      result.current.setSearchText(' risk ');
      result.current.setStatuses([EntityStatus.Draft]);
      result.current.changeQuickFilter({
        key: EntityFields.OWNERS,
        label: 'label.owner-plural',
        value: [
          { key: 'ana', label: 'Ana' },
          { key: 'ben', label: 'Ben' },
        ],
      });
    });

    return result;
  };
  const labels = (result: ReturnType<typeof renderFiltered>) =>
    result.current.active.map(({ label }) => label);

  it('lists everything the articles are narrowed to', () => {
    expect(labels(renderFiltered())).toEqual([
      '“risk”',
      'label.draft',
      'Ana',
      'Ben',
    ]);
  });

  it('takes away one part and keeps the others', () => {
    const result = renderFiltered();

    act(() =>
      result.current.active.find(({ label }) => label === 'Ana')?.onRemove()
    );
    act(() =>
      result.current.active
        .find(({ label }) => label === 'label.draft')
        ?.onRemove()
    );

    expect(labels(result)).toEqual(['“risk”', 'Ben']);
  });

  it('clears the filters at once and keeps the view and the search', () => {
    const result = renderFiltered();

    act(() => result.current.clear());

    expect(labels(result)).toEqual(['“risk”']);
    expect(result.current.hasFilters).toBe(false);
    expect(result.current.view).toBe('mine');
  });
});
