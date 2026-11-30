<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!-- Vue port of official OntologyCreateDialog.tsx. -->
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Alert, Button, Input, Modal, Typography, message } from 'ant-design-vue';
import { createOntology } from '@/api/ontology';
import { fetchRdfConfig } from '@/api/sparql';
import { useAuthStore } from '@/stores/auth';
import type { Ontology } from '@/types/ontology';
import { derivePrefix, isValidPrefix, newOntologyRequest, ontologyIris } from './ontologyForm';

const props = defineProps<{
  open: boolean;
  ontologies?: readonly Ontology[];
}>();
const emit = defineEmits<{
  close: [];
  created: [ontology: Ontology];
}>();

const { t } = useI18n();
const authStore = useAuthStore();
const name = ref('');
const prefixOverride = ref('');
const description = ref('');
const isSaving = ref(false);
const baseUri = ref('');
const statusError = ref(false);
const loadingStatus = ref(false);

const prefix = computed(() => prefixOverride.value.trim() || derivePrefix(name.value));
const isPrefixValid = computed(() => Boolean(prefix.value) && isValidPrefix(prefix.value));
const preview = computed(() =>
  baseUri.value ? ontologyIris(baseUri.value, prefix.value).namespace : '',
);
const isPrefixTaken = computed(
  () =>
    isPrefixValid.value &&
    Boolean(props.ontologies?.some((item) => item.namespace === preview.value)),
);
const catalogReady = computed(() => props.ontologies !== undefined);
const canCreate = computed(
  () =>
    Boolean(name.value.trim()) &&
    isPrefixValid.value &&
    !isPrefixTaken.value &&
    catalogReady.value &&
    Boolean(baseUri.value) &&
    !isSaving.value,
);

const prefixHint = computed(() => {
  if (!isPrefixValid.value) {
    return t('message.invalid-ontology-prefix');
  }
  if (isPrefixTaken.value) {
    return t('message.ontology-prefix-in-use');
  }
  return catalogReady.value ? undefined : t('message.ontology-prefix-check-unavailable');
});

async function loadBaseUri(): Promise<void> {
  loadingStatus.value = true;
  statusError.value = false;
  try {
    const status = await fetchRdfConfig();
    baseUri.value = status.baseUri ?? '';
    if (!baseUri.value) {
      statusError.value = true;
    }
  } catch {
    baseUri.value = '';
    statusError.value = true;
  } finally {
    loadingStatus.value = false;
  }
}

watch(
  () => props.open,
  (open) => {
    if (open) {
      name.value = '';
      prefixOverride.value = '';
      description.value = '';
      isSaving.value = false;
      void loadBaseUri();
    }
  },
  { immediate: true },
);

function handleClose(): void {
  if (!isSaving.value) {
    emit('close');
  }
}

async function handleCreate(): Promise<void> {
  if (!canCreate.value) {
    return;
  }
  isSaving.value = true;
  try {
    const saved = await createOntology(
      newOntologyRequest(
        {
          name: name.value.trim(),
          description: description.value,
          baseUri: baseUri.value,
          prefix: prefix.value,
        },
        authStore.user?.id as string | undefined,
      ),
    );
    emit('created', saved);
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
    isSaving.value = false;
  }
}
</script>

<template>
  <Modal
    :open="open"
    :get-container="false"
    :title="t('label.create-entity', { entity: t('label.ontology') })"
    :confirm-loading="isSaving"
    :mask-closable="!isSaving"
    :keyboard="!isSaving"
    :ok-button-props="{ disabled: !canCreate, 'data-testid': 'ontology-create-submit' }"
    :ok-text="t('label.create')"
    :cancel-text="t('label.cancel')"
    :width="480"
    destroy-on-close
    data-testid="ontology-create-dialog"
    @ok="handleCreate"
    @cancel="handleClose"
  >
    <template #footer>
      <Typography.Text type="secondary" class="ontology-create-dialog__lands">
        {{ t('message.ontology-create-lands-in-edit') }}
      </Typography.Text>
      <Button data-testid="ontology-create-cancel" :disabled="isSaving" @click="handleClose">
        {{ t('label.cancel') }}
      </Button>
      <Button
        type="primary"
        data-testid="ontology-create-submit"
        :disabled="!canCreate"
        :loading="isSaving"
        @click="handleCreate"
      >
        {{ t('label.create') }}
      </Button>
    </template>
    <div class="ontology-create-dialog" data-testid="ontology-create-dialog">
      <div class="ontology-create-dialog__field">
        <label>{{ t('label.name') }}</label>
        <Input
          v-model:value="name"
          data-testid="ontology-create-name"
          :placeholder="t('message.ontology-create-name-placeholder')"
        />
      </div>
      <div class="ontology-create-dialog__field">
        <label>{{ t('label.namespace-prefix') }}</label>
        <Input
          v-model:value="prefixOverride"
          data-testid="ontology-create-prefix"
          :placeholder="derivePrefix(name)"
          :status="!isPrefixValid || isPrefixTaken ? 'error' : undefined"
        />
        <Typography.Text v-if="prefixHint" type="secondary" class="ontology-create-dialog__hint">
          {{ prefixHint }}
        </Typography.Text>
      </div>
      <Alert v-if="statusError" type="error" show-icon>
        {{ t('message.ontology-base-uri-load-failed') }}
        <Button size="small" :loading="loadingStatus" @click="loadBaseUri">
          {{ t('label.retry') }}
        </Button>
      </Alert>
      <Typography.Text
        v-else
        type="secondary"
        data-testid="ontology-create-iri-preview"
        class="ontology-create-dialog__preview"
      >
        {{ preview }}
      </Typography.Text>
      <div class="ontology-create-dialog__field">
        <label>{{ t('label.description') }}</label>
        <Input.TextArea
          v-model:value="description"
          data-testid="ontology-create-description"
          :rows="3"
        />
      </div>
    </div>
  </Modal>
</template>

<style scoped>
.ontology-create-dialog {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.ontology-create-dialog__field label {
  display: block;
  margin-bottom: 6px;
  color: var(--sm-text-primary);
}
.ontology-create-dialog__hint,
.ontology-create-dialog__preview {
  display: block;
  margin-top: 4px;
  font-size: 12px;
}
.ontology-create-dialog__lands {
  margin-right: auto;
  font-size: 12px;
}
</style>
