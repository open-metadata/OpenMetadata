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
import { AxiosError } from 'axios';
import { useCallback, useEffect, useMemo } from 'react';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import {
  getBusinessProcessDocument,
  getBusinessProcessDraft,
  getBusinessProcessLinks,
} from '../../../../rest/businessProcessAPI';
import { showErrorToast } from '../../../../utils/ToastUtils';

const isNotFound = (error: unknown) =>
  (error as AxiosError | null)?.response?.status === 404;

/**
 * What the designer opens on: the draft for people who can edit, the published document for
 * everyone else, with the links of that same version. An editor waits for the draft's links as the
 * server holds them now, never the ones cached from an earlier visit, which another editor may have
 * changed since.
 */
export const useBusinessProcessSource = (
  { id, document }: Pick<BusinessProcess, 'id' | 'document'>,
  canEdit: boolean,
  generation: number
) => {
  const publishedSha = document?.sha256;
  const linksKey = useMemo(
    () => ['businessProcessLinks', id, canEdit, generation],
    [canEdit, generation, id]
  );
  const draftQuery = useQuery({
    queryKey: ['businessProcessDraft', id, generation],
    queryFn: () => getBusinessProcessDraft(id),
    enabled: canEdit,
    gcTime: 0,
    retry: false,
    staleTime: Infinity,
  });
  const documentQuery = useQuery({
    queryKey: ['businessProcessDocument', id, publishedSha],
    queryFn: () => getBusinessProcessDocument(id),
    enabled: !canEdit && Boolean(publishedSha),
  });
  const linksQuery = useQuery({
    queryKey: linksKey,
    queryFn: () => getBusinessProcessLinks(id, canEdit ? 'draft' : 'published'),
    ...(canEdit && { gcTime: 0 }),
  });

  useEffect(() => {
    if (draftQuery.error && !isNotFound(draftQuery.error)) {
      showErrorToast(draftQuery.error as AxiosError);
    }
  }, [draftQuery.error]);

  const hasContent = canEdit
    ? draftQuery.data !== undefined
    : Boolean(publishedSha);
  const isLoading = canEdit
    ? draftQuery.isLoading || linksQuery.isLoading
    : Boolean(publishedSha) && documentQuery.isLoading;
  const { refetch: refetchLinks } = linksQuery;
  const reloadLinks = useCallback(
    async () => (await refetchLinks()).data,
    [refetchLinks]
  );

  return {
    draft: canEdit ? draftQuery.data : undefined,
    hasContent,
    isLoading,
    links: linksQuery.data,
    linksKey,
    reloadLinks,
    xml: canEdit ? draftQuery.data?.xml : documentQuery.data,
  };
};
