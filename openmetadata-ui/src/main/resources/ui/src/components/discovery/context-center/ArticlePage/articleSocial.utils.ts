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
import { EntityReference } from '../../../../generated/entity/type';
import { QueryVoteType } from '../../../../interface/entity/vote.interface';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';

const includesPerson = (people: EntityReference[] = [], userId: string) =>
  people.some(({ id }) => id === userId);

/** What a person voted on an article. */
export const getVote = (
  { votes }: Pick<KnowledgePage, 'votes'>,
  userId: string
): QueryVoteType => {
  if (includesPerson(votes?.upVoters, userId)) {
    return QueryVoteType.votedUp;
  }

  return includesPerson(votes?.downVoters, userId)
    ? QueryVoteType.votedDown
    : QueryVoteType.unVoted;
};

export const isFollowedBy = (
  { followers }: Pick<KnowledgePage, 'followers'>,
  userId: string
): boolean => includesPerson(followers, userId);

/** The followers once a person started or stopped following; the rest stay in place. */
export const withFollower = (
  followers: EntityReference[] = [],
  person: EntityReference,
  isFollowing: boolean
): EntityReference[] => {
  const others = followers.filter(({ id }) => id !== person.id);

  return isFollowing ? [...others, person] : others;
};
