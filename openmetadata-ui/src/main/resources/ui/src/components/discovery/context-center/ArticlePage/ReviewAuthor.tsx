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

import classNames from 'classnames';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityReference } from '../../../../generated/entity/type';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { getShortRelativeTime } from '../../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  ARTICLE_STYLES,
  ARTICLE_TAG,
  REVIEW_STYLES,
} from './ArticlePage.styles';
import ReviewAvatar from './ReviewAvatar';

interface ReviewAuthorProps {
  author: EntityReference;
  isAgent: boolean;
  createdAt: number;
}

const ReviewAuthor: FC<ReviewAuthorProps> = ({
  author,
  isAgent,
  createdAt,
}) => {
  const { t } = useTranslation();
  const isOwn = useApplicationStore(
    ({ currentUser }) => !isAgent && currentUser?.id === author.id
  );
  const name = isOwn ? t('label.you') : getEntityName(author);

  return (
    <div className="tw:mb-[7px] tw:flex tw:items-center tw:gap-2">
      <ReviewAvatar isAgent={isAgent} isOwn={isOwn} name={name} />
      <span className={REVIEW_STYLES.name}>{name}</span>
      {isAgent && <span className={ARTICLE_TAG.agent}>{t('label.agent')}</span>}
      <span
        className={classNames(
          ARTICLE_STYLES.meta,
          'tw:ml-auto tw:whitespace-nowrap'
        )}>
        {getShortRelativeTime(createdAt)}
      </span>
    </div>
  );
};

export default ReviewAuthor;
