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
import { MemoryRouter, useLocation } from 'react-router-dom';
import { LineageDirection } from '../../../generated/api/lineage/lineageQuery';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import {
  compareLineage,
  getLineageImpact,
  getSavedLineageAnalyses,
  markLineageAnalysisSeen,
  saveLineageAnalysis,
} from '../../../rest/lineageAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import ImpactTools from './ImpactTools';

jest.mock('../../../rest/lineageAPI');
jest.mock('../../../hooks/useCustomLocation/useCustomLocation');

const QUERY = {
  roots: [{ type: 'table', id: 'orders-id' }],
  direction: LineageDirection.Downstream,
};
const SAVED = {
  id: 'saved-id',
  name: 'Drop orders',
  query: { ...QUERY, endpointsOnly: true },
  savedAt: 1,
  seenAt: 1_797_500_000_000,
};
const Address = () => {
  const { pathname, search } = useLocation();

  return <output>{decodeURIComponent(pathname + search)}</output>;
};
const renderTools = (query = QUERY) =>
  renderWithQueryClient(
    <MemoryRouter>
      <ImpactTools
        query={query}
        root={{ id: 'orders-id', type: 'table', name: 'orders' }}
      />
      <Address />
    </MemoryRouter>
  );

describe('ImpactTools', () => {
  beforeEach(() => {
    (useCustomLocation as jest.Mock).mockImplementation(() => useLocation());
    (getSavedLineageAnalyses as jest.Mock).mockResolvedValue([SAVED]);
    (compareLineage as jest.Mock).mockResolvedValue({ data: [] });
    (getLineageImpact as jest.Mock).mockResolvedValue({
      data: [],
      total: 0,
      roots: [
        { id: 'orders-id', type: 'table', fullyQualifiedName: 'renamed' },
      ],
    });
  });

  it('offers the unused tables around a table', () => {
    renderTools();

    expect(screen.getByTestId('impact-unused-tables-button')).toBeVisible();
  });

  it('looks for the first broken asset only upstream', () => {
    renderTools();

    expect(screen.queryByTestId('impact-first-broken')).not.toBeInTheDocument();
  });

  it('offers to find the first broken asset when it looks upstream', () => {
    renderTools({ ...QUERY, direction: LineageDirection.Upstream });

    expect(screen.getByTestId('impact-first-broken')).toBeInTheDocument();
  });

  it('saves the question under a name', async () => {
    renderTools();
    fireEvent.click(screen.getByTestId('saved-analyses'));
    fireEvent.click(await screen.findByTestId('save-analysis'));
    fireEvent.change(await screen.findByRole('textbox'), {
      target: { value: ' Drop orders ' },
    });
    fireEvent.click(screen.getByText('label.save'));

    await waitFor(() =>
      expect(saveLineageAnalysis).toHaveBeenCalledWith({
        name: 'Drop orders',
        query: QUERY,
      })
    );
  });

  it('opens a saved analysis where its asset is now, with what changed since', async () => {
    renderTools();
    fireEvent.click(screen.getByTestId('saved-analyses'));
    fireEvent.click(await screen.findByTestId('open-analysis-Drop orders'));

    await waitFor(() =>
      expect(markLineageAnalysisSeen).toHaveBeenCalledWith('saved-id')
    );

    const address = screen.getByRole('status', { hidden: true }).textContent;

    expect(address).toContain('/table/renamed/lineage');
    expect(address).toContain(`since=${SAVED.seenAt}`);
    expect(address).toContain('"endpointsOnly":true');
  });
});
