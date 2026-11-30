/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { computed, ref, toValue, watch, type MaybeRefOrGetter } from 'vue';
import { useI18n } from 'vue-i18n';
import { message } from 'ant-design-vue';
import { ApiError } from '@/api/client';
import {
  applyOntologyChangeSet,
  createOntologyChangeSet,
  getOntologyChangeSet,
  listOntologyChangeSets,
} from '@/api/ontologyEdit';
import type {
  CreateOntologyChangeSetRequest,
  OntologyChangeSet,
  OntologyChangeSetState,
} from '@/types/ontologyEdit';
import { useOntologyEditLease } from '@/features/ontology/useOntologyEditLease';

const CHANGE_SET_FIELDS = 'operations,applicationResult';
const APPLIED: OntologyChangeSetState = 'APPLIED';
const DRAFT: OntologyChangeSetState = 'DRAFT';
const APPLY_FAILED: OntologyChangeSetState = 'APPLY_FAILED';
const OPERATION_FAILED = 'FAILED';

const OPERATION_DEFAULTS: Record<string, unknown> = {
  abstract: false,
  deleted: false,
  deprecated: false,
  isIdentifier: false,
  provider: 'user',
  provenance: 'Manual',
  state: 'ACTIVE',
  version: 0.1,
};

const sameValue = (left: unknown, right: unknown): boolean =>
  JSON.stringify(left) === JSON.stringify(right);

// Java adds defaults and empty lists; compare JSON intent without ignoring changed fields or array order.
const comparableOperations = (operations: CreateOntologyChangeSetRequest['operations']): unknown =>
  JSON.parse(
    JSON.stringify(operations ?? [], (key, value: unknown) => {
      if (key && Array.isArray(value) && value.length === 0) {
        return undefined;
      }
      if (Object.hasOwn(OPERATION_DEFAULTS, key) && sameValue(value, OPERATION_DEFAULTS[key])) {
        return undefined;
      }
      return value;
    }),
  );

// A 4xx is the server's definite refusal. With no response, or a 5xx, the
// apply may still commit, so its outcome stays unknown.
// ADR:2026-10-30-native-class-authoring-rebuilds-only-after-a-definite-refusal
const isRefusedByServer = (error: unknown) =>
  error instanceof ApiError && error.status >= 400 && error.status < 500;

const validateDraft = (draft: OntologyChangeSet, plan: CreateOntologyChangeSetRequest) => {
  const matchesIdentity =
    draft.name === plan.name &&
    draft.ontology?.fullyQualifiedName === plan.ontology &&
    draft.baseWorkingRevision === plan.baseWorkingRevision &&
    sameValue(draft.sourcePack, plan.sourcePack);
  const matchesOperations =
    sameValue(comparableOperations(draft.operations), comparableOperations(plan.operations)) &&
    draft.undoCursor === (plan.undoCursor ?? plan.operations?.length ?? 0);
  if (!matchesIdentity || !matchesOperations) {
    throw new Error('The retained change set does not match this import.');
  }
  return draft;
};

export type ApplyStatus =
  | { kind: 'idle' | 'applied' | 'unchanged' }
  | { kind: 'busy'; step: 'creating' | 'reconciling' | 'leasing' | 'applying' }
  | { kind: 'blocked'; message: string };

const planState = (status: ApplyStatus, outcomeUnknown: boolean, rebuildAfterFailure: boolean) => {
  const isSettled = status.kind === 'applied' || status.kind === 'unchanged';
  const holdsUnknownOutcome = status.kind === 'blocked' && outcomeUnknown;
  const isRejected = status.kind === 'blocked' && !outcomeUnknown;
  const holdsBusyOrUnknown = status.kind === 'busy' || holdsUnknownOutcome;
  return {
    canRebuild: isSettled || (rebuildAfterFailure && isRejected),
    holdsFrozenPlan: rebuildAfterFailure ? holdsBusyOrUnknown : !isSettled,
  };
};

interface ApplyAttempt {
  plan: CreateOntologyChangeSetRequest;
  draft?: OntologyChangeSet;
}

export function useOntologyChangeSetApply({
  canApply,
  onApplied,
  rebuildAfterFailure = false,
}: {
  canApply: MaybeRefOrGetter<boolean>;
  onApplied: () => void;
  rebuildAfterFailure?: boolean;
}) {
  const { t } = useI18n();
  const status = ref<ApplyStatus>({ kind: 'idle' });
  const attempt = ref<ApplyAttempt>();
  const running = ref(false);
  const completed = ref(false);
  const outcomeUnknown = ref(false);
  const outcomeUnknownShown = ref(false);

  const leaseActive = computed(
    () =>
      status.value.kind === 'busy' &&
      (status.value.step === 'leasing' || status.value.step === 'applying'),
  );
  const leaseResourceId = computed(() => attempt.value?.draft?.id);
  const lease = useOntologyEditLease({
    isActive: leaseActive,
    resourceId: leaseResourceId,
    resourceType: 'ontologyChangeSet',
  });

  const block = (msg = t('server.unexpected-error'), error?: unknown, unknown = false) => {
    running.value = false;
    outcomeUnknown.value = unknown;
    outcomeUnknownShown.value = unknown;
    status.value = { kind: 'blocked', message: String(msg) };
    if (error) {
      const text = error instanceof ApiError ? error.message : String(msg);
      void message.error(text);
    }
  };

  const finish = (draft: OntologyChangeSet, plan: CreateOntologyChangeSetRequest) => {
    validateDraft(draft, plan);
    if (draft.state !== APPLIED) {
      block(
        draft.applicationResult?.results?.find((result) => result.status === OPERATION_FAILED)
          ?.message,
      );
      return;
    }
    running.value = false;
    status.value = { kind: 'applied' };
    if (!completed.value) {
      completed.value = true;
      onApplied();
    }
  };

  const recoverDraft = async (plan: CreateOntologyChangeSetRequest) => {
    let after: string | undefined;
    for (let page = 0; page < 100; page++) {
      const response = await listOntologyChangeSets({
        fields: CHANGE_SET_FIELDS,
        limit: 100,
        after,
      });
      const found = response.data.find((draft) => draft.name === plan.name);
      if (found) {
        return validateDraft(found, plan);
      }
      const next = response.paging?.after;
      if (!next) {
        return undefined;
      }
      if (response.data.length === 0 || next === after) {
        break;
      }
      after = next;
    }
    throw new Error('Change-set reconciliation did not reach the end of the list.');
  };

  const resolveDraft = async (current: ApplyAttempt, retry: boolean) => {
    if (current.draft) {
      return getOntologyChangeSet(current.draft.id, CHANGE_SET_FIELDS);
    }
    if (retry) {
      const found = await recoverDraft(current.plan);
      if (found) {
        outcomeUnknown.value = false;
        return found;
      }
    }
    if (!toValue(canApply)) {
      throw new Error('Edit permission is required to create the draft.');
    }
    outcomeUnknown.value = true;
    try {
      const created = await createOntologyChangeSet(current.plan);
      outcomeUnknown.value = false;
      return created;
    } catch (error) {
      status.value = { kind: 'busy', step: 'reconciling' };
      const found = await recoverDraft(current.plan);
      outcomeUnknown.value = false;
      if (found) {
        return found;
      }
      throw error;
    }
  };

  const validatePlan = (plan: CreateOntologyChangeSetRequest) => {
    if (!plan.ontology || plan.baseWorkingRevision === undefined || plan.glossaries?.length) {
      throw new Error('A native import requires its ontology and working revision.');
    }
  };

  const run = async (current: ApplyAttempt, retry: boolean) => {
    if (running.value || completed.value) {
      return;
    }
    if (!toValue(canApply)) {
      block(t('message.no-permission-for-action'));
      return;
    }
    running.value = true;
    try {
      validatePlan(current.plan);
      if (!current.plan.operations?.length) {
        running.value = false;
        status.value = { kind: 'unchanged' };
        return;
      }
      status.value = { kind: 'busy', step: retry ? 'reconciling' : 'creating' };
      current.draft = validateDraft(await resolveDraft(current, retry), current.plan);
      attempt.value = current;
      if (current.draft.state === APPLIED) {
        finish(current.draft, current.plan);
      } else if (current.draft.state === DRAFT || current.draft.state === APPLY_FAILED) {
        status.value = { kind: 'busy', step: 'leasing' };
      } else {
        block();
      }
    } catch (error) {
      block(undefined, error, outcomeUnknown.value);
    }
  };

  watch(
    [status, () => toValue(canApply), () => lease.state.value, () => lease.isOwned.value, () => lease.lock.value],
    () => {
      if (status.value.kind !== 'busy' || status.value.step !== 'leasing') {
        return;
      }
      if (!toValue(canApply)) {
        block(t('message.no-permission-for-action'));
        return;
      }
      if (lease.state.value === 'contended' || lease.state.value === 'lost') {
        const holder = lease.lock.value?.holder;
        block(
          holder
            ? t('message.ontology-class-lease-holder', { holder })
            : t('message.native-ontology-import-lease-unavailable'),
        );
        return;
      }
      const current = attempt.value;
      if (!current?.draft || !lease.isOwned.value || !lease.lock.value) {
        return;
      }
      status.value = { kind: 'busy', step: 'applying' };
      const id = current.draft.id;
      let applyRequested = false;
      let wasDraftBeforeApply = false;
      const apply = async () => {
        const draft = validateDraft(await getOntologyChangeSet(id, CHANGE_SET_FIELDS), current.plan);
        if (!toValue(canApply)) {
          block(t('message.no-permission-for-action'));
          return;
        }
        if (draft.state !== DRAFT && draft.state !== APPLY_FAILED) {
          finish(draft, current.plan);
          return;
        }
        if (!lease.isOwned.value || !lease.lock.value) {
          block(t('message.native-ontology-import-lease-unavailable'));
          return;
        }
        applyRequested = true;
        wasDraftBeforeApply = draft.state === DRAFT;
        const sessionId = lease.lock.value.sessionId;
        const version = lease.lock.value.version;
        if (!sessionId || version === undefined) {
          block(t('message.native-ontology-import-lease-unavailable'));
          return;
        }
        finish(await applyOntologyChangeSet(id, { sessionId, version }), current.plan);
      };
      void apply().catch(async (error: unknown) => {
        try {
          const draft = validateDraft(
            await getOntologyChangeSet(id, CHANGE_SET_FIELDS),
            current.plan,
          );
          if (draft.state === APPLIED || (wasDraftBeforeApply && draft.state === APPLY_FAILED)) {
            finish(draft, current.plan);
            return;
          }
        } catch {
          block(undefined, error, true);
          return;
        }
        block(undefined, error, applyRequested && !isRefusedByServer(error));
      });
    },
    { flush: 'sync' },
  );

  const configurationLocked = computed(() => {
    const { holdsFrozenPlan } = planState(status.value, outcomeUnknownShown.value, rebuildAfterFailure);
    return Boolean(attempt.value) && holdsFrozenPlan;
  });

  return {
    status,
    outcomeUnknown: computed(
      () => outcomeUnknownShown.value && status.value.kind === 'blocked',
    ),
    configurationLocked,
    start: async (plan: CreateOntologyChangeSetRequest) => {
      const { canRebuild } = planState(status.value, outcomeUnknownShown.value, rebuildAfterFailure);
      if (!running.value && (!attempt.value || canRebuild)) {
        attempt.value = { plan };
        completed.value = false;
        outcomeUnknown.value = false;
      }
      if (attempt.value) {
        await run(attempt.value, false);
      }
    },
    retry: async () => {
      if (attempt.value) {
        await run(attempt.value, true);
      }
    },
  };
}

export type UseOntologyChangeSetApply = ReturnType<typeof useOntologyChangeSetApply>;
