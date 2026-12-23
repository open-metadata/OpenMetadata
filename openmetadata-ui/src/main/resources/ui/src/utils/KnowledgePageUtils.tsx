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
import { get } from 'lodash';
import {
  ARTICLE_ANCHOR_PROPS,
  QUICK_LINK_ANCHOR_PROPS,
} from '../constants/KnowledgeCenter.constant';
import {
  KnowledgePage,
  PageType,
  QuickLink,
  RecentlyViewedQuickLinks,
  RecentViewedKnowledgePage,
} from '../interface/knowledge-center.interface';

import { Box } from '@openmetadata/ui-core-components';
import { RecentlyViewedData } from 'Models';
import { Link } from 'react-router-dom';
import { ReactComponent as FileIcon } from '../assets/svg/common/file.svg';
import { ReactComponent as QuickLinkIcon } from '../assets/svg/quick-link.svg';
import { usePersistentStorage } from '../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../hooks/useApplicationStore';
import contextCenterClassBase from './ContextCenterClassBase';
import { t } from './i18next/LocalUtil';
import { getKnowledgePageName } from './KnowledgePagePureUtils';
import { arraySorterByKey } from './RecentActivityUtils';

export const setRecentlyViewedData = (
  recentData: RecentlyViewedQuickLinks['data']
): void => {
  const currentUser = useApplicationStore.getState().currentUser;
  if (!currentUser) {
    return;
  }
  const { setUserPreference } = usePersistentStorage.getState();
  setUserPreference(currentUser.name, {
    recentlyViewedQuickLinks: recentData as unknown as RecentlyViewedData[],
  });
};

export const addToKnowledgeCenterRecentViewed = (
  eData: RecentViewedKnowledgePage
): void => {
  try {
    const entityData = { ...eData, timestamp: Date.now() };

    const currentUser = useApplicationStore.getState().currentUser;
    let recentlyViewed: RecentlyViewedQuickLinks['data'] = [];
    if (!currentUser) {
      recentlyViewed = [];
    } else {
      const { preferences } = usePersistentStorage.getState();
      recentlyViewed = get(
        preferences,
        [currentUser.name, 'recentlyViewedQuickLinks'],
        []
      ) as RecentlyViewedQuickLinks['data'];
    }
    if (recentlyViewed) {
      const arrData = recentlyViewed
        .filter((item) => item.id !== entityData.id)
        .sort(arraySorterByKey<RecentViewedKnowledgePage>('timestamp', true));
      arrData.unshift(entityData);

      if (arrData.length > 10) {
        arrData.pop();
      }
      recentlyViewed = arrData;
    } else {
      recentlyViewed = [entityData];
    }
    setRecentlyViewedData(recentlyViewed);
  } catch (error) {
    // do not throw error
  }
};

export const updateKnowledgeCenterRecentViewed = (
  data: RecentlyViewedQuickLinks['data']
) => {
  try {
    const currentUser = useApplicationStore.getState().currentUser;
    if (!currentUser) {
      return;
    }
    const { setUserPreference } = usePersistentStorage.getState();
    setUserPreference(currentUser.name, {
      recentlyViewedQuickLinks: data as unknown as RecentlyViewedData[],
    });
  } catch (error) {
    // do not throw error
  }
};

export const getLink = (knowledgePage: KnowledgePage, testIdPrefix: string) => {
  const isQuickLink = knowledgePage.pageType === PageType.QUICK_LINK;
  const path = isQuickLink
    ? (knowledgePage.page as QuickLink).url
    : contextCenterClassBase.getArticlePath(knowledgePage.fullyQualifiedName);

  return (
    <Link
      className="no-underline text-primary text-sm"
      data-testid={`${testIdPrefix}-${
        knowledgePage.displayName || knowledgePage.fullyQualifiedName
      }`}
      key={knowledgePage.id}
      {...(isQuickLink ? QUICK_LINK_ANCHOR_PROPS : ARTICLE_ANCHOR_PROPS)}
      to={path}>
      <Box align="center" gap={2}>
        {isQuickLink ? (
          <QuickLinkIcon
            className="tw:shrink-0"
            height={16}
            style={{ verticalAlign: 'middle' }}
            width={16}
          />
        ) : (
          <FileIcon className="tw:shrink-0" height={16} width={16} />
        )}

        <span className="tw:truncate">
          {getKnowledgePageName(knowledgePage, t)}
        </span>
      </Box>
    </Link>
  );
};
