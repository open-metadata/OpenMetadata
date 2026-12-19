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
import { QueryClientProvider } from '@tanstack/react-query';
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import {
  AI_APP_MODE,
  DEFAULT_APP_MODE,
} from '../../../../constants/appMode.constants';
import {
  ActivityEvent,
  ActivityEventType,
} from '../../../../generated/entity/activity/activityEvent';
import { useAppModeStore } from '../../../../hooks/useAppMode';
import { queryClient } from '../../../../queryClient';
import { getMyActivityFeed } from '../../../../rest/activityAPI';
import { registerAppModeSessionPredicate } from '../../../../utils/appModeSession';
import TeamActivityWidget, {
  TEAM_ACTIVITY_COUNT_CAP,
  TEAM_ACTIVITY_WINDOW_DAYS,
} from './TeamActivityWidget';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, options?: Record<string, unknown>) =>
      options ? `${key} ${JSON.stringify(options)}` : key,
  }),
}));

const mockNavigate = jest.fn();

jest.mock('react-router-dom', () => ({
  useNavigate: () => mockNavigate,
}));

jest.mock('../Common/TopicWidget/TopicCard', () => ({
  __esModule: true,
  default: ({
    action,
    children,
    emptyState,
    isError,
    meta,
    status,
    summary,
  }: {
    action?: { label: string; onPress: () => void };
    children?: React.ReactNode;
    emptyState?: { title: string; action?: { label: string } };
    isError?: boolean;
    meta?: React.ReactNode;
    status?: { label: string };
    summary: React.ReactNode;
  }) => (
    <section>
      <div data-testid="summary">{summary}</div>
      {status && <span data-testid="status">{status.label}</span>}
      {meta && <span data-testid="meta">{meta}</span>}
      {action && (
        <button data-testid="action" onClick={action.onPress}>
          {action.label}
        </button>
      )}
      {isError && <span data-testid="card-error" />}
      {emptyState && <div data-testid="empty-state">{emptyState.title}</div>}
      {children}
    </section>
  ),
}));

jest.mock('../Common/TopicWidget/activityVerb', () => ({
  ActivitySentence: ({ event }: { event: { id: string } }) => (
    <span data-testid={`sentence-${event.id}`} />
  ),
}));

jest.mock('../../../../rest/activityAPI', () => ({
  getMyActivityFeed: jest.fn(),
}));

jest.mock('../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn((selector) =>
    selector({ currentUser: { name: 'ada' } })
  ),
}));

jest.mock('../../../../utils/EntityUtilClassBase', () => ({
  __esModule: true,
  default: { getEntityLink: () => '/entity' },
}));

jest.mock('../../../../utils/date-time/DateTimeUtils', () => ({
  getRelativeTime: () => '1h',
}));

const mockFeed = getMyActivityFeed as jest.MockedFunction<
  typeof getMyActivityFeed
>;

const events = (count: number): ActivityEvent[] =>
  Array.from(
    { length: count },
    (_, i) =>
      ({
        actor: { id: 'u', name: 'ada', type: 'user' },
        entity: { fullyQualifiedName: `t${i}`, id: `t${i}`, type: 'table' },
        eventType: ActivityEventType.DescriptionUpdated,
        id: `evt-${i}`,
        timestamp: i,
      } as ActivityEvent)
  );

const renderWidget = () =>
  render(
    <QueryClientProvider client={queryClient}>
      <TeamActivityWidget widgetKey="KnowledgePanel.TeamActivity-1" />
    </QueryClientProvider>
  );

describe('TeamActivityWidget', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    queryClient.clear();
    useAppModeStore.getState().setMode(DEFAULT_APP_MODE);
  });

  it('opens the inbox on My Assets in AI mode, the feed this card reads', async () => {
    useAppModeStore.getState().setMode(AI_APP_MODE);
    mockFeed.mockResolvedValue({ data: events(3) } as never);
    renderWidget();

    fireEvent.click(await screen.findByTestId('action'));

    expect(mockNavigate).toHaveBeenCalledWith(
      '/inbox/activity?filter=my-assets'
    );
  });

  it('opens the profile Activity tab in Classic mode', async () => {
    mockFeed.mockResolvedValue({ data: events(3) } as never);
    renderWidget();

    fireEvent.click(await screen.findByTestId('action'));

    expect(mockNavigate).toHaveBeenCalledWith('/users/ada/activity_feed/all');
  });

  // The AI shell serves no `/users/*` page, so an AI session over a Classic
  // stored mode must not send the viewer to the profile tab.
  it('opens the inbox while an AI session holds the shell in Classic mode', async () => {
    registerAppModeSessionPredicate(() => true);
    mockFeed.mockResolvedValue({ data: events(3) } as never);
    renderWidget();

    try {
      fireEvent.click(await screen.findByTestId('action'));

      expect(mockNavigate).toHaveBeenCalledWith(
        '/inbox/activity?filter=my-assets'
      );
    } finally {
      registerAppModeSessionPredicate(() => false);
    }
  });

  it('reads one event past the cap so it can tell "20" from "more than 20"', async () => {
    mockFeed.mockResolvedValue({ data: events(3) } as never);
    renderWidget();

    await waitFor(() => expect(mockFeed).toHaveBeenCalled());

    expect(mockFeed).toHaveBeenCalledWith({
      days: TEAM_ACTIVITY_WINDOW_DAYS,
      limit: TEAM_ACTIVITY_COUNT_CAP + 1,
    });
  });

  it('shows the exact count when the feed fits under the cap', async () => {
    mockFeed.mockResolvedValue({ data: events(3) } as never);
    renderWidget();

    expect(await screen.findByTestId('status')).toHaveTextContent(
      'message.count-updates {"count":3}'
    );
  });

  it('says "20+" rather than passing the cap off as the total', async () => {
    mockFeed.mockResolvedValue({
      data: events(TEAM_ACTIVITY_COUNT_CAP + 1),
    } as never);
    renderWidget();

    expect(await screen.findByTestId('status')).toHaveTextContent(
      `message.count-plus-updates {"count":${TEAM_ACTIVITY_COUNT_CAP}}`
    );
  });

  // my-feed is "entities owned by the user or their teams", not domains.
  it('describes the feed scope as assets owned by the viewer or their teams', async () => {
    mockFeed.mockResolvedValue({ data: events(2) } as never);
    renderWidget();

    expect(await screen.findByTestId('meta')).toHaveTextContent(
      `message.activity-on-assets-owned-by-you-or-your-teams {"count":${TEAM_ACTIVITY_WINDOW_DAYS}}`
    );
    expect(screen.queryByText(/domains-you-own/)).toBeNull();
  });

  it('renders each row as a whole sentence, capped at six rows', async () => {
    mockFeed.mockResolvedValue({ data: events(8) } as never);
    renderWidget();

    const rows = await screen.findByTestId('team-activity-rows');

    expect(rows.querySelectorAll('li')).toHaveLength(6);
    expect(screen.getByTestId('team-activity-evt-0')).toContainElement(
      screen.getAllByTestId('sentence-evt-0')[1]
    );
  });

  // Avatar and sentence share a centre line, and only the dividers space the
  // rows: the first row gets no extra top padding over the body's own.
  it('centres each sentence on its avatar and spaces rows evenly', async () => {
    mockFeed.mockResolvedValue({ data: events(2) } as never);
    renderWidget();

    const [firstRow] = within(
      await screen.findByTestId('team-activity-rows')
    ).getAllByRole('listitem');

    expect(firstRow).toHaveClass('tw:items-center', 'tw:py-3', 'tw:first:pt-0');
    expect(firstRow).not.toHaveClass('tw:items-start');
  });

  it('shows the empty state when nothing happened', async () => {
    mockFeed.mockResolvedValue({ data: [] } as never);
    renderWidget();

    expect(await screen.findByTestId('empty-state')).toHaveTextContent(
      'message.all-quiet-in-your-domains'
    );
    expect(screen.queryByTestId('status')).toBeNull();
    expect(screen.queryByTestId('team-activity-rows')).toBeNull();
  });

  it('hands the card its error rather than an empty state', async () => {
    mockFeed.mockRejectedValue(new Error('network'));
    renderWidget();

    expect(await screen.findByTestId('card-error')).toBeInTheDocument();
    expect(screen.queryByTestId('team-activity-rows')).toBeNull();
  });
});
