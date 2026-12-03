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
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import {
  ChangeRequest,
  ChangeRequestOrigin,
  ChangeRequestStatus,
  MembershipOperation,
} from '../../../generated/governance/changeRequest/changeRequest';
import { getDataProductMembershipRequests } from '../../../rest/changeRequestsAPI';
import { searchQuery } from '../../../rest/searchAPI';
import { DataProductMembershipRequests } from './DataProductMembershipRequests';

jest.mock('../../../rest/changeRequestsAPI', () => ({
  getDataProductMembershipRequests: jest.fn(),
}));

jest.mock('../../../rest/searchAPI', () => ({
  searchQuery: jest.fn(),
}));

const mockRequests = jest.mocked(getDataProductMembershipRequests);
const mockSearch = jest.mocked(searchQuery);

const pendingRequest: ChangeRequest = {
  id: 'pending-request',
  entityId: 'pending-asset',
  entityType: 'table',
  entityFullyQualifiedName: 'service.db.schema."pending/asset"',
  dataProductId: 'product-a',
  membershipOperation: MembershipOperation.Add,
  requestedBy: 'steward+review',
  status: ChangeRequestStatus.Pending,
  taskId: 'review-task',
  createdAt: 0,
  updatedAt: 0,
  activeRevisionId: 'revision-a',
  activeRevisionNumber: 1,
  origin: ChangeRequestOrigin.Intercepted,
  workflowDefinitionId: 'workflow-a',
};
const rejectedRequest: ChangeRequest = {
  id: 'rejected-request',
  entityId: 'rejected-asset',
  entityType: 'unsupportedAsset',
  entityFullyQualifiedName: 'service.db.schema.rejected',
  dataProductId: 'product-a',
  membershipOperation: MembershipOperation.Remove,
  requestedBy: 'steward',
  status: ChangeRequestStatus.Rejected,
  statusReason: 'Not for this product',
  createdAt: 0,
  updatedAt: 0,
  activeRevisionId: 'revision-b',
  activeRevisionNumber: 1,
  origin: ChangeRequestOrigin.Intercepted,
  workflowDefinitionId: 'workflow-a',
};

const renderPanel = () =>
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter>
        <DataProductMembershipRequests productId="product-a" />
      </MemoryRouter>
    </QueryClientProvider>
  );

beforeEach(() => {
  jest.clearAllMocks();
  mockSearch.mockImplementation(() =>
    Promise.resolve({
      hits: {
        hits: [
          {
            _source: {
              id: 'pending-asset',
              displayName: 'Approval sample table',
            },
          },
        ],
      },
    } as Awaited<ReturnType<typeof searchQuery>>)
  );
});

describe('DataProductMembershipRequests', () => {
  it('keeps rejected requests in history and retains local review and context links', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    mockRequests.mockImplementation(async (_id, { statusGroup }) => ({
      data: statusGroup === 'open' ? [pendingRequest] : [rejectedRequest],
    }));
    renderPanel();
    const panel = await screen.findByTestId('data-product-membership-requests');
    const assetLink = await within(panel).findByRole('link', {
      name: 'Approval sample table',
    });
    const assetFqn = within(panel).getByText(
      'service.db.schema."pending/asset"'
    );

    expect(assetLink).toHaveAttribute(
      'href',
      '/table/service.db.schema.%22pending%2Fasset%22'
    );
    expect(assetFqn).toBeVisible();
    expect(assetFqn.closest('a')).toBeNull();

    const requesterLink = within(panel).getByRole('link', {
      name: 'steward+review',
    });

    expect(requesterLink).toHaveAttribute('href', '/users/steward%2Breview');

    for (const link of [assetLink, requesterLink]) {
      expect(link).toHaveAttribute('target', '_blank');
      expect(link).toHaveAttribute('rel', 'noopener noreferrer');
      expect(link).toHaveAttribute('aria-description');
    }

    expect(
      within(panel).getByText(/add-to-product|Add to product/)
    ).toBeVisible();
    expect(
      within(panel).getByText(/pending-additions-note|Pending additions appear/)
    ).toBeVisible();
    expect(within(panel).getByText(/pending-count|1 pending/)).toBeVisible();
    expect(
      within(panel).queryByText('service.db.schema.rejected')
    ).not.toBeInTheDocument();

    const reviewLink = within(panel).getByRole('link', {
      name: /view-membership-request|View request/,
    });

    expect(reviewLink).toHaveAttribute('href', '/tasks/review-task');
    expect(reviewLink).not.toHaveAttribute('target');
    expect(mockRequests).toHaveBeenCalledWith('product-a', {
      statusGroup: 'open',
    });
    expect(mockSearch).toHaveBeenCalledTimes(1);

    await user.click(
      within(panel).getByRole('button', {
        name: /membership-request-history|Request history/,
      })
    );

    const drawer = await screen.findByRole('dialog');

    expect(
      await within(drawer).findByText('Not for this product')
    ).toBeVisible();
    expect(
      within(drawer).getByText('service.db.schema.rejected')
    ).toBeVisible();
    expect(
      within(drawer).getByText(/remove-from-product|Remove from product/)
    ).toBeVisible();
    expect(
      within(drawer).queryByRole('link', { name: 'rejected' })
    ).not.toBeInTheDocument();
    expect(
      within(drawer).queryByText('Approval sample table')
    ).not.toBeInTheDocument();
  });

  it('caps the Assets preview at five and pages through thirty open requests', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    mockRequests.mockResolvedValue({
      data: Array.from({ length: 30 }, (_, index) => ({
        ...pendingRequest,
        id: `request-${index}`,
        entityId: `asset-${index}`,
        entityFullyQualifiedName: `service.db.schema.asset_${index}`,
        taskId: `task-${index}`,
      })),
    });
    renderPanel();

    const panel = await screen.findByTestId('data-product-membership-requests');
    const viewAll = await within(panel).findByRole('button', {
      name: /view-all-pending|View all pending/,
    });

    expect(within(panel).getAllByRole('listitem')).toHaveLength(5);
    expect(within(panel).getByText(/pending-count|30 pending/)).toBeVisible();
    expect(within(panel).queryByText('asset_5')).not.toBeInTheDocument();
    expect(mockSearch.mock.calls[0][0].pageSize).toBe(5);

    await user.click(viewAll);
    const drawer = await screen.findByRole('dialog');

    expect(within(drawer).getAllByRole('listitem')).toHaveLength(10);

    await user.click(
      within(drawer).getByRole('button', { name: /^(label\.)?next$/i })
    );

    expect(within(drawer).getByText('asset_10', { exact: true })).toBeVisible();

    await user.click(
      within(drawer).getByRole('button', { name: /^(label\.)?next$/i })
    );

    expect(within(drawer).getByText('asset_29', { exact: true })).toBeVisible();
    expect(
      within(drawer).getByRole('button', { name: /^(label\.)?next$/i })
    ).toBeDisabled();
  });

  it('shows a compact zero state and fetches each history page only when opened', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    mockRequests.mockImplementation(async (_id, { statusGroup, after }) => {
      if (statusGroup === 'open') {
        return { data: [] };
      }

      return after
        ? {
            data: [
              {
                ...rejectedRequest,
                id: 'older',
                status: ChangeRequestStatus.Applied,
                statusReason: 'Older decision',
              },
            ],
          }
        : { data: [rejectedRequest], after: 'next-page' };
    });
    renderPanel();

    const panel = await screen.findByTestId('data-product-membership-requests');

    expect(
      await within(panel).findByText(
        /no-pending-membership-requests|No pending requests/
      )
    ).toBeVisible();
    expect(within(panel).queryByRole('list')).not.toBeInTheDocument();
    expect(mockRequests).toHaveBeenCalledTimes(1);

    await user.click(
      within(panel).getByRole('button', {
        name: /membership-request-history|Request history/,
      })
    );
    const drawer = await screen.findByRole('dialog');

    expect(
      await within(drawer).findByText('Not for this product')
    ).toBeVisible();

    await user.click(
      within(drawer).getByRole('button', { name: /^(label\.)?next$/i })
    );

    expect(await within(drawer).findByText('Older decision')).toBeVisible();
    expect(mockRequests).toHaveBeenLastCalledWith('product-a', {
      statusGroup: 'history',
      limit: 10,
      after: 'next-page',
    });

    await user.click(
      within(drawer).getByRole('button', { name: /^(label\.)?previous$/i })
    );
    await waitFor(() =>
      expect(within(drawer).getByText('Not for this product')).toBeVisible()
    );
  });
});
