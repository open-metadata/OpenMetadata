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
  KnowledgePage,
  PageType,
  QuickLink,
  RecentlyViewedQuickLinks,
  RecentViewedKnowledgePage,
} from '../interface/knowledge-center.interface';

import { Box } from '@openmetadata/ui-core-components';
import {
  Article,
  QuickLink as QuickLinkIcon,
} from '@openmetadata/ui-core-components/icons';
import { RecentlyViewedData } from 'Models';
import { Link } from 'react-router-dom';
import {
  ARTICLE_ANCHOR_PROPS,
  QUICK_LINK_ANCHOR_PROPS,
} from '../constants/KnowledgeCenter.constant';
import { usePersistentStorage } from '../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../hooks/useApplicationStore';
import contextCenterClassBase from './ContextCenterClassBase';
import { t } from './i18next/LocalUtil';
import { getKnowledgePageName } from './KnowledgePagePureUtils';
import { arraySorterByKey } from './RecentActivityUtils';
import { getSafeHttpUrl } from './StringUtils';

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

const keepInRecentViewed = (
  isKept: (page: RecentViewedKnowledgePage) => boolean
) => {
  const { currentUser } = useApplicationStore.getState();
  const recentlyViewed = get(
    usePersistentStorage.getState().preferences,
    [currentUser?.name ?? '', 'recentlyViewedQuickLinks'],
    []
  ) as RecentlyViewedQuickLinks['data'];

  updateKnowledgeCenterRecentViewed(recentlyViewed.filter(isKept));
};

export const removeFromKnowledgeCenterRecentViewed = (pageId: string) =>
  keepInRecentViewed(({ id }) => id !== pageId);

/** Drops a page the user may no longer open, whose name the list would otherwise keep showing. */
export const removeBlockedPageFromRecentViewed = (fqn: string) =>
  keepInRecentViewed(({ fullyQualifiedName }) => fullyQualifiedName !== fqn);

export const getLink = (knowledgePage: KnowledgePage, testIdPrefix: string) => {
  const isQuickLink = knowledgePage.pageType === PageType.QUICK_LINK;
  const path = isQuickLink
    ? getSafeHttpUrl((knowledgePage.page as QuickLink).url) ?? '#'
    : contextCenterClassBase.getArticlePath(knowledgePage.fullyQualifiedName);

  return (
    <Link
      className="tw:no-underline tw:text-link tw:text-sm"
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
            size={16}
            style={{ verticalAlign: 'middle' }}
          />
        ) : (
          <Article className="tw:shrink-0" size={16} />
        )}

        <span className="tw:truncate">
          {getKnowledgePageName(knowledgePage, t)}
        </span>
      </Box>
    </Link>
  );
};
