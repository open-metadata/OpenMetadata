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
import {
  TreeSelectDataFetcher,
  TreeSelectNode,
} from '@openmetadata/ui-core-components';
import { Tag01 as TagIcon } from '@openmetadata/ui-core-components/icons';
import axios, { AxiosError } from 'axios';
import { useCallback } from 'react';
import { PAGE_SIZE } from '../../../../constants/constants';
import { TagLabel } from '../../../../generated/type/tagLabel';
import tagClassBase from '../../../../utils/TagClassBase';
import { showErrorToast } from '../../../../utils/ToastUtils';
import {
  buildTagLabelFromResult,
  getTagDisplayLabel,
  RawTagResult,
} from '../../../Tag/TagSelector/TagSelector.utils';

// Same-named tags from different classifications would look identical in a
// flat list, so each row names its classification under the tag.
const getClassificationLabel = (result: RawTagResult): string | undefined => {
  const classification = (
    result.data as { classification?: { displayName?: string; name?: string } }
  )?.classification;

  return classification?.displayName || classification?.name || undefined;
};

// Flat fetcher — classification tags have no hierarchy, every node is a leaf.
export const useClassificationTreeData =
  (): TreeSelectDataFetcher<TagLabel> => {
    return useCallback(async ({ searchTerm, after }) => {
      // The search API pages by number, so the cursor is the next page number.
      const page = Number(after ?? 1);
      try {
        const response = await tagClassBase.getTags(searchTerm ?? '', page);
        const results: RawTagResult[] = response?.data ?? [];
        const total = response?.paging?.total ?? 0;
        const hasMore = (page - 1) * PAGE_SIZE + results.length < total;

        const nodes: TreeSelectNode<TagLabel>[] = results.map((result) => ({
          id: result.value,
          label: getTagDisplayLabel(result),
          description: getClassificationLabel(result),
          title: result.value,
          value: result.value,
          data: buildTagLabelFromResult(result),
          isLeaf: true,
          allowSelection: true,
          icon: <TagIcon size={16} />,
        }));

        return {
          nodes,
          hasMore,
          total,
          nextCursor: hasMore ? String(page + 1) : undefined,
        };
      } catch (error) {
        if (axios.isCancel(error)) {
          throw error;
        }
        showErrorToast(error as AxiosError);

        return { nodes: [] };
      }
    }, []);
  };
