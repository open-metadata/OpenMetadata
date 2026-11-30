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
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { EntityReference } from '../../../../generated/type/entityReference';
import GlossaryTermPendingAssets from './GlossaryTermPendingAssets';

const ORDERS: EntityReference = {
  id: 'orders-id',
  type: 'table',
  name: 'orders',
  fullyQualifiedName: 'svc.db.shop.orders',
};
const SALES: EntityReference = {
  id: 'sales-id',
  type: 'table',
  name: 'daily_sales',
  fullyQualifiedName: 'svc.db.analytics.daily_sales',
};

const renderPanel = (
  props: Partial<Parameters<typeof GlossaryTermPendingAssets>[0]> = {}
) => {
  const onRemove = jest.fn();
  render(
    <MemoryRouter>
      <GlossaryTermPendingAssets
        canRemove
        assets={[ORDERS, SALES]}
        hasMore={false}
        termName="Revenue"
        onRemove={onRemove}
        {...props}
      />
    </MemoryRouter>
  );

  return { onRemove };
};

describe('GlossaryTermPendingAssets', () => {
  it('lists every held asset with a link to it and the exact count', () => {
    renderPanel();

    expect(
      screen.getByTestId('glossary-term-pending-assets-count')
    ).toHaveTextContent('2');
    expect(screen.getByRole('link', { name: 'orders' })).toBeInTheDocument();
    expect(
      screen.getByRole('link', { name: 'daily_sales' })
    ).toBeInTheDocument();
    expect(
      screen.queryByText('message.glossary-term-pending-assets-first-page')
    ).not.toBeInTheDocument();
  });

  it('marks the count as a lower bound and says only the first page is shown when more are held', () => {
    renderPanel({ hasMore: true });

    expect(
      screen.getByTestId('glossary-term-pending-assets-count')
    ).toHaveTextContent('2+');
    expect(
      screen.getByText('message.glossary-term-pending-assets-first-page')
    ).toBeInTheDocument();
  });

  it('removes the asset whose remove button is pressed', () => {
    const { onRemove } = renderPanel();

    fireEvent.click(
      screen.getByTestId('remove-pending-asset-svc.db.analytics.daily_sales')
    );

    expect(onRemove).toHaveBeenCalledWith(SALES);
  });

  it('offers no remove button to a user who cannot remove assets', () => {
    renderPanel({ canRemove: false });

    expect(
      screen.queryByTestId('remove-pending-asset-svc.db.shop.orders')
    ).not.toBeInTheDocument();
  });
});
