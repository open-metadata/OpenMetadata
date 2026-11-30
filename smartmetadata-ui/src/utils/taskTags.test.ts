/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { beforeEach, describe, expect, it, vi } from 'vitest';

const searchAssets = vi.fn();
const escapeESReservedCharacters = vi.fn((value: string) => value);

vi.mock('@/api/search', () => ({
  searchAssets: (...args: unknown[]) => searchAssets(...args),
  escapeESReservedCharacters: (...args: unknown[]) => escapeESReservedCharacters(...(args as [string])),
}));

import { searchClassificationTags } from './taskTags';

describe('searchClassificationTags', () => {
  beforeEach(() => {
    searchAssets.mockReset();
    escapeESReservedCharacters.mockImplementation((value: string) => value);
    searchAssets.mockResolvedValue({
      hits: [{ fullyQualifiedName: 'PII.Sensitive', name: 'Sensitive', displayName: 'Sensitive' }],
    });
  });

  it('searches the official tag index with disabled:false', async () => {
    const options = await searchClassificationTags('sens');
    expect(searchAssets).toHaveBeenCalledWith('*sens*', 0, 12, {
      index: 'tag',
      includeAggregations: false,
      query_filter: JSON.stringify({
        query: { bool: { must: [{ term: { disabled: 'false' } }] } },
      }),
    });
    expect(options).toEqual([
      {
        label: 'PII.Sensitive',
        value: 'PII.Sensitive',
        data: {
          tagFQN: 'PII.Sensitive',
          name: 'Sensitive',
          displayName: 'Sensitive',
          description: undefined,
          source: 'Classification',
        },
      },
    ]);
  });
});
