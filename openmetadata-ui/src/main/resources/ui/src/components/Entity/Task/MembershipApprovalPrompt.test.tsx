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
import { screen, waitFor } from '@testing-library/react';
import { getDataProductByName } from '../../../rest/dataProductAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import MembershipApprovalPrompt from './MembershipApprovalPrompt';

jest.mock('../../../rest/dataProductAPI', () => ({
  getDataProductByName: jest.fn(),
}));

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (_key: string, values: { asset: string; product: string }) =>
      `Approve adding ${values.asset} to the data product ${values.product}?`,
  }),
}));

const change = { asset: 'Orders', product: 'finance_orders', isAddition: true };

it('shows the product display name when the viewer can read it', async () => {
  jest.mocked(getDataProductByName).mockResolvedValueOnce({
    displayName: 'Finance orders',
  } as Awaited<ReturnType<typeof getDataProductByName>>);
  renderWithQueryClient(<MembershipApprovalPrompt change={change} />);

  expect(
    await screen.findByText(
      'Approve adding Orders to the data product Finance orders?'
    )
  ).toBeInTheDocument();
});

it('keeps the task target when the product cannot be read', async () => {
  jest
    .mocked(getDataProductByName)
    .mockRejectedValueOnce({ response: { status: 403 } });
  renderWithQueryClient(<MembershipApprovalPrompt change={change} />);
  await waitFor(() => {
    expect(getDataProductByName).toHaveBeenLastCalledWith('finance_orders', {
      fields: [],
    });
  });

  expect(
    screen.getByText(
      'Approve adding Orders to the data product finance_orders?'
    )
  ).toBeInTheDocument();
});
