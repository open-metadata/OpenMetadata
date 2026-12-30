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
import { render, screen } from '@testing-library/react';
import AppLogo from './AppLogo.component';

describe('AppLogo', () => {
  it('renders the full-colour core icon for a known app', () => {
    const { container } = render(
      <AppLogo appName="SearchIndexingApplication" />
    );

    expect(container.querySelector('svg')).toHaveClass('tw:size-16');
    expect(screen.queryByTestId('app-logo-fallback')).not.toBeInTheDocument();
  });

  it('renders the default glyph on a neutral tile for an unknown app', () => {
    render(<AppLogo appName="UnknownApplication" />);

    const tile = screen.getByTestId('app-logo-fallback');

    expect(tile).toHaveClass('tw:bg-secondary');
    expect(tile.querySelector('svg')).toHaveClass('tw:size-8');
  });
});
