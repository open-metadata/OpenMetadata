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
import { Button, Form, Input, InputNumber, Select, Typography } from 'ant-design-vue';
import { createOntologyAxiom, patchOntologyAxiom } from '@/api/ontologyEdit';
import type { Ontology, OntologyAxiom } from '@/types/ontology';
import {
  AXIOM_TYPES,
  EXPRESSION_KINDS,
  RESTRICTION_KINDS,
  type OfficialOntologyExpression,
} from './ontologyAuthoring';
import { ontologyRef } from './conceptEditor';
import {
  AXIOM_LABELS,
  axiomFormValues,
  axiomPatch,
  buildOntologyAxiomRequest,
  isClassExpressionAxiom,
  isOntologyAxiomReady,
  resetAxiomShape,
  validateAxiomForm,
} from './axiomEditor';

const props = defineProps<{
  ontology: Ontology;
  axiom?: OntologyAxiom;
  canEdit: boolean;
}>();

const emit = defineEmits<{
  saved: [axiom: OntologyAxiom];
}>();

const { t } = useI18n();
const form = reactive(axiomFormValues(props.axiom));
const errors = ref<Record<string, string>>({});
const saving = ref(false);
const saveError = ref('');
const editing = Boolean(props.axiom);

watch(
  () => props.axiom?.id,
  () => {
    Object.assign(form, axiomFormValues(props.axiom));
    errors.value = {};
    saveError.value = '';
  },
);

function emptyExpression(): OfficialOntologyExpression {
  return { kind: 'NAMED_CLASS', classIri: '' };
}

function onAxiomTypeChange(value: (typeof AXIOM_TYPES)[number]): void {
  Object.assign(form, resetAxiomShape(form, value));
}

defineExpose({ onAxiomTypeChange });

async function onSubmit(): Promise<void> {
  errors.value = validateAxiomForm(form, t);
  if (Object.keys(errors.value).length > 0 || !props.canEdit || !isOntologyAxiomReady(form)) {
    return;
  }
  saving.value = true;
  saveError.value = '';
  try {
    const request = buildOntologyAxiomRequest(ontologyRef(props.ontology), form);
    const saved = props.axiom
      ? ((await patchOntologyAxiom(props.axiom.id, axiomPatch(props.axiom, request))) as OntologyAxiom)
      : ((await createOntologyAxiom(request)) as OntologyAxiom);
    Object.assign(form, axiomFormValues(saved));
    emit('saved', saved);
  } catch (error) {
    saveError.value = error instanceof Error ? error.message : t('label.failed');
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <Form class="ontology-axiom-editor" layout="vertical" data-testid="ontology-axiom-editor" @submit.prevent="onSubmit">
    <Form.Item :label="t('label.type')" required>
      <Select
        :value="form.axiomType"
        :disabled="editing || !canEdit"
        :aria-label="t('label.type')"
        data-testid="ontology-axiom-type"
        :options="AXIOM_TYPES.map((id) => ({ value: id, label: t(AXIOM_LABELS[id]) }))"
        @update:value="onAxiomTypeChange"
      />
    </Form.Item>
    <Form.Item :label="t('label.name')" :validate-status="errors.name ? 'error' : ''" :help="errors.name" required>
      <Input v-model:value="form.name" :disabled="editing || !canEdit" :aria-label="t('label.name')" />
    </Form.Item>
    <Form.Item
      :label="t('label.display-name')"
      :validate-status="errors.displayName ? 'error' : ''"
      :help="errors.displayName"
      required
    >
      <Input v-model:value="form.displayName" :disabled="!canEdit" :aria-label="t('label.display-name')" />
    </Form.Item>
    <Form.Item
      :label="t('label.description')"
      :validate-status="errors.description ? 'error' : ''"
      :help="errors.description"
      required
    >
      <Input.TextArea v-model:value="form.description" :disabled="!canEdit" :aria-label="t('label.description')" :rows="3" />
    </Form.Item>
    <Form.Item
      :label="t('label.subject')"
      :validate-status="errors.subjectIri ? 'error' : ''"
      :help="errors.subjectIri"
      required
    >
      <Input v-model:value="form.subjectIri" :disabled="!canEdit" :aria-label="t('label.subject')" />
    </Form.Item>

    <template v-if="isClassExpressionAxiom(form.axiomType)">
      <div
        v-for="(expression, index) in form.expressions"
        :key="index"
        class="ontology-axiom-editor__expression"
        :data-testid="`ontology-axiom-expression-${index}`"
      >
        <Form.Item :label="t('label.type')">
          <Select
            v-model:value="expression.kind"
            :disabled="!canEdit"
            :aria-label="t('label.type')"
            :options="EXPRESSION_KINDS.map((id) => ({ value: id, label: id }))"
          />
        </Form.Item>
        <Form.Item v-if="expression.kind === 'NAMED_CLASS'" :label="t('label.concept-iri')">
          <Input v-model:value="expression.classIri" :disabled="!canEdit" :aria-label="t('label.concept-iri')" />
        </Form.Item>
        <Form.Item v-if="expression.kind === 'ONE_OF'" :label="t('label.concept-iri')">
          <Input.TextArea
            :value="(expression.individualIris ?? []).join('\n')"
            :disabled="!canEdit"
            :aria-label="t('label.concept-iri')"
            :placeholder="t('message.ontology-iri-per-line')"
            :rows="3"
            @update:value="expression.individualIris = String($event ?? '').split('\n').map((line) => line.trim()).filter(Boolean)"
          />
        </Form.Item>
        <template v-if="expression.kind === 'RESTRICTION'">
          <Form.Item :label="t('label.property-iri')">
            <Input v-model:value="expression.propertyIri" :disabled="!canEdit" :aria-label="t('label.property-iri')" />
          </Form.Item>
          <Form.Item :label="t('label.type')">
            <Select
              v-model:value="expression.restrictionKind"
              :disabled="!canEdit"
              :options="RESTRICTION_KINDS.map((id) => ({ value: id, label: id }))"
            />
          </Form.Item>
          <Form.Item v-if="expression.restrictionKind === 'MIN' || expression.restrictionKind === 'MAX' || expression.restrictionKind === 'EXACT'" :label="t('label.type')">
            <InputNumber v-model:value="expression.cardinality" :disabled="!canEdit" />
          </Form.Item>
          <Form.Item :label="t('label.concept-iri')">
            <Input
              :value="expression.filler?.classIri ?? expression.individualIri ?? ''"
              :disabled="!canEdit"
              :aria-label="t('label.concept-iri')"
              @update:value="
                expression.restrictionKind === 'VALUE'
                  ? (expression.individualIri = String($event ?? ''))
                  : (expression.filler = { kind: 'NAMED_CLASS', classIri: String($event ?? '') })
              "
            />
          </Form.Item>
        </template>
        <template v-if="expression.kind === 'INTERSECTION' || expression.kind === 'UNION'">
          <Input.TextArea
            :value="(expression.operands ?? []).map((item) => item.classIri ?? '').join('\n')"
            :disabled="!canEdit"
            :placeholder="t('message.ontology-iri-per-line')"
            :rows="3"
            @update:value="
              expression.operands = String($event ?? '')
                .split('\n')
                .map((line) => line.trim())
                .filter(Boolean)
                .map((classIri) => ({ kind: 'NAMED_CLASS', classIri }))
            "
          />
        </template>
        <Button v-if="canEdit" type="link" @click="form.expressions.splice(index, 1)">{{ t('label.delete') }}</Button>
      </div>
      <Button v-if="canEdit" data-testid="ontology-add-axiom-expression" @click="form.expressions.push(emptyExpression())">
        {{ t('label.add-entity', { entity: t('label.constraint') }) }}
      </Button>
    </template>

    <template v-else>
      <Form.Item
        :label="`${t('label.property')} ${t('label.concept-iri')}`"
        :validate-status="errors.propertyIri ? 'error' : ''"
        :help="errors.propertyIri"
      >
        <Input v-model:value="form.propertyIri" :disabled="!canEdit" :aria-label="`${t('label.property')} ${t('label.concept-iri')}`" />
      </Form.Item>
      <Form.Item
        v-if="form.axiomType === 'OBJECT_PROPERTY_ASSERTION'"
        :label="`${t('label.target')} ${t('label.concept-iri')}`"
        :validate-status="errors.targetIri ? 'error' : ''"
        :help="errors.targetIri"
      >
        <Input v-model:value="form.targetIri" :disabled="!canEdit" :aria-label="`${t('label.target')} ${t('label.concept-iri')}`" />
      </Form.Item>
      <template v-if="form.axiomType === 'DATA_PROPERTY_ASSERTION'">
        <Form.Item :label="t('label.value')">
          <Input v-model:value="form.literalValue" :disabled="!canEdit" :aria-label="t('label.value')" />
        </Form.Item>
        <Form.Item :label="`${t('label.data-type')} ${t('label.concept-iri')}`">
          <Input v-model:value="form.literalDatatypeIri" :disabled="!canEdit" :aria-label="`${t('label.data-type')} ${t('label.concept-iri')}`" />
        </Form.Item>
      </template>
    </template>

    <Typography.Text v-if="saveError" type="danger">{{ saveError }}</Typography.Text>
    <Button
      html-type="submit"
      type="primary"
      :disabled="!canEdit || saving || !isOntologyAxiomReady(form)"
      :loading="saving"
    >
      {{ t('label.save') }}
    </Button>
  </Form>
</template>

<style scoped>
.ontology-axiom-editor__expression {
  display: grid;
  gap: 8px;
  margin-bottom: 12px;
  padding: 12px;
  border: 1px solid var(--sm-border-secondary);
  border-radius: var(--sm-border-radius);
}
</style>
