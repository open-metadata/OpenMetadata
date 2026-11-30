/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { computed, ref, toValue, watch, type MaybeRefOrGetter } from 'vue';
import { usePermissionStore } from '@/stores/permissions';
import type { Ontology } from '@/types/ontology';
import { COUNT_WORKERS, unpublishedCandidates, type UnpublishedCount } from './ontologyPublication';

async function readOwnerUnpublishedCount(owner: Ontology): Promise<number | undefined> {
  const store = usePermissionStore();
  try {
    const ops = await store.getEntityPermissionById('ontology', owner.id);
    if (ops.EditAll !== true) {
      return 0;
    }
  } catch {
    return undefined;
  }
  const changes = owner.publicationStatus?.unpublishedChanges;
  return changes !== undefined && Number.isSafeInteger(changes) && changes >= 0 ? changes : undefined;
}

export function useOntologyUnpublishedCount(
  ontologies: MaybeRefOrGetter<Ontology[]>,
  enabled: MaybeRefOrGetter<boolean>,
  userId: MaybeRefOrGetter<string | undefined>,
) {
  const result = ref<UnpublishedCount>({ status: 'loading' });
  let generation = 0;

  watch(
    () => [toValue(enabled), toValue(userId), toValue(ontologies).map((owner) => [owner.id, owner.deleted, owner.publicationStatus?.unpublishedChanges])] as const,
    async () => {
      const isEnabled = toValue(enabled);
      const currentUserId = toValue(userId);
      const owners = toValue(ontologies);
      if (!isEnabled || !currentUserId) {
        result.value = { status: 'loading' };
        return;
      }
      const token = ++generation;
      result.value = { status: 'loading' };
      const candidates = unpublishedCandidates(owners);
      let position = 0;
      let count = 0;
      let unavailable = false;
      const worker = async () => {
        while (position < candidates.length) {
          const owner = candidates[position++];
          const changes = await readOwnerUnpublishedCount(owner);
          if (token !== generation) {
            return;
          }
          if (changes === undefined) {
            unavailable = true;
          } else {
            count += changes;
          }
        }
      };
      await Promise.all(Array.from({ length: Math.min(COUNT_WORKERS, Math.max(candidates.length, 1)) }, worker));
      if (token !== generation) {
        return;
      }
      result.value = unavailable ? { status: 'unavailable' } : { status: 'ready', count };
    },
    { immediate: true },
  );

  return computed(() => result.value);
}
