/*
 *  Copyright 2025 Collate.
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
import { AxiosError } from 'axios';
import { compare, Operation } from 'fast-json-patch';
import { TFunction } from 'i18next';
import { EntityType } from '../enums/entity.enum';
import { TagLabel } from '../generated/type/tagLabel';
import entityUtilClassBase from './EntityUtilClassBase';
import { validateEntityId } from './EntityValidationUtils';
import { showErrorToast, showSuccessToast } from './ToastUtils';

interface UpdateEntityFieldOptions<T> {
  entityId: string | undefined;
  entityType: EntityType | undefined;
  fieldName: string;
  currentValue: T;
  newValue: T;
  entityLabel: string;
  onSuccess?: (value: T) => void;
  t: TFunction;
}

interface UpdateEntityFieldResult<T> {
  success: boolean;
  data?: T;
}

// A JSON patch op on a tag list: the entity's (`/tags`) or a child's, at any depth
// (`/columns/3/tags/2/style`, `/messageSchema/schemaFields/0/children/1/tags/0`, `/tasks/2/tags`).
// Custom properties live under `/extension`, and one named `tags` is not a tag list.
const NOT_EXTENSION = '(?!/extension(?:/|$))';
const TAG_LIST_PATH = new RegExp(
  `^${NOT_EXTENSION}((?:/[^/]+)*?/tags)(?:/(\\d+))?(?:/|$)`
);
const WHOLE_TAG_LIST_PATH = new RegExp(`^${NOT_EXTENSION}(?:/[^/]+)*/tags$`);

const valueAt = (document: unknown, pointer: string): unknown =>
  pointer
    .split('/')
    .slice(1)
    .reduce<unknown>(
      (node, key) =>
        (node as Record<string, unknown> | undefined)?.[
          key.replace(/~1/g, '/').replace(/~0/g, '~')
        ],
      document
    );

const asTagList = (value: unknown): TagLabel[] | undefined =>
  Array.isArray(value) &&
  value.every((label) => typeof label?.tagFQN === 'string')
    ? (value as TagLabel[])
    : undefined;

/**
 * The JSON patch from `original` to `updated`, led by a `test` op for every tag label the patch
 * addresses by position, on the entity and on its children. Tag ops name labels by index, so a
 * patch built from a copy read before another writer (an ingestion bot, another user) changed the
 * tags lands on the wrong labels: it fails, or worse, succeeds and drops the other writer's tags.
 * The tests make the server refuse such a patch instead, and the refusal reads as "changed
 * elsewhere, refresh and retry" (#40290).
 */
export const compareGuardingTags = (
  original: object,
  updated: object
): Operation[] => {
  // Removing a whole list would also drop labels another writer appended, which no test on the
  // labels this copy holds can catch: remove the labels this copy holds, one by one, instead.
  const patch = compare(original, updated).flatMap((operation): Operation[] => {
    const list =
      operation.op === 'remove' && WHOLE_TAG_LIST_PATH.test(operation.path)
        ? asTagList(valueAt(original, operation.path))
        : undefined;

    return list?.length
      ? list
          .map((_, index) => ({
            op: 'remove' as const,
            path: `${operation.path}/${index}`,
          }))
          .reverse()
      : [operation];
  });

  // An add at the end of a list needs no test: it can't land on another label. Nor can an add of
  // a whole list the copy lacks: the page reads `tags`, which the server always returns.
  const tests = new Map<string, Operation>();
  patch.forEach(({ path }) => {
    const match = TAG_LIST_PATH.exec(path);
    const label =
      match?.[2] === undefined
        ? undefined
        : asTagList(valueAt(original, match[1]))?.[Number(match[2])];
    if (match && typeof label?.tagFQN === 'string') {
      const labelPath = `${match[1]}/${match[2]}/tagFQN`;
      tests.set(labelPath, {
        op: 'test',
        path: labelPath,
        value: label.tagFQN,
      });
    }
  });

  const ordered = [...tests.values()].sort((a, b) =>
    a.path.localeCompare(b.path, undefined, { numeric: true })
  );

  return [...ordered, ...patch];
};

export const mergeEntityStateUpdate = <T extends object>(
  previous: T,
  response: Partial<T>,
  updatedEntity: T,
  key?: keyof T
): T => {
  if (key && updatedEntity[key] === undefined) {
    const { [key]: _, ...restFromPrevious } = previous;
    const { [key]: __, ...restFromResponse } = response;

    return { ...restFromPrevious, ...restFromResponse } as T;
  }

  const merged = { ...previous, ...response } as T;

  if (key) {
    merged[key] = (response[key] ?? updatedEntity[key]) as T[keyof T];
  }

  return merged;
};

export const updateEntityField = async <T>({
  entityId,
  entityType,
  fieldName,
  currentValue,
  newValue,
  entityLabel,
  onSuccess,
  t,
}: UpdateEntityFieldOptions<T>): Promise<UpdateEntityFieldResult<T>> => {
  if (!validateEntityId(entityId, t)) {
    return { success: false };
  }

  if (!entityType) {
    // If onSuccess callback is provided, call it directly to allow custom handling
    if (onSuccess) {
      onSuccess(newValue);

      return { success: true, data: newValue };
    }
    showErrorToast(t('message.entity-type-required'));

    return { success: false };
  }

  const currentData = { [fieldName]: currentValue };
  const updatedData = { [fieldName]: newValue };
  const jsonPatch = compare(currentData, updatedData);

  if (jsonPatch.length === 0) {
    return { success: true, data: currentValue };
  }

  try {
    const patchAPI = entityUtilClassBase.getEntityPatchAPI(entityType);
    await patchAPI(entityId, jsonPatch);

    showSuccessToast(
      t('server.update-entity-success', { entity: entityLabel })
    );

    if (onSuccess) {
      onSuccess(newValue);
    }

    return { success: true, data: newValue };
  } catch (error) {
    // If patch API is not available but onSuccess callback is provided, use custom handling
    if (
      error instanceof Error &&
      error.message.includes('No patch API available') &&
      onSuccess
    ) {
      onSuccess(newValue);

      return { success: true, data: newValue };
    }

    showErrorToast(
      error as AxiosError,
      t('server.entity-updating-error', {
        entity: entityLabel.toLowerCase(),
      })
    );

    return { success: false };
  }
};
