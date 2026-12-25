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

import { Tree } from '@openmetadata/ui-core-components';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { useContextCenterMenuStore } from '../../../../hooks/useContextCenterMenuStore';
import { PageType } from '../../../../interface/knowledge-center.interface';
import { getPageTreeLevel } from '../../../../rest/knowledgeCenterAPI';
import { runQueryNotificationsSynchronously } from '../../../../test/unit/test-utils';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import ArticlePagesLevel from './ArticlePagesLevel';

jest.mock('../../../../rest/knowledgeCenterAPI', () => ({
  getArticleCount: jest.fn(),
  getKnowledgePageByFqn: jest.fn(),
  getPageTreeLevel: jest.fn(),
}));

const serveTitle = (displayName: string) =>
  (getPageTreeLevel as jest.Mock).mockResolvedValue({
    data: [
      {
        id: 'a1',
        name: 'runbook',
        fullyQualifiedName: 'runbook',
        displayName,
        pageType: PageType.ARTICLE,
        childrenCount: 0,
      },
    ],
    paging: { total: 1 },
  });

const queryClient = new QueryClient();

describe('ArticlePagesLevel', () => {
  runQueryNotificationsSynchronously();

  it('shows the title as typed until its own data has it, then follows the data', async () => {
    serveTitle('Old title');
    render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter>
          <Tree aria-label="Articles">
            <ArticlePagesLevel
              activeChain={[]}
              canCreate={false}
              holdsFolders={false}
              levelKey="articles"
              scope={{}}
              onCreateArticle={jest.fn()}
              onCreateFolder={jest.fn()}
            />
          </Tree>
        </MemoryRouter>
      </QueryClientProvider>
    );
    const readAgain = () =>
      act(() =>
        queryClient.invalidateQueries({
          queryKey: CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
        })
      );

    expect(await screen.findByText('Old title')).toBeInTheDocument();

    act(() =>
      useContextCenterMenuStore.getState().setTypedTitle('runbook', 'My title')
    );

    expect(screen.getByText('My title')).toBeInTheDocument();

    await readAgain();

    expect(screen.getByText('My title')).toBeInTheDocument();

    serveTitle('My title');
    await readAgain();
    serveTitle('Renamed by someone else');
    await readAgain();

    expect(
      await screen.findByText('Renamed by someone else')
    ).toBeInTheDocument();
  });
});
