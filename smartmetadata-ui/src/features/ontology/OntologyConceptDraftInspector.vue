<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!-- Official OntologyConceptDraftInspector as embedded by Studio's
     glossary OntologyExplorer (isEditMode / concept draft / onConceptCreated). -->
<script setup lang="ts">
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Input, Select, Typography, message } from 'ant-design-vue';
import { CloseOutlined } from '@ant-design/icons-vue';
import { createGlossaryTerm } from '@/api/glossaryTerms';
import { ApiError } from '@/api/client';
import type { Glossary, GlossaryTerm } from '@/types/governance';
import type { OntologyGraphNode } from './ontologyGraph';

type DraftNodeUpdate = Partial<Pick<OntologyGraphNode, 'description' | 'glossaryId' | 'group' | 'label' | 'originalLabel'>>;

const props = defineProps<{
  glossaries: Glossary[];
  isLeaseOwned: boolean;
  node: OntologyGraphNode;
}>();

const emit = defineEmits<{
  cancel: [];
  change: [update: DraftNodeUpdate];
  created: [concept: GlossaryTerm];
}>();

const { t } = useI18n();
const glossaryId = ref(props.node.glossaryId ?? '');
const name = ref('');
const displayName = ref('');
const description = ref('');
const iri = ref('');
const iriError = ref<string>();
const isCreating = ref(false);
const touched = ref<Record<string, boolean>>({});

function markTouched(field: string): void {
  touched.value = { ...touched.value, [field]: true };
}

function getDraftLabel(nextName: string, nextDisplayName: string, fallback: string): string {
  return nextDisplayName.trim() || nextName.trim() || fallback;
}

const glossaryItems = computed(() =>
  props.glossaries.map((item) => ({
    value: item.id,
    label: item.displayName ?? item.name,
  })),
);
const selectedGlossary = computed(() => props.glossaries.find((item) => item.id === glossaryId.value));
const glossaryHint = computed(() => {
  if (!glossaryId.value) {
    return t('label.field-required', { field: t('label.glossary') });
  }
  if (!props.isLeaseOwned) {
    return t('label.loading');
  }
  return undefined;
});
const nameHint = computed(() =>
  touched.value.name && !name.value.trim() ? t('label.field-required', { field: t('label.name') }) : undefined,
);
const descriptionHint = computed(() =>
  touched.value.description && !description.value.trim()
    ? t('label.field-required', { field: t('label.description') })
    : undefined,
);
const isComplete = computed(
  () => Boolean(selectedGlossary.value && name.value.trim() && description.value.trim() && props.isLeaseOwned),
);

function onGlossaryChange(nextId: string): void {
  glossaryId.value = nextId ?? '';
  const glossary = props.glossaries.find((item) => item.id === glossaryId.value);
  emit('change', {
    glossaryId: glossaryId.value || undefined,
    group: glossary?.displayName ?? glossary?.name,
  });
}

function onNameChange(value: string): void {
  markTouched('name');
  name.value = value;
  const label = getDraftLabel(value, displayName.value, props.node.label);
  emit('change', { label, originalLabel: label });
}

function onDisplayNameChange(value: string): void {
  displayName.value = value;
  const label = getDraftLabel(name.value, value, props.node.label);
  emit('change', { label, originalLabel: label });
}

async function handleSubmit(): Promise<void> {
  if (!selectedGlossary.value || !isComplete.value) {
    return;
  }
  const normalizedIri = iri.value.trim();
  if (normalizedIri) {
    try {
      new URL(normalizedIri);
    } catch {
      iriError.value = t('message.invalid-concept-iri');
      return;
    }
  }
  isCreating.value = true;
  try {
    const concept = await createGlossaryTerm({
      description: description.value.trim(),
      displayName: displayName.value.trim() || undefined,
      glossary: selectedGlossary.value.fullyQualifiedName ?? selectedGlossary.value.name,
      iri: normalizedIri || undefined,
      name: name.value.trim(),
    });
    message.success(`${concept.displayName ?? concept.name} ${t('message.has-been-created-successfully')}`);
    emit('created', concept);
  } catch (error) {
    message.error(error instanceof ApiError ? error.message : t('server.unexpected-error'));
  } finally {
    isCreating.value = false;
  }
}
</script>

<template>
  <form class="ontology-concept-draft-inspector" data-testid="ontology-concept-draft-inspector" @submit.prevent="handleSubmit">
    <div class="ontology-concept-draft-inspector__header">
      <Typography.Text type="secondary">{{ t('label.concept') }}</Typography.Text>
      <Typography.Text type="secondary">{{ t('label.draft') }}</Typography.Text>
      <span style="flex: 1" />
      <Button type="text" size="small" data-testid="ontology-draft-close" @click="emit('cancel')">
        <CloseOutlined />
      </Button>
    </div>
    <Typography.Title :level="5">{{ node.label }}</Typography.Title>
    <label>{{ t('label.glossary') }}</label>
    <Select
      :value="glossaryId || undefined"
      allow-clear
      data-testid="ontology-draft-glossary-field"
      :options="glossaryItems"
      :status="glossaryId ? undefined : 'error'"
      :placeholder="t('label.select-entity', { entity: t('label.glossary') })"
      @update:value="onGlossaryChange"
    />
    <Typography.Text v-if="glossaryHint" type="secondary">{{ glossaryHint }}</Typography.Text>
    <label>{{ t('label.name') }}</label>
    <Input
      :value="name"
      data-testid="ontology-draft-name-field"
      :status="nameHint ? 'error' : undefined"
      :placeholder="t('message.concept-name-placeholder')"
      @update:value="onNameChange"
    />
    <Typography.Text v-if="nameHint" type="danger">{{ nameHint }}</Typography.Text>
    <label>{{ t('label.display-name') }}</label>
    <Input
      :value="displayName"
      data-testid="ontology-draft-display-name-field"
      :placeholder="t('message.concept-display-name-placeholder')"
      @update:value="onDisplayNameChange"
    />
    <label>{{ t('label.description') }}</label>
    <Input.TextArea
      :value="description"
      :rows="4"
      data-testid="ontology-draft-description-field"
      :status="descriptionHint ? 'error' : undefined"
      :placeholder="t('message.concept-description-placeholder')"
      @update:value="(value: string) => { markTouched('description'); description = value; emit('change', { description: value }); }"
    />
    <Typography.Text v-if="descriptionHint" type="danger">{{ descriptionHint }}</Typography.Text>
    <label>{{ t('label.concept-iri') }}</label>
    <Input
      :value="iri"
      data-testid="ontology-draft-iri-field"
      :status="iriError ? 'error' : undefined"
      :placeholder="t('message.concept-iri-placeholder')"
      @update:value="(value: string) => { iri = value; iriError = undefined; }"
    />
    <Typography.Text v-if="iriError" type="danger">{{ iriError }}</Typography.Text>
    <div class="ontology-concept-draft-inspector__footer">
      <Button :disabled="isCreating" @click="emit('cancel')">{{ t('label.cancel') }}</Button>
      <Button type="primary" html-type="submit" data-testid="ontology-draft-save" :disabled="!isComplete" :loading="isCreating">
        {{ t('label.add-entity', { entity: t('label.concept') }) }}
      </Button>
    </div>
  </form>
</template>

<style scoped>
.ontology-concept-draft-inspector {
  display: flex;
  flex-direction: column;
  gap: 8px;
  height: 100%;
  min-height: 0;
}
.ontology-concept-draft-inspector__header,
.ontology-concept-draft-inspector__footer {
  display: flex;
  align-items: center;
  gap: 8px;
}
.ontology-concept-draft-inspector__footer {
  justify-content: flex-end;
  padding-top: 12px;
  border-top: 1px solid var(--sm-border-secondary);
}
</style>
