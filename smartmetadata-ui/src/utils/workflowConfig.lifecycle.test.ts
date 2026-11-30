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
import { getEntityLifecycleStages } from '@/api/metadataTypes';
import {
  fetchLifecycleStatuses,
  resolveLifecycleStatuses,
  type EntityLifecycleStages,
} from '@/utils/workflowConfig';

/**
 * Official LifecycleStatus.utils.test.ts contract for resolve/fetch
 * (in-repo official source). Official lifecycleStatusAutocomplete tests
 * stay held until a product official-has consumer is landed; they are
 * not required by SetActionForm, which uses fetchLifecycleStatuses.
 * These tests use getEntityLifecycleStages (GET /metadata/types/lifecycleStages)
 * and do not invent a search API.
 */

vi.mock('@/api/metadataTypes', () => ({
  getEntityLifecycleStages: vi.fn(),
}));

const lifecycles: EntityLifecycleStages & { stages: string[] } = {
  stages: ['Approved', 'In Review', 'Superseded', 'Invalidated'],
  entityTypes: [
    {
      entityType: 'table',
      stages: ['Approved', 'In Review'],
    },
    {
      entityType: 'contextMemory',
      stages: ['Approved', 'Superseded', 'Invalidated'],
    },
  ],
};

describe('entity-specific lifecycle statuses', () => {
  beforeEach(() => {
    vi.mocked(getEntityLifecycleStages).mockReset();
  });

  it('keeps memory-only values out of table filters', () => {
    expect(resolveLifecycleStatuses(lifecycles, ['table'])).toEqual([
      'Approved',
      'In Review',
    ]);
    expect(resolveLifecycleStatuses(lifecycles, ['contextMemory'])).toEqual([
      'Approved',
      'Invalidated',
      'Superseded',
    ]);
  });

  it('combines vocabularies for searches across entity types', () => {
    expect(
      resolveLifecycleStatuses(lifecycles, ['table', 'contextMemory']),
    ).toEqual(lifecycles.stages.slice().sort());
  });

  it('offers workflow writes only when every target type accepts the status', () => {
    expect(
      resolveLifecycleStatuses(
        lifecycles,
        ['table', 'contextMemory'],
        'intersection',
      ),
    ).toEqual(['Approved']);
    expect(
      resolveLifecycleStatuses(lifecycles, ['table', 'unknown'], 'intersection'),
    ).toEqual([]);
    expect(resolveLifecycleStatuses(lifecycles, [], 'intersection')).toEqual(
      [],
    );
  });

  it('uses discovery for all entities and does not invent statuses for an unknown type', () => {
    expect(resolveLifecycleStatuses(lifecycles, ['all'])).toEqual(
      lifecycles.stages.slice().sort(),
    );
    expect(resolveLifecycleStatuses(lifecycles, ['unknown'])).toEqual([]);
  });

  it('resolves workflow targets without requiring a search index', async () => {
    vi.mocked(getEntityLifecycleStages).mockResolvedValue(lifecycles);

    await expect(
      fetchLifecycleStatuses(['table', 'contextMemory'], 'intersection'),
    ).resolves.toEqual(['Approved']);
    expect(getEntityLifecycleStages).toHaveBeenLastCalledWith(undefined);
  });

  it('keeps asset-wide workflow choices scoped to data assets', async () => {
    vi.mocked(getEntityLifecycleStages).mockResolvedValue({
      stages: ['Approved', 'In Review'],
      entityTypes: [lifecycles.entityTypes[0]],
    });

    await expect(
      fetchLifecycleStatuses(['dataAsset'], 'intersection'),
    ).resolves.toEqual(['Approved', 'In Review']);
    expect(getEntityLifecycleStages).toHaveBeenLastCalledWith(['dataAsset']);
  });
});
