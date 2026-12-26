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
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { usePersistentStorage } from '../../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { RecentlyViewedQuickLinks } from '../../../interface/knowledge-center.interface';
import { setRecentlyViewedData } from '../../../utils/KnowledgePageUtils';
import BlockedArticle from './BlockedArticle';

jest.mock('../../../hooks/useAppMode', () => ({
  ...jest.requireActual('../../../hooks/useAppMode'),
  useIsAiMode: jest.fn(),
}));

const READER = { id: 'user-1', name: 'reader', email: 'reader@test.org' };
const BLOCKED = 'policies.refunds';
const OPEN = 'policies.fees';

const recentFqns = () => {
  const { recentlyViewedQuickLinks } =
    usePersistentStorage.getState().preferences[READER.name];

  return (
    recentlyViewedQuickLinks as unknown as RecentlyViewedQuickLinks['data']
  ).map(({ fullyQualifiedName }) => fullyQualifiedName);
};

describe('BlockedArticle', () => {
  beforeEach(() => {
    (useIsAiMode as jest.Mock).mockReturnValue(true);
    useApplicationStore.setState({ currentUser: READER });
    setRecentlyViewedData(
      [BLOCKED, OPEN].map((fullyQualifiedName) => ({
        fullyQualifiedName,
        timestamp: 1,
      })) as unknown as RecentlyViewedQuickLinks['data']
    );
  });

  it('says why and who can help, and drops the article from recently viewed', () => {
    render(<BlockedArticle isRefused fqn={BLOCKED} />, {
      wrapper: MemoryRouter,
    });

    expect(screen.getByText('message.article-blocked')).toBeInTheDocument();
    expect(
      screen.getByText('message.article-blocked-description')
    ).toBeInTheDocument();
    expect(recentFqns()).toEqual([OPEN]);
  });

  it('keeps recently viewed when the access check itself failed', () => {
    render(<BlockedArticle fqn={BLOCKED} isRefused={false} />, {
      wrapper: MemoryRouter,
    });

    expect(recentFqns()).toEqual([BLOCKED, OPEN]);
  });

  it('is unchanged in Classic mode', () => {
    (useIsAiMode as jest.Mock).mockReturnValue(false);
    render(<BlockedArticle isRefused fqn={BLOCKED} />);

    expect(screen.getByText('label.access-denied')).toBeInTheDocument();
    expect(recentFqns()).toEqual([BLOCKED, OPEN]);
  });
});
