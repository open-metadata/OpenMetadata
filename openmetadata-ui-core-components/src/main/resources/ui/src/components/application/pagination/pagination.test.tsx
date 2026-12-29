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

import { render } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { PaginationCardWithControls } from './pagination';

describe('PaginationCardWithControls theme roles', () => {
  it('uses shared card surface and border roles with an upward separator shadow', () => {
    const { container } = render(<PaginationCardWithControls />);
    const pagination = container.firstElementChild;

    expect(pagination).toHaveClass('tw:bg-surface', 'tw:border-subtle');
    // The bar sits at the card bottom; its shadow must cast upward (negative
    // y) to separate it from the rows above. shadow-card/shadow-xs cast
    // downward and would be a no-op here, so this keeps the purpose-built value.
    expect(pagination?.className).toMatch(/tw:shadow-\[0_-1px_4px/);
  });

  it('centres the page buttons in their own column without a size picker', () => {
    const { getByTestId, queryByTestId } = render(
      <PaginationCardWithControls page={1} total={3} />
    );
    const buttons = getByTestId('next').parentElement;

    expect(queryByTestId('rows-per-page-dropdown')).not.toBeInTheDocument();
    expect(buttons).toHaveClass('tw:justify-self-center');
    expect(buttons?.parentElement).toHaveClass(
      'tw:grid',
      'tw:grid-cols-[1fr_auto_1fr]'
    );
  });

  it('keeps the spread flex layout when the size picker is shown', () => {
    const { getByTestId } = render(
      <PaginationCardWithControls
        page={1}
        total={3}
        onPageSizeChange={() => undefined}
      />
    );
    const row = getByTestId('next').parentElement?.parentElement;

    expect(getByTestId('rows-per-page-dropdown')).toBeInTheDocument();
    expect(row).toHaveClass('tw:flex', 'tw:flex-wrap', 'tw:justify-between');
    expect(row).not.toHaveClass('tw:grid');
  });
});
