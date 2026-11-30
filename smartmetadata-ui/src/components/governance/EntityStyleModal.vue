<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!--
  Official Style / IconColorModal fields: color and iconURL only
  (StyleModal.interface.ts). Saves the official style object; does not
  invent additional fields.
-->
<script setup lang="ts">
import { ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Form, Input, Modal } from 'ant-design-vue';
import type { EntityStyle } from '@/types/governance';

const props = defineProps<{
  open: boolean;
  style?: EntityStyle;
}>();

const emit = defineEmits<{
  (event: 'update:open', open: boolean): void;
  (event: 'save', style: EntityStyle): void;
}>();

const { t } = useI18n();
const color = ref('');
const iconURL = ref('');

watch(
  () => [props.open, props.style] as const,
  ([open]) => {
    if (open) {
      color.value = props.style?.color ?? '';
      iconURL.value = props.style?.iconURL ?? '';
    }
  },
  { immediate: true },
);

function onCancel(): void {
  emit('update:open', false);
}

function onOk(): void {
  const next: EntityStyle = {};
  const nextColor = color.value.trim();
  const nextIcon = iconURL.value.trim();
  if (nextColor) {
    next.color = nextColor;
  }
  if (nextIcon) {
    next.iconURL = nextIcon;
  }
  emit('save', next);
  emit('update:open', false);
}
</script>

<template>
  <Modal
    :open="open"
    :title="t('label.edit-entity', { entity: t('label.style') })"
    :ok-text="t('label.save')"
    :get-container="false"
    data-testid="entity-style-modal"
    @ok="onOk"
    @cancel="onCancel"
  >
    <Form layout="vertical">
      <Form.Item :label="t('label.color')">
        <Input v-model:value="color" data-testid="style-color-input" :placeholder="t('label.color')" />
      </Form.Item>
      <Form.Item :label="t('label.icon-url')">
        <Input v-model:value="iconURL" data-testid="style-icon-url-input" :placeholder="t('label.icon-url')" />
      </Form.Item>
    </Form>
  </Modal>
</template>
