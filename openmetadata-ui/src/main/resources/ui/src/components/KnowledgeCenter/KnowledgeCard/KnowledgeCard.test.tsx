/*
 *  Copyright 2023 Collate.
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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { KnowledgePage } from '../../../interface/knowledge-center.interface';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import UserPopOverCard from '../../common/PopOverCard/UserPopOverCard';
import KnowledgeCard, { KnowledgeCardProps } from './KnowledgeCard';
import {
  KNOWLEDGE_PAGE_MOCK_DATA,
  KNOWLEDGE_PAGE_PARTIAL_MOCK_DATA,
  KNOWLEDGE_PAGE_TAGS,
  QUICK_LINK_MOCK_DATA,
} from './KnowledgeCard.mock';

const mockUseEntityPermissions = jest.fn();

const setMockPermissions = (
  overrides: Partial<OperationPermission> = {},
  {
    isLoading = false,
    error = null as unknown,
  }: { isLoading?: boolean; error?: unknown } = {}
) => {
  const permissions = overrides as OperationPermission;
  mockUseEntityPermissions.mockReturnValue({
    permissions,
    isLoading,
    error,
    refresh: jest.fn(),
    ...getDerivedPermissionFlags(permissions, false),
  });
};

jest.mock('../../../hooks/useEntityPermissions/useEntityPermissions', () => ({
  useEntityPermissions: (...args: unknown[]) =>
    mockUseEntityPermissions(...args),
}));

const mockOnUpdateVote = jest.fn();
const mockOnFollow = jest.fn();
const mockOnUnFollow = jest.fn();

const mockProps: KnowledgeCardProps = {
  knowledgeItem: KNOWLEDGE_PAGE_MOCK_DATA,
  onUpdateVote: mockOnUpdateVote,
  onFollow: mockOnFollow,
  onUnFollow: mockOnUnFollow,
  onDelete: jest.fn(),
  onRefreshTagsCategory: jest.fn(),
  readonly: false,
};

jest.mock('@openmetadata/ui-core-components', () => ({
  Badge: jest
    .fn()
    .mockImplementation(({ children }) => (
      <span data-testid="badge">{children}</span>
    )),
  Box: jest
    .fn()
    .mockImplementation(({ children, ...props }) => (
      <div {...props}>{children}</div>
    )),
  ButtonUtility: jest
    .fn()
    .mockImplementation(({ children, onClick, 'data-testid': testId }) => (
      <button data-testid={testId} onClick={onClick}>
        {children}
      </button>
    )),
  Card: jest
    .fn()
    .mockImplementation(({ children, ...props }) => (
      <div {...props}>{children}</div>
    )),
  ClassificationTag: jest
    .fn()
    .mockImplementation(({ label, color, icon, ...props }) => (
      <span
        data-color={color}
        data-icon={icon}
        data-testid={props['data-testid'] ?? 'tag-chip'}>
        {label}
      </span>
    )),
  Dot: jest.fn().mockReturnValue(<span data-testid="dot" />),
  GlossaryTag: jest
    .fn()
    .mockImplementation(({ label, color, icon, ...props }) => (
      <span
        data-color={color}
        data-icon={icon}
        data-testid={props['data-testid'] ?? 'tag-chip'}>
        {label}
      </span>
    )),
  TooltipTrigger: jest
    .fn()
    .mockImplementation(({ children }) => <span>{children}</span>),
  Typography: jest
    .fn()
    .mockImplementation(({ children, ...props }) => (
      <span {...props}>{children}</span>
    )),
}));

jest.mock('../../../utils/ColorUtils', () => ({
  reduceColorOpacity: jest.fn().mockReturnValue('rgba(0,0,0,0.05)'),
}));

jest.mock('../../../components/common/PopOverCard/UserPopOverCard', () =>
  jest
    .fn()
    .mockImplementation(({ userName }) => (
      <div data-testid="owner-name">{userName}</div>
    ))
);

jest.mock('../QuickLinkFormModal/QuickLinkFormModal', () => ({
  QuickLinkFormModal: jest
    .fn()
    .mockReturnValue(
      <div data-testid="quick-link-form-modal">QuickLinkFormModal</div>
    ),
}));

jest.mock('../../../components/common/DeleteModal/DeleteModal', () =>
  jest
    .fn()
    .mockReturnValue(<div data-testid="delete-widget-modal">DeleteModal</div>)
);

jest.mock('../../../utils/RichTextStringUtils', () => ({
  ...jest.requireActual('../../../utils/RichTextStringUtils'),
  stripMarkdown: jest.fn().mockImplementation((text: string) => text),
}));

jest.mock('../../../utils/FeedUtilsPure', () => ({
  getFrontEndFormat: jest.fn().mockImplementation((text: string) => text),
}));

jest.mock('../../../utils/date-time/DateTimeUtils', () => ({
  ...jest.requireActual('../../../utils/date-time/DateTimeUtils'),
  getEpochMillisForPastDays: jest
    .fn()
    .mockImplementation(
      (days: number) => Date.now() - days * 24 * 60 * 60 * 1000
    ),
  getCurrentMillis: jest.fn().mockReturnValue(Date.now()),
  getShortRelativeTime: jest.fn().mockReturnValue('2 days ago'),
}));

jest.mock('../../../hooks/currentUserStore/useCurrentUserStore', () => ({
  useCurrentUserPreferences: jest.fn().mockReturnValue({
    preferences: { recentlyViewedQuickLinks: [] },
  }),
}));

jest.mock('../../../utils/KnowledgePageUtils', () => ({
  addToKnowledgeCenterRecentViewed: jest.fn(),
  updateKnowledgeCenterRecentViewed: jest.fn(),
  getKnowledgePageName: jest
    .fn()
    .mockImplementation(
      (page: { displayName?: string; name?: string }) =>
        page.displayName ?? page.name ?? ''
    ),
}));

jest.mock('../../../utils/ContextCenterClassBase', () => ({
  __esModule: true,
  default: {
    getArticlePath: jest
      .fn()
      .mockImplementation((fqn: string) => `/knowledge/${fqn}`),
  },
}));

jest.mock('../../../rest/knowledgeCenterAPI', () => ({
  deleteKnowledgePage: jest.fn().mockResolvedValue({}),
}));

describe('Knowledge Card', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    setMockPermissions({
      Create: true,
      Delete: true,
      ViewAll: true,
      EditAll: true,
      EditDescription: true,
      EditDisplayName: true,
      EditTags: true,
    });
  });

  // Guardrail: this component owns the single useEntityPermissions call whose raw
  // `permissions` prop feeds QuickLinkFormModal — see TableDetailsPageV1.test.tsx's afterEach
  // for the general rationale on asserting the (resource, identifier) pair.
  afterEach(() => {
    const calls = mockUseEntityPermissions.mock.calls;
    if (calls.length === 0) {
      return;
    }
    const [expectedResource, expectedIdentifier] = calls[0];
    calls.forEach(([resource, identifier]) => {
      expect(resource).toBe(expectedResource);
      expect(identifier).toEqual(expectedIdentifier);
    });
  });

  it('fetches permissions for the knowledge item fqn, enabled only for quick links', async () => {
    render(
      <KnowledgeCard {...mockProps} knowledgeItem={QUICK_LINK_MOCK_DATA} />,
      { wrapper: MemoryRouter }
    );

    await waitFor(() => {
      expect(mockUseEntityPermissions).toHaveBeenCalledWith(
        ResourceEntity.KNOWLEDGE_PAGE,
        QUICK_LINK_MOCK_DATA.fullyQualifiedName,
        { enabled: true, deleted: false }
      );
    });
  });

  it('disables the permission fetch for a non-quick-link (article) card', async () => {
    render(<KnowledgeCard {...mockProps} />, { wrapper: MemoryRouter });

    await waitFor(() => {
      expect(mockUseEntityPermissions).toHaveBeenCalledWith(
        ResourceEntity.KNOWLEDGE_PAGE,
        KNOWLEDGE_PAGE_MOCK_DATA.fullyQualifiedName,
        { enabled: false, deleted: false }
      );
    });
  });

  it('should render the knowledge card with title and description', async () => {
    render(<KnowledgeCard {...mockProps} />, { wrapper: MemoryRouter });

    expect(screen.getByTestId('knowledge-card-title')).toHaveTextContent(
      'OpenMetadata 1.1.0 Release UI'
    );

    expect(
      screen.getByTestId('knowledge-card-description')
    ).toBeInTheDocument();
  });

  it('should render owner name via UserPopOverCard', () => {
    render(<KnowledgeCard {...mockProps} />, { wrapper: MemoryRouter });

    expect(screen.getByTestId('owner-name')).toHaveTextContent(
      KNOWLEDGE_PAGE_MOCK_DATA.owners?.[0]?.name as string
    );
    // Only a real display name is passed, so UserPopOverCard can resolve the rest.
    expect(UserPopOverCard).toHaveBeenCalledWith(
      expect.objectContaining({
        displayName: KNOWLEDGE_PAGE_MOCK_DATA.owners?.[0]?.displayName,
      }),
      expect.anything()
    );
  });

  it('should render domain name when domain is present', () => {
    const withDomain: KnowledgePage = {
      ...KNOWLEDGE_PAGE_MOCK_DATA,
      domains: [
        {
          id: 'd1',
          type: 'domain',
          name: 'Marketing',
          fullyQualifiedName: 'Marketing',
        },
      ],
    };
    render(<KnowledgeCard {...mockProps} knowledgeItem={withDomain} />, {
      wrapper: MemoryRouter,
    });

    expect(screen.getByTestId('domain-name')).toHaveTextContent('Marketing');
  });

  it('should render "No domain" placeholder when domain is absent', () => {
    render(<KnowledgeCard {...mockProps} />, { wrapper: MemoryRouter });

    expect(screen.getByTestId('domain-name')).toHaveTextContent(
      'label.no-entity'
    );
  });

  it('should render no-description placeholder when description is empty', () => {
    render(
      <KnowledgeCard
        {...mockProps}
        knowledgeItem={KNOWLEDGE_PAGE_PARTIAL_MOCK_DATA}
      />,
      { wrapper: MemoryRouter }
    );

    expect(screen.getByTestId('no-description')).toHaveTextContent(
      'label.no-description'
    );
  });

  it('should render UserPopOverCard when owners are absent', () => {
    render(
      <KnowledgeCard
        {...mockProps}
        knowledgeItem={KNOWLEDGE_PAGE_PARTIAL_MOCK_DATA}
      />,
      { wrapper: MemoryRouter }
    );

    expect(screen.getByTestId('owner-name')).toHaveTextContent(/^--$/);
  });

  it('should render the footer row', () => {
    render(<KnowledgeCard {...mockProps} />, { wrapper: MemoryRouter });

    expect(screen.getByTestId('knowledge-footer')).toBeInTheDocument();
  });

  it('should render at most 2 tags as TagChip and an overflow count', () => {
    render(<KnowledgeCard {...mockProps} />, { wrapper: MemoryRouter });

    const visibleTags = KNOWLEDGE_PAGE_TAGS.slice(0, 2);
    visibleTags.forEach((tag) => {
      expect(screen.getByText(tag.displayName ?? tag.name)).toBeInTheDocument();
    });

    const overflowCount = KNOWLEDGE_PAGE_TAGS.length - 2;

    expect(screen.getByText(`+${overflowCount}`)).toBeInTheDocument();
  });

  it('should pass tag style color to TagChip', () => {
    render(<KnowledgeCard {...mockProps} />, { wrapper: MemoryRouter });

    const styledTag = KNOWLEDGE_PAGE_TAGS.find((t) => t.style?.color);
    if (styledTag) {
      const chip = screen.getByText(styledTag.displayName ?? styledTag.name);

      expect(chip).toHaveAttribute('data-color', styledTag.style?.color);
    }
  });

  it('should render the edit and delete button for quick link', async () => {
    render(
      <KnowledgeCard {...mockProps} knowledgeItem={QUICK_LINK_MOCK_DATA} />,
      { wrapper: MemoryRouter }
    );

    expect(
      await screen.findByTestId('edit-quick-link-btn')
    ).toBeInTheDocument();
    expect(screen.getByTestId('delete-quick-link-btn')).toBeInTheDocument();
  });

  it('keeps the owner and quick link actions outside the card link', async () => {
    render(
      <KnowledgeCard {...mockProps} knowledgeItem={QUICK_LINK_MOCK_DATA} />,
      { wrapper: MemoryRouter }
    );

    const link = screen.getByTestId('knowledge-link');

    expect(link).not.toContainElement(
      await screen.findByTestId('edit-quick-link-btn')
    );
    expect(link).not.toContainElement(
      screen.getByTestId('delete-quick-link-btn')
    );
    expect(link).not.toContainElement(screen.getByTestId('owner-name'));
    expect(link).toHaveTextContent(QUICK_LINK_MOCK_DATA.displayName ?? '');
  });

  it('should open the quick link form modal on edit click', async () => {
    render(
      <KnowledgeCard {...mockProps} knowledgeItem={QUICK_LINK_MOCK_DATA} />,
      { wrapper: MemoryRouter }
    );

    fireEvent.click(await screen.findByTestId('edit-quick-link-btn'));

    expect(screen.getByTestId('quick-link-form-modal')).toBeInTheDocument();
  });

  it('should open the delete modal on delete click', async () => {
    render(
      <KnowledgeCard {...mockProps} knowledgeItem={QUICK_LINK_MOCK_DATA} />,
      { wrapper: MemoryRouter }
    );

    fireEvent.click(await screen.findByTestId('delete-quick-link-btn'));

    expect(screen.getByTestId('delete-widget-modal')).toBeInTheDocument();
  });

  it('should open quick links in a new tab without an opener', () => {
    render(
      <KnowledgeCard {...mockProps} knowledgeItem={QUICK_LINK_MOCK_DATA} />,
      { wrapper: MemoryRouter }
    );

    const link = screen.getByTestId('knowledge-link');

    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
  });

  it('should neutralise a javascript: quick link url (XSS guard)', () => {
    const maliciousQuickLink: KnowledgePage = {
      ...QUICK_LINK_MOCK_DATA,
      page: { url: 'javascript:alert(document.domain)' },
    } as KnowledgePage;
    render(
      <KnowledgeCard {...mockProps} knowledgeItem={maliciousQuickLink} />,
      { wrapper: MemoryRouter }
    );

    const link = screen.getByTestId('knowledge-link');

    // getSafeHttpUrl rejects the javascript: scheme, so the '#' fallback is
    // used — React Router renders that as href="/", never the script url.
    expect(link.getAttribute('href')).not.toContain('javascript:');
    expect(link).toHaveAttribute('href', '/');
  });

  it('should render a safe http(s) quick link url unchanged', () => {
    render(
      <KnowledgeCard {...mockProps} knowledgeItem={QUICK_LINK_MOCK_DATA} />,
      { wrapper: MemoryRouter }
    );

    expect(screen.getByTestId('knowledge-link')).toHaveAttribute(
      'href',
      'https://open-metadata.org'
    );
  });

  it('should not render edit and delete buttons when user has no permission', async () => {
    setMockPermissions({
      Create: false,
      Delete: false,
      ViewAll: false,
      EditAll: false,
      EditDescription: false,
      EditDisplayName: false,
      EditTags: false,
    });
    render(
      <KnowledgeCard {...mockProps} knowledgeItem={QUICK_LINK_MOCK_DATA} />,
      { wrapper: MemoryRouter }
    );

    expect(screen.queryByTestId('edit-quick-link-btn')).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('delete-quick-link-btn')
    ).not.toBeInTheDocument();
  });

  it('should render edit button when user has partial edit permission', async () => {
    setMockPermissions({
      Create: false,
      Delete: false,
      ViewAll: false,
      EditAll: false,
      EditDescription: true,
      EditDisplayName: false,
      EditTags: true,
    });
    render(
      <KnowledgeCard {...mockProps} knowledgeItem={QUICK_LINK_MOCK_DATA} />,
      { wrapper: MemoryRouter }
    );

    expect(
      await screen.findByTestId('edit-quick-link-btn')
    ).toBeInTheDocument();
  });

  it('should not render edit and delete buttons for quick link when readonly', () => {
    setMockPermissions({
      Create: true,
      Delete: true,
      ViewAll: true,
      EditAll: true,
      EditDescription: true,
      EditDisplayName: true,
      EditTags: true,
    });
    render(
      <KnowledgeCard
        {...mockProps}
        readonly
        knowledgeItem={QUICK_LINK_MOCK_DATA}
      />,
      { wrapper: MemoryRouter }
    );

    expect(screen.queryByTestId('edit-quick-link-btn')).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('delete-quick-link-btn')
    ).not.toBeInTheDocument();
  });
});
