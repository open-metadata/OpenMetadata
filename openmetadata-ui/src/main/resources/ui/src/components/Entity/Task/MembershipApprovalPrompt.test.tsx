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
import i18next from 'i18next';
import { I18nextProvider } from 'react-i18next';
import { MemoryRouter, useLocation } from 'react-router-dom';
import english from '../../../locale/languages/en-us.json';
import { getDataProductByName } from '../../../rest/dataProductAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import MembershipApprovalPrompt from './MembershipApprovalPrompt';

jest.mock('../../../rest/dataProductAPI', () => ({
  getDataProductByName: jest.fn(),
}));

const translation = i18next.createInstance();
const change = { asset: 'Orders', product: 'finance_orders', isAddition: true };
const assetPath = '/table/service.db.schema.orders';
const LocationProbe = () => (
  <span data-testid="location">{useLocation().pathname}</span>
);

beforeAll(async () => {
  await translation.init({
    lng: 'en',
    resources: { en: { translation: english } },
  });
});

it('links the asset and readable product without submitting a decision', async () => {
  const onSubmit = jest.fn();
  jest.mocked(getDataProductByName).mockResolvedValueOnce({
    displayName: 'Finance orders',
  } as Awaited<ReturnType<typeof getDataProductByName>>);
  renderWithQueryClient(
    <I18nextProvider i18n={translation}>
      <MemoryRouter>
        <form data-testid="approval-form" onSubmit={onSubmit}>
          <MembershipApprovalPrompt assetPath={assetPath} change={change} />
          <button type="submit">Approve</button>
        </form>
        <LocationProbe />
      </MemoryRouter>
    </I18nextProvider>
  );

  const product = await screen.findByRole('link', { name: 'Finance orders' });
  const asset = screen.getByRole('link', { name: 'Orders' });

  expect(asset).toHaveAttribute('href', assetPath);
  expect(product).toHaveAttribute('href', '/dataProduct/finance_orders');

  for (const link of [asset, product]) {
    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
    expect(link.getAttribute('aria-description')).toMatch(
      /open in new tab|label\.open-in-new-tab/i
    );
  }

  expect(screen.getByTestId('approval-form')).toHaveTextContent(
    'Approve adding Orders to the data product Finance orders?'
  );

  fireEvent.click(product);

  expect(screen.getByTestId('location')).toHaveTextContent(/^\/$/);
  expect(onSubmit).not.toHaveBeenCalled();
});

it('renders unavailable targets as plain text in the removal question', async () => {
  jest
    .mocked(getDataProductByName)
    .mockRejectedValueOnce({ response: { status: 403 } });
  renderWithQueryClient(
    <I18nextProvider i18n={translation}>
      <MemoryRouter>
        <div data-testid="approval-question">
          <MembershipApprovalPrompt change={{ ...change, isAddition: false }} />
        </div>
      </MemoryRouter>
    </I18nextProvider>
  );

  await waitFor(() => {
    expect(getDataProductByName).toHaveBeenLastCalledWith('finance_orders', {
      fields: [],
    });
  });

  expect(screen.queryByRole('link')).not.toBeInTheDocument();
  expect(screen.getByTestId('approval-question')).toHaveTextContent(
    'Approve removing Orders from the data product finance_orders?'
  );
});
