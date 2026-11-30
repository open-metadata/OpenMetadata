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

const resolveTaskFormSchema = vi.fn();
const getDefaultTaskFormSchema = vi.fn();

vi.mock('@/api/taskFormSchemas', () => ({
  resolveTaskFormSchema: (...args: unknown[]) => resolveTaskFormSchema(...args),
}));

vi.mock('@/views/admin/taskFormTemplates', () => ({
  getDefaultTaskFormSchema: (...args: unknown[]) => getDefaultTaskFormSchema(...args),
}));

import {
  applyTaskFormSchemaDefaults,
  clearResolvedTaskFormSchemaCache,
  getResolvedTaskFormSchema,
} from './taskFormSchema';

const serverSchema = {
  name: 'tag-update-server',
  taskType: 'TagUpdate',
  taskCategory: 'MetadataUpdate',
  formSchema: {
    type: 'object',
    properties: {
      operation: { type: 'string', default: 'Add' },
      source: { type: 'string', default: 'manual' },
    },
  },
};

const defaultSchema = {
  name: 'tag-update-default',
  taskType: 'TagUpdate',
  taskCategory: 'MetadataUpdate',
  formSchema: { type: 'object', properties: {} },
};

describe('applyTaskFormSchemaDefaults', () => {
  it('applies schema defaults first, then the caller payload', () => {
    expect(
      applyTaskFormSchemaDefaults(
        { operation: 'Replace', tagsToAdd: [] },
        serverSchema.formSchema,
      ),
    ).toEqual({
      operation: 'Replace',
      source: 'manual',
      tagsToAdd: [],
    });
  });
});

describe('getResolvedTaskFormSchema', () => {
  beforeEach(() => {
    clearResolvedTaskFormSchemaCache();
    resolveTaskFormSchema.mockReset();
    getDefaultTaskFormSchema.mockReset();
    getDefaultTaskFormSchema.mockReturnValue(defaultSchema);
  });

  it('returns the official /v1/taskFormSchemas hit when one exists', async () => {
    resolveTaskFormSchema.mockResolvedValue(serverSchema);
    const resolved = await getResolvedTaskFormSchema('TagUpdate', 'MetadataUpdate');
    expect(resolveTaskFormSchema).toHaveBeenCalledWith('TagUpdate', 'MetadataUpdate');
    expect(resolved).toEqual(serverSchema);
    expect(getDefaultTaskFormSchema).not.toHaveBeenCalled();
  });

  it('falls back to the official default template when the server has no schema', async () => {
    resolveTaskFormSchema.mockResolvedValue(undefined);
    const resolved = await getResolvedTaskFormSchema('TagUpdate', 'MetadataUpdate');
    expect(getDefaultTaskFormSchema).toHaveBeenCalledWith('TagUpdate', 'MetadataUpdate');
    expect(resolved).toEqual(defaultSchema);
  });

  it('falls back to the official default template when the server call fails', async () => {
    resolveTaskFormSchema.mockRejectedValue(new Error('network'));
    const resolved = await getResolvedTaskFormSchema('TagUpdate', 'MetadataUpdate');
    expect(resolved).toEqual(defaultSchema);
  });

  it('caches the in-flight resolve and returns a structured clone', async () => {
    resolveTaskFormSchema.mockResolvedValue(serverSchema);
    const first = await getResolvedTaskFormSchema('TagUpdate', 'MetadataUpdate');
    const second = await getResolvedTaskFormSchema('TagUpdate', 'MetadataUpdate');
    expect(resolveTaskFormSchema).toHaveBeenCalledTimes(1);
    expect(second).toEqual(first);
    expect(second).not.toBe(first);
  });
});
