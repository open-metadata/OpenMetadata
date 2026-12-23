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
import { RouteVisibilityProvider } from '../../../../context/RouteVisibilityProvider/RouteVisibilityProvider';
import { EntityType } from '../../../../enums/entity.enum';
import ListingCustomPropertyFilter from './ListingCustomPropertyFilter';

jest.mock('../../../../hooks/useEntityTypeCustomProperties', () => ({
  useEntityTypeCustomProperties: () => ({
    customProperties: [{ name: 'region' }],
  }),
}));

jest.mock('./ListingCustomPropertyFilterContent', () => ({
  __esModule: true,
  default: () => <div data-testid="filter" />,
}));

const renderFilter = (isVisible: boolean) =>
  render(
    <RouteVisibilityProvider isVisible={isVisible}>
      <ListingCustomPropertyFilter
        entityType={EntityType.DOMAIN}
        value="{}"
        onApply={jest.fn()}
      />
    </RouteVisibilityProvider>
  );

describe('ListingCustomPropertyFilter', () => {
  it('shows on the visible page', async () => {
    renderFilter(true);

    expect(await screen.findByTestId('filter')).toBeInTheDocument();
  });

  it("does not read another page's URL while mounted in the background", async () => {
    renderFilter(false);
    // Lets the lazy chunk resolve, so an unguarded filter would be on screen.
    await import('./ListingCustomPropertyFilterContent');

    expect(screen.queryByTestId('filter')).not.toBeInTheDocument();
  });
});
