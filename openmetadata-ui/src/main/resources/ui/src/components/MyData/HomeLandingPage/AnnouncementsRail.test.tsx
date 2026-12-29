/*
 *  Copyright 2025 Collate.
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

import { QueryClientProvider } from '@tanstack/react-query';
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import React from 'react';
import { AnnouncementType } from '../../../generated/entity/feed/announcement';
import { queryClient } from '../../../queryClient';
import {
  AnnouncementEntity,
  listAnnouncements,
  ListAnnouncementsParams,
} from '../../../rest/announcementsAPI';
import { ALL_ANNOUNCEMENTS_PAGE_SIZE } from './AllAnnouncementsDialog';
import AnnouncementsRail from './AnnouncementsRail';
import { getDismissedAnnouncementsStorageKey } from './useDismissedAnnouncements';

jest.mock('react-router-dom', () => ({
  Link: ({
    children,
    to,
    ...rest
  }: React.PropsWithChildren<{ to: string }>) => (
    <a href={to} {...rest}>
      {children}
    </a>
  ),
}));

let mockCurrentUser: { id: string; isAdmin?: boolean } | undefined;

jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn(() => ({ currentUser: mockCurrentUser })),
}));

jest.mock('../../../rest/announcementsAPI', () => ({
  listAnnouncements: jest.fn(),
}));

jest.mock('../../../utils/FeedUtilsPure', () => ({
  getEntityFQN: jest.fn(() => 'service.table'),
  getEntityType: jest.fn(() => 'table'),
  prepareFeedLink: jest.fn(() => '/table/service.table'),
}));

jest.mock('../../../utils/date-time/DateTimeUtils', () => ({
  getRelativeTime: jest.fn(() => '1 day ago'),
}));

jest.mock('../../../components/common/Loader/Loader', () => ({
  __esModule: true,
  default: () => <div data-testid="loader" />,
}));

jest.mock('../../../utils/TableUtils', () => ({
  getEntityIcon: jest.fn(() => <svg data-testid="entity-icon" />),
}));

jest.mock('../../../components/common/ProfilePicture/ProfilePicture', () => ({
  __esModule: true,
  default: () => <span data-testid="profile-picture" />,
}));

interface MockTestIdProps {
  'data-testid'?: string;
}

jest.mock('@openmetadata/ui-core-components', () => {
  const Passthrough = ({ children }: { children?: React.ReactNode }) => (
    <span>{children}</span>
  );

  const Dialog = ({
    children,
    onClose,
  }: {
    children?: React.ReactNode;
    onClose?: () => void;
  }) => (
    <div data-testid="dialog">
      <button data-testid="dialog-close" onClick={onClose}>
        close
      </button>
      {children}
    </div>
  );
  Dialog.Header = Passthrough;
  Dialog.Title = Passthrough;
  Dialog.Content = Passthrough;
  Dialog.Footer = Passthrough;

  const WithTestId = ({
    children,
    'data-testid': dataTestId,
  }: MockTestIdProps & { children?: React.ReactNode }) => (
    <span data-testid={dataTestId}>{children}</span>
  );

  return {
    Badge: WithTestId,
    Button: ({
      children,
      onPress,
      'data-testid': dataTestId,
    }: MockTestIdProps & {
      children?: React.ReactNode;
      onPress?: () => void;
    }) => (
      <button data-testid={dataTestId} onClick={onPress}>
        {children}
      </button>
    ),
    ButtonUtility: ({
      tooltip,
      onClick,
      isDisabled,
      'data-testid': dataTestId,
    }: MockTestIdProps & {
      tooltip?: string;
      onClick?: (e: React.MouseEvent) => void;
      isDisabled?: boolean;
    }) => (
      <button
        aria-label={tooltip}
        data-testid={dataTestId}
        disabled={isDisabled}
        onClick={onClick}>
        {tooltip}
      </button>
    ),
    Dialog,
    Dot: () => <span data-testid="dot" />,
    Modal: Passthrough,
    ModalOverlay: ({
      children,
      isOpen,
    }: {
      children?: React.ReactNode;
      isOpen?: boolean;
    }) => (isOpen ? <div>{children}</div> : null),
    Tooltip: ({
      children,
      title,
    }: {
      children?: React.ReactNode;
      title?: string;
    }) => <span title={title}>{children}</span>,
    Typography: WithTestId,
  };
});

jest.mock('../../../../assets/svg/ic-announcement.svg', () => ({
  ReactComponent: () => <svg data-testid="announcement-icon" />,
}));

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

const mockListAnnouncementsApi = listAnnouncements as jest.MockedFunction<
  typeof listAnnouncements
>;
// One endpoint serves both reads, and both ask for live announcements, so route
// by page size: the dialog pages at ALL_ANNOUNCEMENTS_PAGE_SIZE, the rail does not.
const mockGetActiveAnnouncements = jest.fn();
const mockListAnnouncements = jest.fn();
// The dialog also reads the banner's criticals, the one request asking for
// system announcements alone.
const mockListCriticalAnnouncements = jest.fn();
const routeListAnnouncements = (params?: ListAnnouncementsParams) => {
  if (params?.system) {
    return mockListCriticalAnnouncements(params);
  }

  return params?.limit === ALL_ANNOUNCEMENTS_PAGE_SIZE
    ? mockListAnnouncements(params)
    : mockGetActiveAnnouncements(params);
};

const USER_ID = 'user-1';
const ANNOUNCEMENT_ID = 'announcement-1';
const CARD_TESTID = `announcement-card-${ANNOUNCEMENT_ID}`;
const RAIL_TESTID = 'announcement-rail';
const NEXT_BTN = 'announcement-next';
const PREV_BTN = 'announcement-previous';
const VIEW_ALL_BTN = 'announcement-view-all';
const DISMISS_LABEL = 'label.close';
const TYPE_BADGE = 'announcement-type-badge';

const cardId = (id: string) => `announcement-card-${id}`;

const DAY_MS = 24 * 60 * 60 * 1000;

/**
 * Status is derived from the window, not read off the stored `status` field, so
 * the fixtures carry real windows. The default is a live one — the rail only
 * ever shows announcements the server already considered active.
 */
const LIVE_WINDOW = {
  startTime: Date.now() - DAY_MS,
  endTime: Date.now() + DAY_MS,
};
const EXPIRED_WINDOW = {
  startTime: Date.now() - 2 * DAY_MS,
  endTime: Date.now() - DAY_MS,
};
const SCHEDULED_WINDOW = {
  startTime: Date.now() + DAY_MS,
  endTime: Date.now() + 2 * DAY_MS,
};

const makeAnnouncement = (
  id: string,
  overrides: Partial<AnnouncementEntity> = {}
): AnnouncementEntity =>
  ({
    id,
    entityLink: '<#E::table::service.table>',
    ...LIVE_WINDOW,
    ...overrides,
  } as AnnouncementEntity);

/**
 * jsdom reports every layout box as 0, so the rail would always look
 * unscrollable. Give it a real geometry and a spy-able `scrollBy`.
 */
const stubRailGeometry = ({
  clientWidth = 400,
  scrollWidth = 1200,
  scrollLeft = 0,
}: {
  clientWidth?: number;
  scrollWidth?: number;
  scrollLeft?: number;
} = {}) => {
  const rail = screen.getByTestId(RAIL_TESTID);
  Object.defineProperty(rail, 'clientWidth', {
    configurable: true,
    value: clientWidth,
  });
  Object.defineProperty(rail, 'scrollWidth', {
    configurable: true,
    value: scrollWidth,
  });
  Object.defineProperty(rail, 'scrollLeft', {
    configurable: true,
    value: scrollLeft,
    writable: true,
  });
  rail.scrollBy = jest.fn();
  // Re-run the widget's scroll-state sync now that the box has a size.
  fireEvent.scroll(rail);

  return rail;
};

const renderWithQueryClient = (children: React.ReactNode) =>
  render(
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  );

describe('AnnouncementsRail cache integration', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockListAnnouncementsApi.mockImplementation(routeListAnnouncements);
    queryClient.clear();
    window.sessionStorage.clear();
    window.localStorage.clear();
    mockCurrentUser = { id: USER_ID };
    mockGetActiveAnnouncements.mockResolvedValue({
      data: [makeAnnouncement(ANNOUNCEMENT_ID)],
    } as never);
    mockListAnnouncements.mockResolvedValue({ data: [] } as never);
  });

  it('asks for asset and system announcements alike', async () => {
    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(mockGetActiveAnnouncements).toHaveBeenCalledWith({
        active: true,
        limit: 100,
      });
    });
  });

  it('shows every system announcement but the criticals the banner already shows', async () => {
    mockGetActiveAnnouncements.mockResolvedValue({
      data: [
        makeAnnouncement('asset-critical', { type: AnnouncementType.Critical }),
        makeAnnouncement('system-notice', {
          entityLink: undefined,
          type: AnnouncementType.Notice,
        }),
        makeAnnouncement('system-critical', {
          entityLink: undefined,
          type: AnnouncementType.Critical,
        }),
      ],
    } as never);

    renderWithQueryClient(<AnnouncementsRail />);

    expect(
      await screen.findByTestId(cardId('system-notice'))
    ).toBeInTheDocument();
    expect(screen.getByTestId(cardId('asset-critical'))).toBeInTheDocument();
    expect(
      screen.queryByTestId(cardId('system-critical'))
    ).not.toBeInTheDocument();
  });

  it('deduplicates concurrent active-announcement requests', async () => {
    renderWithQueryClient(
      <>
        <AnnouncementsRail />
        <AnnouncementsRail />
      </>
    );

    await waitFor(() => {
      expect(screen.getAllByTestId(CARD_TESTID)).toHaveLength(2);
    });

    expect(mockGetActiveAnnouncements).toHaveBeenCalledTimes(1);
  });

  it('hydrates a remounted widget from cache without another API call', async () => {
    const first = renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(screen.getByTestId(CARD_TESTID)).toBeInTheDocument();
    });

    first.unmount();
    renderWithQueryClient(<AnnouncementsRail />);

    expect(screen.getByTestId(CARD_TESTID)).toBeInTheDocument();
    expect(mockGetActiveAnnouncements).toHaveBeenCalledTimes(1);
  });

  it('links the whole card to the announcement entity route', async () => {
    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(screen.getByTestId(CARD_TESTID)).toBeInTheDocument();
    });

    // A real anchor, so the card supports cmd/middle-click like any link.
    expect(screen.getByRole('link')).toHaveAttribute(
      'href',
      '/table/service.table'
    );
  });

  it('flattens the description to plain text with the full body on hover', async () => {
    mockGetActiveAnnouncements.mockResolvedValue({
      data: [
        makeAnnouncement(ANNOUNCEMENT_ID, {
          description: '<p>Hi team, big change coming</p>',
        }),
      ],
    } as never);

    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(screen.getByTestId(CARD_TESTID)).toBeInTheDocument();
    });

    // The clamped body carries the full plain text as a hover tooltip.
    expect(screen.getByTitle('Hi team, big change coming')).toBeInTheDocument();
  });

  it('renders no description block for an empty rich-text description', async () => {
    mockGetActiveAnnouncements.mockResolvedValue({
      data: [makeAnnouncement(ANNOUNCEMENT_ID, { description: '<p></p>' })],
    } as never);

    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(screen.getByTestId(CARD_TESTID)).toBeInTheDocument();
    });

    expect(screen.queryByTitle(/./)).not.toBeInTheDocument();
  });

  it('renders no section at all on fetch failure', async () => {
    mockGetActiveAnnouncements.mockRejectedValue(new Error('network'));

    renderWithQueryClient(<AnnouncementsRail />);

    // On error (incl. a 403) the whole section stands down — no stray heading.
    await waitFor(() => {
      expect(mockGetActiveAnnouncements).toHaveBeenCalled();
    });

    expect(
      screen.queryByTestId('announcements-section')
    ).not.toBeInTheDocument();
    expect(screen.queryByTestId(CARD_TESTID)).not.toBeInTheDocument();
  });
});

describe('AnnouncementsRail rail', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockListAnnouncementsApi.mockImplementation(routeListAnnouncements);
    queryClient.clear();
    window.sessionStorage.clear();
    window.localStorage.clear();
    mockCurrentUser = { id: USER_ID };
    mockGetActiveAnnouncements.mockResolvedValue({
      data: [
        makeAnnouncement('a1'),
        makeAnnouncement('a2'),
        makeAnnouncement('a3'),
      ],
    } as never);
    mockListAnnouncements.mockResolvedValue({ data: [] } as never);
  });

  it('lays every active announcement out in the rail', async () => {
    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(screen.getByTestId(cardId('a1'))).toBeInTheDocument();
    });

    expect(screen.getByTestId(cardId('a2'))).toBeInTheDocument();
    expect(screen.getByTestId(cardId('a3'))).toBeInTheDocument();
  });

  it('scrolls the rail by a page on next and previous', async () => {
    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(screen.getByTestId(cardId('a1'))).toBeInTheDocument();
    });

    const rail = stubRailGeometry({ clientWidth: 400 });

    fireEvent.click(screen.getByTestId(NEXT_BTN));

    expect(rail.scrollBy).toHaveBeenCalledWith({
      behavior: 'smooth',
      left: 360,
    });

    // `scrollBy` is a spy, so move the rail by hand before paging back —
    // previous stays disabled while the rail sits at its start.
    Object.defineProperty(rail, 'scrollLeft', {
      configurable: true,
      value: 360,
      writable: true,
    });
    fireEvent.scroll(rail);

    fireEvent.click(screen.getByTestId(PREV_BTN));

    expect(rail.scrollBy).toHaveBeenLastCalledWith({
      behavior: 'smooth',
      left: -360,
    });
  });

  it('disables previous at the start of the rail and next at the end', async () => {
    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(screen.getByTestId(cardId('a1'))).toBeInTheDocument();
    });

    const rail = stubRailGeometry({ clientWidth: 400, scrollWidth: 1200 });

    expect(screen.getByTestId(PREV_BTN)).toBeDisabled();
    expect(screen.getByTestId(NEXT_BTN)).not.toBeDisabled();

    // Scrolled to the far end: 1200 - 400.
    Object.defineProperty(rail, 'scrollLeft', {
      configurable: true,
      value: 800,
      writable: true,
    });
    fireEvent.scroll(rail);

    expect(screen.getByTestId(PREV_BTN)).not.toBeDisabled();
    expect(screen.getByTestId(NEXT_BTN)).toBeDisabled();
  });

  it('hides the pager for a single announcement but keeps view all', async () => {
    mockGetActiveAnnouncements.mockResolvedValue({
      data: [makeAnnouncement('solo')],
    } as never);

    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(screen.getByTestId(cardId('solo'))).toBeInTheDocument();
    });

    expect(screen.queryByTestId(NEXT_BTN)).not.toBeInTheDocument();
    expect(screen.queryByTestId(PREV_BTN)).not.toBeInTheDocument();
    expect(screen.getByTestId(VIEW_ALL_BTN)).toBeInTheDocument();
  });

  it('gives a lone announcement the full width, and two-up otherwise', async () => {
    const halfWidth = 'tw:@2xl:basis-[calc(50%-0.4375rem)]';
    mockGetActiveAnnouncements.mockResolvedValue({
      data: [makeAnnouncement('solo')],
    } as never);

    const { unmount } = renderWithQueryClient(<AnnouncementsRail />);

    expect(await screen.findByTestId(cardId('solo'))).toBeInTheDocument();
    expect(screen.getByTestId(cardId('solo')).closest('li')).not.toHaveClass(
      halfWidth
    );

    unmount();
    queryClient.clear();
    mockGetActiveAnnouncements.mockResolvedValue({
      data: [makeAnnouncement('a1'), makeAnnouncement('a2')],
    } as never);
    renderWithQueryClient(<AnnouncementsRail />);

    expect(await screen.findByTestId(cardId('a1'))).toBeInTheDocument();
    expect(screen.getByTestId(cardId('a1')).closest('li')).toHaveClass(
      halfWidth
    );
  });

  it('hides the whole section when nothing is active', async () => {
    mockGetActiveAnnouncements.mockResolvedValue({ data: [] } as never);

    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(mockGetActiveAnnouncements).toHaveBeenCalled();
    });

    expect(
      screen.queryByTestId('announcements-section')
    ).not.toBeInTheDocument();
  });

  it('removes a dismissed announcement from the rail', async () => {
    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(screen.getByTestId(cardId('a1'))).toBeInTheDocument();
    });

    fireEvent.click(screen.getAllByLabelText(DISMISS_LABEL)[0]);

    expect(screen.queryByTestId(cardId('a1'))).not.toBeInTheDocument();
    expect(screen.getByTestId(cardId('a2'))).toBeInTheDocument();
  });
});

describe('AnnouncementsRail type badge', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockListAnnouncementsApi.mockImplementation(routeListAnnouncements);
    queryClient.clear();
    window.sessionStorage.clear();
    window.localStorage.clear();
    mockCurrentUser = { id: USER_ID };
    mockListAnnouncements.mockResolvedValue({ data: [] } as never);
  });

  const renderWithType = async (overrides: Partial<AnnouncementEntity>) => {
    mockGetActiveAnnouncements.mockResolvedValue({
      data: [makeAnnouncement('a1', overrides)],
    } as never);

    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(screen.getByTestId(cardId('a1'))).toBeInTheDocument();
    });
  };

  // These read through the real `AnnouncementsUtils`, not a mock, so a drift in
  // OpenMetadata's type table fails here rather than passing against a stub.
  it.each([
    [AnnouncementType.Critical, 'label.critical'],
    [AnnouncementType.Notice, 'label.notice'],
    [AnnouncementType.Warning, 'label.warning'],
    [AnnouncementType.Deprecation, 'label.deprecation'],
  ])('badges a %s announcement with the shared label', async (type, label) => {
    await renderWithType({ type });

    expect(screen.getByTestId(TYPE_BADGE)).toHaveTextContent(label);
  });

  it('falls back to the schema default when no type is stored', async () => {
    await renderWithType({});

    expect(screen.getByTestId(TYPE_BADGE)).toHaveTextContent('label.notice');
  });

  it('shows a custom announcement by its own name', async () => {
    await renderWithType({
      type: AnnouncementType.Custom,
      customTypeName: 'Release',
    });

    expect(screen.getByTestId(TYPE_BADGE)).toHaveTextContent('Release');
  });

  it('leaves a live announcement unlabelled but dismissible', async () => {
    await renderWithType({});

    // The rail only shows live announcements, so a status pill there would name
    // what the surrounding section already says.
    expect(screen.queryByTestId('announcement-status')).not.toBeInTheDocument();
    expect(screen.getByLabelText(DISMISS_LABEL)).toBeInTheDocument();
  });
});

describe('AnnouncementsRail all-announcements dialog', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockListAnnouncementsApi.mockImplementation(routeListAnnouncements);
    queryClient.clear();
    window.sessionStorage.clear();
    window.localStorage.clear();
    mockCurrentUser = { id: USER_ID };
    mockGetActiveAnnouncements.mockResolvedValue({
      data: [makeAnnouncement('a1')],
    } as never);
    mockListAnnouncements.mockResolvedValue({
      data: [makeAnnouncement('a1'), makeAnnouncement('a2')],
    } as never);
    mockListCriticalAnnouncements.mockResolvedValue({ data: [] } as never);
  });

  const openDialog = async () => {
    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(screen.getByTestId(cardId('a1'))).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId(VIEW_ALL_BTN));

    await waitFor(() => {
      expect(screen.getByTestId('all-announcements-list')).toBeInTheDocument();
    });
  };

  it('fetches the full list only once opened', async () => {
    renderWithQueryClient(<AnnouncementsRail />);

    await waitFor(() => {
      expect(screen.getByTestId(cardId('a1'))).toBeInTheDocument();
    });

    expect(mockListAnnouncements).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId(VIEW_ALL_BTN));

    await waitFor(() => {
      expect(mockListAnnouncements).toHaveBeenCalledTimes(1);
    });
  });

  // The section only appears while something is live, so the dialog is no
  // place for expired or scheduled announcements; it lists every live one.
  it('asks only for live announcements, every one of them dismissible', async () => {
    await openDialog();

    expect(mockListAnnouncements).toHaveBeenCalledWith(
      expect.objectContaining({ active: true })
    );
    expect(mockListAnnouncements.mock.calls[0][0]).not.toHaveProperty('system');

    const list = screen.getByTestId('all-announcements-list');

    expect(list).toContainElement(screen.getByTestId(cardId('a2')));
    expect(
      within(list).queryByTestId('announcement-status')
    ).not.toBeInTheDocument();
    expect(within(list).getAllByLabelText(DISMISS_LABEL)).toHaveLength(2);
  });

  it('lists system announcements too, leaving the criticals to the banner', async () => {
    mockListAnnouncements.mockResolvedValue({
      data: [
        makeAnnouncement('system-critical', {
          entityLink: undefined,
          type: AnnouncementType.Critical,
        }),
        makeAnnouncement('system-notice', { entityLink: undefined }),
      ],
    } as never);
    await openDialog();

    const list = screen.getByTestId('all-announcements-list');

    expect(list).toContainElement(screen.getByTestId(cardId('system-notice')));
    expect(
      within(list).queryByTestId(cardId('system-critical'))
    ).not.toBeInTheDocument();
  });

  it("leaves the banner's criticals out of the badge's server total", async () => {
    const critical = makeAnnouncement('system-critical', {
      entityLink: undefined,
      type: AnnouncementType.Critical,
    });
    mockListCriticalAnnouncements.mockResolvedValue({
      data: [critical],
    } as never);
    mockListAnnouncements.mockResolvedValue({
      data: [critical, makeAnnouncement('a1'), makeAnnouncement('a2')],
      paging: { after: 'cursor-2', total: 5 },
    } as never);
    await openDialog();

    // 5 on the server, less the banner's one critical. Two are listed, so the
    // fallback count could not produce this.
    await waitFor(() => {
      expect(screen.getByTestId('all-announcements-count')).toHaveTextContent(
        '4'
      );
    });
  });

  it('counts what it lists while the banner criticals are unknown', async () => {
    mockListCriticalAnnouncements.mockRejectedValue(new Error('unavailable'));
    mockListAnnouncements.mockResolvedValue({
      data: [makeAnnouncement('a1'), makeAnnouncement('a2')],
      paging: { total: 3 },
    } as never);
    await openDialog();

    await waitFor(() => {
      expect(screen.getByTestId('all-announcements-count')).toHaveTextContent(
        '2'
      );
    });
  });

  it('closes itself when an announcement in it is opened', async () => {
    await openDialog();

    const list = screen.getByTestId('all-announcements-list');
    fireEvent.click(within(list).getAllByRole('link')[0]);

    await waitFor(() => {
      expect(
        screen.queryByTestId('all-announcements-list')
      ).not.toBeInTheDocument();
    });
  });

  it('keeps a dismissal from the rail out of the dialog', async () => {
    await openDialog();

    // The rail copy and the dialog copy of `a1` share one dismissed-id set.
    fireEvent.click(screen.getAllByLabelText(DISMISS_LABEL)[0]);

    expect(screen.queryByTestId(cardId('a1'))).not.toBeInTheDocument();
  });

  // The dialog used to live inside the rail's section, so dismissing the last
  // live card emptied the rail, unmounted the section and closed the dialog
  // under the user.
  it('stays open when the last live announcement is dismissed from it', async () => {
    mockListAnnouncements.mockResolvedValue({
      data: [makeAnnouncement('a1')],
    } as never);
    await openDialog();

    const list = screen.getByTestId('all-announcements-list');
    fireEvent.click(
      list.querySelector(`[aria-label="${DISMISS_LABEL}"]`) as HTMLElement
    );

    expect(
      screen.queryByTestId('announcements-section')
    ).not.toBeInTheDocument();
    expect(
      screen.getByText('message.no-active-announcements')
    ).toBeInTheDocument();
  });

  it('pages past the first batch instead of silently truncating', async () => {
    mockListAnnouncements
      .mockResolvedValueOnce({
        data: [makeAnnouncement('a1'), makeAnnouncement('a2')],
        paging: { after: 'cursor-2', total: 3 },
      } as never)
      .mockResolvedValueOnce({
        data: [makeAnnouncement('a3')],
        paging: { total: 3 },
      } as never);

    await openDialog();

    expect(mockListAnnouncements).toHaveBeenLastCalledWith({
      active: true,
      after: undefined,
      limit: ALL_ANNOUNCEMENTS_PAGE_SIZE,
    });
    // The badge counts the whole list, not just the page on screen.
    expect(screen.getByTestId('all-announcements-count')).toHaveTextContent(
      '3'
    );
    expect(screen.queryByTestId(cardId('a3'))).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('all-announcements-load-more'));

    expect(await screen.findByTestId(cardId('a3'))).toBeInTheDocument();
    expect(mockListAnnouncements).toHaveBeenLastCalledWith({
      active: true,
      after: 'cursor-2',
      limit: ALL_ANNOUNCEMENTS_PAGE_SIZE,
    });
    expect(
      screen.queryByTestId('all-announcements-load-more')
    ).not.toBeInTheDocument();
  });
});

describe('AnnouncementsRail persisted dismissals', () => {
  const storageKey = getDismissedAnnouncementsStorageKey(USER_ID);

  beforeEach(() => {
    jest.clearAllMocks();
    mockListAnnouncementsApi.mockImplementation(routeListAnnouncements);
    queryClient.clear();
    window.localStorage.clear();
    mockCurrentUser = { id: USER_ID };
    mockGetActiveAnnouncements.mockResolvedValue({
      data: [makeAnnouncement('a1'), makeAnnouncement('a2')],
    } as never);
    mockListAnnouncements.mockResolvedValue({ data: [] } as never);
  });

  it('keeps a dismissed announcement hidden on the next visit', async () => {
    const first = renderWithQueryClient(<AnnouncementsRail />);

    fireEvent.click((await screen.findAllByLabelText(DISMISS_LABEL))[0]);

    expect(JSON.parse(localStorage.getItem(storageKey) ?? '[]')).toEqual([
      'a1',
    ]);

    first.unmount();
    renderWithQueryClient(<AnnouncementsRail />);

    expect(await screen.findByTestId(cardId('a2'))).toBeInTheDocument();
    expect(screen.queryByTestId(cardId('a1'))).not.toBeInTheDocument();
  });

  it("does not hand one user's dismissals to another", async () => {
    localStorage.setItem(storageKey, JSON.stringify(['a1']));
    mockCurrentUser = { id: 'user-2' };

    renderWithQueryClient(<AnnouncementsRail />);

    expect(await screen.findByTestId(cardId('a1'))).toBeInTheDocument();
  });

  // Only live announcements can be dismissed, so an id the active list stops
  // returning has expired or been deleted and would otherwise be kept forever.
  it('forgets dismissals of announcements that are no longer live', async () => {
    localStorage.setItem(storageKey, JSON.stringify(['a1', 'gone']));

    renderWithQueryClient(<AnnouncementsRail />);

    await screen.findByTestId(cardId('a2'));

    await waitFor(() => {
      expect(JSON.parse(localStorage.getItem(storageKey) ?? '[]')).toEqual([
        'a1',
      ]);
    });

    expect(screen.queryByTestId(cardId('a1'))).not.toBeInTheDocument();
  });
});

describe('AnnouncementsRail with nothing live', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockListAnnouncementsApi.mockImplementation(routeListAnnouncements);
    queryClient.clear();
    window.localStorage.clear();
    mockGetActiveAnnouncements.mockResolvedValue({ data: [] } as never);
    mockListAnnouncements.mockResolvedValue({
      data: [
        makeAnnouncement('soon', SCHEDULED_WINDOW),
        makeAnnouncement('old', EXPIRED_WINDOW),
      ],
    } as never);
  });

  it.each([
    ['an admin', { id: USER_ID, isAdmin: true }],
    ['everyone else', { id: USER_ID }],
  ])(
    'shows %s no section even with scheduled or expired ones',
    async (_, user) => {
      mockCurrentUser = user;

      renderWithQueryClient(<AnnouncementsRail />);

      await waitFor(() => {
        expect(mockGetActiveAnnouncements).toHaveBeenCalled();
      });

      expect(
        screen.queryByTestId('announcements-section')
      ).not.toBeInTheDocument();
      expect(screen.queryByTestId(VIEW_ALL_BTN)).not.toBeInTheDocument();
      expect(mockListAnnouncements).not.toHaveBeenCalled();
    }
  );
});
