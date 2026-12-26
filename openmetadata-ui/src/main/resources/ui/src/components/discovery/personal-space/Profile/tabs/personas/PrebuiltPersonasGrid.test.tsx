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
import { fireEvent, screen } from '@testing-library/react';
import { getAllPersonas } from '../../../../../../rest/PersonaAPI';
import { renderWithQueryClient } from '../../../../../../test/unit/test-utils';
import PrebuiltPersonasGrid from './PrebuiltPersonasGrid';

jest.mock('../../../../../../rest/PersonaAPI', () => ({
  getAllPersonas: jest.fn(),
}));

const mockOnNavigate = jest.fn();

const renderGrid = () =>
  renderWithQueryClient(<PrebuiltPersonasGrid onNavigate={mockOnNavigate} />);

describe('PrebuiltPersonasGrid', () => {
  beforeEach(() => jest.clearAllMocks());

  it('lists the shipped personas and opens one', async () => {
    (getAllPersonas as jest.Mock).mockResolvedValue({
      data: [
        {
          id: 'p1',
          name: 'MarketplaceConsumer',
          displayName: 'Marketplace consumer',
          description: 'Finds data products.',
          default: true,
          userCount: 3,
        },
        { id: 'p2', name: 'Unknown' },
      ],
    });
    renderGrid();

    const card = await screen.findByTestId(
      'prebuilt-persona-card-MarketplaceConsumer'
    );

    expect(getAllPersonas).toHaveBeenCalledWith(
      expect.objectContaining({ provider: 'system' })
    );
    expect(card).toHaveTextContent('label.data-marketplace');
    expect(card).toHaveTextContent('label.default');
    expect(
      screen.getByTestId('prebuilt-persona-card-Unknown')
    ).not.toHaveTextContent('label.default');

    fireEvent.click(
      screen.getByRole('button', { name: 'Marketplace consumer' })
    );

    expect(mockOnNavigate).toHaveBeenCalledWith({
      type: 'detail',
      fqn: 'MarketplaceConsumer',
      name: 'Marketplace consumer',
    });
  });

  it('says so when no persona ships', async () => {
    (getAllPersonas as jest.Mock).mockResolvedValue({ data: [] });
    renderGrid();

    expect(
      await screen.findByText('label.no-entity-found')
    ).toBeInTheDocument();
  });

  it('offers a retry when loading fails', async () => {
    (getAllPersonas as jest.Mock).mockRejectedValue(new Error('down'));
    renderGrid();

    expect(
      await screen.findByText('message.something-went-wrong')
    ).toBeInTheDocument();
  });
});
