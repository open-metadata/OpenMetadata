/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import {
  resolveTaskFormSchema,
  type JsonSchemaObject,
  type TaskFormSchema,
} from '@/api/taskFormSchemas';
import { getDefaultTaskFormSchema } from '@/views/admin/taskFormTemplates';

const TASK_FORM_SCHEMA_CACHE_MAX = 100;
const taskFormSchemaCache = new Map<string, Promise<TaskFormSchema | undefined>>();

function getSchemaPropertyDefaults(schema?: JsonSchemaObject): Record<string, unknown> {
  const properties =
    (schema?.properties as Record<string, JsonSchemaObject> | undefined) ?? {};
  const defaults: Record<string, unknown> = {};
  for (const [fieldName, fieldSchema] of Object.entries(properties)) {
    if (Object.prototype.hasOwnProperty.call(fieldSchema, 'default')) {
      defaults[fieldName] = fieldSchema.default;
    }
  }
  return defaults;
}

/**
 * Official applyTaskFormSchemaDefaults (TaskFormSchemaUtils.ts): schema
 * property defaults first, then the caller payload so explicit values win.
 */
export function applyTaskFormSchemaDefaults(
  payload: Record<string, unknown>,
  schema?: JsonSchemaObject,
): Record<string, unknown> {
  return {
    ...getSchemaPropertyDefaults(schema),
    ...payload,
  };
}

/**
 * Official getResolvedTaskFormSchema: resolve GET /v1/taskFormSchemas
 * (taskType + taskCategory, limit 1) and fall back to the official
 * default TagUpdate / MetadataUpdate (and other) templates when the
 * server has no schema or the call fails.
 */
export async function getResolvedTaskFormSchema(
  taskType: string,
  taskCategory: string,
): Promise<TaskFormSchema | undefined> {
  const cacheKey = `${taskType}::${taskCategory}`;
  const existing = taskFormSchemaCache.get(cacheKey);
  if (existing) {
    return structuredClone(await existing);
  }

  const resolverPromise = (async () => {
    try {
      const resolvedSchema = await resolveTaskFormSchema(taskType, taskCategory);
      return resolvedSchema ?? (getDefaultTaskFormSchema(taskType, taskCategory) as TaskFormSchema | undefined);
    } catch {
      return getDefaultTaskFormSchema(taskType, taskCategory) as TaskFormSchema | undefined;
    }
  })();

  if (taskFormSchemaCache.size >= TASK_FORM_SCHEMA_CACHE_MAX) {
    const oldestKey = taskFormSchemaCache.keys().next().value;
    if (oldestKey !== undefined) {
      taskFormSchemaCache.delete(oldestKey);
    }
  }
  taskFormSchemaCache.set(cacheKey, resolverPromise);
  return structuredClone(await resolverPromise);
}

export function clearResolvedTaskFormSchemaCache(): void {
  taskFormSchemaCache.clear();
}
