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

import { useQuery } from '@tanstack/react-query';
import { QuickLink } from '../../../../interface/knowledge-center.interface';
import { getKnowledgePageByFqn } from '../../../../rest/knowledgeCenterAPI';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { addToKnowledgeCenterRecentViewed } from '../../../../utils/KnowledgePageUtils';
import { getEncodedFqn, getSafeHttpUrl } from '../../../../utils/StringUtils';

/**
 * Opens the address a quick link leads to. A menu level does not carry addresses, so it is read
 * ahead: a tab opened later than the click would be blocked. Unset until then.
 */
export const useQuickLink = (
  fqn: string,
  isQuickLink: boolean
): (() => void) | undefined => {
  const { data: quickLink } = useQuery({
    queryKey: [...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY, 'quick-link', fqn],
    queryFn: () => getKnowledgePageByFqn(getEncodedFqn(fqn)),
    enabled: isQuickLink,
  });
  const url = getSafeHttpUrl((quickLink?.page as QuickLink | undefined)?.url);

  return quickLink && url
    ? () => {
        addToKnowledgeCenterRecentViewed({ ...quickLink, timestamp: 0 });
        window.open(url, '_blank', 'noopener,noreferrer');
      }
    : undefined;
};
