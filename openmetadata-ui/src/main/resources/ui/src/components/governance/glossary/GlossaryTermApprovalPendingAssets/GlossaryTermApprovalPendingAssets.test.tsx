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
import { getGlossaryTermPendingAssets } from '../../../../rest/glossaryAPI';
import { Task, TaskEntityType } from '../../../../rest/tasksAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import GlossaryTermApprovalPendingAssets from './GlossaryTermApprovalPendingAssets';

jest.mock('../../../../rest/glossaryAPI', () => ({
  getGlossaryTermPendingAssets: jest.fn(),
}));

const mockPending = getGlossaryTermPendingAssets as jest.Mock;

const termApprovalTask = {
  id: 'task-id',
  type: TaskEntityType.RequestApproval,
  about: {
    id: 'term-id',
    type: 'glossaryTerm',
    name: 'Revenue',
    fullyQualifiedName: 'Finance.Revenue',
  },
} as unknown as Task;

const heldAssets = (count: number) =>
  Array.from({ length: count }, (_, index) => ({
    id: `asset-${index}`,
    type: 'table',
    name: `table_${index}`,
  }));

describe('GlossaryTermApprovalPendingAssets', () => {
  beforeEach(() => {
    mockPending.mockReset();
  });

  it('tells the reviewer how many held assets approval applies the term to', async () => {
    mockPending.mockResolvedValue({ data: heldAssets(2), paging: {} });

    renderWithQueryClient(
      <GlossaryTermApprovalPendingAssets task={termApprovalTask} />
    );

    expect(
      await screen.findByTestId('glossary-term-approval-pending-assets')
    ).toHaveTextContent('message.approving-term-applies-to-pending-assets');
    expect(mockPending).toHaveBeenCalledWith('term-id', { limit: 100 });
  });

  it('shows nothing when the term holds no assets', async () => {
    mockPending.mockResolvedValue({ data: [], paging: {} });

    renderWithQueryClient(
      <GlossaryTermApprovalPendingAssets task={termApprovalTask} />
    );

    await waitFor(() => expect(mockPending).toHaveBeenCalled());

    expect(
      screen.queryByTestId('glossary-term-approval-pending-assets')
    ).not.toBeInTheDocument();
  });

  it('does not look up held assets for a task that is not a term approval', () => {
    renderWithQueryClient(
      <GlossaryTermApprovalPendingAssets
        task={
          {
            ...termApprovalTask,
            about: { ...termApprovalTask.about, type: 'table' },
          } as Task
        }
      />
    );

    expect(mockPending).not.toHaveBeenCalled();
    expect(
      screen.queryByTestId('glossary-term-approval-pending-assets')
    ).not.toBeInTheDocument();
  });
});
