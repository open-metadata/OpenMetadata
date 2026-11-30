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
import { createOntologyConcept, patchOntologyConcept } from '@/api/ontologyEdit';
import type { Ontology, OntologyConcept } from '@/types/ontology';
import { CONCEPT_MAPPING_TYPES, ONTOLOGY_CONCEPT_TYPES } from './ontologyAuthoring';
import {
  conceptFormValues,
  conceptPatch,
  conceptRequest,
  emptyConceptMapping,
  ontologyRef,
  validateConceptForm,
} from './conceptEditor';

const props = defineProps<{
  ontology: Ontology;
  concept?: OntologyConcept;
  canEdit: boolean;
}>();

const emit = defineEmits<{
  saved: [concept: OntologyConcept];
}>();

const { t } = useI18n();
const form = reactive(conceptFormValues(props.concept));
const errors = ref<Record<string, string>>({});
const saving = ref(false);
const saveError = ref('');
const editing = Boolean(props.concept);

watch(
  () => props.concept?.id,
  () => {
    Object.assign(form, conceptFormValues(props.concept));
    errors.value = {};
    saveError.value = '';
  },
);

async function onSubmit(): Promise<void> {
  errors.value = validateConceptForm(form, t);
  if (Object.keys(errors.value).length > 0 || !props.canEdit) {
    return;
  }
  saving.value = true;
  saveError.value = '';
  try {
    const request = conceptRequest(form, ontologyRef(props.ontology));
    const saved = props.concept
      ? ((await patchOntologyConcept(props.concept.id, conceptPatch(props.concept, request))) as OntologyConcept)
      : ((await createOntologyConcept(request)) as OntologyConcept);
    Object.assign(form, conceptFormValues(saved));
    emit('saved', saved);
  } catch (error) {
    saveError.value = error instanceof Error ? error.message : t('label.failed');
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <Form class="ontology-concept-editor" layout="vertical" data-testid="ontology-concept-editor" @submit.prevent="onSubmit">
    <Form.Item :label="t('label.name')" :validate-status="errors.name ? 'error' : ''" :help="errors.name" required>
      <Input v-model:value="form.name" :disabled="editing || !canEdit" :aria-label="t('label.name')" />
    </Form.Item>
    <Form.Item :label="t('label.display-name')">
      <Input v-model:value="form.displayName" :disabled="!canEdit" :aria-label="t('label.display-name')" />
    </Form.Item>
    <Form.Item :label="t('label.description')">
      <Input.TextArea v-model:value="form.description" :disabled="!canEdit" :aria-label="t('label.description')" :rows="3" />
    </Form.Item>
    <Form.Item :label="t('label.type')" required>
      <Select
        v-model:value="form.conceptType"
        :disabled="!canEdit"
        :aria-label="t('label.type')"
        :options="ONTOLOGY_CONCEPT_TYPES.map((id) => ({ value: id, label: id }))"
      />
    </Form.Item>
    <Form.Item :label="t('label.concept-iri')" :validate-status="errors.iri ? 'error' : ''" :help="errors.iri">
      <Input v-model:value="form.iri" :disabled="editing || !canEdit" :aria-label="t('label.concept-iri')" />
    </Form.Item>
    <Form.Item :label="t('label.synonym-plural')">
      <Select
        v-model:value="form.synonyms"
        mode="tags"
        :disabled="!canEdit"
        :aria-label="t('label.synonym-plural')"
        :placeholder="t('message.synonym-placeholder')"
        :options="[]"
      />
    </Form.Item>
    <div class="ontology-concept-editor__mappings">
      <Typography.Text>{{ t('label.mapping-type') }}</Typography.Text>
      <div
        v-for="(mapping, index) in form.conceptMappings"
        :key="index"
        class="ontology-concept-editor__mapping"
        :data-testid="`ontology-concept-mapping-${index}`"
      >
        <Form.Item :label="t('label.mapping-type')" required>
          <Select
            v-model:value="mapping.mappingType"
            :disabled="!canEdit"
            :aria-label="t('label.mapping-type')"
            :options="CONCEPT_MAPPING_TYPES.map((id) => ({ value: id, label: id }))"
          />
        </Form.Item>
        <Form.Item
          :label="t('label.concept-iri')"
          :validate-status="errors[`conceptMappings.${index}.conceptIri`] ? 'error' : ''"
          :help="errors[`conceptMappings.${index}.conceptIri`]"
          required
        >
          <Input v-model:value="mapping.conceptIri" :disabled="!canEdit" :aria-label="t('label.concept-iri')" />
        </Form.Item>
        <Form.Item
          :label="t('label.scheme-iri')"
          :validate-status="errors[`conceptMappings.${index}.schemeIri`] ? 'error' : ''"
          :help="errors[`conceptMappings.${index}.schemeIri`]"
        >
          <Input v-model:value="mapping.schemeIri" :disabled="!canEdit" :aria-label="t('label.scheme-iri')" />
        </Form.Item>
        <Form.Item :label="t('label.source')">
          <Input v-model:value="mapping.source" :disabled="!canEdit" :aria-label="t('label.source')" />
        </Form.Item>
        <Button v-if="canEdit" type="link" @click="form.conceptMappings.splice(index, 1)">
          {{ t('label.delete') }}
        </Button>
      </div>
      <Button v-if="canEdit" data-testid="ontology-add-concept-mapping" @click="form.conceptMappings.push(emptyConceptMapping())">
        {{ t('label.add-entity', { entity: t('label.mapping-type') }) }}
      </Button>
    </div>
    <Typography.Text v-if="saveError" type="danger">{{ saveError }}</Typography.Text>
    <Button html-type="submit" type="primary" :disabled="!canEdit || saving" :loading="saving">
      {{ t('label.save') }}
    </Button>
  </Form>
</template>

<style scoped>
.ontology-concept-editor__mapping {
  display: grid;
  gap: 8px;
  margin-bottom: 12px;
  padding: 12px;
  border: 1px solid var(--sm-border-secondary);
  border-radius: var(--sm-border-radius);
}
</style>
