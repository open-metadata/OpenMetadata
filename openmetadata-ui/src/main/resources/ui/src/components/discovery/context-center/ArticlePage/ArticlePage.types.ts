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
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { ArticlePropertyChange } from './articleProperties.utils';
import { DraftSaveState } from './draftSync.types';

export type ArticleMode = 'commenting' | 'editing' | 'suggesting' | 'viewing';

/** What someone writes about words of the text; a request to the agent is a comment it answers. */
export type ComposeKind = 'ask' | 'comment' | 'suggestion';

export type ArticlePanel = 'comments' | 'markdown' | 'history';

/** Shows what changed about an article on the server, unless another article has opened since. */
export type ArticleChange = (
  articleId: string,
  change: (article: KnowledgePage) => Partial<KnowledgePage>
) => void;

export interface ArticleSocialActions {
  vote: QueryVoteType;
  isFollowing: boolean;
  /** Votes, or takes the same vote back. */
  toggleVote: (vote: QueryVoteType) => Promise<void>;
  toggleFollow: () => Promise<void>;
}

export interface ArticleCrumb {
  key: string;
  label: string;
  href: string;
  /** A parent article, whose long title is cut short. */
  isParentArticle?: boolean;
}

export interface ArticleSaveStatus {
  state: DraftSaveState;
  isKeptOnDevice: boolean;
  /** Whether there is text that readers do not see yet. */
  hasDraft: boolean;
  savedAt?: number;
}

/** What a property of an article needs to show itself and to be set. */
export interface ArticlePropertyProps {
  article: KnowledgePage;
  canEdit: boolean;
  isSaving: boolean;
  onSave: (change: ArticlePropertyChange) => Promise<void>;
}
