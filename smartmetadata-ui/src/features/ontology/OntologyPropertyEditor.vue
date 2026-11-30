<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0 (the "License");
  you may not use this file except in compliance with the License.
  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0
-->
<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Checkbox, Form, Input, Select, Typography } from 'ant-design-vue';
import { createOntologyProperty, patchOntologyProperty } from '@/api/ontologyEdit';
import type { Ontology, OntologyProperty } from '@/types/ontology';
import { PROPERTY_CHARACTERISTICS, PROPERTY_KINDS } from './ontologyAuthoring';
import { ontologyRef } from './conceptEditor';
import { propertyFormValues, propertyPatch, propertyRequest, validatePropertyForm } from './propertyEditor';

const props = defineProps<{
  ontology: Ontology;
  property?: OntologyProperty;
  canEdit: boolean;
}>();

const emit = defineEmits<{
  saved: [property: OntologyProperty];
}>();

const { t } = useI18n();
const form = reactive(propertyFormValues(props.property));
const errors = ref<Record<string, string>>({});
const saving = ref(false);
const saveError = ref('');
const editing = Boolean(props.property);
const characteristicOptions = computed(() =>
  (form.kind === 'DATA' ? (['FUNCTIONAL'] as const) : PROPERTY_CHARACTERISTICS).map((id) => ({
    value: id,
    label: id,
  })),
);

watch(
  () => props.property?.id,
  () => {
    Object.assign(form, propertyFormValues(props.property));
    errors.value = {};
    saveError.value = '';
  },
);

async function onSubmit(): Promise<void> {
  errors.value = validatePropertyForm(form, t);
  if (Object.keys(errors.value).length > 0 || !props.canEdit) {
    return;
  }
  saving.value = true;
  saveError.value = '';
  try {
    const request = propertyRequest(form, ontologyRef(props.ontology));
    const saved = props.property
      ? ((await patchOntologyProperty(props.property.id, propertyPatch(props.property, request))) as OntologyProperty)
      : ((await createOntologyProperty(request)) as OntologyProperty);
    Object.assign(form, propertyFormValues(saved));
    emit('saved', saved);
  } catch (error) {
    saveError.value = error instanceof Error ? error.message : t('label.failed');
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <Form class="ontology-property-editor" layout="vertical" data-testid="ontology-property-editor" @submit.prevent="onSubmit">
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
        v-model:value="form.kind"
        :disabled="editing || !canEdit"
        :aria-label="t('label.type')"
        :options="PROPERTY_KINDS.map((id) => ({ value: id, label: id }))"
      />
    </Form.Item>
    <Form.Item :label="t('label.property-iri')" :validate-status="errors.iri ? 'error' : ''" :help="errors.iri">
      <Input v-model:value="form.iri" :disabled="editing || !canEdit" :aria-label="t('label.property-iri')" />
    </Form.Item>
    <Form.Item :label="t('label.property-domain')" :validate-status="errors.domain ? 'error' : ''" :help="errors.domain">
      <Input.TextArea
        v-model:value="form.domain"
        :disabled="!canEdit"
        :aria-label="t('label.property-domain')"
        :placeholder="t('message.ontology-iri-per-line')"
        :rows="3"
      />
    </Form.Item>
    <Form.Item :label="t('label.range')" :validate-status="errors.range ? 'error' : ''" :help="errors.range">
      <Input.TextArea
        v-model:value="form.range"
        :disabled="!canEdit"
        :aria-label="t('label.range')"
        :placeholder="t('message.ontology-iri-per-line')"
        :rows="3"
      />
    </Form.Item>
    <template v-if="form.kind !== 'ANNOTATION'">
      <Form.Item :label="t('label.characteristic-plural')">
        <Select
          v-model:value="form.characteristics"
          mode="multiple"
          :disabled="!canEdit"
          :aria-label="t('label.characteristic-plural')"
          :options="characteristicOptions"
        />
      </Form.Item>
      <Form.Item
        :label="t('label.disjoint-properties')"
        :validate-status="errors.disjointWith ? 'error' : ''"
        :help="errors.disjointWith"
      >
        <Input.TextArea
          v-model:value="form.disjointWith"
          :disabled="!canEdit"
          :aria-label="t('label.disjoint-properties')"
          :placeholder="t('message.ontology-iri-per-line')"
          :rows="3"
        />
      </Form.Item>
    </template>
    <template v-if="form.kind === 'OBJECT'">
      <Form.Item :label="t('label.inverse')" :validate-status="errors.inverse ? 'error' : ''" :help="errors.inverse">
        <Input v-model:value="form.inverse" :disabled="!canEdit" :aria-label="t('label.inverse')" />
      </Form.Item>
      <Form.Item
        :label="t('label.property-chain')"
        :validate-status="errors.propertyChain ? 'error' : ''"
        :help="errors.propertyChain"
      >
        <Input.TextArea
          v-model:value="form.propertyChain"
          :disabled="!canEdit"
          :aria-label="t('label.property-chain')"
          :placeholder="t('message.ontology-iri-per-line')"
          :rows="3"
        />
      </Form.Item>
    </template>
    <template v-if="form.kind === 'DATA'">
      <Form.Item :label="t('label.unit')">
        <Input v-model:value="form.unit" :disabled="!canEdit" :aria-label="t('label.unit')" />
      </Form.Item>
      <Form.Item>
        <Checkbox v-model:checked="form.isIdentifier" :disabled="!canEdit">{{ t('label.identifier') }}</Checkbox>
      </Form.Item>
      <div v-for="(item, index) in form.enumValues" :key="index" class="ontology-property-editor__enum">
        <Input v-model:value="item.value" :disabled="!canEdit" :aria-label="t('label.name')" />
        <Input v-model:value="item.datatypeIri" :disabled="!canEdit" :aria-label="t('label.scheme-iri')" />
        <Button v-if="canEdit" type="link" @click="form.enumValues.splice(index, 1)">{{ t('label.delete') }}</Button>
      </div>
      <Button v-if="canEdit" @click="form.enumValues.push({ value: '', datatypeIri: '' })">
        {{ t('label.add-entity', { entity: t('label.name') }) }}
      </Button>
    </template>
    <Typography.Text v-if="saveError" type="danger">{{ saveError }}</Typography.Text>
    <Button html-type="submit" type="primary" :disabled="!canEdit || saving" :loading="saving">
      {{ t('label.save') }}
    </Button>
  </Form>
</template>

<style scoped>
.ontology-property-editor__enum {
  display: flex;
  gap: 8px;
  margin-bottom: 8px;
}
</style>
