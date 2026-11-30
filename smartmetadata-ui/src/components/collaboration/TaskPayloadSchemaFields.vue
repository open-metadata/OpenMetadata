<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official TaskPayloadSchemaFields: render the resolved form/ui schema
 * for a tag (or other) task payload. Hidden widgets are omitted.
 * tagsTabs uses official Current/Diff/New + TagSuggestion and writes
 * tagsToAdd / tagsToRemove the official way.
 */
import { computed } from 'vue';
import { Checkbox, Input, InputNumber, Select } from 'ant-design-vue';
import type { JsonSchemaObject } from '@/api/taskFormSchemas';
import TagsTabs from './TagsTabs.vue';
import TagSuggestion from './TagSuggestion.vue';
import type { TaskTagLabel } from '@/utils/taskField';

const props = defineProps<{
  payload: Record<string, unknown>;
  schema?: JsonSchemaObject;
  uiSchema?: JsonSchemaObject;
}>();

const emit = defineEmits<{
  change: [payload: Record<string, unknown>];
}>();

type FieldSchema = {
  type?: string;
  title?: string;
  description?: string;
  enum?: string[];
};

const properties = computed(() => (props.schema?.properties as Record<string, FieldSchema>) ?? {});

const orderedFields = computed(() => {
  const uiOrder = props.uiSchema?.['ui:order'];
  const propertyKeys = Object.keys(properties.value);
  if (!Array.isArray(uiOrder)) {
    return propertyKeys;
  }
  const order = uiOrder.filter((key): key is string => typeof key === 'string');
  return [...order.filter((key) => propertyKeys.includes(key)), ...propertyKeys.filter((key) => !order.includes(key))];
});

function widgetOf(fieldName: string): unknown {
  const fieldUi = props.uiSchema?.[fieldName] as JsonSchemaObject | undefined;
  return fieldUi?.['ui:widget'];
}

function isHidden(fieldName: string): boolean {
  return widgetOf(fieldName) === 'hidden';
}

function labelOf(fieldName: string, fieldSchema?: FieldSchema): string {
  return fieldSchema?.title || fieldName;
}

function updateField(fieldName: string, value: unknown): void {
  emit('change', { ...props.payload, [fieldName]: value });
}

function suggestedTags(): TaskTagLabel[] {
  const currentTags = (props.payload.currentTags as TaskTagLabel[] | undefined) ?? [];
  const tagsToAdd = (props.payload.tagsToAdd as TaskTagLabel[] | undefined) ?? [];
  const tagsToRemove = (props.payload.tagsToRemove as TaskTagLabel[] | undefined) ?? [];
  const removed = new Set(tagsToRemove.map((tag) => tag.tagFQN));
  const merged = [
    ...currentTags.filter((tag) => !removed.has(tag.tagFQN)),
    ...tagsToAdd,
  ];
  const seen = new Set<string>();
  return merged.filter((tag) => {
    if (seen.has(tag.tagFQN)) {
      return false;
    }
    seen.add(tag.tagFQN);
    return true;
  });
}

function onSuggestedTagsChange(newTags: TaskTagLabel[]): void {
  const currentTags = (props.payload.currentTags as TaskTagLabel[] | undefined) ?? [];
  const currentFqns = new Set(currentTags.map((tag) => tag.tagFQN));
  const newFqns = new Set(newTags.map((tag) => tag.tagFQN));
  emit('change', {
    ...props.payload,
    tagsToAdd: newTags.filter((tag) => !currentFqns.has(tag.tagFQN)),
    tagsToRemove: currentTags.filter((tag) => !newFqns.has(tag.tagFQN)),
  });
}
</script>

<template>
  <div class="task-payload-schema-fields" data-testid="task-payload-schema-fields">
    <template v-for="fieldName in orderedFields" :key="fieldName">
      <div v-if="!isHidden(fieldName)" class="task-payload-schema-fields__item">
        <label class="task-payload-schema-fields__label">{{ labelOf(fieldName, properties[fieldName]) }}</label>
        <TagsTabs
          v-if="widgetOf(fieldName) === 'tagsTabs'"
          :tags="(payload.currentTags as TaskTagLabel[]) ?? []"
          :value="suggestedTags()"
          @change="onSuggestedTagsChange"
        />
        <TagSuggestion
          v-else-if="widgetOf(fieldName) === 'tagSelector'"
          :value="(payload[fieldName] as TaskTagLabel[]) ?? []"
          @change="(tags) => updateField(fieldName, tags)"
        />
        <Select
          v-else-if="properties[fieldName]?.enum?.length"
          :value="payload[fieldName] as string | undefined"
          :options="(properties[fieldName]?.enum ?? []).map((item) => ({ label: item, value: item }))"
          allow-clear
          @change="(value) => updateField(fieldName, value)"
        />
        <InputNumber
          v-else-if="properties[fieldName]?.type === 'number'"
          :value="payload[fieldName] as number | undefined"
          style="width: 100%"
          @change="(value) => updateField(fieldName, value)"
        />
        <Checkbox
          v-else-if="properties[fieldName]?.type === 'boolean'"
          :checked="Boolean(payload[fieldName])"
          @change="(event) => updateField(fieldName, event.target.checked)"
        >
          {{ labelOf(fieldName, properties[fieldName]) }}
        </Checkbox>
        <Input.TextArea
          v-else-if="widgetOf(fieldName) === 'textarea' || properties[fieldName]?.type === 'object' || properties[fieldName]?.type === 'array'"
          :value="typeof payload[fieldName] === 'string' ? (payload[fieldName] as string) : JSON.stringify(payload[fieldName] ?? '', null, 2)"
          :rows="4"
          @change="(event) => updateField(fieldName, event.target.value)"
        />
        <Input
          v-else
          :value="(payload[fieldName] as string | undefined) ?? ''"
          @change="(event) => updateField(fieldName, event.target.value)"
        />
        <p v-if="properties[fieldName]?.description" class="task-payload-schema-fields__help">
          {{ properties[fieldName]?.description }}
        </p>
      </div>
    </template>
  </div>
</template>

<style scoped>
.task-payload-schema-fields {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.task-payload-schema-fields__item {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.task-payload-schema-fields__label {
  font-weight: 500;
}
.task-payload-schema-fields__help {
  margin: 0;
  color: var(--sm-text-secondary);
  font-size: 12px;
}
</style>
