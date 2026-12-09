/*
 *  Copyright 2022 Collate.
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

import { act, findByTestId, render, screen } from '@testing-library/react';
import EntitySummaryDetails from './EntitySummaryDetails';

const mockData = {
  key: 'test-owner',
  value: '/test-path/test-entity',
  placeholderText: 'test-entity',
  id: '397e4280-02df-4ef6-9bf5-c0f439517b55',
  isEntityDetails: true,
  isLink: true,
  openInNewTab: false,
};

jest.mock('../../../utils/TeamUtils', () => ({
  getTeamsUser: jest.fn().mockReturnValue({
    ownerName: 'test-owner',
    id: 'test-id',
  }),
}));

jest.mock('../ProfilePicture/ProfilePicture', () =>
  jest.fn().mockReturnValue(<>ProfilePicture</>)
);
jest.mock('../TierCard/TierCard', () =>
  jest.fn().mockReturnValue(<>TierCard</>)
);

describe('EntitySummaryDetails Component', () => {
  it('On Load Component should render', async () => {
    const { container } = render(<EntitySummaryDetails data={mockData} />);

    await act(async () => {
      const EntitySummary = await findByTestId(
        container,
        'entity-summary-details'
      );

      expect(EntitySummary).toBeInTheDocument();
    });
  });

  it('shows -- for an empty owner', async () => {
    const { findByTestId: findInContainer } = render(
      <EntitySummaryDetails data={{ key: 'Owner', value: undefined }} />
    );

    expect(await findInContainer('owner-link')).toHaveTextContent(/^--$/);
  });

  it('renders a tier name and a tier chip the same way, without a wrapping tooltip', () => {
    const { rerender } = render(
      <EntitySummaryDetails data={{ key: 'Tier', value: 'Tier3' }} />
    );

    expect(screen.getByTestId('Tier')).toHaveTextContent('Tier3');
    expect(screen.getByTestId('classification-icon')).toBeInTheDocument();

    rerender(
      <EntitySummaryDetails
        data={{ key: 'Tier', value: <span>Tier3 chip</span> }}
      />
    );

    expect(screen.getByTestId('Tier')).toHaveTextContent('Tier3 chip');
  });
});
