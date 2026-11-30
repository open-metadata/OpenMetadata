/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { type Ref, computed, onBeforeUnmount, ref, watch } from 'vue';
import { createTask } from '@/api/tasks';
import { getEntityFeedLink } from '@/utils/entityLink';
import { ontologyReviewTaskPath } from '@/features/ontology/ontologyNativeImport.utils';
import { useRouter } from 'vue-router';
import { ApiError } from '@/api/client';
import { activateOntologyRelease, getOntologyState, getOntologyReleaseReview } from '@/api/ontologyEdit';
import { captureOntologyRelease } from '@/api/ontologyEdit';
import { getOntology, patchOntology } from '@/api/ontology';
import {
  getOntologyRelease,
  getOntologyWorkingDiff,
  listOntologyReleaseHistory,
} from '@/api/ontologyRelease';
import type { Ontology, OntologyRelease } from '@/types/ontology';
import type { OntologyReleaseReview, OntologyState } from '@/types/ontologyEdit';
import type { OntologyWorkingDiff } from '@/types/ontologyPublication';
import type { JsonPatchOperation } from '@/types/ontologyEdit';
import type {
  CurrentPublication,
  OntologyReleaseMetadata,
  PublicationRead,
  PublicationReceipt,
  ReceiptRead,
  ReviewSettings,
  SettingsOutcome,
} from './useOntologyPublication.types';
import {
  capturedIdentity,
  findCapturedAttempt,
  isReviewableCandidate,
  isValidReviewSettings,
  canEditPublicationSettings,
  joinPublicationReads,
  latestVersionedOntologyRelease,
  matchesReviewSettings,
  readPublicationQuery,
  readPublicationReceipt,
  savePublicationReceipt,
} from './ontologyPublication.hook.utils';

export type { OntologyReleaseMetadata } from './useOntologyPublication.types';
export const ONTOLOGY_RELEASE_VALIDATION_QUERY_KEY = 'ontology-release-validation';
export const ONTOLOGY_WORKING_DIFF_QUERY_KEY = 'ontology-working-diff';

const isDefinitiveWriteRejection = (error: unknown) =>
  error instanceof ApiError && [400, 401, 403, 404, 409, 412, 422].includes(error.status);

interface QueryBox<T> {
  isPending: boolean;
  isFetching: boolean;
  isError: boolean;
  isSuccess: boolean;
  data: T | undefined;
}

function box<T>(data?: T, error = false, pending = false): QueryBox<T> {
  return {
    isPending: pending,
    isFetching: pending,
    isError: error,
    isSuccess: !error && !pending && data !== undefined,
    data,
  };
}

/**
 * Official useOntologyPublication (Vue composable). Loads the official
 * projection/state/working/history/review reads, joins them with the official
 * utils, and runs capture / review / activation with sessionStorage receipts.
 */
export function useOntologyPublication(
  ontologyId: Ref<string>,
  canEdit: Ref<boolean>,
  userId: Ref<string>,
  showHistory = true,
) {
  const router = useRouter();
  const scopeKey = computed(() => `${userId.value}:${ontologyId.value}`);
  let owner = '';
  const selectedId = ref<string>();
  const receipt = ref<ReceiptRead>({ kind: 'loading' });
  const isBusy = ref(false);
  const refreshFailed = ref(false);

  const projection = ref<QueryBox<Ontology>>(box(undefined, false, true));
  const state = ref<QueryBox<OntologyState>>(box(undefined, false, true));
  const working = ref<QueryBox<OntologyWorkingDiff>>(box(undefined, false, true));
  const latestVersioned = ref<QueryBox<OntologyRelease | null>>(box(undefined, false, true));
  const history = ref<{
    data: OntologyRelease[];
    after?: string;
    isError: boolean;
    isPending: boolean;
    isFetchingMore: boolean;
  }>({ data: [], isError: false, isPending: true, isFetchingMore: false });
  const candidate = ref<QueryBox<OntologyRelease | null>>(box(null));
  const selected = ref<QueryBox<OntologyRelease>>(box(undefined, false, true));
  const review = ref<QueryBox<OntologyReleaseReview | null>>(box(null));

  const loadAll = async () => {
    const scope = scopeKey.value;
    owner = scope;
    const id = ontologyId.value;
    projection.value = box(undefined, false, true);
    state.value = box(undefined, false, true);
    working.value = box(undefined, false, true);
    refreshFailed.value = false;
    try {
      const ontology = await getOntology(id);
      if (owner !== scope) return;
      if (ontology.id !== id || !ontology.publicationStatus) {
        throw new Error('Ontology publication is unavailable');
      }
      projection.value = box(ontology);
    } catch {
      if (owner !== scope) return;
      projection.value = box(undefined, true);
    }
    try {
      const nextState = await getOntologyState(id);
      if (owner !== scope) return;
      if (nextState.ontologyId && nextState.ontologyId !== id) {
        throw new Error('Ontology state owner does not match');
      }
      state.value = box(nextState);
    } catch {
      if (owner !== scope) return;
      state.value = box(undefined, true);
    }
    try {
      const diff = await getOntologyWorkingDiff(id, { limit: 25, groupBy: 'concept' });
      if (owner !== scope) return;
      if (diff.state.ontologyId && diff.state.ontologyId !== id) {
        throw new Error('Ontology working owner does not match');
      }
      working.value = box(diff);
      try {
        const versioned = await latestVersionedOntologyRelease(id);
        if (owner !== scope) return;
        latestVersioned.value = box(versioned);
      } catch {
        if (owner !== scope) return;
        latestVersioned.value = box(undefined, true);
      }
    } catch {
      if (owner !== scope) return;
      working.value = box(undefined, true);
      latestVersioned.value = box(undefined, true);
    }
    if (showHistory && state.value.isSuccess) {
      history.value = { ...history.value, isPending: true, isError: false };
      try {
        const page = await listOntologyReleaseHistory(id, { limit: 25 });
        if (owner !== scope) return;
        if (
          page.data.some(
            (release) =>
              (release.ontology?.id && release.ontology.id !== id) ||
              (release.releaseRevision ?? 0) > (state.value.data?.lastReleaseRevision ?? 0),
          )
        ) {
          throw new Error('Ontology history identity changed');
        }
        history.value = {
          data: page.data,
          after: page.paging?.after,
          isError: false,
          isPending: false,
          isFetchingMore: false,
        };
      } catch {
        if (owner !== scope) return;
        history.value = { data: [], isError: true, isPending: false, isFetchingMore: false };
      }
    } else {
      history.value = { data: [], isError: false, isPending: false, isFetchingMore: false };
    }
    await loadReleases(scope);
    loadReceipt();
  };

  const loadReleases = async (scope: string) => {
    const id = ontologyId.value;
    const currentId = projection.value.data?.publicationStatus?.latest?.releaseId;
    const releaseId = selectedId.value ?? currentId;
    if (!currentId) {
      candidate.value = box(null);
    } else {
      candidate.value = box(undefined, false, true);
      try {
        const value = await getOntologyRelease(currentId);
        if (owner !== scope) return;
        if (value.id !== currentId || (value.ontology?.id && value.ontology.id !== id)) {
          throw new Error('Ontology release identity does not match');
        }
        candidate.value = box(value);
      } catch {
        if (owner !== scope) return;
        candidate.value = box(undefined, true);
      }
    }
    if (!releaseId) {
      selected.value = box(undefined, false, false);
    } else if (releaseId === currentId && candidate.value.isSuccess) {
      selected.value = box(candidate.value.data ?? undefined);
    } else {
      selected.value = box(undefined, false, true);
      try {
        const value = await getOntologyRelease(releaseId);
        if (owner !== scope) return;
        if (value.id !== releaseId || (value.ontology?.id && value.ontology.id !== id)) {
          throw new Error('Ontology release identity does not match');
        }
        selected.value = box(value);
      } catch {
        if (owner !== scope) return;
        selected.value = box(undefined, true);
      }
    }
    const reviewTask = candidate.value.data?.reviewTask;
    if (!reviewTask || !currentId) {
      review.value = box(null);
      return;
    }
    review.value = box(undefined, false, true);
    try {
      const value = await getOntologyReleaseReview(currentId);
      if (owner !== scope) return;
      review.value = box(value);
    } catch {
      if (owner !== scope) return;
      review.value = box(undefined, true);
    }
  };

  const loadReceipt = () => {
    receipt.value = readPublicationReceipt({
      origin: window.location.origin,
      userId: userId.value,
      ontologyId: ontologyId.value,
    });
  };

  const current = computed<PublicationRead<CurrentPublication>>(() => {
    if (refreshFailed.value) {
      return { kind: 'unavailable', reason: 'failed' };
    }
    const currentId = projection.value.data?.publicationStatus?.latest?.releaseId;
    const candidateRead = currentId
      ? readPublicationQuery(candidate.value)
      : { kind: 'ready' as const, value: null };
    const reviewRead = candidate.value.data?.reviewTask
      ? readPublicationQuery(review.value)
      : { kind: 'ready' as const, value: null };
    return joinPublicationReads(
      readPublicationQuery(projection.value),
      readPublicationQuery(state.value),
      candidateRead,
      reviewRead,
    );
  });

  const canWrite = computed(() => canEdit.value && current.value.kind === 'ready' && !isBusy.value);
  const activeReleaseId = computed(() => state.value.data?.activeReleaseId);
  const releaseId = computed(
    () => selectedId.value ?? projection.value.data?.publicationStatus?.latest?.releaseId,
  );

  const storeReceipt = (
    attempt: PublicationReceipt | null,
    previous: PublicationReceipt | null,
    scope: { origin: string; userId: string; ontologyId: string },
  ) => {
    savePublicationReceipt(scope, attempt, previous);
    if (owner === `${scope.userId}:${scope.ontologyId}`) {
      receipt.value = { kind: 'ready', value: attempt };
    }
  };

  const run = async (work: () => Promise<void>) => {
    if (isBusy.value) {
      return;
    }
    isBusy.value = true;
    try {
      await work();
      await loadAll();
    } finally {
      isBusy.value = false;
    }
  };


  const submitReview = async (
    attempt: Extract<PublicationReceipt, { operation: 'review' }>,
  ) => {
    const running: PublicationReceipt = { ...attempt, phase: 'running' };
    storeReceipt(running, attempt, attempt);
    let task: Awaited<ReturnType<typeof createTask>>;
    try {
      task = await createTask({
        category: 'Approval',
        type: 'RequestApproval',
        about: getEntityFeedLink('ontologyRelease', attempt.release.fullyQualifiedName),
      });
      if (task.about?.id !== attempt.release.id || task.type !== 'RequestApproval') {
        throw new Error('Created task does not match the release');
      }
    } catch (error) {
      storeReceipt(
        {
          ...running,
          phase: isDefinitiveWriteRejection(error) ? 'failed' : 'unknown',
        },
        running,
        attempt,
      );
      throw error;
    }
    storeReceipt(null, running, attempt);
    await router.push(ontologyReviewTaskPath(task));
  };

  const captureCandidate = async (
    metadata: OntologyReleaseMetadata,
    intent: 'capture' | 'review',
  ) => {
    const ready = current.value;
    if (ready.kind !== 'ready' || !state.value.data) {
      return;
    }
    const attempt: PublicationReceipt = {
      origin: window.location.origin,
      userId: userId.value,
      ontologyId: ontologyId.value,
      state: { ...state.value.data },
      operation: 'capture',
      phase: 'running',
      intent,
      metadata,
    };
    storeReceipt(attempt, null, attempt);
    try {
      const captured = (await captureOntologyRelease(ontologyId.value, {
        expectedWorkingRevision: attempt.state.workingRevision as number,
        expectedActivationRevision: attempt.state.activationRevision,
        expectedLatestReleaseRevision: attempt.state.lastReleaseRevision,
        versionBump: metadata.versionBump,
        releaseNotes: metadata.releaseNotes,
      })) as unknown as OntologyRelease;
      if (!captured?.id) {
        throw new Error('Capture response does not match');
      }
      if (intent === 'capture') {
        storeReceipt(null, attempt, attempt);
        return captured;
      }
      const reviewAttempt: PublicationReceipt = {
        origin: attempt.origin,
        userId: attempt.userId,
        ontologyId: attempt.ontologyId,
        state: attempt.state,
        operation: 'review',
        phase: 'failed',
        release: capturedIdentity(captured),
      };
      storeReceipt(reviewAttempt, attempt, attempt);
      await submitReview(reviewAttempt);
      return captured;
    } catch (error) {
      storeReceipt(
        isDefinitiveWriteRejection(error) ? null : { ...attempt, phase: 'unknown' },
        attempt,
        attempt,
      );
      throw error;
    }
  };

  const canCapture = computed(() => {
    const ready = current.value;
    return canWrite.value && ready.kind === 'ready';
  });

  const capture = (metadata: OntologyReleaseMetadata) =>
    canCapture.value ? run(() => captureCandidate(metadata, 'capture').then(() => undefined)) : Promise.resolve();

  const captureAndRequestApproval = (metadata: OntologyReleaseMetadata) => {
    const ready = current.value;
    if (!canWrite.value || ready.kind !== 'ready' || !isReviewableCandidate(ready.value)) {
      return Promise.resolve();
    }
    return run(() => captureCandidate(metadata, 'review').then(() => undefined));
  };

  const activate = () => {
    const target = selected.value.data;
    if (
      !canWrite.value ||
      !target ||
      !state.value.data ||
      !state.value.data.activationRevision ||
      target.id === activeReleaseId.value
    ) {
      return Promise.resolve();
    }
    const attempt: PublicationReceipt = {
      origin: window.location.origin,
      userId: userId.value,
      ontologyId: ontologyId.value,
      state: { ...state.value.data },
      operation: 'activation',
      phase: 'running',
      release: capturedIdentity(target),
    };
    return run(async () => {
      storeReceipt(attempt, null, attempt);
      try {
        const activated = await activateOntologyRelease(ontologyId.value, {
          releaseId: attempt.release.id,
          expectedActivationRevision: attempt.state.activationRevision as number,
        });
        if (activated.ontologyId && activated.ontologyId !== ontologyId.value) {
          throw new Error('Activation response does not match');
        }
        if (activated.activeReleaseId && activated.activeReleaseId !== attempt.release.id) {
          throw new Error('Activation response does not match');
        }
        storeReceipt(null, attempt, attempt);
      } catch (error) {
        storeReceipt(
          isDefinitiveWriteRejection(error) ? null : { ...attempt, phase: 'unknown' },
          attempt,
          attempt,
        );
        throw error;
      }
    });
  };

  const reconcile = async (attempt: PublicationReceipt) => {
    if (attempt.operation === 'activation') {
      const fresh = await getOntologyState(attempt.ontologyId);
      if (fresh.activeReleaseId === attempt.release.id) {
        storeReceipt(null, attempt, attempt);
      } else if (
        fresh.activationRevision !== attempt.state.activationRevision &&
        attempt.phase !== 'conflict'
      ) {
        storeReceipt({ ...attempt, phase: 'conflict' }, attempt, attempt);
      }
      return;
    }
    if (attempt.operation === 'capture') {
      const captured = await findCapturedAttempt(attempt);
      if (captured && attempt.intent === 'capture') {
        storeReceipt(null, attempt, attempt);
      }
    }
  };

  const retryRecovery = () =>
    run(async () => {
      const scope = { origin: window.location.origin, userId: userId.value, ontologyId: ontologyId.value };
      const fresh = readPublicationReceipt(scope);
      receipt.value = fresh;
      if (fresh.kind === 'ready' && fresh.value) {
        await reconcile(fresh.value);
      }
    });

  const dismissActivationConflict = () => {
    if (!canEdit.value) {
      return Promise.resolve();
    }
    const currentReceipt = receipt.value;
    if (currentReceipt.kind === 'ready' && currentReceipt.value?.operation === 'activation') {
      storeReceipt(null, currentReceipt.value, currentReceipt.value);
    }
    return Promise.resolve();
  };

  const updateReviewSettings = async (settings: ReviewSettings): Promise<SettingsOutcome> => {
    const ready = current.value;
    if (!canWrite.value || ready.kind !== 'ready') {
      return { kind: 'unavailable' };
    }
    if (!canEditPublicationSettings(ready.value) || !isValidReviewSettings(settings)) {
      return { kind: 'unavailable' };
    }
    const ontology = ready.value.ontology;
    try {
      await patchOntology(ontologyId.value, [
        { op: 'test', path: '/version', value: ontology.version },
        { op: 'add', path: '/reviewers', value: settings.reviewers },
        { op: 'add', path: '/approvalRule', value: settings.approvalRule },
      ] as JsonPatchOperation[]);
      await loadAll();
      return { kind: 'saved' };
    } catch (error) {
      if (error instanceof ApiError && error.status === 409) {
        return { kind: 'conflict' };
      }
      if (matchesReviewSettings(projection.value.data, ontologyId.value, settings)) {
        return { kind: 'saved' };
      }
      return { kind: 'unavailable' };
    }
  };

  const loadMoreHistory = async () => {
    if (!history.value.after || history.value.isFetchingMore) {
      return;
    }
    history.value = { ...history.value, isFetchingMore: true };
    const scope = scopeKey.value;
    try {
      const page = await listOntologyReleaseHistory(ontologyId.value, {
        limit: 25,
        after: history.value.after,
      });
      if (owner !== scope) return;
      history.value = {
        data: [...history.value.data, ...page.data],
        after: page.paging?.after,
        isError: false,
        isPending: false,
        isFetchingMore: false,
      };
    } catch {
      if (owner !== scope) return;
      history.value = { ...history.value, isFetchingMore: false, isError: true };
    }
  };

  const setSelectedId = (id?: string) => {
    selectedId.value = id;
    void loadReleases(scopeKey.value);
  };

  const stop = watch([ontologyId, userId], () => {
    selectedId.value = undefined;
    void loadAll();
  }, { immediate: true });

  onBeforeUnmount(() => {
    owner = '';
    stop();
  });

  return {
    state: computed(() => state.value),
    activeReleaseId,
    working: computed(() => working.value),
    selected: computed(() => selected.value),
    selectedId: computed(() => selectedId.value),
    releaseId,
    release: computed(() => selected.value.data),
    current,
    candidate: computed(() => candidate.value),
    review: computed(() => review.value),
    projection: computed(() => projection.value),
    latestVersioned: computed(() => latestVersioned.value),
    history: computed(() => history.value),
    setSelectedId,
    isBusy: computed(() => isBusy.value),
    canWrite,
    receipt: computed(() => receipt.value),
    refresh: loadAll,
    capture,
    captureAndRequestApproval,
    activate,
    retryRecovery,
    dismissActivationConflict,
    updateReviewSettings,
    loadMoreHistory,
  };
}
