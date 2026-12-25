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
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { useArticleSelection } from './useArticleSelection';

const articles = (...ids: string[]) =>
  ids.map((id) => ({ id } as KnowledgePage));

describe('useArticleSelection', () => {
  it('picks an article and lets it go again', () => {
    const { result } = renderHook(() =>
      useArticleSelection(articles('a', 'b'))
    );

    act(() => result.current.toggle('b'));

    expect(result.current.selected).toEqual(articles('b'));

    act(() => result.current.toggle('b'));

    expect(result.current.selected).toEqual([]);
  });

  it('picks every article shown, then none', () => {
    const { result } = renderHook(() =>
      useArticleSelection(articles('a', 'b'))
    );

    act(() => result.current.toggleAll());

    expect(result.current.isAllSelected).toBe(true);
    expect(result.current.selected).toEqual(articles('a', 'b'));

    act(() => result.current.toggleAll());

    expect(result.current.selected).toEqual([]);
  });

  it('acts on no article that left the page', () => {
    const { result, rerender } = renderHook(useArticleSelection, {
      initialProps: articles('a', 'b'),
    });
    act(() => {
      result.current.toggle('a');
      result.current.toggle('b');
    });

    rerender(articles('b', 'c'));

    expect(result.current.selected).toEqual(articles('b'));
  });
});
