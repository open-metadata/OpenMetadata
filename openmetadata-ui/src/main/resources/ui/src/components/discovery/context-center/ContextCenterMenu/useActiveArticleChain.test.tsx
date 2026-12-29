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
import { PropsWithChildren } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { useContextCenterMenuStore } from '../../../../hooks/useContextCenterMenuStore';
import { getPageKey } from '../../../../utils/ContextCenterMenuUtils';
import { useActiveArticleChain } from './useActiveArticleChain';

const renderAt = (path: string) =>
  renderHook(useActiveArticleChain, {
    wrapper: ({ children }: PropsWithChildren) => (
      <MemoryRouter initialEntries={[path]}>{children}</MemoryRouter>
    ),
  });

const openLevels = () =>
  useContextCenterMenuStore.getState().expandedKeys.articles;

describe('useActiveArticleChain', () => {
  beforeEach(() =>
    useContextCenterMenuStore.getState().setExpandedKeys('articles', [])
  );

  it('opens the levels above the open article, and its own sub-articles', () => {
    const { result } = renderAt(
      '/context-center/articles/Policies.Refunds.Limits'
    );

    expect(result.current).toEqual([
      'Policies',
      'Policies.Refunds',
      'Policies.Refunds.Limits',
    ]);
    expect(openLevels()).toEqual(
      ['Policies', 'Policies.Refunds', 'Policies.Refunds.Limits'].map(
        getPageKey
      )
    );
  });

  it('leaves a level closed that the person closed afterwards', () => {
    const { rerender } = renderAt('/context-center/articles/Policies.Refunds');
    act(() =>
      useContextCenterMenuStore.getState().setExpandedKeys('articles', [])
    );

    rerender();

    expect(openLevels()).toEqual([]);
  });

  it('opens the folder that the list is filtered to', () => {
    renderAt('/context-center/articles?folder=Policies.Refunds');

    expect(openLevels()).toEqual(
      ['Policies', 'Policies.Refunds'].map(getPageKey)
    );
  });

  it('opens nothing on the unfiltered list', () => {
    const { result } = renderAt('/context-center/articles');

    expect(result.current).toEqual([]);
    expect(openLevels()).toEqual([]);
  });
});
