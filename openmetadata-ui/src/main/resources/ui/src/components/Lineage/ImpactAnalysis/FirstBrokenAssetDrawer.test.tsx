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
import { bisectLineage } from '../../../rest/lineageAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import FirstBrokenAssetDrawer from './FirstBrokenAssetDrawer';

jest.mock('../../../rest/lineageAPI');

const BROKEN = { type: 'table', id: 'report-id' };
const RAW = { type: 'table', id: 'raw-id', name: 'raw' };
const STAGING = { type: 'table', id: 'staging-id', name: 'staging' };
const mockBisect = bisectLineage as jest.Mock;

const renderDrawer = () =>
  renderWithQueryClient(
    <MemoryRouter>
      <FirstBrokenAssetDrawer
        isOpen
        broken={BROKEN}
        name="report"
        onClose={jest.fn()}
      />
    </MemoryRouter>
  );

describe('FirstBrokenAssetDrawer', () => {
  beforeEach(() => {
    mockBisect
      .mockReset()
      .mockResolvedValueOnce({ suspects: 3, data: [], next: STAGING })
      .mockResolvedValueOnce({ suspects: 1, data: [], found: RAW });
  });

  it('suggests the asset to check next', async () => {
    renderDrawer();

    expect(await screen.findByText('staging')).toBeInTheDocument();
  });

  it('asks again with what was found, until one asset is left', async () => {
    renderDrawer();
    fireEvent.click(await screen.findByTestId('first-broken-bad'));

    const found = await screen.findByTestId('first-broken-found');

    expect(found).toHaveTextContent('label.impact-first-broken-found');
    expect(found).toHaveTextContent('raw');
    expect(mockBisect).toHaveBeenLastCalledWith({
      broken: BROKEN,
      good: [],
      bad: [{ type: 'table', id: 'staging-id' }],
      useTests: true,
    });
  });

  it('starts over without what was found', async () => {
    renderDrawer();
    fireEvent.click(await screen.findByTestId('first-broken-good'));
    await screen.findByTestId('first-broken-found');
    fireEvent.click(screen.getByTestId('first-broken-restart'));

    await waitFor(() =>
      expect(screen.getByTestId('first-broken-restart')).toBeDisabled()
    );
  });
});
