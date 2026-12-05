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

import { screen, within } from '@testing-library/react';
import i18next from 'i18next';
import { I18nextProvider } from 'react-i18next';
import { MemoryRouter } from 'react-router-dom';
import english from '../../../../../locale/languages/en-us.json';
import { getDataProductByName } from '../../../../../rest/dataProductAPI';
import { renderWithQueryClient } from '../../../../../test/unit/test-utils';
import TaskDetailMembership, {
  isDefaultMembershipContext,
} from './TaskDetailMembership';

jest.unmock('react-i18next');

jest.mock('../../../../../rest/dataProductAPI', () => ({
  getDataProductByName: jest.fn(),
}));

const translation = i18next.createInstance();
const change = { asset: 'Orders', product: 'finance_orders', isAddition: true };
const assetPath = '/table/service.db.schema.orders';
const renderDetails = (isAddition: boolean, showContext: boolean) =>
  renderWithQueryClient(
    <I18nextProvider i18n={translation}>
      <MemoryRouter>
        <TaskDetailMembership
          assetPath={assetPath}
          change={{ ...change, isAddition }}
          isAssignedToDecide={isAddition}
          showContext={showContext}
        />
      </MemoryRouter>
    </I18nextProvider>
  );

beforeAll(async () => {
  await translation.init({
    lng: 'en',
    resources: { en: { translation: english } },
  });
});

it('describes an addition and provides separate, safe context links', async () => {
  jest.mocked(getDataProductByName).mockResolvedValueOnce({
    displayName: 'Finance orders',
  } as Awaited<ReturnType<typeof getDataProductByName>>);
  renderDetails(true, true);

  const card = screen.getByTestId('task-membership-change');
  const context = screen.getByTestId('task-membership-context');
  const product = await within(card).findByRole('link', {
    name: /^Finance orders/,
  });
  const asset = within(context).getByRole('link', { name: /^Orders/ });

  expect(card).toHaveTextContent('Proposed membership change');
  expect(card).toHaveTextContent('Add to data product');
  expect(context).toHaveTextContent(
    'A request was made to add Orders to the data product Finance orders.'
  );
  expect(asset).toHaveAttribute('href', assetPath);
  expect(product).toHaveAttribute('href', '/dataProduct/finance_orders');
  expect(product).toHaveAttribute('target', '_blank');
  expect(product).toHaveAttribute('rel', expect.stringContaining('noopener'));
  expect(asset).toHaveAttribute('target', '_blank');
  expect(
    screen.getByText('You’re assigned to approve or reject this request.')
  ).toBeInTheDocument();
});

it('describes a removal without creating a link for an unreadable product or claiming assignment', () => {
  jest
    .mocked(getDataProductByName)
    .mockRejectedValueOnce({ response: { status: 403 } });
  renderDetails(false, true);

  expect(screen.getByTestId('task-membership-change')).toHaveTextContent(
    'Remove from data product'
  );
  expect(screen.getByTestId('task-membership-context')).toHaveTextContent(
    'A request was made to remove Orders from the data product finance_orders.'
  );
  expect(
    screen.queryByRole('link', { name: /^finance_orders/ })
  ).not.toBeInTheDocument();
  expect(screen.queryByText(/You’re assigned/)).not.toBeInTheDocument();
});

it('does not generate context when a task has no canned description', () => {
  jest.mocked(getDataProductByName).mockResolvedValueOnce({
    displayName: 'Finance orders',
  } as Awaited<ReturnType<typeof getDataProductByName>>);
  renderDetails(true, false);

  expect(
    screen.queryByTestId('task-membership-context')
  ).not.toBeInTheDocument();
});

it('only replaces the exact server-generated description', () => {
  expect(
    isDefaultMembershipContext('Approval required for orders', 'orders')
  ).toBe(true);
  expect(
    isDefaultMembershipContext(
      'Approval required for orders because it is customer-facing',
      'orders'
    )
  ).toBe(false);
  expect(isDefaultMembershipContext(undefined, 'orders')).toBe(false);
});
