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
    <QueryClientProvider
      client={
        new QueryClient({ defaultOptions: { queries: { retry: false } } })
      }>
      <MemoryRouter>
        <DataProductMembershipRequests
          productId="product-a"
          productName="Customer Insights"
        />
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

const openDrawer = async (user: ReturnType<typeof userEvent.setup>) => {
  await user.click(screen.getByTestId('data-product-membership-requests'));

  return screen.findByRole('dialog');
};

describe('DataProductMembershipRequests', () => {
  it('keeps the count visible while moving requests and history into one drawer', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    mockRequests.mockImplementation(async (_id, { statusGroup }) => ({
      data: statusGroup === 'open' ? [pendingRequest] : [rejectedRequest],
    }));
    renderPanel();

    const trigger = screen.getByTestId('data-product-membership-requests');

    expect(
      await within(trigger).findByText(/pending-count|1 pending/)
    ).toBeVisible();
    expect(screen.queryByRole('list')).not.toBeInTheDocument();
    expect(mockSearch).not.toHaveBeenCalled();

    const drawer = await openDrawer(user);
    const pending = within(drawer).getByRole('tab', {
      name: /^(label\.)?pending\s*1$/i,
    });
    const assetLink = await within(drawer).findByRole('link', {
      name: 'Approval sample table',
    });

    expect(pending).toHaveAttribute('aria-selected', 'true');
    expect(pending).toHaveTextContent('1');
    expect(within(drawer).getByText('Customer Insights')).toBeVisible();
    expect(assetLink).toHaveAttribute(
      'href',
      '/table/service.db.schema.%22pending%2Fasset%22'
    );
    expect(
      within(drawer).queryByText('service.db.schema."pending/asset"')
    ).not.toBeInTheDocument();
    expect(
      within(drawer).queryByText(/^(label\.)?pending$/i, { selector: 'li *' })
    ).not.toBeInTheDocument();

    const requesterLink = within(drawer).getByRole('link', {
      name: 'steward+review',
    });

    expect(requesterLink).toHaveAttribute('href', '/users/steward%2Breview');

    for (const link of [assetLink, requesterLink]) {
      expect(link).toHaveAttribute('target', '_blank');
      expect(link).toHaveAttribute('rel', 'noopener noreferrer');
      expect(link).toHaveAttribute('aria-description');
    }

    expect(
      within(drawer).getByText(/add-to-product|Add to product/)
    ).toBeVisible();

    const reviewLink = within(drawer).getByRole('link', {
      name: /view-membership-request|View request/,
    });

    expect(reviewLink).toHaveAttribute('href', '/tasks/review-task');
    expect(reviewLink).not.toHaveAttribute('target');
    expect(
      mockRequests.mock.calls.every(
        ([, options]) => options.statusGroup === 'open'
      )
    ).toBe(true);
    expect(
      within(drawer).queryByText('Not for this product')
    ).not.toBeInTheDocument();

    await user.click(
      within(drawer).getByRole('tab', { name: /^(label\.)?history$/i })
    );

    expect(
      await within(drawer).findByText('Not for this product')
    ).toBeVisible();
    expect(
      within(drawer).getByText(/remove-from-product|Remove from product/)
    ).toBeVisible();
    expect(
      within(drawer).getByText(/^(label\.)?rejected$/i, { selector: 'li span' })
    ).toBeVisible();
    expect(
      within(drawer).queryByRole('link', { name: 'rejected' })
    ).not.toBeInTheDocument();
    expect(
      within(drawer).queryByText('Approval sample table')
    ).not.toBeInTheDocument();
  });

  it('fetches pending pages without presenting the first page as a total', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    const requests = Array.from({ length: 30 }, (_, index) => ({
      ...pendingRequest,
      id: `request-${index}`,
      entityId: `asset-${index}`,
      entityFullyQualifiedName: `service.db.schema.asset_${index}`,
      taskId: `task-${index}`,
    }));
    mockRequests.mockImplementation(async (_id, { after }) => {
      const start = after === 'third' ? 20 : after === 'second' ? 10 : 0;

      return {
        data: requests.slice(start, start + 10),
        after: start === 0 ? 'second' : start === 10 ? 'third' : null,
      };
    });
    renderPanel();
    const trigger = screen.getByTestId('data-product-membership-requests');
    const drawer = await openDrawer(user);

    expect(await within(drawer).findAllByRole('listitem')).toHaveLength(10);
    expect(
      within(trigger).queryByText(/pending-count|10 pending/)
    ).not.toBeInTheDocument();
    expect(within(trigger).getByText(/^(label\.)?pending$/i)).toBeVisible();

    await user.click(
      within(drawer).getByRole('button', { name: /^(label\.)?next$/i })
    );

    expect(
      await within(drawer).findByText('asset_10', { exact: true })
    ).toBeVisible();

    await user.click(
      within(drawer).getByRole('button', { name: /^(label\.)?next$/i })
    );

    expect(
      await within(drawer).findByText('asset_29', { exact: true })
    ).toBeVisible();
    expect(mockRequests).toHaveBeenLastCalledWith('product-a', {
      statusGroup: 'open',
      limit: 10,
      after: 'third',
    });
    expect(
      within(drawer).getByRole('button', { name: /^(label\.)?next$/i })
    ).toBeDisabled();
  });

  it.each(['open', 'history'] as const)(
    'offers continuation from an empty %s page',
    async (statusGroup) => {
      const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
      mockRequests.mockImplementation(async (_id, options) => {
        if (options.statusGroup !== statusGroup) {
          return { data: [] };
        }

        return options.after
          ? {
              data: [statusGroup === 'open' ? pendingRequest : rejectedRequest],
            }
          : { data: [], after: 'scan-more' };
      });
      renderPanel();
      const drawer = await openDrawer(user);

      if (statusGroup === 'history') {
        await user.click(
          within(drawer).getByRole('tab', { name: /^(label\.)?history$/i })
        );
      }

      expect(
        await within(drawer).findByText(
          /no-data-product-membership-requests|No membership requests to display/i
        )
      ).toBeVisible();

      await user.click(
        within(drawer).getByRole('button', { name: /^(label\.)?next$/i })
      );

      expect(await within(drawer).findByRole('listitem')).toBeVisible();
      expect(mockRequests).toHaveBeenLastCalledWith('product-a', {
        statusGroup,
        limit: 10,
        after: 'scan-more',
      });
    }
  );

  it('refreshes from page one when the server rejects an old cursor', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    let cursor = 'stale-cursor';
    mockRequests.mockImplementation(async (_id, { after }) => {
      if (after === 'stale-cursor') {
        cursor = 'fresh-cursor';

        throw Object.assign(new Error('Invalid membership request cursor'), {
          isAxiosError: true,
          response: { status: 400 },
        });
      }

      return {
        data: after ? [rejectedRequest] : [pendingRequest],
        after: after ? null : cursor,
      };
    });
    renderPanel();
    const drawer = await openDrawer(user);

    expect(await within(drawer).findByRole('listitem')).toBeVisible();

    await user.click(
      within(drawer).getByRole('button', { name: /^(label\.)?next$/i })
    );

    expect(await within(drawer).findByRole('alert')).toBeVisible();

    await user.click(
      within(drawer).getByRole('button', { name: /^(label\.)?refresh$/i })
    );
    await waitFor(() =>
      expect(mockRequests).toHaveBeenLastCalledWith('product-a', {
        statusGroup: 'open',
        limit: 10,
        after: undefined,
      })
    );

    expect(within(drawer).queryByRole('alert')).not.toBeInTheDocument();

    await user.click(
      within(drawer).getByRole('button', { name: /^(label\.)?next$/i })
    );

    expect(
      await within(drawer).findByText('Not for this product')
    ).toBeVisible();
    expect(mockRequests).toHaveBeenLastCalledWith('product-a', {
      statusGroup: 'open',
      limit: 10,
      after: 'fresh-cursor',
    });
  });

  it('keeps history accessible with no pending requests and fetches each history page on demand', async () => {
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
    const drawer = await openDrawer(user);

    expect(
      await within(drawer).findByText(
        /no-pending-membership-requests|No pending requests/
      )
    ).toBeVisible();
    expect(
      mockRequests.mock.calls.every(
        ([, options]) => options.statusGroup === 'open'
      )
    ).toBe(true);

    await user.click(
      within(drawer).getByRole('tab', { name: /^(label\.)?history$/i })
    );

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
