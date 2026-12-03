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
} from '../../../generated/governance/changeRequest/changeRequest';
import { getDataProductMembershipRequests } from '../../../rest/changeRequestsAPI';
import { DataProductMembershipRequests } from './DataProductMembershipRequests';

jest.mock('../../../rest/changeRequestsAPI', () => ({
  getDataProductMembershipRequests: jest.fn(),
}));

const mockRequests = getDataProductMembershipRequests as jest.MockedFunction<
  typeof getDataProductMembershipRequests
>;

describe('DataProductMembershipRequests', () => {
  it('shows product-scoped decisions and links to the pending review task', async () => {
    mockRequests.mockResolvedValue([
      {
        id: 'pending-request',
        entityId: 'pending-asset',
        entityType: 'table',
        entityFullyQualifiedName: 'service.db.schema.pending',
        dataProductId: 'product-a',
        requestedBy: 'steward',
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
        entityType: 'table',
        entityFullyQualifiedName: 'service.db.schema.rejected',
        dataProductId: 'product-a',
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
    render(
      <QueryClientProvider client={new QueryClient()}>
        <MemoryRouter>
          <DataProductMembershipRequests productId="product-a" />
        </MemoryRouter>
      </QueryClientProvider>
    );

    const panel = await screen.findByTestId('data-product-membership-requests');
    expect(
      await within(panel).findByText('service.db.schema.pending')
    ).toBeVisible();
    expect(within(panel).getByText('service.db.schema.rejected')).toBeVisible();
    expect(within(panel).getByText('Not for this product')).toBeVisible();
    expect(within(panel).getByRole('link')).toHaveAttribute(
      'href',
      '/tasks/review-task'
    );
    expect(mockRequests).toHaveBeenCalledWith('product-a');
  });
});
