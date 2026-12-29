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
import { ButtonUtility } from '@openmetadata/ui-core-components';
import {
  ArrowUpRight,
  Article,
  File04,
  QuickLink as QuickLinkIcon,
} from '@openmetadata/ui-core-components/icons';
import { map } from 'lodash';
import { FC, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import Loader from '../../../components/common/Loader/Loader';
import WidgetCard from '../../../components/common/WidgetCard/WidgetCard';
import { useGenericContext } from '../../../components/Customization/GenericProvider/GenericContext';
import { PAGE_SIZE, ROUTES } from '../../../constants/constants';
import { QUICK_LINK_ANCHOR_PROPS } from '../../../constants/KnowledgeCenter.constant';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import {
  OperationPermission,
  ResourceEntity,
} from '../../../context/PermissionProvider/PermissionProvider.interface';
import { DetailPageWidgetKeys } from '../../../enums/CustomizeDetailPage.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { ContextFile } from '../../../generated/entity/data/contextFile';
import { Paging } from '../../../generated/type/paging';
import {
  KnowledgePage,
  PageType,
  QuickLink,
} from '../../../interface/knowledge-center.interface';
import {
  addContextFileRelatedEntities,
  listContextFiles,
  removeContextFileRelatedEntities,
} from '../../../rest/assetAPI';
import {
  addKnowledgePageUsage,
  getListKnowledgePages,
  removeKnowledgePageUsage,
} from '../../../rest/knowledgeCenterAPI';
import contextCenterClassBase from '../../../utils/ContextCenterClassBase';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getSafeHttpUrl } from '../../../utils/StringUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import ContextEntryRow from './ContextEntryRow';
import ContextLinkPicker from './ContextLinkPicker';
import {
  canLinkContextToEntity,
  canLinkDocumentsToEntity,
  getLinkChanges,
} from './KnowledgePages.utils';

const getPageIcon = (pageType?: PageType) =>
  pageType === PageType.QUICK_LINK ? (
    <QuickLinkIcon size={16} />
  ) : (
    <Article size={16} />
  );

const DOCUMENT_ENTRY_ICON = (
  <File04 className="tw:align-middle" data-testid="document-icon" size={16} />
);

const getPageEntryIcon = (pageType?: PageType) =>
  pageType === PageType.QUICK_LINK ? (
    <QuickLinkIcon
      className="tw:align-middle"
      data-testid="link-icon"
      size={16}
    />
  ) : (
    <Article className="tw:align-middle" data-testid="article-icon" size={16} />
  );

// A quick link opens its URL in a new tab; an article opens in place.
const getPageEntryLink = (page: KnowledgePage) =>
  page.pageType === PageType.QUICK_LINK
    ? {
        to: getSafeHttpUrl((page.page as QuickLink).url) ?? '#',
        ...QUICK_LINK_ANCHOR_PROPS,
      }
    : {
        to: {
          pathname: contextCenterClassBase.getArticlePath(
            page.fullyQualifiedName
          ),
        },
      };

const toArticleNode = (page: KnowledgePage) => ({
  id: page.id,
  label: getEntityName(page),
  value: page.id,
  data: page,
  isLeaf: true,
  icon: getPageIcon(page.pageType),
});

const toDocumentNode = (file: ContextFile) => ({
  id: file.id,
  label: getEntityName(file),
  value: file.id,
  data: file,
  isLeaf: true,
  icon: <File04 size={16} />,
});

/** Rejected link requests are reported one by one; the rest still apply. */
const settleLinkRequests = async (requests: Promise<unknown>[]) => {
  const results = await Promise.allSettled(requests);
  results.forEach((result) => {
    if (result.status === 'rejected') {
      showErrorToast(result.reason);
    }
  });
};

export interface KnowledgePagesProps {
  title?: string;
  entityId?: string;
  entityType?: string;
  entityPermissions?: OperationPermission;
  deleted?: boolean;
}

const useArticleEntity = (props: KnowledgePagesProps) => {
  const context = useGenericContext<{ id: string; deleted?: boolean }>();
  const entityId = props.entityId ?? context.data?.id ?? '';
  const entityType = props.entityType ?? context.type;
  const deleted = props.deleted ?? context.data?.deleted;
  const permissions = props.entityPermissions ?? context.permissions;
  const { filterWidgets } = context;

  return { entityId, entityType, deleted, permissions, filterWidgets };
};

const KnowledgePages: FC<KnowledgePagesProps> = ({ title, ...entityProps }) => {
  const { t } = useTranslation();
  const [isLoading, setIsLoading] = useState<boolean>(true);
  const [knowledgePages, setKnowledgePages] = useState<KnowledgePage[]>([]);
  const [documents, setDocuments] = useState<ContextFile[]>([]);
  const [paging, setPaging] = useState<Paging>({ total: 0 });
  const [hasLoadError, setHasLoadError] = useState(false);
  const [hasDocumentLoadError, setHasDocumentLoadError] = useState(false);
  const { entityId, entityType, deleted, permissions, filterWidgets } =
    useArticleEntity(entityProps);
  const { permissions: resourcePermissions } = usePermissionProvider();
  // No picker over a list that failed to load: diffing against it would relink what is there.
  const canLinkArticles =
    !hasLoadError &&
    canLinkContextToEntity({
      entityType,
      entityPermissions: permissions,
      contextPermissions: resourcePermissions?.[ResourceEntity.KNOWLEDGE_PAGE],
      deleted,
    });
  const canLinkDocuments = canLinkDocumentsToEntity({
    entityType,
    entityPermissions: permissions,
    contextPermissions: resourcePermissions?.[ResourceEntity.CONTEXT_FILE],
    deleted,
    hasLoadError: hasDocumentLoadError,
  });

  // A refresh after linking updates the card in place instead of swapping it for the loader.
  const fetchLinkedItems = useCallback(
    async (showLoader = true) => {
      setIsLoading(showLoader);
      const [pagesResult, documentsResult] = await Promise.allSettled([
        getListKnowledgePages({ entityId, entityType }),
        // The card shows names only, so it skips the per-row fields the Documents list reads.
        listContextFiles({
          relatedEntityId: entityId,
          limit: PAGE_SIZE,
          fields: '',
        }),
      ]);
      // No toast: the widget hides what failed instead of offering links over an unknown list.
      setKnowledgePages(
        pagesResult.status === 'fulfilled' ? pagesResult.value.data : []
      );
      setPaging(
        pagesResult.status === 'fulfilled'
          ? pagesResult.value.paging
          : { total: 0 }
      );
      setHasLoadError(pagesResult.status === 'rejected');
      setDocuments(
        documentsResult.status === 'fulfilled' ? documentsResult.value.data : []
      );
      setHasDocumentLoadError(documentsResult.status === 'rejected');
      setIsLoading(false);
    },
    [entityId, entityType]
  );

  useEffect(() => {
    if (entityId && entityType) {
      fetchLinkedItems();
    } else {
      setIsLoading(false);
    }
  }, [entityId, entityType, fetchLinkedItems]);

  const entityRef = useMemo(
    () => ({ id: entityId, type: entityType }),
    [entityId, entityType]
  );

  // Diff only against the listed items: links beyond the first page are never touched.
  const handleArticleLinkUpdate = useCallback(
    async (selectedIds: Set<string>) => {
      const { toLink, toUnlink } = getLinkChanges(
        knowledgePages.map((page) => page.id),
        selectedIds
      );
      await settleLinkRequests([
        // eslint-disable-next-line openmetadata-imports/no-api-calls-in-iteration -- no bulk link endpoint
        ...toLink.map((id) => addKnowledgePageUsage(id, [entityRef])),
        // eslint-disable-next-line openmetadata-imports/no-api-calls-in-iteration -- no bulk link endpoint
        ...toUnlink.map((id) => removeKnowledgePageUsage(id, [entityRef])),
      ]);
      await fetchLinkedItems(false);
    },
    [knowledgePages, entityRef, fetchLinkedItems]
  );

  const handleDocumentLinkUpdate = useCallback(
    async (selectedIds: Set<string>) => {
      const { toLink, toUnlink } = getLinkChanges(
        documents.map((file) => file.id),
        selectedIds
      );
      await settleLinkRequests([
        // eslint-disable-next-line openmetadata-imports/no-api-calls-in-iteration -- no bulk link endpoint
        ...toLink.map((id) => addContextFileRelatedEntities(id, [entityRef])),
        ...toUnlink.map((id) =>
          // eslint-disable-next-line openmetadata-imports/no-api-calls-in-iteration -- no bulk link endpoint
          removeContextFileRelatedEntities(id, [entityRef])
        ),
      ]);
      await fetchLinkedItems(false);
    },
    [documents, entityRef, fetchLinkedItems]
  );

  const articleNodes = useMemo(
    () => knowledgePages.map(toArticleNode),
    [knowledgePages]
  );
  const documentNodes = useMemo(
    () => documents.map(toDocumentNode),
    [documents]
  );

  const pickers = (
    <>
      {canLinkArticles && (
        <ContextLinkPicker<KnowledgePage>
          dataTestId="article-picker"
          entityLabel={t('label.article-plural')}
          popoverClassName="article-picker-popover"
          searchIndex={SearchIndex.KNOWLEDGE_PAGE_INDEX}
          toNode={toArticleNode}
          triggerDataTestId="edit-linked-articles"
          value={articleNodes}
          onChange={handleArticleLinkUpdate}
        />
      )}
      {canLinkDocuments && (
        <ContextLinkPicker<ContextFile>
          dataTestId="document-picker"
          entityLabel={t('label.document-plural')}
          popoverClassName="document-picker-popover"
          searchIndex={SearchIndex.DRIVE_FILE}
          toNode={toDocumentNode}
          triggerDataTestId="edit-linked-documents"
          value={documentNodes}
          onChange={handleDocumentLinkUpdate}
        />
      )}
    </>
  );

  // Same right-aligned icon action the Custom Properties widget uses, so the title keeps its room.
  const viewAllAction = paging?.total > PAGE_SIZE && (
    <ButtonUtility
      data-testid="view-all-data-asset-related-articles"
      href={`${ROUTES.CONTEXT_CENTER_FILTER}?entityId=${entityId}&entityType=${entityType}`}
      icon={ArrowUpRight}
      size="sm"
      tooltip={t('label.view-all')}
    />
  );

  const linkedCount = knowledgePages.length + documents.length;

  const content = (
    <div
      className="entity-list-body article-list"
      data-testid="knowledge-pages">
      {map(knowledgePages, (knowledgePage, index) => (
        <ContextEntryRow
          dataTestId="article-entry"
          icon={getPageEntryIcon(knowledgePage.pageType)}
          isLast={linkedCount - 1 === index}
          key={knowledgePage.id}
          label={getEntityName(knowledgePage)}
          linkDataTestId="page-link"
          {...getPageEntryLink(knowledgePage)}
        />
      ))}
      {map(documents, (file, index) => (
        <ContextEntryRow
          dataTestId="document-entry"
          icon={DOCUMENT_ENTRY_ICON}
          isLast={linkedCount - 1 === knowledgePages.length + index}
          key={file.id}
          label={getEntityName(file)}
          linkDataTestId="document-link"
          to={contextCenterClassBase.getDocumentPath(file.id)}
        />
      ))}
    </div>
  );

  // Each list hides on its own when it fails, so the card goes only when nothing is left to show.
  const hideWidget = linkedCount === 0 && !canLinkArticles && !canLinkDocuments;

  useEffect(() => {
    if (!isLoading && hideWidget) {
      filterWidgets?.([DetailPageWidgetKeys.KNOWLEDGE_ARTICLE]);
    }
  }, [isLoading, hideWidget, filterWidgets]);

  if (isLoading) {
    return <Loader />;
  }

  if (hideWidget) {
    return null;
  }

  return (
    <WidgetCard
      dataTestId="knowledge-center"
      headerActions={viewAllAction}
      headerExtra={pickers}
      isExpandDisabled={linkedCount === 0}
      title={title ?? t('label.context-center')}>
      {content}
    </WidgetCard>
  );
};

export default KnowledgePages;
