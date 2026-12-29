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
import { QueryVoteType } from '../../../../interface/entity/vote.interface';
import { getVote, isFollowedBy, withFollower } from './articleSocial.utils';

const ANA = { id: 'ana', type: 'user', name: 'ana' };
const BEN = { id: 'ben', type: 'user', name: 'ben' };

describe('articleSocial utils', () => {
  it.each([
    ['found it helpful', { upVoters: [ANA] }, QueryVoteType.votedUp],
    ['found it not helpful', { downVoters: [ANA] }, QueryVoteType.votedDown],
    ['has not voted', { upVoters: [BEN] }, QueryVoteType.unVoted],
    ['is the first to vote', undefined, QueryVoteType.unVoted],
  ])('reads the vote of someone who %s', (_, votes, expected) => {
    expect(getVote({ votes }, ANA.id)).toBe(expected);
  });

  it('knows who follows', () => {
    expect(isFollowedBy({ followers: [ANA] }, ANA.id)).toBe(true);
    expect(isFollowedBy({ followers: [ANA] }, BEN.id)).toBe(false);
    expect(isFollowedBy({}, ANA.id)).toBe(false);
  });

  it('adds a follower once and removes only that one', () => {
    expect(withFollower([BEN, ANA], ANA, true)).toEqual([BEN, ANA]);
    expect(withFollower([BEN, ANA], ANA, false)).toEqual([BEN]);
    expect(withFollower(undefined, ANA, true)).toEqual([ANA]);
  });
});
