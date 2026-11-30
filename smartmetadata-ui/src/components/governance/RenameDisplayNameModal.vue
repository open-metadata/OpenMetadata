<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!--
  Official EntityNameModal as used by GlossaryHeader / TagPage rename:
  width 520, name field disabled, displayName min 1 / max 128.
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Form, Input, Modal } from 'ant-design-vue';

const ENTITY_NAME_MAX_LENGTH = 128;
const MODAL_WIDTH = 520;

const props = defineProps<{
  open: boolean;
  name: string;
  displayName?: string;
}>();

const emit = defineEmits<{
  (event: 'update:open', open: boolean): void;
  (event: 'save', payload: { name: string; displayName: string }): void;
}>();

const { t } = useI18n();
const renameName = ref('');
const renameDisplayName = ref('');
const renameDirty = ref(false);
const renameSubmitAttempted = ref(false);
const isRenaming = ref(false);

watch(
  () => props.open,
  (open) => {
    if (open) {
      renameName.value = props.name;
      renameDisplayName.value = props.displayName ?? '';
      renameDirty.value = false;
      renameSubmitAttempted.value = false;
    }
  },
);

function displayNameError(value: string): string | null {
  if (value.length < 1 || value.length > ENTITY_NAME_MAX_LENGTH) {
    return t('message.entity-size-in-between', {
      entity: t('label.display-name'),
      min: 1,
      max: ENTITY_NAME_MAX_LENGTH,
    });
  }
  return null;
}

const visibleRenameError = computed(() =>
  renameDirty.value || renameSubmitAttempted.value
    ? displayNameError(renameDisplayName.value)
    : null,
);

function onCancel(): void {
  if (!isRenaming.value) {
    emit('update:open', false);
  }
}

async function onOk(): Promise<void> {
  renameSubmitAttempted.value = true;
  if (displayNameError(renameDisplayName.value) !== null) {
    return;
  }
  isRenaming.value = true;
  try {
    emit('save', { name: renameName.value, displayName: renameDisplayName.value });
    emit('update:open', false);
  } finally {
    isRenaming.value = false;
  }
}
</script>

<template>
  <Modal
    :open="open"
    :title="t('label.rename')"
    :width="MODAL_WIDTH"
    :confirm-loading="isRenaming"
    :mask-closable="!isRenaming"
    data-testid="rename-display-name-modal"
    @ok="onOk"
    @cancel="onCancel"
  >
    <Form layout="vertical">
      <Form.Item :label="t('label.name')">
        <Input v-model:value="renameName" data-testid="rename-name-input" disabled />
      </Form.Item>
      <Form.Item
        :label="t('label.display-name')"
        :validate-status="visibleRenameError ? 'error' : ''"
        :help="visibleRenameError ?? undefined"
      >
        <Input
          v-model:value="renameDisplayName"
          data-testid="rename-display-name-input"
          @update:value="renameDirty = true"
        />
      </Form.Item>
    </Form>
  </Modal>
</template>
