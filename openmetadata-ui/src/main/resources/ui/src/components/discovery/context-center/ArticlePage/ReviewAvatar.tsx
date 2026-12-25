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
import { ArticleAgent } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { FC } from 'react';
import { getRandomColor } from '../../../../utils/ColorUtils';
import { REVIEW_STYLES } from './ArticlePage.styles';
import { getInitials } from './ArticlePage.utils';

interface ReviewAvatarProps {
  /** The name shown beside it. */
  name: string;
  isAgent?: boolean;
  /** Whether it stands for the person who is looking at the page. */
  isOwn?: boolean;
}

const ReviewAvatar: FC<ReviewAvatarProps> = ({
  name,
  isAgent = false,
  isOwn = false,
}) => (
  <span
    aria-hidden="true"
    className={classNames(
      REVIEW_STYLES.avatar,
      isAgent ? REVIEW_STYLES.agentAvatar : 'tw:rounded-full',
      { [REVIEW_STYLES.ownAvatar]: isOwn }
    )}
    style={
      isAgent || isOwn
        ? undefined
        : { backgroundColor: getRandomColor(name).color }
    }>
    {isAgent ? <ArticleAgent size={15} /> : getInitials(name)}
  </span>
);

export default ReviewAvatar;
