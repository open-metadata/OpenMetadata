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

import { fireEvent, render, screen } from '@testing-library/react';
import { ARTICLE_SORT_OPTIONS } from '../../../constants/ContextCenter.constants';
import ArticlesListToolbar from './ArticlesListToolbar';

const quickFilters = <div data-testid="quick-filters" />;

describe('ArticlesListToolbar', () => {
  it('renders the sort dropdown with the selected option when sort options are given', () => {
    render(
      <ArticlesListToolbar
        hasActiveFilters={false}
        quickFilters={quickFilters}
        selectedSortId="name"
        sortOptions={ARTICLE_SORT_OPTIONS}
        onClearFilters={jest.fn()}
        onSortChange={jest.fn()}
      />
    );

    expect(screen.getByTestId('quick-filters')).toBeInTheDocument();
    expect(screen.getByTestId('articles-sort-button')).toHaveTextContent(
      'label.alphabetical'
    );
    expect(
      screen.queryByTestId('clear-articles-filters')
    ).not.toBeInTheDocument();
  });

  it('renders no sort dropdown without sort options', () => {
    render(
      <ArticlesListToolbar
        hasActiveFilters={false}
        quickFilters={quickFilters}
        onClearFilters={jest.fn()}
      />
    );

    expect(screen.getByTestId('quick-filters')).toBeInTheDocument();
    expect(
      screen.queryByTestId('articles-sort-button')
    ).not.toBeInTheDocument();
  });

  it('clears the filters from Clear all when a filter is active', () => {
    const onClearFilters = jest.fn();
    render(
      <ArticlesListToolbar
        hasActiveFilters
        quickFilters={quickFilters}
        onClearFilters={onClearFilters}
      />
    );

    fireEvent.click(screen.getByTestId('clear-articles-filters'));

    expect(onClearFilters).toHaveBeenCalledTimes(1);
  });
});
