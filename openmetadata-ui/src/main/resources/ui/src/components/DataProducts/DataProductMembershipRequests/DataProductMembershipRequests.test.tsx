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
import { render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import {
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

describe('DataProductMembershipRequests', () => {
  it('distinguishes proposed additions from removals and links to the review task', async () => {
    mockRequests.mockResolvedValue([
      {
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
      },
      {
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
      },
    ]);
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
    render(
      <QueryClientProvider client={new QueryClient()}>
        <MemoryRouter>
          <DataProductMembershipRequests productId="product-a" />
        </MemoryRouter>
      </QueryClientProvider>
    );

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
    expect(within(panel).getByText('service.db.schema.rejected')).toBeVisible();
    expect(within(panel).getByText('rejected', { exact: true })).toBeVisible();
    expect(
      within(panel).queryByRole('link', { name: 'rejected' })
    ).not.toBeInTheDocument();
    expect(
      within(panel).getByText(/remove-from-product|Remove from product/)
    ).toBeVisible();
    expect(within(panel).getByText('Not for this product')).toBeVisible();

    const reviewLink = within(panel).getByRole('link', {
      name: /view-membership-request|View request/,
    });

    expect(reviewLink).toHaveAttribute('href', '/tasks/review-task');
    expect(reviewLink).not.toHaveAttribute('target');
    expect(mockRequests).toHaveBeenCalledWith('product-a');
    expect(mockSearch).toHaveBeenCalledTimes(1);
  });
});
