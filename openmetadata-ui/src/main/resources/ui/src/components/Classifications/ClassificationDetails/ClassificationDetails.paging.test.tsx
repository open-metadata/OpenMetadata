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

import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { noop } from 'lodash';
import { PagingResponse } from 'Models';
import React, { createRef } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { ProviderType } from '../../../generated/entity/bot';
import { Classification } from '../../../generated/entity/classification/classification';
import { Tag } from '../../../generated/entity/classification/tag';
import { ENTITY_PERMISSIONS } from '../../../mocks/Permissions.mock';
import { getTags } from '../../../rest/tagAPI';
import { renderWithQueryClient as render } from '../../../test/unit/test-utils';
import ClassificationDetails from './ClassificationDetails';
import { ClassificationDetailsRef } from './ClassificationDetails.interface';

jest.mock('@openmetadata/ui-core-components', () => ({
  // Spread the real module: TableV2 pulls Table/Button/Dropdown/Typography
  // from here, and a wholesale mock leaves them undefined.
  ...jest.requireActual('@openmetadata/ui-core-components'),
  Tooltip: ({ children }: { children: React.ReactNode }) => (
    <div data-testid="tooltip">{children}</div>
  ),
  TooltipTrigger: ({
    children,
    className,
  }: {
    children: React.ReactNode;
    className?: string;
  }) => <span className={className}>{children}</span>,
  Badge: ({
    children,
    'data-testid': testId,
  }: {
    children: React.ReactNode;
    'data-testid'?: string;
  }) => <span data-testid={testId}>{children}</span>,
  Toggle: ({
    isSelected,
    onChange,
    isDisabled,
    'data-testid': testId,
  }: {
    isSelected?: boolean;
    onChange?: (val: boolean) => void;
    isDisabled?: boolean;
    'data-testid'?: string;
  }) => (
    <button
      aria-checked={isSelected}
      aria-disabled={isDisabled}
      data-testid={testId}
      role="switch"
      onClick={() => onChange?.(!isSelected)}>
      toggle
    </button>
  ),
  SlideoutMenu: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
  Box: ({
    children,
    'data-testid': testId,
  }: {
    children: React.ReactNode;
    'data-testid'?: string;
  }) => <div data-testid={testId}>{children}</div>,
  EmptyPlaceholder: ({ title }: { title?: string }) => (
    <div data-testid="empty-tags-placeholder">{title}</div>
  ),
  Owner: ({ owners }: { owners?: unknown[] }) => (
    <div data-testid="owner-label">{owners?.length ? 'Owner' : ''}</div>
  ),
  toOwnerRef: (ref: {
    id: string;
    type?: string;
    name?: string;
    displayName?: string;
    href?: string;
    profileUrl?: string;
  }) => ({
    id: ref.id,
    name: ref.name,
    displayName: ref.displayName,
    type: ref.type ?? 'user',
    href: ref.href,
    profileUrl: ref.profileUrl,
  }),
  toOwnerRefs: (
    refs?: Array<{
      id: string;
      type?: string;
      name?: string;
      displayName?: string;
      href?: string;
      profileUrl?: string;
    }>
  ) =>
    (refs ?? []).map(
      (ref: {
        id: string;
        type?: string;
        name?: string;
        displayName?: string;
        href?: string;
        profileUrl?: string;
      }) => ({
        id: ref.id,
        name: ref.name,
        displayName: ref.displayName,
        type: ref.type ?? 'user',
        href: ref.href,
        profileUrl: ref.profileUrl,
      })
    ),
}));

const mockIsAiMode = jest.fn().mockReturnValue(false);
jest.mock('../../../hooks/useAppMode', () => ({
  useIsAiMode: () => mockIsAiMode(),
}));

jest.mock('../../../hooks/useFqn', () => ({
  useFqn: () => ({ fqn: 'TestClassification' }),
}));

jest.mock('../../../hooks/useEntityRules', () => ({
  useEntityRules: jest.fn().mockImplementation(() => ({
    entityRules: {
      canAddMultipleUserOwners: true,
      canAddMultipleTeamOwner: true,
    },
  })),
}));

jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: () => ({
    theme: { primaryColor: '#1890ff' },
  }),
}));

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: () => ({
    permissions: {
      tag: ENTITY_PERMISSIONS,
      classification: ENTITY_PERMISSIONS,
    },
  }),
}));

jest.mock('../../../rest/tagAPI', () => ({
  getTags: jest.fn().mockResolvedValue({
    data: [],
    paging: { total: 0 },
  }),
}));

jest.mock('../../../rest/miscAPI', () => ({
  postExactAggregateFieldOptions: jest.fn(),
}));

jest.mock('../../common/EntityDescription/Description', () =>
  jest.fn().mockImplementation(({ onDescriptionUpdate }) => (
    <div data-testid="description-container">
      <button
        data-testid="edit-description"
        onClick={() => onDescriptionUpdate?.('Updated description')}>
        Edit Description
      </button>
    </div>
  ))
);

jest.mock('../../common/EntityPageInfos/ManageButton/ManageButton', () =>
  jest
    .fn()
    .mockImplementation(({ onEditDisplayName, extraDropdownContent }) => (
      <div data-testid="manage-button">
        <button
          data-testid="edit-display-name"
          onClick={() =>
            onEditDisplayName?.({ name: 'test', displayName: 'New Display' })
          }>
          Edit Display Name
        </button>
        {extraDropdownContent?.map(
          (item: { key: string; onClick?: () => void }) => (
            <button
              data-testid={item.key}
              key={item.key}
              onClick={item.onClick}>
              {item.key}
            </button>
          )
        )}
      </div>
    ))
);

jest.mock('../../common/Table/TableV2', () =>
  jest.fn().mockImplementation(({ dataSource, customPaginationProps }) => (
    <div data-testid="tags-table">
      {dataSource?.map((tag: Tag) => (
        <div data-testid={`tag-row-${tag.name}`} key={tag.id}>
          {tag.name}
        </div>
      ))}
      <button
        data-testid="next"
        onClick={() =>
          customPaginationProps?.pagingHandler({
            cursorType: 'after',
            currentPage: 2,
          })
        }>
        Next
      </button>
      <span data-testid="current-page">
        {customPaginationProps?.currentPage}
      </span>
    </div>
  ))
);

jest.mock('../../Customization/GenericProvider/GenericProvider', () => ({
  GenericProvider: jest
    .fn()
    .mockImplementation(({ children }) => <div>{children}</div>),
}));

jest.mock('../../common/WidgetCard/WidgetCard', () =>
  jest
    .fn()
    .mockImplementation(
      ({ children, title }: { children?: React.ReactNode; title?: string }) => (
        <div data-testid="widget-card">
          {title && <div>{title}</div>}
          {children}
        </div>
      )
    )
);

jest.mock('../../common/DomainLabel/DomainLabel.component', () => ({
  DomainLabel: jest
    .fn()
    .mockImplementation(() => <div data-testid="domain-label">Domain</div>),
}));

jest.mock('../../common/Badge/Badge.component', () =>
  jest
    .fn()
    .mockImplementation(({ label }) => (
      <span data-testid="system-badge">{label}</span>
    ))
);

jest.mock('../../common/Loader/Loader', () =>
  jest.fn().mockImplementation(() => <div data-testid="loader">Loading...</div>)
);

const mockClassification: Classification = {
  id: 'classification-id-1',
  name: 'TestClassification',
  displayName: 'Test Classification Display',
  description: 'Test classification description',
  fullyQualifiedName: 'TestClassification',
  version: 0.1,
  updatedAt: 1672922279939,
  updatedBy: 'admin',
  href: 'http://localhost:8585/api/v1/classifications/classification-id-1',
  deleted: false,
  provider: ProviderType.User,
  mutuallyExclusive: false,
};

const mockTags: Tag[] = [
  {
    id: 'tag-1',
    name: 'Tag1',
    displayName: 'Tag One',
    description: 'First tag',
    fullyQualifiedName: 'TestClassification.Tag1',
    provider: ProviderType.User,
  },
  {
    id: 'tag-2',
    name: 'Tag2',
    displayName: 'Tag Two',
    description: 'Second tag',
    fullyQualifiedName: 'TestClassification.Tag2',
    provider: ProviderType.User,
  },
];

const mockGetTags = getTags as jest.MockedFunction<typeof getTags>;
const defaultProps = {
  classificationPermissions: ENTITY_PERMISSIONS,
  currentClassification: mockClassification,
  handleAfterDeleteAction: jest.fn(),
  handleUpdateClassification: jest.fn().mockResolvedValue(undefined),
  handleEditTagClick: jest.fn(),
  handleActionDeleteTag: jest.fn(),
  handleAddNewTagClick: jest.fn(),
  handleToggleDisable: jest.fn(),
  handleEditClassificationClick: jest.fn(),
  deleteTags: undefined,
  isAddingTag: false,
  disableEditButton: false,
  isVersionView: false,
};

describe('ClassificationDetails paging', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockGetTags.mockResolvedValue({
      data: mockTags,
      paging: { total: 30, after: 'cursor-2' },
    });
  });

  it('fetches the next page after switching classification on page 1', async () => {
    const { rerender } = render(
      <MemoryRouter>
        <ClassificationDetails {...defaultProps} />
      </MemoryRouter>
    );

    await waitFor(() => expect(mockGetTags).toHaveBeenCalled());

    rerender(
      <MemoryRouter>
        <ClassificationDetails
          {...defaultProps}
          currentClassification={{
            ...mockClassification,
            id: 'classification-id-2',
            name: 'Other',
            fullyQualifiedName: 'Other',
          }}
        />
      </MemoryRouter>
    );

    await waitFor(() =>
      expect(mockGetTags).toHaveBeenLastCalledWith(
        expect.objectContaining({ parent: 'Other' })
      )
    );

    mockGetTags.mockClear();
    fireEvent.click(screen.getByTestId('next'));

    await waitFor(() =>
      expect(mockGetTags).toHaveBeenCalledWith(
        expect.objectContaining({ parent: 'Other', after: 'cursor-2' })
      )
    );
  });

  it('stays on the current page when the tags are refreshed after a tag change', async () => {
    const pageTwoTag: Tag = {
      id: 'tag-16',
      name: 'Tag16',
      description: 'Tag on the second page',
      fullyQualifiedName: 'TestClassification.Tag16',
      provider: ProviderType.User,
    };
    mockGetTags.mockImplementation(async ({ after }) =>
      after === 'cursor-2'
        ? { data: [pageTwoTag], paging: { total: 30, before: 'cursor-1' } }
        : { data: mockTags, paging: { total: 30, after: 'cursor-2' } }
    );
    const ref = createRef<ClassificationDetailsRef>();

    render(
      <MemoryRouter>
        <ClassificationDetails {...defaultProps} ref={ref} />
      </MemoryRouter>
    );

    // Next only carries a cursor once page 1 has loaded its paging
    expect(await screen.findByTestId('tag-row-Tag1')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('next'));

    expect(await screen.findByTestId('tag-row-Tag16')).toBeInTheDocument();

    act(() => ref.current?.refreshClassificationTags());

    expect(await screen.findByTestId('tag-row-Tag16')).toBeInTheDocument();
    expect(screen.queryByTestId('tag-row-Tag1')).not.toBeInTheDocument();
    expect(screen.getByTestId('current-page')).toHaveTextContent('2');
  });

  it('goes back to the first page when a refresh finds the current page empty', async () => {
    let isPageTwoEmpty = false;
    mockGetTags.mockImplementation(async ({ after }) =>
      after === 'cursor-2'
        ? {
            data: isPageTwoEmpty
              ? []
              : [{ ...mockTags[0], id: 'tag-16', name: 'Tag16' }],
            paging: { total: isPageTwoEmpty ? 2 : 3, before: 'cursor-1' },
          }
        : { data: mockTags, paging: { total: 3, after: 'cursor-2' } }
    );
    const ref = createRef<ClassificationDetailsRef>();

    render(
      <MemoryRouter>
        <ClassificationDetails {...defaultProps} ref={ref} />
      </MemoryRouter>
    );

    // Next only carries a cursor once page 1 has loaded its paging
    expect(await screen.findByTestId('tag-row-Tag1')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('next'));

    expect(await screen.findByTestId('tag-row-Tag16')).toBeInTheDocument();

    isPageTwoEmpty = true;
    act(() => ref.current?.refreshClassificationTags());

    expect(await screen.findByTestId('tag-row-Tag1')).toBeInTheDocument();
    expect(screen.getByTestId('current-page')).toHaveTextContent('1');
    expect(
      screen.queryByTestId('empty-tags-placeholder')
    ).not.toBeInTheDocument();
  });

  it('ignores a refresh that answers after the user switched classification', async () => {
    const otherClassification = {
      ...mockClassification,
      id: 'classification-id-2',
      name: 'Other',
      fullyQualifiedName: 'Other',
    };
    let answerRefresh: (response: PagingResponse<Tag[]>) => void = noop;
    let isRefreshing = false;
    mockGetTags.mockImplementation(({ after, parent }) => {
      if (parent === 'Other') {
        return Promise.resolve({
          data: [{ ...mockTags[0], id: 'other-tag', name: 'OtherTag' }],
          paging: { total: 1 },
        });
      }
      if (after === 'cursor-2' && isRefreshing) {
        return new Promise((resolve) => {
          answerRefresh = resolve;
        });
      }

      return Promise.resolve(
        after === 'cursor-2'
          ? {
              data: [{ ...mockTags[0], id: 'tag-16', name: 'Tag16' }],
              paging: { total: 3, before: 'cursor-1' },
            }
          : { data: mockTags, paging: { total: 3, after: 'cursor-2' } }
      );
    });
    const ref = createRef<ClassificationDetailsRef>();

    const { rerender } = render(
      <MemoryRouter>
        <ClassificationDetails {...defaultProps} ref={ref} />
      </MemoryRouter>
    );

    // Next only carries a cursor once page 1 has loaded its paging
    expect(await screen.findByTestId('tag-row-Tag1')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('next'));

    expect(await screen.findByTestId('tag-row-Tag16')).toBeInTheDocument();

    isRefreshing = true;
    act(() => ref.current?.refreshClassificationTags());
    rerender(
      <MemoryRouter>
        <ClassificationDetails
          {...defaultProps}
          currentClassification={otherClassification}
          ref={ref}
        />
      </MemoryRouter>
    );

    expect(await screen.findByTestId('tag-row-OtherTag')).toBeInTheDocument();

    mockGetTags.mockClear();
    // The page the refresh asked for has emptied in the meantime
    await act(async () => answerRefresh({ data: [], paging: { total: 2 } }));

    expect(screen.getByTestId('tag-row-OtherTag')).toBeInTheDocument();
    expect(screen.queryByTestId('tag-row-Tag1')).not.toBeInTheDocument();
    expect(screen.getByTestId('current-page')).toHaveTextContent('1');
    expect(mockGetTags).not.toHaveBeenCalled();
  });

  it('still fetches the next page after an emptied page reset while a tag was being added', async () => {
    let isPageTwoEmpty = false;
    mockGetTags.mockImplementation(async ({ after }) =>
      after === 'cursor-2'
        ? {
            data: isPageTwoEmpty
              ? []
              : [{ ...mockTags[0], id: 'tag-16', name: 'Tag16' }],
            paging: { total: 3, before: 'cursor-1' },
          }
        : { data: mockTags, paging: { total: 3, after: 'cursor-2' } }
    );
    const ref = createRef<ClassificationDetailsRef>();
    const renderDetails = (isAddingTag: boolean) => (
      <MemoryRouter>
        <ClassificationDetails
          {...defaultProps}
          isAddingTag={isAddingTag}
          ref={ref}
        />
      </MemoryRouter>
    );

    const { rerender } = render(renderDetails(false));

    // Next only carries a cursor once page 1 has loaded its paging
    expect(await screen.findByTestId('tag-row-Tag1')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('next'));

    expect(await screen.findByTestId('tag-row-Tag16')).toBeInTheDocument();

    // The paging effect does nothing while a tag is being added, so the reset to page 1 below
    // never reaches it
    rerender(renderDetails(true));
    isPageTwoEmpty = true;
    act(() => ref.current?.refreshClassificationTags());

    expect(await screen.findByTestId('tag-row-Tag1')).toBeInTheDocument();

    rerender(renderDetails(false));
    isPageTwoEmpty = false;
    fireEvent.click(screen.getByTestId('next'));

    expect(await screen.findByTestId('tag-row-Tag16')).toBeInTheDocument();
    expect(screen.getByTestId('current-page')).toHaveTextContent('2');
  });
});
