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

import { FC, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import MissingFolder from '../../../components/discovery/context-center/EmptyList/MissingFolder';
import contextCenterClassBase from '../../../utils/ContextCenterClassBase';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import PermissionPlaceholder from '../../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import SomethingWentWrongPlaceholder from '../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import { useReviewAgent } from '../../../components/discovery/context-center/ArticlePage/useReviewAgent';
import { useArticlesScope } from '../../../components/discovery/context-center/ArticlesList/useArticlesScope';
import ArticleDomain from '../../../components/discovery/context-center/NewArticle/ArticleDomain';
import ArticleImports from '../../../components/discovery/context-center/NewArticle/ArticleImports';
import ArticleTemplates from '../../../components/discovery/context-center/NewArticle/ArticleTemplates';
import DescribeArticle from '../../../components/discovery/context-center/NewArticle/DescribeArticle';
import { readImportedFile } from '../../../components/discovery/context-center/NewArticle/importFile.utils';
import { NEW_ARTICLE_STYLES } from '../../../components/discovery/context-center/NewArticle/NewArticle.styles';
import { ArticleTemplate } from '../../../components/discovery/context-center/NewArticle/NewArticle.types';
import { useStartArticle } from '../../../components/discovery/context-center/NewArticle/useStartArticle';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { EntityReference } from '../../../generated/entity/type';
import { useDomainStore } from '../../../hooks/useDomainStore';
import { PagePlacement } from '../../../interface/knowledge-center.interface';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { showInfoToast } from '../../../utils/ToastUtils';

/** Where an article starts in AI mode: described to an agent, from a template or from a file. */
const ContextCenterNewArticlePage: FC = () => {
  const { t } = useTranslation();
  const agent = useReviewAgent();
  const { permissions } = usePermissionProvider();
  const { canCreate } = getDerivedPermissionFlags(
    permissions?.[ResourceEntity.KNOWLEDGE_PAGE] ?? DEFAULT_ENTITY_PERMISSION
  );
  const {
    isMissing,
    page: container,
    placement,
    retry,
    scope,
  } = useArticlesScope();
  const [ownDomain, setOwnDomain] = useState<EntityReference | undefined>(
    () => {
      const { activeDomainEntityRef, userDomains } = useDomainStore.getState();

      return activeDomainEntityRef ?? userDomains[0];
    }
  );
  const isUnderPage = Boolean(scope.parent);
  const domain = isUnderPage ? container?.domains?.[0] : ownDomain;
  const articlePlacement = useMemo<PagePlacement>(
    () =>
      isUnderPage || !ownDomain?.fullyQualifiedName
        ? placement
        : { domains: [ownDomain.fullyQualifiedName] },
    [isUnderPage, ownDomain, placement]
  );
  const { isStarting, start } = useStartArticle(articlePlacement);
  // Until the page above is known, the article would land at the top instead of under it.
  const isDisabled = isStarting || (isUnderPage && !container);

  const startFromTemplate = ({ content }: ArticleTemplate) =>
    void start(
      content
        ? async () => ({ text: t(content), format: 'markdown' as const })
        : undefined
    );

  const startFromFile = (file: File) =>
    void start(async () => {
      const imported = await readImportedFile(file);
      if (imported.omittedPictures > 0) {
        showInfoToast(
          t('message.pictures-left-out', { count: imported.omittedPictures })
        );
      }

      return imported;
    });

  if (!canCreate) {
    return (
      <main className="tw:relative tw:h-full">
        <PermissionPlaceholder />
      </main>
    );
  }

  if (isMissing) {
    return (
      <main className={NEW_ARTICLE_STYLES.page}>
        <DocumentTitle title={t('label.start-an-article')} />
        <div className={NEW_ARTICLE_STYLES.content}>
          <MissingFolder
            listLabel={t('label.view-all-article-plural')}
            listPath={contextCenterClassBase.getArticlesListPath()}
          />
        </div>
      </main>
    );
  }

  if (retry) {
    return (
      <main className="tw:relative tw:h-full">
        <SomethingWentWrongPlaceholder onReload={retry} />
      </main>
    );
  }

  return (
    <main className={NEW_ARTICLE_STYLES.page} data-testid="new-article-page">
      <DocumentTitle title={t('label.start-an-article')} />
      <div className={NEW_ARTICLE_STYLES.content}>
        <h1 className={NEW_ARTICLE_STYLES.title}>
          {t('label.start-an-article')}
        </h1>
        <ArticleDomain
          domain={domain}
          isFixed={isUnderPage}
          onChange={setOwnDomain}
        />
        {agent && <DescribeArticle isDisabled={isDisabled} onStart={start} />}
        <h2 className={NEW_ARTICLE_STYLES.heading}>
          {t('label.start-from-a-template')}
        </h2>
        <ArticleTemplates isDisabled={isDisabled} onPick={startFromTemplate} />
        <h2 className={NEW_ARTICLE_STYLES.heading}>{t('label.import')}</h2>
        <ArticleImports isDisabled={isDisabled} onFile={startFromFile} />
      </div>
    </main>
  );
};

export default ContextCenterNewArticlePage;
