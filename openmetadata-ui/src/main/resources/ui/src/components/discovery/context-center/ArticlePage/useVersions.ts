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
import type { Editor } from '@tiptap/core';
import { useQuery } from '@tanstack/react-query';
import { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { getKnowledgePageVersionsList } from '../../../../rest/knowledgeCenterAPI';
import { showSuccessToast } from '../../../../utils/ToastUtils';
import { replaceDocument } from './replaceDocument.utils';
import { ArticleVersion, readVersions, toDocument } from './versions.utils';

/** What the marks in an older text show. */
export type VersionCompare = 'now' | 'previous';

const NO_VERSIONS: ArticleVersion[] = [];

/** The versions of an article, and the one being read instead of the current text. */
export const useVersions = (
  { id, version }: KnowledgePage,
  editor: Editor | null,
  isOpen: boolean
) => {
  const { t } = useTranslation();
  const [viewed, setViewed] = useState<ArticleVersion>();
  const [compare, setCompare] = useState<VersionCompare>('previous');
  const { data: versions = NO_VERSIONS, isError } = useQuery({
    queryKey: ['articleVersions', id, version],
    queryFn: async () => readVersions(await getKnowledgePageVersionsList(id)),
    enabled: isOpen,
  });

  const showNow = useCallback(() => setViewed(undefined), []);

  /** Makes the text on screen the draft. The versions stay as they are. */
  const restore = useCallback(() => {
    if (editor && viewed) {
      replaceDocument(editor, toDocument(editor.schema, viewed.text));
      setViewed(undefined);
      showSuccessToast(
        t('message.version-is-now-your-draft', { version: viewed.version })
      );
    }
  }, [editor, t, viewed]);

  return {
    versions,
    isError,
    viewed: isOpen ? viewed : undefined,
    compare,
    setCompare,
    view: setViewed,
    showNow,
    restore,
  };
};
