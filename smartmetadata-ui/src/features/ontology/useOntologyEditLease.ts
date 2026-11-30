/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { computed, onBeforeUnmount, ref, toValue, watch, type MaybeRefOrGetter } from 'vue';
import { useI18n } from 'vue-i18n';
import { message } from 'ant-design-vue';
import {
  acquireOntologyEditLock,
  getOntologyEditLock,
  releaseOntologyEditLock,
  renewOntologyEditLock,
} from '@/api/ontologyEdit';
import type { OntologyEditLock } from '@/types/ontologyEdit';

const LEASE_SECONDS = 60;
const HEARTBEAT_MILLIS = 20_000;

export type OntologyEditLeaseState = 'idle' | 'acquiring' | 'owned' | 'contended' | 'lost';

function newSessionId(): string {
  if (typeof crypto !== 'undefined' && 'randomUUID' in crypto) {
    return crypto.randomUUID();
  }
  return `lease-${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

function statusOf(error: unknown): number | undefined {
  if (typeof error !== 'object' || error === null) {
    return undefined;
  }
  const record = error as { status?: unknown; response?: { status?: unknown } };
  if (typeof record.status === 'number') {
    return record.status;
  }
  if (typeof record.response?.status === 'number') {
    return record.response.status;
  }
  return undefined;
}

export function useOntologyEditLease(options: {
  isActive: MaybeRefOrGetter<boolean>;
  resourceId: MaybeRefOrGetter<string | undefined>;
  resourceType: string;
}) {
  const { t } = useI18n();
  const sessionId = newSessionId();
  const lockRef = ref<OntologyEditLock>();
  const visibleLock = ref<OntologyEditLock>();
  const state = ref<OntologyEditLeaseState>('idle');
  const retryCount = ref(0);

  const isOwned = computed(() => state.value === 'owned');

  watch(
    () => [toValue(options.isActive), toValue(options.resourceId), options.resourceType, retryCount.value] as const,
    (_current, _previous, onCleanup) => {
      const isActive = toValue(options.isActive);
      const resourceId = toValue(options.resourceId);
      const resourceType = options.resourceType;
      let isCurrent = true;
      let heartbeat: ReturnType<typeof setTimeout> | undefined;

      const request = (expectedVersion?: number) => ({
        expectedVersion,
        leaseSeconds: LEASE_SECONDS,
        resourceId: resourceId ?? '',
        resourceType,
        sessionId,
      });

      const release = async () => {
        try {
          await releaseOntologyEditLock(resourceType, resourceId ?? '', sessionId);
        } catch (error) {
          if (statusOf(error) === 404) {
            return;
          }
          message.error(t('server.unexpected-error'));
        }
      };

      const publishOwnedLock = (nextLock: OntologyEditLock) => {
        lockRef.value = nextLock;
        visibleLock.value = nextLock;
        state.value = 'owned';
      };

      const discoverHolder = async () => {
        try {
          const activeLock = await getOntologyEditLock(resourceType, resourceId ?? '');
          if (isCurrent) {
            visibleLock.value = activeLock;
            state.value = 'contended';
          }
        } catch {
          if (isCurrent) {
            visibleLock.value = undefined;
            state.value = 'lost';
          }
        }
      };

      const acquire = async (): Promise<void> => {
        if (state.value !== 'owned') {
          state.value = 'acquiring';
          visibleLock.value = undefined;
        }
        try {
          const acquired = await acquireOntologyEditLock(request());
          if (isCurrent) {
            publishOwnedLock(acquired);
            heartbeat = setTimeout(() => {
              void renew();
            }, HEARTBEAT_MILLIS);
          } else {
            await release();
          }
        } catch {
          if (isCurrent) {
            await discoverHolder();
          }
        }
      };

      const renew = async (): Promise<void> => {
        try {
          const renewed = await renewOntologyEditLock(request(lockRef.value?.version));
          if (isCurrent) {
            publishOwnedLock(renewed);
            heartbeat = setTimeout(() => {
              void renew();
            }, HEARTBEAT_MILLIS);
          } else {
            await release();
          }
        } catch {
          if (isCurrent) {
            await acquire();
          }
        }
      };

      if (isActive && resourceId) {
        void acquire();
      } else {
        lockRef.value = undefined;
        visibleLock.value = undefined;
        state.value = 'idle';
      }

      onCleanup(() => {
        isCurrent = false;
        if (heartbeat !== undefined) {
          clearTimeout(heartbeat);
        }
        if (lockRef.value && resourceId) {
          void release();
        }
        lockRef.value = undefined;
      });
    },
    { immediate: true },
  );

  onBeforeUnmount(() => {
    visibleLock.value = undefined;
    state.value = 'idle';
  });

  return {
    isOwned,
    lock: visibleLock,
    retry: () => {
      retryCount.value += 1;
    },
    state,
  };
}
