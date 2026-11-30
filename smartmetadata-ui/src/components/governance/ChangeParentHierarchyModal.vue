<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!--
  Official ChangeParentHierarchy: pick a glossary or glossary term as
  the new parent, confirm when the term has reviewers, then
  moveGlossaryTerm PUT /glossaryTerms/{id}/moveAsync and wait on
  official moveGlossaryTermChannel for the job result.
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Checkbox, Modal, Select, Typography, message } from 'ant-design-vue';
import { listGlossaries } from '@/api/glossaries';
import { moveGlossaryTerm, searchGlossaryTermsPaginated, type MoveGlossaryTermResponse } from '@/api/glossaryTerms';
import type { EntityRef } from '@/types/api';
import type { GlossaryTerm } from '@/types/governance';
import { SOCKET_CHANNELS, useSocketChannel } from '@/composables/useSocketChannel';

interface ParentOption {
  value: string;
  label: string;
  entity: EntityRef;
  kind: 'glossary' | 'glossaryTerm';
}

const props = defineProps<{
  open: boolean;
  term: GlossaryTerm | null;
}>();

const emit = defineEmits<{
  (event: 'update:open', open: boolean): void;
  (event: 'moved', payload: { fullyQualifiedName?: string }): void;
}>();

const { t } = useI18n();
const loadingOptions = ref(false);
const isSaving = ref(false);
const options = ref<ParentOption[]>([]);
const selectedValue = ref<string>();
const confirmCheckboxChecked = ref(false);
const submittedJobId = ref<string>();
const pendingResolve = ref<((response: MoveGlossaryTermResponse) => void) | null>(null);

const hasReviewers = computed(() => (props.term?.reviewers?.length ?? 0) > 0);
const selectedParent = computed(() => options.value.find((item) => item.value === selectedValue.value));
const isSaveDisabled = computed(
  () => !selectedParent.value || (hasReviewers.value && !confirmCheckboxChecked.value) || isSaving.value,
);

useSocketChannel(SOCKET_CHANNELS.MOVE_GLOSSARY_TERM, (payload) => {
  const data = (typeof payload === 'string' ? JSON.parse(payload) : payload) as MoveGlossaryTermResponse;
  if (submittedJobId.value && data.jobId === submittedJobId.value) {
    pendingResolve.value?.(data);
  }
});

watch(
  () => props.open,
  (open) => {
    if (open) {
      selectedValue.value = undefined;
      confirmCheckboxChecked.value = false;
      submittedJobId.value = undefined;
      void loadOptions();
    }
  },
);

async function loadOptions(): Promise<void> {
  if (!props.term) {
    return;
  }
  loadingOptions.value = true;
  try {
    const [glossaries, terms] = await Promise.all([
      listGlossaries({ limit: 50 }),
      searchGlossaryTermsPaginated({ q: '*', limit: 50 }),
    ]);
    const selfId = props.term.id;
    const selfFqn = props.term.fullyQualifiedName;
    const glossaryOptions: ParentOption[] = (glossaries.data ?? []).map((glossary) => ({
      value: `glossary:${glossary.id}`,
      label: glossary.displayName || glossary.name,
      kind: 'glossary',
      entity: {
        id: glossary.id,
        type: 'glossary',
        name: glossary.name,
        fullyQualifiedName: glossary.fullyQualifiedName || glossary.name,
      },
    }));
    const termOptions: ParentOption[] = (terms.data ?? [])
      .filter((term) => term.id !== selfId && term.fullyQualifiedName !== selfFqn)
      .map((term) => ({
        value: `glossaryTerm:${term.id}`,
        label: term.displayName || term.name,
        kind: 'glossaryTerm',
        entity: {
          id: term.id,
          type: 'glossaryTerm',
          name: term.name,
          fullyQualifiedName: term.fullyQualifiedName || term.name,
        },
      }));
    options.value = [...glossaryOptions, ...termOptions];
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
  } finally {
    loadingOptions.value = false;
  }
}

function onCancel(): void {
  if (!isSaving.value) {
    emit('update:open', false);
  }
}

function handleMoveResult(response: MoveGlossaryTermResponse): void {
  if (response.status === 'FAILED') {
    message.error(response.error || response.message || t('label.failed'));
    isSaving.value = false;
    return;
  }
  if (response.status === 'COMPLETED' || !response.status) {
    message.success(response.message || t('message.entity-updated-successfully', { entity: t('label.glossary-term') }));
    emit('moved', { fullyQualifiedName: response.fullyQualifiedName });
    isSaving.value = false;
    emit('update:open', false);
  }
}

async function onOk(): Promise<void> {
  if (!props.term || !selectedParent.value || isSaveDisabled.value) {
    return;
  }
  isSaving.value = true;
  try {
    const parent = selectedParent.value.entity;
    const response = await moveGlossaryTerm(props.term.id, {
      id: parent.id,
      type: selectedParent.value.kind,
      fullyQualifiedName: parent.fullyQualifiedName,
    });
    submittedJobId.value = response.jobId;
    if (response.status === 'COMPLETED' || response.status === 'FAILED' || !response.jobId) {
      handleMoveResult({ ...response, status: response.status ?? 'COMPLETED' });
      return;
    }
    const early = await new Promise<MoveGlossaryTermResponse>((resolve) => {
      pendingResolve.value = resolve;
    });
    pendingResolve.value = null;
    handleMoveResult(early);
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
    isSaving.value = false;
  }
}
</script>

<template>
  <Modal
    :open="open"
    :title="t('label.change-parent-entity', { entity: t('label.term') })"
    :confirm-loading="isSaving"
    :ok-button-props="{ disabled: isSaveDisabled, 'data-testid': 'change-parent-save' }"
    data-testid="change-parent-hierarchy-modal"
    @ok="onOk"
    @cancel="onCancel"
  >
    <Typography.Paragraph>
      {{ t('message.modify-hierarchy-entity-description', { entity: t('label.term') }) }}
    </Typography.Paragraph>
    <Select
      v-model:value="selectedValue"
      show-search
      option-filter-prop="label"
      :loading="loadingOptions"
      :options="options"
      style="width: 100%"
      data-testid="change-parent-select"
      :placeholder="t('label.change-parent-entity', { entity: t('label.term') })"
    />
    <Checkbox
      v-if="hasReviewers"
      v-model:checked="confirmCheckboxChecked"
      data-testid="confirm-status-checkbox"
      style="margin-top: 12px"
    >
      {{ t('message.entity-transfer-confirmation-message', { from: term.displayName || term.name }) }}
    </Checkbox>
  </Modal>
</template>
