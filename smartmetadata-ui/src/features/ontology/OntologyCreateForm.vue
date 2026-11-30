<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0 (the "License");
  you may not use this file except in compliance with the License.
  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0
-->
<script setup lang="ts">
import { reactive, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Form, Input, Select, Typography } from 'ant-design-vue';
import { patchOntology } from '@/api/ontology';
import type { EntityRef } from '@/types/api';
import type { Ontology } from '@/types/ontology';
import { ONTOLOGY_LAYERS } from './ontologyAuthoring';
import { ontologyFormValues, ontologyPatch, validateOntologyForm } from './ontologyForm';

const props = defineProps<{
  ontology?: Ontology;
  canEdit: boolean;
}>();

const emit = defineEmits<{
  saved: [ontology: Ontology];
}>();

const { t } = useI18n();
const form = reactive(ontologyFormValues(props.ontology));
const errors = ref<Record<string, string>>({});
const saving = ref(false);
const saveError = ref('');
const editing = Boolean(props.ontology);
const ownerDraft = reactive({ id: '', type: 'user' });
const reviewerDraft = reactive({ id: '', type: 'user' });

watch(
  () => props.ontology?.id,
  () => {
    Object.assign(form, ontologyFormValues(props.ontology));
    errors.value = {};
    saveError.value = '';
  },
);

function entityLabel(entity: EntityRef): string {
  return entity.displayName || entity.name || entity.id;
}

function addReference(list: EntityRef[], draft: { id: string; type: string }): void {
  const id = draft.id.trim();
  if (!id) {
    return;
  }
  if (!list.some((item) => item.id === id && item.type === draft.type)) {
    list.push({ id, type: draft.type, name: id });
  }
  draft.id = '';
}

async function onSubmit(): Promise<void> {
  errors.value = validateOntologyForm(form, t, editing);
  if (Object.keys(errors.value).length > 0 || !props.canEdit || !props.ontology) {
    return;
  }
  saving.value = true;
  saveError.value = '';
  try {
    const saved = (await patchOntology(props.ontology.id, ontologyPatch(props.ontology, form))) as Ontology;
    Object.assign(form, ontologyFormValues(saved));
    emit('saved', saved);
  } catch (error) {
    saveError.value = error instanceof Error ? error.message : t('label.failed');
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <Form
    class="ontology-create-form"
    layout="vertical"
    data-testid="ontology-create-form"
    @submit.prevent="onSubmit"
  >
    <Typography.Title v-if="!editing" :level="4">{{ t('label.new-entity', { entity: t('label.glossary') }) }}</Typography.Title>
    <Form.Item :label="t('label.name')" :validate-status="errors.name ? 'error' : ''" :help="errors.name" required>
      <Input v-model:value="form.name" :disabled="editing || !canEdit" :aria-label="t('label.name')" />
    </Form.Item>
    <Form.Item :label="t('label.display-name')">
      <Input v-model:value="form.displayName" :disabled="!canEdit" :aria-label="t('label.display-name')" />
    </Form.Item>
    <Form.Item :label="t('label.description')">
      <Input.TextArea v-model:value="form.description" :disabled="!canEdit" :aria-label="t('label.description')" :rows="3" />
    </Form.Item>
    <Form.Item :label="t('label.ontology-iri')" :validate-status="errors.iri ? 'error' : ''" :help="errors.iri" required>
      <Input v-model:value="form.iri" :disabled="editing || !canEdit" :aria-label="t('label.ontology-iri')" />
    </Form.Item>
    <Form.Item :label="t('label.namespace')" :validate-status="errors.namespace ? 'error' : ''" :help="errors.namespace" required>
      <Input v-model:value="form.namespace" :disabled="!canEdit" :aria-label="t('label.namespace')" />
    </Form.Item>
    <Form.Item :label="t('label.layer')" required>
      <div class="ontology-create-form__layers" role="tablist" :aria-label="t('label.layer')">
        <button
          v-for="layer in ONTOLOGY_LAYERS"
          :key="layer"
          type="button"
          role="tab"
          :aria-selected="form.layer === layer ? 'true' : 'false'"
          :class="{ 'is-active': form.layer === layer }"
          :disabled="!canEdit"
          @click="form.layer = layer"
        >
          {{ layer }}
        </button>
      </div>
    </Form.Item>
    <Form.Item :label="t('label.owner-plural')">
      <ul class="ontology-create-form__refs">
        <li v-for="owner in form.owners" :key="`${owner.type}:${owner.id}`">
          {{ entityLabel(owner) }}
          <Button v-if="canEdit" type="link" @click="form.owners = form.owners.filter((item) => item !== owner)">
            {{ t('label.delete') }}
          </Button>
        </li>
      </ul>
      <div v-if="canEdit" class="ontology-create-form__add">
        <Input v-model:value="ownerDraft.id" :aria-label="t('label.owner-plural')" />
        <Select
          v-model:value="ownerDraft.type"
          :options="[
            { value: 'user', label: 'user' },
            { value: 'team', label: 'team' },
          ]"
        />
        <Button @click="addReference(form.owners, ownerDraft)">{{ t('label.add-entity', { entity: t('label.owner-plural') }) }}</Button>
      </div>
    </Form.Item>
    <Form.Item :label="t('label.reviewer-plural')">
      <ul class="ontology-create-form__refs">
        <li v-for="reviewer in form.reviewers" :key="`${reviewer.type}:${reviewer.id}`">
          {{ entityLabel(reviewer) }}
          <Button v-if="canEdit" type="link" @click="form.reviewers = form.reviewers.filter((item) => item !== reviewer)">
            {{ t('label.delete') }}
          </Button>
        </li>
      </ul>
      <div v-if="canEdit" class="ontology-create-form__add">
        <Input v-model:value="reviewerDraft.id" :aria-label="t('label.reviewer-plural')" />
        <Select
          v-model:value="reviewerDraft.type"
          :options="[
            { value: 'user', label: 'user' },
            { value: 'team', label: 'team' },
          ]"
        />
        <Button @click="addReference(form.reviewers, reviewerDraft)">
          {{ t('label.add-entity', { entity: t('label.reviewer-plural') }) }}
        </Button>
      </div>
    </Form.Item>
    <Typography.Text v-if="saveError" type="danger">{{ saveError }}</Typography.Text>
    <Button html-type="submit" type="primary" :disabled="!canEdit || saving || !ontology" :loading="saving">
      {{ t('label.save') }}
    </Button>
  </Form>
</template>

<style scoped>
.ontology-create-form__layers {
  display: flex;
  gap: 4px;
}

.ontology-create-form__layers button {
  border: 1px solid var(--sm-border-color);
  background: var(--sm-bg-container);
  color: var(--sm-text-primary);
  border-radius: var(--sm-border-radius);
  padding: 4px 10px;
  cursor: pointer;
}

.ontology-create-form__layers button.is-active {
  border-color: var(--sm-color-primary);
  color: var(--sm-color-primary);
}

.ontology-create-form__refs {
  margin: 0 0 8px;
  padding: 0;
  list-style: none;
}

.ontology-create-form__add {
  display: flex;
  gap: 8px;
}
</style>
