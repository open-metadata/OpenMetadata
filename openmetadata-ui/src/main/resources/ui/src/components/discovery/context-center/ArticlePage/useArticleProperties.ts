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
import { useCallback, useState } from 'react';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Operation } from '../../../../generated/entity/policies/policy';
import { useEntityPermissions } from '../../../../hooks/useEntityPermissions/useEntityPermissions';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { patchKnowledgePage } from '../../../../rest/knowledgeCenterAPI';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { ArticleChange } from './ArticlePage.types';
import {
  ArticlePropertyChange,
  getPropertiesPatch,
  readProperties,
} from './articleProperties.utils';

/** Which properties of an article this person may set, and how one is saved. */
export const useArticleProperties = (
  article: KnowledgePage,
  onArticleChange: ArticleChange
) => {
  const [isSaving, setIsSaving] = useState(false);
  const {
    can,
    canEditAll,
    canEditDomains,
    canEditGlossaryTerms,
    canEditOwners,
    canEditTags,
    canEditTier,
  } = useEntityPermissions(
    ResourceEntity.KNOWLEDGE_PAGE,
    article.fullyQualifiedName,
    { deleted: Boolean(article.deleted) }
  );

  const save = useCallback(
    async (change: ArticlePropertyChange) => {
      const patch = getPropertiesPatch(article, change);
      if (patch.length === 0) {
        return;
      }
      setIsSaving(true);
      try {
        const saved = await patchKnowledgePage(article.id, patch);
        onArticleChange(article.id, () => ({
          ...readProperties(saved),
          version: saved.version,
        }));
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsSaving(false);
      }
    },
    [article, onArticleChange]
  );

  return {
    isSaving,
    save,
    rights: {
      certification: can(Operation.EditCertification),
      dataAssets: canEditAll,
      dataProducts: canEditAll,
      domains: canEditDomains,
      owners: canEditOwners,
      reviewers: can(Operation.EditReviewers),
      tags: canEditTags,
      terms: canEditGlossaryTerms,
      tier: canEditTier,
    },
  };
};
