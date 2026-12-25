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
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useSearchParams } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import { PagePlacement } from '../../../../interface/knowledge-center.interface';
import { getKnowledgePageByFqn } from '../../../../rest/knowledgeCenterAPI';
import {
  getArticlesListScope,
  getDomainNameFromFqn,
  isFolderPage,
} from '../../../../utils/ContextCenterMenuUtils';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { getKnowledgePageName } from '../../../../utils/KnowledgePagePureUtils';
import { getEncodedFqn } from '../../../../utils/StringUtils';

/** What the Articles list is filtered to from the menu: a folder, a domain, or "no domain". */
export const useArticlesScope = () => {
  const { t } = useTranslation();
  const [searchParams] = useSearchParams();
  const scope = useMemo(
    () => getArticlesListScope(searchParams),
    [searchParams]
  );
  const { data } = useQuery({
    queryKey: [
      ...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
      'scope',
      scope.parent,
    ],
    queryFn: () =>
      getKnowledgePageByFqn(getEncodedFqn(scope.parent ?? ''), {
        fields: 'domains',
      }),
    enabled: Boolean(scope.parent),
    retry: false,
  });
  const parentPage = scope.parent ? data : undefined;

  let label: string | undefined;
  if (parentPage) {
    label = getKnowledgePageName(parentPage, t);
  } else if (scope.domain) {
    label = getDomainNameFromFqn(scope.domain);
  } else if (scope.withoutDomain) {
    label = t('label.no-domain');
  }

  /** Where an article created from the filtered list goes. */
  const placement = useMemo<PagePlacement>(
    () =>
      parentPage
        ? {
            parent: { id: parentPage.id, type: EntityType.KNOWLEDGE_PAGE },
            domainFqn: parentPage.domains?.[0]?.fullyQualifiedName,
          }
        : { domainFqn: scope.domain },
    [parentPage, scope.domain]
  );

  return {
    folder: parentPage && isFolderPage(parentPage) ? parentPage : undefined,
    isScoped: Object.keys(scope).length > 0,
    label,
    placement,
    scope,
  };
};
