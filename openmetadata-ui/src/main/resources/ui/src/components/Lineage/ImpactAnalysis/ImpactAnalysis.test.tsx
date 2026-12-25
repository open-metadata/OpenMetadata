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
import { AxiosError } from 'axios';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { EntityType } from '../../../enums/entity.enum';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import {
  getLineageImpact,
  getLineageImpactCSV,
} from '../../../rest/lineageAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import { downloadCsv } from '../../../utils/Export/ExportUtils';
import ImpactAnalysis from './ImpactAnalysis';
import { makeRow } from './ImpactAnalysis.fixtures';

jest.mock('../../../rest/lineageAPI');
jest.mock('../../../utils/Export/ExportUtils');
jest.mock('../../../hooks/useCustomLocation/useCustomLocation');
jest.mock('../../LineageTable/LineageTable', () =>
  jest.fn(() => <div>table-from-search</div>)
);
jest.mock('../../Entity/EntityLineage/CustomControls.component', () =>
  jest.fn(({ onExport, onSearchValueChange }) => (
    <>
      <button onClick={onExport}>export</button>
      <button onClick={() => onSearchValueChange('dai')}>search</button>
    </>
  ))
);
jest.mock('./ImpactTools', () => jest.fn(() => null));
jest.mock('./ImpactTable', () =>
  jest.fn(({ answer }) => (
    <ul>
      {(answer?.data ?? []).map(({ asset }: ReturnType<typeof makeRow>) => (
        <li key={asset.id}>{asset.name}</li>
      ))}
    </ul>
  ))
);
jest.mock('./ImpactPathsDrawer', () => jest.fn(() => null));

const mockImpact = getLineageImpact as jest.Mock;
const ORDERS = {
  id: 'orders-id',
  name: 'orders',
  fullyQualifiedName: 'shop.orders',
  columns: [{ name: 'amount', fullyQualifiedName: 'shop.orders.amount' }],
} as never;

const renderAnalysis = (search = '?mode=impact_analysis') =>
  renderWithQueryClient(
    <MemoryRouter initialEntries={[`/table/shop.orders/lineage${search}`]}>
      <ImpactAnalysis entity={ORDERS} entityType={EntityType.TABLE} />
    </MemoryRouter>
  );
const answerWithStatus = (status: number) =>
  new AxiosError('failed', undefined, undefined, undefined, {
    status,
    data: { message: 'why it failed' },
  } as never);

describe('ImpactAnalysis', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (useCustomLocation as jest.Mock).mockImplementation(() => useLocation());
    mockImpact.mockResolvedValue({ data: [makeRow('daily', 1)], total: 1 });
  });

  it('shows what depends on the asset', async () => {
    renderAnalysis();

    expect(await screen.findByText('daily')).toBeInTheDocument();
  });

  it('asks what the link asks', async () => {
    renderAnalysis(
      `?mode=impact_analysis&dir=Upstream&depth=2&impact=${encodeURIComponent(
        '{"endpointsOnly":true}'
      )}`
    );
    await screen.findByText('daily');

    expect(mockImpact).toHaveBeenCalledWith(
      expect.objectContaining({
        roots: [{ type: 'table', id: 'orders-id' }],
        direction: 'Upstream',
        toDepth: 2,
        endpointsOnly: true,
      })
    );
  });

  it('starts at every column once columns are chosen as the level', async () => {
    renderAnalysis();
    await screen.findByText('daily');
    fireEvent.click(screen.getByRole('radio', { name: 'label.column-plural' }));

    await waitFor(() =>
      expect(mockImpact.mock.lastCall[0].roots[0].columns).toEqual([
        'shop.orders.amount',
      ])
    );
  });

  it('exports the whole answer, not the page on screen', async () => {
    (getLineageImpactCSV as jest.Mock).mockResolvedValue('Depth,Name');
    renderAnalysis();
    await screen.findByText('daily');
    fireEvent.click(screen.getByText('export'));

    await waitFor(() =>
      expect(downloadCsv).toHaveBeenCalledWith(
        'Depth,Name',
        'orders_impact_analysis.csv'
      )
    );

    expect(
      (getLineageImpactCSV as jest.Mock).mock.calls[0][0]
    ).not.toHaveProperty('limit');
  });

  it('shows the table from search while the lineage tables are off', async () => {
    mockImpact.mockRejectedValue(answerWithStatus(503));
    renderAnalysis();

    expect(await screen.findByText('table-from-search')).toBeInTheDocument();
  });

  it('says why another request failed', async () => {
    mockImpact.mockRejectedValue(answerWithStatus(400));
    renderAnalysis();

    expect(await screen.findByTestId('impact-error')).toHaveTextContent(
      'why it failed'
    );
  });
});
