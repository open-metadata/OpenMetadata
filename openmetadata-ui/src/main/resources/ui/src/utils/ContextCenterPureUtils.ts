/*
 *  Copyright 2025 Collate.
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

import { AxiosError } from 'axios';
import cryptoRandomString from 'crypto-random-string-with-promisify-polyfill';
import { Operation } from 'fast-json-patch';
import { isNull, isUndefined, noop } from 'lodash';
import { MemorySortBy } from '../components/ContextCenter/MemoriesView/MemoriesView.interface';
import type { QuickLinkFormModalFormData } from '../components/KnowledgeCenter/QuickLinkFormModal/QuickLinkFormModal';
import { CREATE_PAGE_HASH } from '../constants/constants';
import { EntityType } from '../enums/entity.enum';
import type { Asset } from '../generated/attachments/asset';
import { AssetType } from '../generated/attachments/asset';
import type {
  ContextMemory,
  ContextMemoryStatus,
} from '../generated/entity/context/contextMemory';
import type { ContextFile } from '../generated/entity/data/contextFile';
import { useContextCenterMenuStore } from '../hooks/useContextCenterMenuStore';
import { ListParams } from '../interface/API.interface';
import type {
  CreateKnowledgePage,
  KnowledgePage,
  PagePlacement,
  QuickLink,
} from '../interface/knowledge-center.interface';
import { PageType } from '../interface/knowledge-center.interface';
import { queryClient } from '../queryClient';
import { downloadDriveFile, listAssetsByFqn } from '../rest/assetAPI';
import { getContentDraft, saveContentDraft } from '../rest/contentDraftAPI';
import {
  deleteKnowledgePage,
  postKnowledgePage,
} from '../rest/knowledgeCenterAPI';
import contextCenterClassBase from './ContextCenterClassBase';
import {
  CONTEXT_CENTER_ARCHIVE_COUNT_QUERY_KEY,
  CONTEXT_CENTER_ARTICLES_COUNT_QUERY_KEY,
  CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
} from './ContextCenterQueryKeys';
import EntityLink from './EntityLink';
import { getEntityName } from './EntityNameUtils';
import { showErrorToast } from './ToastUtils';

export const CONTEXT_CENTER_DOCUMENTS_FQN = 'contextCenter.documents';

export const CONTEXT_CENTER_DOCUMENTS_ENTITY_LINK = EntityLink.getEntityLink(
  EntityType.KNOWLEDGE_PAGE,
  CONTEXT_CENTER_DOCUMENTS_FQN
);

export const getContextCenterHeaderPresentation = (isAiMode: boolean) => ({
  // OSS does not override the extension hooks, so AI mode itself must opt into
  // the same embedded header treatment used by downstream applications.
  breadcrumbInsideCard:
    isAiMode || contextCenterClassBase.isBreadcrumbInsideCard(),
  isEmbedded: isAiMode || contextCenterClassBase.isEmbeddedMode(),
});

export const formatBytes = (bytes?: number): string => {
  if (isUndefined(bytes) || isNull(bytes)) {
    return '';
  }
  if (bytes < 1024) {
    return `${bytes} B`;
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KB`;
  }

  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
};

interface KnowledgePageArticleItem {
  description: string;
  href?: string;
  id: string;
  lastEditedAt: number;
  tags: { label: string }[];
  title: string;
}

export const knowledgePageToArticleItem = (
  data: {
    id: string;
    displayName?: string;
    description?: string;
    updatedAt: number;
    tags?: { tagFQN: string }[];
    fullyQualifiedName?: string;
    pageType?: PageType;
    page?: QuickLink | unknown;
  },
  untitledLabel: string
): KnowledgePageArticleItem => {
  let href: string | undefined;
  if (data.pageType === PageType.QUICK_LINK) {
    href = (data.page as QuickLink)?.url;
  } else if (data.fullyQualifiedName) {
    href = contextCenterClassBase.getArticlePath(data.fullyQualifiedName);
  }

  return {
    description: data.description ?? '',
    href,
    id: data.id,
    lastEditedAt: data.updatedAt,
    tags: (data.tags ?? []).map((tag) => ({
      label: tag.tagFQN.split('.').pop() ?? tag.tagFQN,
    })),
    title: getEntityName(data) || untitledLabel,
  };
};

export const fetchContextCenterDocuments = async (
  params?: ListParams
): Promise<Asset[]> => {
  return listAssetsByFqn(
    CONTEXT_CENTER_DOCUMENTS_FQN,
    AssetType.External,
    params
  );
};

export const refreshArticleCountAndMenu = () => {
  queryClient.invalidateQueries({
    queryKey: CONTEXT_CENTER_ARTICLES_COUNT_QUERY_KEY,
  });
  queryClient.invalidateQueries({
    queryKey: CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
  });
  queryClient.invalidateQueries({
    queryKey: CONTEXT_CENTER_ARCHIVE_COUNT_QUERY_KEY,
  });
};

const createPageName = (type: PageType) =>
  `${type}_${cryptoRandomString({ length: 8, type: 'alphanumeric' })}`;

/** Who owns a page and the domains it is in, leaving out what its folder gives it. */
export const getOwnersAndDomains = ({
  owners = [],
  domains = [],
}: Pick<KnowledgePage, 'domains' | 'owners'>): string[] =>
  [...owners, ...domains]
    .filter(({ inherited }) => !inherited)
    .map(({ id }) => id)
    .sort();

interface ArticleStart {
  title?: string;
  /** Saved as a draft: nobody has published it yet. */
  content?: string;
  placement?: PagePlacement;
}

const saveFirstDraft = async (id: string, content: string) => {
  const { base } = await getContentDraft(EntityType.KNOWLEDGE_PAGE, id);
  await saveContentDraft(EntityType.KNOWLEDGE_PAGE, id, { base, content });
};

/** Creates an article that belongs to the person, with the text it starts with, and opens it. */
export const startArticle = async (
  userId: string,
  navigate: (to: { hash: string; pathname: string }) => void,
  { title = '', content, placement }: ArticleStart
): Promise<void> => {
  const data: CreateKnowledgePage = {
    description: '',
    displayName: title,
    name: createPageName(PageType.ARTICLE),
    owners: [{ id: userId, type: 'user' }],
    page: { publicationDate: new Date(), relatedArticles: [] },
    pageType: PageType.ARTICLE,
    ...placement,
  };
  const article = await postKnowledgePage(data);
  const { id, fullyQualifiedName: fqn } = article;
  if (content) {
    try {
      await saveFirstDraft(id, content);
    } catch (error) {
      // Without its text the article is not what was asked for, and trying again makes a new one.
      await deleteKnowledgePage(id, false, true).catch(noop);

      throw error;
    }
  }
  useContextCenterMenuStore.getState().setNewArticle({
    id,
    fqn,
    ownersAndDomains: getOwnersAndDomains(article),
  });
  refreshArticleCountAndMenu();
  navigate({
    hash: CREATE_PAGE_HASH,
    pathname: contextCenterClassBase.getArticlePath(fqn),
  });
};

export const createArticleKnowledgePage = async (
  userId: string,
  navigate: (to: { hash: string; pathname: string }) => void,
  onResourceLimit?: () => void,
  placement: PagePlacement = {}
): Promise<void> => {
  try {
    await startArticle(userId, navigate, { placement });
    onResourceLimit?.();
  } catch (error) {
    showErrorToast(error as AxiosError);
  }
};

/**
 * Creates a folder page: it only holds other pages, so it has no body. What a person calls it is
 * its display name, since the name is part of the address of everything in it. Throws on failure.
 */
export const createFolderKnowledgePage = async (
  displayName: string,
  userId: string,
  placement: PagePlacement = {}
): Promise<KnowledgePage> => {
  const folder = await postKnowledgePage({
    name: createPageName(PageType.FOLDER),
    displayName,
    owners: [{ id: userId, type: 'user' }],
    page: {},
    pageType: PageType.FOLDER,
    ...placement,
  });
  refreshArticleCountAndMenu();

  return folder;
};

/** Creates a quick link from its form. Throws on failure. */
export const createQuickLinkKnowledgePage = async (
  formData: QuickLinkFormModalFormData,
  userId?: string,
  placement: PagePlacement = {}
): Promise<KnowledgePage> => {
  const quickLink = await postKnowledgePage({
    name: createPageName(PageType.QUICK_LINK),
    displayName: formData.displayName ?? '',
    description: formData.description,
    owners: userId ? [{ id: userId, type: 'user' }] : [],
    page: { url: formData.url },
    pageType: PageType.QUICK_LINK,
    relatedEntities: formData.relatedEntities,
    tags: [...(formData.tags ?? []), ...(formData.glossaryTerms ?? [])],
    ...placement,
  });
  refreshArticleCountAndMenu();

  return quickLink;
};

const DOWNLOAD_URL_REVOKE_DELAY_MS = 1000;

export const downloadBlob = (blob: Blob, fileName: string) => {
  const safeBlob = new Blob([blob], { type: 'application/octet-stream' });
  const url = URL.createObjectURL(safeBlob);
  const element = document.createElement('a');

  try {
    element.href = url;
    element.download = fileName;
    document.body.appendChild(element);
    element.click();
  } finally {
    element.remove();
    setTimeout(() => URL.revokeObjectURL(url), DOWNLOAD_URL_REVOKE_DELAY_MS);
  }
};

export const handleAssetDownload = async (file: ContextFile) => {
  try {
    const blob = await downloadDriveFile(file.id);
    downloadBlob(blob, file.displayName ?? file.name);
  } catch (err) {
    showErrorToast(err as AxiosError);
  }
};

/**
 * How often a memory was cited and when last: the answers it was applied to once a recount has
 * stamped its outcomes, otherwise the retrieval usage it recorded before outcomes existed.
 */
export const getMemoryCitations = (
  memory: ContextMemory
): { count?: number; lastAt?: number } => {
  const { outcomes } = memory;

  return outcomes?.countedAt === undefined
    ? { count: memory.usageCount, lastAt: memory.lastUsedAt }
    : { count: outcomes.appliedCount ?? 0, lastAt: outcomes.lastAppliedAt };
};

/**
 * The JSON patch that moves a memory to another stage, refused unless the memory is still the one
 * its reader saw: an edit or review meanwhile makes the decision fail instead of overwriting it.
 */
export const getMemoryStatusPatch = (
  memory: ContextMemory,
  status: ContextMemoryStatus
): Operation[] => [
  { op: 'test', path: '/updatedAt', value: memory.updatedAt },
  { op: 'replace', path: '/entityStatus', value: status },
];

export const getSortConfig = (
  sortBy: MemorySortBy
): {
  sortBy: 'updatedAt' | 'appliedCount' | 'usageCount' | 'updatedBy';
  sortOrder: 'asc' | 'desc';
} => {
  if (sortBy === 'usage') {
    return { sortBy: 'appliedCount', sortOrder: 'desc' };
  }
  if (sortBy === 'updatedBy') {
    return { sortBy: 'updatedBy', sortOrder: 'asc' };
  }

  return { sortBy: 'updatedAt', sortOrder: 'desc' };
};

export const getFilterTabClassName = ({
  isSelected,
}: {
  isSelected: boolean;
}): string =>
  `tw:rounded-md tw:border tw:px-3 tw:py-2 tw:text-sm tw:font-medium tw:cursor-pointer ${
    isSelected
      ? 'tw:border-utility-brand-100 tw:bg-brand-primary tw:text-brand-secondary'
      : 'tw:border-primary tw:bg-surface tw:text-secondary'
  }`;
