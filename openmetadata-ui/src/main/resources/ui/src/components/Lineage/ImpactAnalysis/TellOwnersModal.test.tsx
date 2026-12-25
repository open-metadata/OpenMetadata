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
import { createConversation } from '../../../rest/conversationsAPI';
import { getLineageImpactOwners } from '../../../rest/lineageAPI';
import { createTask } from '../../../rest/tasksAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import { showErrorToast } from '../../../utils/ToastUtils';
import TellOwnersModal, { type TellOwnersBy } from './TellOwnersModal';

jest.mock('../../../rest/lineageAPI');
jest.mock('../../../rest/conversationsAPI');
jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));
jest.mock('../../../rest/tasksAPI', () => ({
  ...jest.requireActual('../../../rest/tasksAPI'),
  createTask: jest.fn(),
}));

const LINK = 'https://metadata.example.com/table/orders/lineage';
const owner = (name: string, fullyQualifiedName = name) => ({
  id: `${name}-id`,
  type: 'user',
  name,
  fullyQualifiedName,
});
const onClose = jest.fn();

const renderModal = (by: TellOwnersBy) =>
  renderWithQueryClient(
    <TellOwnersModal
      asset={{
        id: 'orders-id',
        type: 'table',
        name: 'orders',
        fullyQualifiedName: 'orders',
      }}
      by={by}
      link={LINK}
      query={{ roots: [{ type: 'table', id: 'orders-id' }] }}
      onClose={onClose}
    />
  );
const send = async () => {
  await screen.findByTestId('owner-ana');
  fireEvent.click(screen.getByText('label.send'));
};

describe('TellOwnersModal', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (getLineageImpactOwners as jest.Mock).mockResolvedValue({
      data: [
        { owner: owner('ana'), assets: 3 },
        { owner: owner('ben'), assets: 1 },
      ],
      withoutOwner: 0,
    });
  });

  it('mentions every owner in one message about the asset', async () => {
    renderModal('message');
    await send();

    await waitFor(() => expect(onClose).toHaveBeenCalled());

    const [{ about, message }] = (createConversation as jest.Mock).mock
      .calls[0];

    expect(about).toBe('<#E::table::orders>');
    expect(message).toContain('[@ana](');
    expect(message).toContain('[@ben](');
    expect(message).toContain(LINK);
  });

  it('mentions an owner with a dot in the name without the quotes', async () => {
    (getLineageImpactOwners as jest.Mock).mockResolvedValue({
      data: [{ owner: owner('ana.diaz', '"ana.diaz"'), assets: 3 }],
      withoutOwner: 0,
    });
    renderModal('message');
    await screen.findByTestId('owner-ana.diaz');
    fireEvent.click(screen.getByText('label.send'));

    await waitFor(() => expect(createConversation).toHaveBeenCalled());

    const [{ message }] = (createConversation as jest.Mock).mock.calls[0];

    expect(message).toContain('/users/ana.diaz)');
  });

  it('opens a task for each owner that is chosen', async () => {
    renderModal('task');
    fireEvent.click(await screen.findByTestId('owner-ben'));
    await send();

    await waitFor(() => expect(onClose).toHaveBeenCalled());

    expect(
      (createTask as jest.Mock).mock.calls.map(([{ assignees }]) => assignees)
    ).toEqual([['ana']]);
  });

  it('stays open and says how many tasks could not be opened', async () => {
    (createTask as jest.Mock)
      .mockRejectedValueOnce(new Error('no'))
      .mockResolvedValueOnce({});
    renderModal('task');
    await send();

    await waitFor(() => expect(showErrorToast).toHaveBeenCalled());

    expect(onClose).not.toHaveBeenCalled();
  });
});
