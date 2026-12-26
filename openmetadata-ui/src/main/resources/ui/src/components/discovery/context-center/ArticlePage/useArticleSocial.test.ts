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
import { act, renderHook } from '@testing-library/react';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { QueryVoteType } from '../../../../interface/entity/vote.interface';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import {
  followKnowledgePage,
  updateKnowledgePageVote,
} from '../../../../rest/knowledgeCenterAPI';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { useArticleSocial } from './useArticleSocial';

jest.mock('../../../../rest/knowledgeCenterAPI', () => ({
  followKnowledgePage: jest.fn(),
  unFollowKnowledgePage: jest.fn(),
  updateKnowledgePageVote: jest.fn(),
}));
jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

const ARTICLE = { id: 'refunds' } as KnowledgePage;

const renderSocial = () => {
  const onArticleChange = jest.fn();
  const { result } = renderHook(() =>
    useArticleSocial(ARTICLE, onArticleChange)
  );

  return { onArticleChange, result };
};

describe('useArticleSocial', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    useApplicationStore.setState({
      currentUser: { id: 'me', name: 'me', email: 'me@example.com' },
    });
  });

  it('sends one vote for a double click', async () => {
    let answer: (value: unknown) => void = jest.fn();
    (updateKnowledgePageVote as jest.Mock).mockReturnValue(
      new Promise((resolve) => {
        answer = resolve;
      })
    );
    const { result } = renderSocial();

    act(() => void result.current.toggleVote(QueryVoteType.votedUp));
    act(() => void result.current.toggleVote(QueryVoteType.votedUp));
    await act(async () => answer({ entity: { votes: { upVotes: 1 } } }));

    expect(updateKnowledgePageVote).toHaveBeenCalledTimes(1);
  });

  it('leaves the followers as they were when following is refused', async () => {
    const refused = new Error('refused');
    (followKnowledgePage as jest.Mock).mockRejectedValue(refused);
    const { onArticleChange, result } = renderSocial();

    await act(() => result.current.toggleFollow());

    expect(onArticleChange).not.toHaveBeenCalled();
    expect(showErrorToast).toHaveBeenCalledWith(refused);
  });
});
