/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { escapeESReservedCharacters, searchAssets } from '@/api/search';
import type { TaskTagLabel } from '@/utils/taskField';

export interface TagSuggestionOption {
  label: string;
  value: string;
  data: TaskTagLabel;
}

/**
 * Official TagClassBase.getTags: search the tag index for classification
 * tags (`disabled: false`) and return FQN-addressed options.
 */
export async function searchClassificationTags(
  searchText: string,
  page = 1,
  pageSize = 12,
): Promise<TagSuggestionOption[]> {
  const encodedValue = escapeESReservedCharacters(searchText);
  const query = searchText.trim() ? `*${encodedValue}*` : '*';
  const queryFilter = JSON.stringify({
    query: { bool: { must: [{ term: { disabled: 'false' } }] } },
  });
  const from = Math.max(0, (page - 1) * pageSize);
  const pageResult = await searchAssets(query, from, pageSize, {
    index: 'tag',
    includeAggregations: false,
    query_filter: queryFilter,
  });
  return pageResult.hits.flatMap((hit) => {
    const tagFQN = hit.fullyQualifiedName || hit.name;
    if (!tagFQN) {
      return [];
    }
    return [
      {
        label: tagFQN,
        value: tagFQN,
        data: {
          tagFQN,
          name: hit.name,
          displayName: hit.displayName,
          description: hit.description,
          source: 'Classification',
        },
      },
    ];
  });
}
