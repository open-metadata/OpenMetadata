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
import { getLineagePaths } from '../../../rest/lineageAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import ImpactPathsDrawer from './ImpactPathsDrawer';

jest.mock('../../../rest/lineageAPI');

const mockPaths = getLineagePaths as jest.Mock;
const step = (from: string, to: string, more = {}) => ({
  fromEntity: { id: from, type: 'table', fullyQualifiedName: from },
  toEntity: { id: to, type: 'table', fullyQualifiedName: to },
  docId: `${from}-${to}`,
  ...more,
});

const renderDrawer = () =>
  renderWithQueryClient(
    <MemoryRouter>
      <ImpactPathsDrawer
        name="report"
        query={{ roots: [{ type: 'table', id: 'orders-id' }] }}
        to={{ type: 'table', id: 'report-id' }}
        onClose={jest.fn()}
      />
    </MemoryRouter>
  );

describe('ImpactPathsDrawer', () => {
  it('shows every step of a path with its SQL', async () => {
    mockPaths.mockResolvedValue({
      paths: [
        {
          edges: [
            step('orders', 'daily', { sqlQuery: 'select sum(amount)' }),
            step('daily', 'report'),
          ],
        },
      ],
    });
    renderDrawer();

    expect(await screen.findByTestId('impact-path-0')).toHaveTextContent(
      /orders.*select sum\(amount\).*daily.*report/
    );
  });

  it('says when a step records no columns', async () => {
    mockPaths.mockResolvedValue({
      paths: [{ edges: [step('orders', 'report')] }],
    });
    renderDrawer();

    expect(
      await screen.findByText('message.impact-step-without-columns')
    ).toBeInTheDocument();
  });

  it('says when there are more paths', async () => {
    mockPaths.mockResolvedValue({ paths: [], more: true });
    renderDrawer();

    expect(
      await screen.findByText('message.impact-more-paths')
    ).toBeInTheDocument();
  });
});
