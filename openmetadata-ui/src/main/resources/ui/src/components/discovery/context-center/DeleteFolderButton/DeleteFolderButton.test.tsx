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

import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { showErrorToast } from '../../../../utils/ToastUtils';
import DeleteFolderButton from './DeleteFolderButton';

jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
const onDelete = jest.fn();
const onDeleted = jest.fn();

const openDialog = async () => {
  render(
    <DeleteFolderButton
      message="Only an empty folder can be deleted."
      name="Policies"
      onDelete={onDelete}
      onDeleted={onDeleted}
    />
  );
  await user.click(screen.getByTestId('delete-folder'));

  expect(
    screen.getByText('Only an empty folder can be deleted.')
  ).toBeInTheDocument();
};

const confirm = () => user.click(screen.getByTestId('confirm-button'));

describe('DeleteFolderButton', () => {
  beforeEach(() => jest.clearAllMocks());

  it('deletes only after it is confirmed', async () => {
    onDelete.mockResolvedValue(undefined);
    await openDialog();

    expect(onDelete).not.toHaveBeenCalled();

    await confirm();

    await waitFor(() => expect(onDeleted).toHaveBeenCalledTimes(1));
  });

  it('shows why a folder was not deleted and keeps the dialog open', async () => {
    const refusal = new Error('not empty');
    onDelete.mockRejectedValue(refusal);
    await openDialog();
    await confirm();

    await waitFor(() => expect(showErrorToast).toHaveBeenCalledWith(refusal));

    await waitFor(() =>
      expect(screen.getByTestId('confirm-button')).toBeEnabled()
    );

    expect(onDeleted).not.toHaveBeenCalled();
  });
});
