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
import {
  countSearchMatches,
  SearchPageRequest,
} from '../../../../utils/SearchPagedList.utils';

/** One thing that narrows a list, and the search without it. */
export interface WayOut {
  id: string;
  /** What it is, such as “owner: Finance”. */
  label: string;
  request: SearchPageRequest;
  remove: () => void;
}

export interface CountedWayOut extends WayOut {
  /** How many the list would show without it. */
  count: number;
}

const SHOWN = 3;

/** A count that could not be read is left out; the list itself did load. */
const countAll = async (requests: SearchPageRequest[]) => {
  const counted = await Promise.allSettled(requests.map(countSearchMatches));

  return counted.map((result) =>
    result.status === 'fulfilled' ? result.value : undefined
  );
};

/** Which of the things that narrow an empty list hide something, the fewest first. */
export const useWaysOut = (
  candidates: WayOut[],
  folderRequest?: SearchPageRequest
) => {
  const requests = [
    ...candidates.map(({ request }) => request),
    folderRequest ?? [],
  ].flat();
  const { data: counts = [], isLoading } = useQuery({
    queryKey: ['context-center-empty-list', requests],
    queryFn: () => countAll(requests),
    enabled: requests.length > 0,
    gcTime: 0,
  });

  return {
    isLoading,
    isFolderEmpty: Boolean(folderRequest) && counts[candidates.length] === 0,
    waysOut: candidates
      .map((candidate, index) => ({ ...candidate, count: counts[index] ?? 0 }))
      .filter(({ count }) => count > 0)
      .sort((left, right) => left.count - right.count)
      .slice(0, SHOWN),
  };
};
