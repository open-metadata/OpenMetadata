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
import { FC, useEffect } from 'react';
import { useTranslation } from 'react-i18next';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { removeBlockedPageFromRecentViewed } from '../../../utils/KnowledgePageUtils';
import PermissionPlaceholder from '../../common/EmptyPlaceholder/PermissionPlaceholder';
import AccessRequest from '../../discovery/context-center/ArticlePage/AccessRequest';

interface BlockedArticleProps {
  fqn: string;
  /** The server refused the article, rather than failing to say whether it may be opened. */
  isRefused: boolean;
}

/** Stands in for an article the user may not open, without naming it. */
const BlockedArticle: FC<BlockedArticleProps> = ({ fqn, isRefused }) => {
  const { t } = useTranslation();
  const isAiMode = useIsAiMode();

  useEffect(() => {
    if (isAiMode && isRefused) {
      removeBlockedPageFromRecentViewed(fqn);
    }
  }, [fqn, isAiMode, isRefused]);

  return isAiMode ? (
    <AccessRequest fqn={fqn} />
  ) : (
    <div className="tw:relative tw:flex-1 tw:h-full">
      <PermissionPlaceholder
        description={t('message.no-access-placeholder', {
          entity: t('label.view-entity', { entity: t('label.article') }),
        })}
        title={t('label.access-denied')}
      />
    </div>
  );
};

export default BlockedArticle;
