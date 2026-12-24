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
import { fireEvent, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { getUnusedAssets } from '../../../rest/lineageAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import UnusedTablesDrawer from './UnusedTablesDrawer';

jest.mock('../../../rest/lineageAPI');

const mockUnused = getUnusedAssets as jest.Mock;
const FOUND = {
  total: 80,
  complete: true,
  usageKnown: true,
  data: [
    {
      id: 'old-id',
      name: 'old_orders',
      fullyQualifiedName: 'shop.db.sales.old_orders',
    },
  ],
};
const renderDrawer = () =>
  renderWithQueryClient(
    <MemoryRouter>
      <UnusedTablesDrawer
        isOpen
        table={{
          id: 'orders-id',
          type: 'table',
          fullyQualifiedName: 'shop.db.sales.orders',
        }}
        onClose={jest.fn()}
      />
    </MemoryRouter>
  );

describe('UnusedTablesDrawer', () => {
  beforeEach(() => mockUnused.mockReset().mockResolvedValue(FOUND));

  it('looks in the schema of the table first', async () => {
    renderDrawer();

    expect(await screen.findByText('old_orders')).toBeInTheDocument();
    expect(mockUnused).toHaveBeenCalledWith(
      expect.objectContaining({
        within: {
          type: 'databaseSchema',
          fullyQualifiedName: 'shop.db.sales',
        },
      })
    );
  });

  it('looks in the whole service when asked to', async () => {
    renderDrawer();
    fireEvent.click(await screen.findByText('label.service'));

    await waitFor(() =>
      expect(mockUnused).toHaveBeenLastCalledWith(
        expect.objectContaining({
          within: { type: 'databaseService', fullyQualifiedName: 'shop' },
        })
      )
    );
  });

  it('asks for more tables when there are more', async () => {
    renderDrawer();
    fireEvent.click(await screen.findByTestId('unused-show-more'));

    await waitFor(() =>
      expect(mockUnused).toHaveBeenLastCalledWith(
        expect.objectContaining({ limit: 100 })
      )
    );
  });

  it('warns when nobody records which tables are used', async () => {
    mockUnused.mockResolvedValue({ ...FOUND, usageKnown: false });
    renderDrawer();

    expect(await screen.findByTestId('unused-usage-unknown')).toBeVisible();
  });
});
