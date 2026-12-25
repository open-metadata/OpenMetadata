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
import { useEffect, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useLocation } from 'react-router-dom';
import { useContextCenterMenuStore } from '../../../../hooks/useContextCenterMenuStore';
import {
  getKnowledgePageByFqn,
  getPageDomainFqns,
  getPageTreeLevel,
} from '../../../../rest/knowledgeCenterAPI';
import {
  getActiveArticleFqn,
  getDomainKey,
  getDomainNameFromFqn,
  getFqnChain,
  getPageKey,
  MENU_TREE_LEVEL_SIZE,
  NO_DOMAIN_KEY,
  PageLevelScope,
} from '../../../../utils/ContextCenterMenuUtils';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { getEncodedFqn } from '../../../../utils/StringUtils';

const NO_DOMAIN_SCOPE: PageLevelScope = { withoutDomain: true };
const NO_CHAIN: string[] = [];

/** A top-level row of the Articles tree: one domain, or the pages that have none. */
export interface ArticleBranch {
  key: string;
  label: string;
  scope: PageLevelScope;
  domainFqn?: string;
}

/** The open article's place in the tree, read from the article itself. */
const useActiveArticle = () => {
  const { pathname } = useLocation();
  const activeFqn = getActiveArticleFqn(pathname);
  const { data: activePage } = useQuery({
    queryKey: [...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY, 'active', activeFqn],
    queryFn: () =>
      getKnowledgePageByFqn(getEncodedFqn(activeFqn ?? ''), {
        fields: 'domains',
      }),
    enabled: Boolean(activeFqn),
  });

  return useMemo(() => {
    const domainFqn = activePage?.domains?.[0]?.fullyQualifiedName;
    const domainKey = domainFqn ? getDomainKey(domainFqn) : NO_DOMAIN_KEY;

    return {
      activeBranchKey: activePage ? domainKey : undefined,
      activeChain: activePage && activeFqn ? getFqnChain(activeFqn) : NO_CHAIN,
    };
  }, [activeFqn, activePage]);
};

/** The tree's top level. Without any domain there are no branches and pages list at the top. */
export const useArticleBranches = () => {
  const { t } = useTranslation();
  const expandKeys = useContextCenterMenuStore((state) => state.expandKeys);
  const { activeBranchKey, activeChain } = useActiveArticle();

  const { data: domainFqns, isLoading } = useQuery({
    queryKey: [...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY, 'domains'],
    queryFn: getPageDomainFqns,
  });
  const hasDomains = Boolean(domainFqns?.length);

  // Shares its cache entry with the "no domain" level, which lists the same pages when open.
  const { data: pagesWithoutDomain } = useQuery({
    queryKey: [
      ...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
      'level',
      NO_DOMAIN_SCOPE,
    ],
    queryFn: () =>
      getPageTreeLevel({ ...NO_DOMAIN_SCOPE, limit: MENU_TREE_LEVEL_SIZE }),
    enabled: hasDomains,
  });
  const hasPagesWithoutDomain =
    Boolean(pagesWithoutDomain?.paging.total) ||
    activeBranchKey === NO_DOMAIN_KEY;

  // Opening an article opens the tree down to it once; the person can close levels afterwards.
  useEffect(() => {
    if (activeBranchKey) {
      expandKeys('articles', [
        activeBranchKey,
        ...activeChain.slice(0, -1).map(getPageKey),
      ]);
    }
  }, [activeBranchKey, activeChain, expandKeys]);

  const branches = useMemo<ArticleBranch[]>(() => {
    const domainBranches = (domainFqns ?? []).map((domainFqn) => ({
      key: getDomainKey(domainFqn),
      label: getDomainNameFromFqn(domainFqn),
      scope: { domain: domainFqn },
      domainFqn,
    }));
    const noDomainBranch = {
      key: NO_DOMAIN_KEY,
      label: t('label.no-domain'),
      scope: NO_DOMAIN_SCOPE,
    };

    return domainBranches.length > 0 && hasPagesWithoutDomain
      ? [...domainBranches, noDomainBranch]
      : domainBranches;
  }, [domainFqns, hasPagesWithoutDomain, t]);

  return { activeBranchKey, activeChain, branches, isLoading };
};
