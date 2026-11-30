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
import { GlossaryTerm } from '../../../generated/entity/data/glossaryTerm';
import { VotingDataProps } from '../../../interface/entity/vote.interface';

export interface GlossaryHeaderProps {
  /** Assets the term is held on until it is approved; shown next to its status. */
  pendingAssetCount?: number;
  /** Whether more assets are held than {@link pendingAssetCount}, the first page. */
  hasMorePendingAssets?: boolean;
  supportAddOwner?: boolean;
  onDelete: (id: string) => Promise<void>;
  onAssetAdd?: () => void;
  updateVote?: (data: VotingDataProps) => Promise<void>;
  onAddGlossaryTerm: (glossaryTerm: GlossaryTerm | undefined) => void;
  /** Reloads the term once its proposal is decided, since the approval workflow moves its stage. */
  onProposalDecided?: () => void;
}
