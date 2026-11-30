<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Vue-idiomatic official OntologyDraftProvider: dirty/locked form sets, a
 * discard modal, and route-leave blocking that mirrors official
 * useWorkflowNavigationBlock({ isBlocked }). Official default context is a
 * no-op; this provider is mounted on the official explorer shell.
 */
import { computed, onBeforeUnmount, provide, ref } from 'vue';
import { onBeforeRouteLeave, type NavigationGuardNext } from 'vue-router';
import { useI18n } from 'vue-i18n';
import { Modal } from 'ant-design-vue';
import {
  ontologyDraftGuardKey,
  type OntologyDraftGuardApi,
} from '@/features/ontology/useOntologyDraftGuard';

const { t } = useI18n();
const dirtyForms = new Set<string>();
const lockedForms = new Set<string>();
const dirty = ref(false);
const locked = ref(false);
const pending = ref<() => void>();
const showRouteModal = ref(false);
let pendingRoute: NavigationGuardNext | undefined;
let ignoreNextLeave = false;

const setDirty = (id: string, next: boolean) => {
  if (next) {
    dirtyForms.add(id);
  } else {
    dirtyForms.delete(id);
  }
  dirty.value = dirtyForms.size > 0;
};

const setLocked = (id: string, next: boolean) => {
  if (next) {
    lockedForms.add(id);
  } else {
    lockedForms.delete(id);
  }
  locked.value = lockedForms.size > 0;
};

const isBlocked = () => dirtyForms.size > 0 || lockedForms.size > 0;

const runConfirmed = (action: () => void) => {
  ignoreNextLeave = true;
  action();
};

const guard = (action: () => void) => {
  if (isBlocked()) {
    pending.value = action;
  } else {
    action();
  }
};

provide<OntologyDraftGuardApi>(ontologyDraftGuardKey, {
  setDirty,
  setLocked,
  guard,
  runConfirmed,
});

const isOpen = computed(() => Boolean(pending.value) || showRouteModal.value);

const cancel = () => {
  pending.value = undefined;
  showRouteModal.value = false;
  if (pendingRoute) {
    pendingRoute(false);
    pendingRoute = undefined;
  }
};

const discard = () => {
  if (lockedForms.size) {
    return;
  }
  const action = pending.value;
  pending.value = undefined;
  showRouteModal.value = false;
  if (action) {
    runConfirmed(action);
  } else if (pendingRoute) {
    const next = pendingRoute;
    pendingRoute = undefined;
    ignoreNextLeave = true;
    next();
  }
};

onBeforeRouteLeave((_to, _from, next) => {
  if (ignoreNextLeave || !isBlocked()) {
    ignoreNextLeave = false;
    next();
    return;
  }
  pendingRoute = next;
  showRouteModal.value = true;
});

onBeforeUnmount(() => {
  if (pendingRoute) {
    pendingRoute(false);
    pendingRoute = undefined;
  }
});
</script>

<template>
  <div class="ontology-draft-provider">
    <slot />
    <Modal
      :open="isOpen"
      :title="t('message.discard-your-changes')"
      :ok-text="t('label.discard')"
      :ok-button-props="{ danger: true, disabled: locked }"
      :cancel-text="t('label.cancel')"
      @ok="discard"
      @cancel="cancel"
    >
      {{
        t(
          locked
            ? 'message.ontology-class-attempt-pending'
            : 'message.unsaved-change-in-page',
        )
      }}
    </Modal>
  </div>
</template>
