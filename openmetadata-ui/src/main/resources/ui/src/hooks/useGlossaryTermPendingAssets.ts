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
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useState } from 'react';
import { EntityReference } from '../generated/type/entityReference';
import { getGlossaryTermPendingAssets } from '../rest/glossaryAPI';

export const GLOSSARY_TERM_PENDING_ASSETS_PAGE_SIZE = 100;
// Approval applies the held assets in the background, so the list is polled until it empties.
export const PENDING_ASSETS_POLL_INTERVAL_MS = 2000;
export const PENDING_ASSETS_POLL_WINDOW_MS = 60000;

export const glossaryTermPendingAssetsQueryKey = (termId: string) => [
  'glossary-term-pending-assets',
  termId,
];

export interface GlossaryTermPendingAssets {
  assets: EntityReference[];
  hasMore: boolean;
}

const fetchPendingAssets = async (
  termId: string
): Promise<GlossaryTermPendingAssets> => {
  const response = await getGlossaryTermPendingAssets(termId, {
    limit: GLOSSARY_TERM_PENDING_ASSETS_PAGE_SIZE,
  });

  return {
    assets: response.data ?? [],
    hasMore: Boolean(response.paging?.after),
  };
};

/**
 * The assets a glossary term is held on until it is approved. Once the term is
 * Approved, the list is polled until the background apply has emptied it.
 */
export const useGlossaryTermPendingAssets = (
  termId: string | undefined,
  isApproved: boolean
) => {
  const queryClient = useQueryClient();
  const [approvedAt, setApprovedAt] = useState<number>();

  useEffect(() => {
    setApprovedAt(isApproved ? Date.now() : undefined);
  }, [isApproved, termId]);

  const query = useQuery({
    queryKey: glossaryTermPendingAssetsQueryKey(termId ?? ''),
    queryFn: () => fetchPendingAssets(termId as string),
    enabled: Boolean(termId),
    refetchInterval: (current) => {
      const isWaitingForApply =
        approvedAt !== undefined &&
        Date.now() - approvedAt < PENDING_ASSETS_POLL_WINDOW_MS &&
        (current.state.data?.assets.length ?? 0) > 0;

      return isWaitingForApply ? PENDING_ASSETS_POLL_INTERVAL_MS : false;
    },
  });

  const refresh = useCallback(async () => {
    if (termId) {
      await queryClient.invalidateQueries({
        queryKey: glossaryTermPendingAssetsQueryKey(termId),
      });
    }
  }, [termId, queryClient]);

  return {
    pendingAssets: query.data?.assets ?? [],
    hasMorePendingAssets: query.data?.hasMore ?? false,
    isLoading: query.isLoading,
    refresh,
  };
};
