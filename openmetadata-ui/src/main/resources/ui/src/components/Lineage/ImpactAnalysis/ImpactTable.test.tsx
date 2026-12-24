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
import { MemoryRouter } from 'react-router-dom';
import { Consequence } from '../../../generated/api/lineage/lineageAnswer';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import { EImpactLevel } from '../../LineageTable/LineageTable.interface';
import { makeRow, SCHEMA_FQN } from './ImpactAnalysis.fixtures';
import { DEFAULT_IMPACT_OPTIONS } from './ImpactAnalysis.utils';
import ImpactTable from './ImpactTable';

const onExplain = jest.fn();
const daily = {
  ...makeRow('daily', 1, [
    {
      name: `${SCHEMA_FQN}.daily.total`,
      from: [`${SCHEMA_FQN}.orders.amount`],
      function: 'sum(amount)',
    },
  ]),
  consequence: Consequence.Breaks,
};

const renderTable = (level = EImpactLevel.TableLevel) =>
  renderWithQueryClient(
    <MemoryRouter>
      <ImpactTable
        answer={{ data: [daily], total: 1 }}
        isLoading={false}
        options={{ ...DEFAULT_IMPACT_OPTIONS, level }}
        paging={{
          currentPage: 1,
          pageSize: 15,
          handlePageChange: jest.fn(),
          handlePageSizeChange: jest.fn(),
        }}
        search=""
        selected={[]}
        onExplain={onExplain}
        onSelect={jest.fn()}
      />
    </MemoryRouter>
  );

describe('ImpactTable', () => {
  it('says what the change does to an asset', async () => {
    renderTable();

    expect(await screen.findByText('daily')).toBeInTheDocument();
    expect(screen.getByText('label.impact-breaks')).toBeInTheDocument();
  });

  it('shows an affected column with its source and function', async () => {
    renderTable(EImpactLevel.ColumnLevel);

    expect(await screen.findByText('total')).toBeInTheDocument();
    expect(screen.getByText('orders.amount')).toBeInTheDocument();
    expect(screen.getByText('sum(amount)')).toBeInTheDocument();
  });

  it('explains why an asset is here', async () => {
    renderTable();
    fireEvent.click(await screen.findByTestId('impact-why-daily'));

    expect(onExplain).toHaveBeenCalledWith(
      expect.objectContaining({ asset: daily.asset })
    );
  });
});
