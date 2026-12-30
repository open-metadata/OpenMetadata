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
import { EntityReference } from '../../../../generated/entity/type';
import ProfilePicture from '../../../common/ProfilePicture/ProfilePicture';
import { REVIEW_STYLES } from './ArticlePage.styles';

interface ReviewAvatarProps {
  person?: Pick<EntityReference, 'displayName' | 'name'>;
  isAgent?: boolean;
}

/** A person's profile picture, or the agent's mark. The name beside it says who it is. */
const ReviewAvatar: FC<ReviewAvatarProps> = ({ person, isAgent = false }) => (
  <span aria-hidden="true" className="tw:flex tw:flex-none">
    {isAgent ? (
      <span
        className={classNames(REVIEW_STYLES.avatar, REVIEW_STYLES.agentAvatar)}>
        <ArticleAgent size={15} />
      </span>
    ) : (
      <ProfilePicture
        borderless
        avatarType="solid"
        className="tw:size-[26px]"
        displayName={person?.displayName}
        name={person?.name ?? ''}
        size="xs"
      />
    )}
  </span>
);

export default ReviewAvatar;
