/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { computed, ref, watch, type Ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { ApiError } from '@/api/client';
import { useEntityPermissions } from '@/composables/useEntityPermissions';
import type { CreateOntologyRequest, Ontology } from '@/types/ontology';
import type { CreateOntologyChangeSetRequest } from '@/types/ontologyEdit';
import { useOntologyChangeSetApply } from '@/features/ontology/useOntologyChangeSetApply';
import type { NativeInstallOutcome, NativeInstallTarget } from '@/features/ontology/ontologyNativeImport.utils';

type NativeInstallPhase = 'idle' | 'creating' | 'permission' | 'planning' | 'blocked';

const BUSY_PHASES: ReadonlySet<NativeInstallPhase> = new Set(['creating', 'permission', 'planning']);

const blockedMessage = (status: { kind: string; message?: string }) =>
  status.kind === 'blocked' ? status.message : undefined;

/**
 * Official useNativeOntologyInstall: create or recover one target ontology,
 * wait for edit rights, plan the change set (the plan must not write), and
 * apply it under the edit lease. The first `start` freezes the target so a
 * retry after a lost response reuses the same create request.
 */
export function useNativeOntologyInstall({
  canCreate,
  resolveNew,
  plan,
  onInstalled,
}: {
  canCreate: boolean | Ref<boolean>;
  resolveNew: (request: CreateOntologyRequest, isRetry: boolean) => Promise<Ontology>;
  plan: (target: Ontology) => Promise<CreateOntologyChangeSetRequest>;
  onInstalled: (ontology: Ontology, outcome: NativeInstallOutcome) => void;
}) {
  const { t } = useI18n();
  const phase = ref<NativeInstallPhase>('idle');
  const target = ref<Ontology>();
  const error = ref<string>();
  const attempt = ref<NativeInstallTarget>();
  const preparing = ref(false);
  const latestPlan = ref(plan);
  const latestOnInstalled = ref(onInstalled);
  latestPlan.value = plan;
  latestOnInstalled.value = onInstalled;

  const { canEditAll, isLoading: isPermissionLoading, error: permissionError } = useEntityPermissions(
    'ontology',
    computed(() => ({ id: target.value?.id ?? '' })),
    {
      enabled: computed(() => Boolean(target.value)),
      deleted: computed(() => Boolean(target.value?.deleted)),
    },
  );

  const canEditTarget = computed(
    () => Boolean(target.value && canEditAll.value && !isPermissionLoading.value && !permissionError.value),
  );

  const finish = (outcome: NativeInstallOutcome) => {
    const wasInstalling = Boolean(attempt.value);
    attempt.value = undefined;
    preparing.value = false;
    phase.value = 'idle';
    if (wasInstalling && target.value) {
      latestOnInstalled.value(target.value, outcome);
    }
  };

  const apply = useOntologyChangeSetApply({
    canApply: canEditTarget,
    onApplied: () => finish('applied'),
  });

  const block = (cause: unknown) => {
    preparing.value = false;
    phase.value = 'blocked';
    error.value =
      cause instanceof ApiError ? cause.message || t('server.unexpected-error') : t('server.unexpected-error');
  };

  watch(
    () => apply.status.value.kind,
    (kind) => {
      if (kind === 'unchanged' && attempt.value) {
        finish('unchanged');
      }
    },
  );

  watch(
    [phase, isPermissionLoading, canEditTarget, target],
    () => {
      if (phase.value !== 'permission' || isPermissionLoading.value || !preparing.value) {
        return;
      }
      if (!target.value) {
        return;
      }
      if (!canEditTarget.value) {
        preparing.value = false;
        phase.value = 'blocked';
        error.value = t('message.no-permission-for-action');
        return;
      }
      preparing.value = false;
      phase.value = 'planning';
      const resolved = target.value;
      latestPlan
        .value(resolved)
        .then(async (changeSet) => {
          phase.value = 'idle';
          await apply.start(changeSet);
        })
        .catch(block);
    },
  );

  const allowedToCreate = () => (typeof canCreate === 'boolean' ? canCreate : canCreate.value);

  const resolveTarget = async (frozen: NativeInstallTarget) => {
    if (frozen.kind === 'existing') {
      target.value = frozen.ontology;
      return;
    }
    if (target.value) {
      return;
    }
    if (!allowedToCreate()) {
      throw new Error('Ontology creation is not permitted.');
    }
    const isRetry = phase.value === 'blocked';
    phase.value = 'creating';
    target.value = await resolveNew(frozen.request, isRetry);
  };

  const start = async (requested: NativeInstallTarget) => {
    if (preparing.value || phase.value === 'creating' || phase.value === 'planning') {
      return;
    }
    error.value = undefined;
    if (apply.configurationLocked.value) {
      await apply.retry();
      return;
    }
    attempt.value ??= requested;
    preparing.value = true;
    try {
      await resolveTarget(attempt.value);
      phase.value = 'permission';
    } catch (cause) {
      block(cause);
    }
  };

  const isBusy = computed(
    () => BUSY_PHASES.has(phase.value) || apply.status.value.kind === 'busy',
  );

  return {
    start,
    isBusy,
    isLocked: computed(() => Boolean(attempt.value) || apply.configurationLocked.value),
    error: computed(() => error.value ?? blockedMessage(apply.status.value)),
    target,
    canEditTarget,
    isPermissionLoading,
  };
}
