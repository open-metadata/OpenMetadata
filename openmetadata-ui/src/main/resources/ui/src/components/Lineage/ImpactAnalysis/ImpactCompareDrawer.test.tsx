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
import { screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { DifferenceKind } from '../../../generated/api/lineage/lineageComparison';
import { compareLineage } from '../../../rest/lineageAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import ImpactCompareDrawer from './ImpactCompareDrawer';

jest.mock('../../../rest/lineageAPI');

const mockCompare = compareLineage as jest.Mock;
const LAST_WEEK = 1_797_500_000_000;

const renderDrawer = (since?: number, columns?: string[]) =>
  renderWithQueryClient(
    <MemoryRouter>
      <ImpactCompareDrawer
        isOpen
        query={{ roots: [{ type: 'table', id: 'orders-id', columns }] }}
        since={since}
        onClose={jest.fn()}
      />
    </MemoryRouter>
  );

describe('ImpactCompareDrawer', () => {
  beforeEach(() =>
    mockCompare.mockReset().mockResolvedValue({
      added: 1,
      removed: 0,
      changed: 0,
      unchanged: 4,
      data: [
        {
          kind: DifferenceKind.Added,
          asset: { id: 'report-id', type: 'dashboard', name: 'report' },
          depthAfter: 2,
        },
      ],
    })
  );

  it('waits for a day before it asks', () => {
    renderDrawer();

    expect(mockCompare).not.toHaveBeenCalled();
  });

  it('lists what differs from the given time', async () => {
    renderDrawer(LAST_WEEK);

    expect(await screen.findByText('report')).toBeInTheDocument();
    expect(screen.getByText('label.added')).toBeInTheDocument();
  });

  it('compares whole assets, and says so, when columns are chosen', async () => {
    renderDrawer(LAST_WEEK, ['orders.amount']);
    await screen.findByText('report');

    expect(mockCompare.mock.calls[0][0].query.roots[0].columns).toBeUndefined();
    expect(
      screen.getByText('message.impact-compare-assets-only')
    ).toBeInTheDocument();
  });
});
