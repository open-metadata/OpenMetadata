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
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import { DEFAULT_IMPACT_OPTIONS } from './ImpactAnalysis.utils';
import ImpactOptionsBar from './ImpactOptionsBar';

const onChange = jest.fn();
const renderBar = ({
  columnOptions = [] as { value: string; label: string }[],
  options = DEFAULT_IMPACT_OPTIONS,
} = {}) =>
  renderWithQueryClient(
    <MemoryRouter initialEntries={['/table/orders']}>
      <Routes>
        <Route
          element={
            <ImpactOptionsBar
              columnOptions={columnOptions}
              options={options}
              onChange={onChange}
            />
          }
          path="/:entityType/:fqn"
        />
      </Routes>
    </MemoryRouter>
  );

describe('ImpactOptionsBar', () => {
  it('changes the direction', () => {
    renderBar();
    fireEvent.click(screen.getByRole('radio', { name: 'label.upstream' }));

    expect(onChange).toHaveBeenCalledWith({ direction: 'Upstream' });
  });

  it('offers no columns for an asset without any', () => {
    renderBar();

    expect(screen.queryByTestId('impact-columns')).not.toBeInTheDocument();
  });

  it('offers the columns of the asset', () => {
    renderBar({ columnOptions: [{ value: 'orders.amount', label: 'amount' }] });

    expect(screen.getByTestId('impact-columns')).toBeInTheDocument();
  });

  it('counts the advanced options that are set', () => {
    renderBar({ options: { ...DEFAULT_IMPACT_OPTIONS, endpointsOnly: true } });

    expect(screen.getByTestId('impact-more-options')).toHaveTextContent(
      'label.advanced (1)'
    );
  });

  it('puts the advanced options back', async () => {
    renderBar({ options: { ...DEFAULT_IMPACT_OPTIONS, endpointsOnly: true } });
    fireEvent.click(screen.getByTestId('impact-more-options'));
    fireEvent.click(await screen.findByTestId('impact-reset-options'));

    expect(onChange).toHaveBeenCalledWith(
      expect.objectContaining({ endpointsOnly: false, through: undefined })
    );
  });
});
