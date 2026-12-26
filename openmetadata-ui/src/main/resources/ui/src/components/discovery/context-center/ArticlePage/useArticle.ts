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

import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { debounce } from 'lodash';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  getKnowledgePageFields,
  KNOWLEDGE_PAGE_FIELDS,
} from '../../../../constants/KnowledgeCenter.constant';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Include } from '../../../../generated/type/include';
import { useEntityPermissions } from '../../../../hooks/useEntityPermissions/useEntityPermissions';
import {
  KnowledgePage,
  PageType,
} from '../../../../interface/knowledge-center.interface';
import {
  getKnowledgePageByFqn,
  patchKnowledgePage,
} from '../../../../rest/knowledgeCenterAPI';
import { isMissingOrClosed } from '../../../../utils/APIUtils';
import { isFolderPage } from '../../../../utils/ContextCenterMenuUtils';
import { addToKnowledgeCenterRecentViewed } from '../../../../utils/KnowledgePageUtils';
import { getDerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { getEncodedFqn } from '../../../../utils/StringUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { ArticleChange } from './ArticlePage.types';

const TITLE_SAVE_DELAY_MS = 800;
// An archived article still opens, to be read once more or restored.
const READ = {
  fields: getKnowledgePageFields([
    KNOWLEDGE_PAGE_FIELDS.CERTIFICATION,
    KNOWLEDGE_PAGE_FIELDS.PARENT,
    KNOWLEDGE_PAGE_FIELDS.EXTENSION,
  ]),
  include: Include.All,
};

interface UseArticleOptions {
  fqn: string;
  onFolderOpened: (folderFqn: string) => void;
  /** Called after the title is saved, so lists that show it can reload. */
  onTitleSaved: () => void;
}

/** Loads an article and saves its title. The text is drafted separately, by useArticleDraft. */
export const useArticle = ({
  fqn,
  onFolderOpened,
  onTitleSaved,
}: UseArticleOptions) => {
  const [article, setArticle] = useState<KnowledgePage>();
  const [title, setTitle] = useState('');
  /** Why there is no article; a failed load can be tried again. */
  const [problem, setProblem] = useState<'failed' | 'missing'>();
  const [attempt, setAttempt] = useState(0);
  const {
    permissions,
    isLoading: isPermissionLoading,
    error: permissionError,
    refresh: refreshPermissions,
    hasViewAccess,
    canEditAll,
    canEditDescription,
    canEditDisplayName,
    canCreate,
    canDelete,
    canComment,
    canSuggest,
  } = useEntityPermissions(ResourceEntity.KNOWLEDGE_PAGE, fqn, {
    deleted: Boolean(article?.deleted),
  });

  useEffect(() => {
    let isCurrent = true;
    const load = async () => {
      try {
        const page = await getKnowledgePageByFqn(getEncodedFqn(fqn), READ);
        if (!isCurrent) {
          return;
        }
        if (isFolderPage(page)) {
          onFolderOpened(page.fullyQualifiedName);
        } else {
          setArticle(page);
          setTitle(page.displayName ?? '');
          addToKnowledgeCenterRecentViewed({ ...page, timestamp: 0 });
        }
      } catch (error) {
        if (isCurrent) {
          setProblem(isMissingOrClosed(error) ? 'missing' : 'failed');
          showErrorToast(error as AxiosError);
        }
      }
    };
    setArticle(undefined);
    setProblem(undefined);
    if (hasViewAccess) {
      void load();
    }

    return () => {
      isCurrent = false;
    };
  }, [attempt, fqn, hasViewAccess, onFolderOpened]);

  const retry = useCallback(() => setAttempt((count) => count + 1), []);

  const reload = useCallback(async (): Promise<KnowledgePage | undefined> => {
    let latest: KnowledgePage | undefined;
    try {
      latest = await getKnowledgePageByFqn(getEncodedFqn(fqn), READ);
      setArticle(latest);
    } catch (error) {
      showErrorToast(error as AxiosError);
    }

    return latest;
  }, [fqn]);

  /** For when what this person may do with it changed: its owners, its state or their role. */
  const reloadWithRights = useCallback(async () => {
    await Promise.all([refreshPermissions(), reload()]);
  }, [refreshPermissions, reload]);

  const changeArticle = useCallback<ArticleChange>(
    (articleId, change) =>
      setArticle((previous) =>
        previous?.id === articleId
          ? { ...previous, ...change(previous) }
          : previous
      ),
    []
  );

  const saveTitle = useMemo(
    () =>
      debounce(async (page: KnowledgePage, displayName: string) => {
        try {
          // Always sent: the title the page shows may differ from one that is still on its way.
          const saved = await patchKnowledgePage(
            page.id,
            compare({}, { displayName })
          );
          changeArticle(saved.id, () => ({
            displayName: saved.displayName,
            version: saved.version,
          }));
          onTitleSaved();
        } catch (error) {
          showErrorToast(error as AxiosError);
        }
      }, TITLE_SAVE_DELAY_MS),
    [changeArticle, onTitleSaved]
  );

  // A title typed just before leaving is still saved.
  useEffect(() => () => void saveTitle.flush(), [saveTitle, fqn]);

  const changeTitle = useCallback(
    (next: string) => {
      setTitle(next);
      if (article) {
        void saveTitle(article, next);
      }
    },
    [article, saveTitle]
  );

  const isQuickLink = article?.pageType === PageType.QUICK_LINK;

  return {
    article: isQuickLink ? undefined : article,
    /** What the name belongs to when it is a quick link, which has no text to edit. */
    quickLink: isQuickLink ? article : undefined,
    title,
    changeArticle,
    changeTitle,
    reload,
    reloadWithRights,
    retry,
    isMissing: problem === 'missing',
    hasLoadFailed: problem === 'failed',
    isBlocked: !isPermissionLoading && !hasViewAccess,
    isRefused: !permissionError,
    canEditText: canEditDescription,
    // Whoever may create articles publishes; the server checks the same.
    canPublish: canEditDescription && canCreate,
    canEditStatus: canEditAll,
    canEditTitle: canEditDisplayName,
    canDelete,
    canComment,
    canSuggest,
    // An archived article can be edited by nobody, so its restore asks for the right itself.
    canRestore: getDerivedPermissionFlags(permissions, false).canEditAll,
  };
};
