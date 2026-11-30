<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!-- Official OntologyNewClassPanel: the panel itself calls
     getOntologyState + buildNewClassChangeSet + useOntologyChangeSetApply.start,
     with the official NewClassDraft field set, create-class / retry, and
     lock when apply is in flight or outcome-unknown. -->
<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Alert, Button, Checkbox, Input, Select, Tag, Typography } from 'ant-design-vue';
import { CloseOutlined } from '@ant-design/icons-vue';
import { useAuthStore } from '@/stores/auth';
import { getOntologyState } from '@/api/ontologyEdit';
import type { EntityRef } from '@/types/api';
import type { Ontology } from '@/types/ontology';
import type { OntologyStudioModel } from './ontologyGraph';
import { useOntologyChangeSetApply } from './useOntologyChangeSetApply';
import { useOntologyDraftContext } from './useOntologyDraftGuard';
import { useUserTeamOptions, type EntityReferenceOption } from './useUserTeamOptions';
import {
  buildNewClassChangeSet,
  STUDIO_DATATYPE_OPTIONS,
  type NewClassDraft,
  type OwnPropertyDraft,
  type StudioDatatype,
} from './ontologyNativeChangeSet';
import {
  classLocalName,
  distinctChipValues,
  inheritedClassProperties,
  isValidClassIdentity,
  isValidLocalName,
  isValidOwnProperty,
  ownPropertyDraft,
  ownPropertyTypeLabel,
} from './OntologyNewClassPanel.utils';
import { isAbsoluteOntologyIri } from './ontologyAuthoring';

const DATATYPE_LABEL_KEYS: Record<StudioDatatype | 'object', string> = {
  boolean: 'label.boolean',
  date: 'label.date',
  dateTime: 'label.date-time',
  decimal: 'label.decimal',
  enum: 'label.enum',
  integer: 'label.integer',
  object: 'label.object',
  string: 'label.string',
};

const props = defineProps<{
  ontology: Ontology;
  model: OntologyStudioModel;
  canCreate: boolean;
  canCreateProperty: boolean;
  canCreateAxiom: boolean;
  onBeforeCreate: () => void;
  onCreated: (iri: string) => Promise<boolean>;
  onLockChange?: (locked: boolean) => void;
}>();

const emit = defineEmits<{
  close: [];
}>();

const { t } = useI18n();
const authStore = useAuthStore();
const draftGuard = useOntologyDraftContext();
const ownerPicker = useUserTeamOptions();
const label = ref('');
const manualName = ref<string | undefined>(undefined);
const localName = computed(() => manualName.value ?? classLocalName(label.value));
const description = ref('');
const source = ref('');
const isAbstract = ref(false);
const synonyms = ref<string[]>([]);
const synonym = ref('');
const properties = ref<OwnPropertyDraft[]>([]);
const propertyName = ref('');
const datatype = ref<StudioDatatype | 'object'>('string');
const range = ref('');
const identifier = ref(false);
const enumInput = ref('');
const enumValues = ref<string[]>([]);
const parentIris = ref<string[]>([]);
const equivalentIris = ref<string[]>([]);
const disjointIris = ref<string[]>([]);
const owners = ref<EntityReferenceOption[]>([]);
const preparing = ref(false);
const reconciling = ref(false);
const refreshFailed = ref(false);
const attemptIri = ref('');
const submitting = ref(false);

onMounted(() => {
  const user = authStore.user;
  if (user?.id) {
    const display = String(user.displayName ?? user.name ?? user.id);
    owners.value = [
      {
        id: user.id,
        label: `${display} (${t('label.you')})`,
        value: {
          id: user.id,
          type: 'user',
          name: user.name as string | undefined,
          displayName: user.displayName as string | undefined,
          fullyQualifiedName: user.fullyQualifiedName as string | undefined,
        },
      },
    ];
  }
});

const conceptOptions = computed(() =>
  props.model.concepts
    .filter((concept) => concept.iri)
    .map((concept) => ({ value: concept.iri as string, label: concept.displayName ?? concept.name })),
);
const needsAxioms = computed(
  () => parentIris.value.length + equivalentIris.value.length + disjointIris.value.length > 0,
);
const permitted = computed(() =>
  [props.canCreate, properties.value.length === 0 || props.canCreateProperty, !needsAxioms.value || props.canCreateAxiom].every(
    Boolean,
  ),
);
const apply = useOntologyChangeSetApply({
  canApply: () => permitted.value,
  rebuildAfterFailure: true,
  onApplied: () => {
    draftGuard.setDirty('ontology-new-class', false);
    void reconcile();
  },
});
const leaveLocked = computed(() => preparing.value || reconciling.value || apply.configurationLocked.value);
const locked = computed(() => leaveLocked.value || apply.status.value.kind === 'applied');

watch(
  leaveLocked,
  (value) => {
    draftGuard.setLocked('ontology-new-class', value);
    props.onLockChange?.(value);
  },
  { immediate: true },
);

onBeforeUnmount(() => {
  draftGuard.setLocked('ontology-new-class', false);
  draftGuard.setDirty('ontology-new-class', false);
  props.onLockChange?.(false);
});

watch(
  [label, manualName, description, source, isAbstract, synonyms, synonym, properties, parentIris, equivalentIris, disjointIris, owners],
  () => {
    const dirty = Boolean(
      label.value ||
        manualName.value ||
        description.value ||
        source.value ||
        isAbstract.value ||
        synonyms.value.length ||
        synonym.value ||
        properties.value.length,
    );
    draftGuard.setDirty('ontology-new-class', dirty);
  },
);

const valid = computed(() => isValidClassIdentity(props.model, label.value, localName.value, source.value));
const propertyInput = computed(() => ({
  name: propertyName.value,
  datatype: datatype.value,
  range: range.value,
  isIdentifier: identifier.value,
  values: enumValues.value,
}));
const rowValid = computed(() =>
  isValidOwnProperty(props.model, properties.value, localName.value, propertyInput.value),
);
const inherited = computed(() => inheritedClassProperties(props.model, parentIris.value));

function selectedOwners(): EntityRef[] {
  return owners.value.map((option) => option.value);
}

async function reconcile(): Promise<void> {
  reconciling.value = true;
  refreshFailed.value = false;
  try {
    const ok = await props.onCreated(attemptIri.value);
    if (!ok) {
      refreshFailed.value = true;
    }
  } catch {
    refreshFailed.value = true;
  } finally {
    reconciling.value = false;
  }
}

async function create(): Promise<void> {
  if (!valid.value || !permitted.value || locked.value || submitting.value) {
    return;
  }
  submitting.value = true;
  preparing.value = true;
  refreshFailed.value = false;
  try {
    const state = await getOntologyState(props.ontology.id);
    if (state.workingRevision === undefined) {
      throw new Error('workingRevision');
    }
    const draft: NewClassDraft = {
      label: label.value,
      localName: localName.value,
      synonyms: distinctChipValues([...synonyms.value, synonym.value]),
      description: description.value,
      definitionSource: source.value,
      parentIris: parentIris.value,
      equivalentIris: equivalentIris.value,
      disjointIris: disjointIris.value,
      abstract: isAbstract.value,
      owners: selectedOwners(),
      ownProperties: properties.value,
    };
    const plan = buildNewClassChangeSet(props.ontology, draft, `class-${crypto.randomUUID()}`, state.workingRevision);
    attemptIri.value = (props.ontology.namespace ?? '') + localName.value;
    props.onBeforeCreate();
    await apply.start(plan);
  } catch {
    refreshFailed.value = true;
  } finally {
    preparing.value = false;
    submitting.value = false;
  }
}

function addSynonymFromInput(value: string): void {
  if (value.includes(',')) {
    const parts = value.split(',');
    synonyms.value = distinctChipValues([...synonyms.value, ...parts.slice(0, -1)]);
    synonym.value = parts.at(-1) ?? '';
    return;
  }
  synonym.value = value;
}

function commitSynonym(): void {
  synonyms.value = distinctChipValues([...synonyms.value, synonym.value]);
  synonym.value = '';
}

function addProperty(): void {
  if (!rowValid.value || locked.value || !props.canCreateProperty) {
    return;
  }
  properties.value = [...properties.value, ownPropertyDraft(propertyInput.value)];
  propertyName.value = '';
  enumValues.value = [];
  enumInput.value = '';
  identifier.value = false;
}

function addEnumValue(): void {
  enumValues.value = distinctChipValues([...enumValues.value, enumInput.value]);
  enumInput.value = '';
}

function onOwnerChange(ids: string[]): void {
  const selected = new Map(owners.value.map((option) => [option.id, option]));
  for (const option of ownerPicker.options) {
    selected.set(option.id, option);
  }
  owners.value = ids.flatMap((id) => {
    const option = selected.get(id);
    return option ? [option] : [];
  });
}

const ownerSelectOptions = computed(() => {
  const merged = new Map<string, EntityReferenceOption>();
  for (const option of owners.value) {
    merged.set(option.id, option);
  }
  for (const option of ownerPicker.options) {
    merged.set(option.id, option);
  }
  return [...merged.values()].map((option) => ({ value: option.id, label: option.label }));
});

const isBusy = computed(() => preparing.value || apply.status.value.kind === 'busy');
const showRetryApplied = computed(() => apply.status.value.kind === 'applied');
const showRetryUnknown = computed(() => apply.outcomeUnknown.value);
</script>

<template>
  <aside class="ontology-new-class-panel" data-testid="ontology-new-class-panel" :aria-label="t('label.new-class')">
    <div class="ontology-new-class-panel__header">
      <Typography.Text strong>{{ t('label.new-class') }}</Typography.Text>
      <Button type="text" size="small" data-testid="ontology-new-class-close" :disabled="leaveLocked" @click="emit('close')">
        <CloseOutlined />
      </Button>
    </div>
    <div class="ontology-new-class-panel__body">
      <Typography.Text strong>{{ t('label.identity') }}</Typography.Text>
      <label>{{ t('label.label') }}</label>
      <Input
        :value="label"
        data-testid="new-class-label"
        :disabled="locked"
        @update:value="(value: string) => (label = value)"
      />
      <label>{{ t('label.local-name') }}</label>
      <Input
        :value="localName"
        data-testid="new-class-local-name"
        :disabled="locked"
        :status="localName && !isValidLocalName(localName) ? 'error' : undefined"
        @update:value="(value: string) => (manualName = value)"
      />
      <Typography.Text type="secondary" data-testid="new-class-iri" class="ontology-new-class-panel__iri">
        {{ (ontology.namespace ?? '') + localName }}
      </Typography.Text>
      <label>{{ t('label.alternative-label-plural') }}</label>
      <Input
        :value="synonym"
        data-testid="new-class-synonyms"
        :disabled="locked"
        @update:value="(value: string) => addSynonymFromInput(value)"
        @keydown.enter.prevent="commitSynonym"
      />
      <div class="ontology-new-class-panel__chips">
        <Tag v-for="item in synonyms" :key="item" :closable="!locked" @close="synonyms = synonyms.filter((entry) => entry !== item)">
          {{ item }}
        </Tag>
      </div>
      <Typography.Text strong>{{ t('label.definition') }}</Typography.Text>
      <label>{{ t('label.description') }}</label>
      <Input.TextArea
        :value="description"
        :rows="3"
        data-testid="new-class-description"
        :disabled="locked"
        @update:value="(value: string) => (description = value)"
      />
      <label>{{ t('label.definition-source') }}</label>
      <Input
        :value="source"
        data-testid="new-class-source"
        :disabled="locked"
        :status="source && !isAbsoluteOntologyIri(source) ? 'error' : undefined"
        @update:value="(value: string) => (source = value)"
      />
      <Typography.Text strong>{{ t('label.axiom-plural') }}</Typography.Text>
      <label>{{ t('label.subclass-of') }}</label>
      <Select
        v-model:value="parentIris"
        mode="multiple"
        allow-clear
        data-testid="new-class-parents"
        :options="conceptOptions"
        :disabled="locked || !canCreateAxiom"
      />
      <Typography.Text v-if="parentIris.length === 0" type="secondary">
        {{ t('message.ontology-top-level-class') }}
      </Typography.Text>
      <Tag v-else-if="parentIris.length >= 2" data-testid="new-class-polyhierarchy">{{ t('label.polyhierarchy') }}</Tag>
      <label>{{ t('label.equivalent-to') }}</label>
      <Select
        v-model:value="equivalentIris"
        mode="multiple"
        allow-clear
        data-testid="new-class-equivalent"
        :options="conceptOptions"
        :disabled="locked || !canCreateAxiom"
      />
      <label>{{ t('label.disjoint-with') }}</label>
      <Select
        v-model:value="disjointIris"
        mode="multiple"
        allow-clear
        data-testid="new-class-disjoint"
        :options="conceptOptions"
        :disabled="locked || !canCreateAxiom"
      />
      <Checkbox :checked="isAbstract" :disabled="locked" data-testid="new-class-abstract" @update:checked="(value: boolean) => (isAbstract = value)">
        {{ t('label.abstract') }}
      </Checkbox>
      <Typography.Text strong>{{ t('label.inherited-property-plural') }}</Typography.Text>
      <Typography.Text v-for="row in inherited" :key="row.property.id" type="secondary">
        {{ row.property.displayName ?? row.property.name }} ·
        {{ t('label.from-parent', { parent: row.parent.displayName ?? row.parent.name }) }}
      </Typography.Text>
      <Typography.Text strong>{{ t('label.own-property-plural') }}</Typography.Text>
      <div v-for="(property, index) in properties" :key="property.name + index" class="ontology-new-class-panel__property">
        <span>{{ property.name }} · {{ ownPropertyTypeLabel(property) }}</span>
        <Button type="text" size="small" :disabled="locked" @click="properties = properties.filter((item) => item !== property)">
          <CloseOutlined />
        </Button>
      </div>
      <label>{{ t('label.property-name') }}</label>
      <Input v-model:value="propertyName" data-testid="new-class-property-name" :disabled="locked || !canCreateProperty" />
      <label>{{ t('label.type') }}</label>
      <Select
        v-model:value="datatype"
        data-testid="new-class-property-type"
        :disabled="locked || !canCreateProperty"
        :options="STUDIO_DATATYPE_OPTIONS.map((item) => ({ value: item, label: t(DATATYPE_LABEL_KEYS[item]) }))"
      />
      <template v-if="datatype === 'object'">
        <label>{{ t('label.range') }}</label>
        <Select
          v-model:value="range"
          allow-clear
          data-testid="new-class-property-range"
          :options="conceptOptions"
          :disabled="locked || !canCreateProperty"
        />
      </template>
      <template v-if="datatype === 'enum'">
        <label>{{ t('label.allowed-values') }}</label>
        <Input
          v-model:value="enumInput"
          data-testid="new-class-enum-value"
          :disabled="locked || !canCreateProperty"
          @keydown.enter.prevent="addEnumValue"
        />
        <Tag v-for="item in enumValues" :key="item" :closable="!locked" @close="enumValues = enumValues.filter((entry) => entry !== item)">
          {{ item }}
        </Tag>
        <Typography.Text v-if="enumValues.length < 2" type="secondary">{{ t('message.ontology-enum-minimum') }}</Typography.Text>
      </template>
      <Checkbox :checked="identifier" :disabled="locked || !canCreateProperty" @update:checked="(value: boolean) => (identifier = value)">
        {{ t('label.identifier') }}
      </Checkbox>
      <Button data-testid="new-class-add-property" :disabled="!rowValid || locked || !canCreateProperty" @click="addProperty">
        {{ t('label.add') }}
      </Button>
      <Typography.Text strong>{{ t('label.governance') }}</Typography.Text>
      <label>{{ t('label.layer') }}</label>
      <Input
        :value="ontology.layer === 'L2' ? `L2 ${t('label.industry')}` : (ontology.layer ?? '')"
        disabled
        data-testid="new-class-layer"
      />
      <label>{{ t('label.owner-plural') }}</label>
      <Select
        :value="owners.map((item) => item.id)"
        mode="multiple"
        allow-clear
        data-testid="new-class-owners"
        :options="ownerSelectOptions"
        :disabled="locked"
        :filter-option="false"
        @focus="ownerPicker.onFocus"
        @search="(text: string) => ownerPicker.onSearchChange(text)"
        @update:value="(ids: string[]) => onOwnerChange(ids)"
      />
      <Alert type="info" show-icon :message="t('message.ontology-class-draft-notice')" />
    </div>
    <div class="ontology-new-class-panel__footer">
      <Alert v-if="refreshFailed" type="warning" show-icon :message="t('message.ontology-class-refresh-failed')" />
      <Alert v-if="apply.status.kind === 'blocked'" type="error" show-icon :message="apply.status.message" />
      <Button v-if="showRetryApplied" :loading="reconciling" data-testid="new-class-retry" @click="reconcile">
        {{ t('label.retry') }}
      </Button>
      <Button v-else-if="showRetryUnknown" :disabled="!permitted" data-testid="new-class-retry" @click="apply.retry">
        {{ t('label.retry') }}
      </Button>
      <Button
        v-else
        type="primary"
        data-testid="new-class-create"
        :disabled="!valid || !permitted || locked"
        :loading="isBusy"
        @click="create"
      >
        {{ t('label.create-class') }}
      </Button>
    </div>
  </aside>
</template>

<style scoped>
.ontology-new-class-panel {
  display: flex;
  flex-direction: column;
  width: 360px;
  flex-shrink: 0;
  min-height: 0;
  height: 100%;
  overflow: hidden;
  border-left: 1px solid var(--sm-border-secondary);
  background: var(--sm-bg-container);
}
.ontology-new-class-panel__header,
.ontology-new-class-panel__footer {
  display: flex;
  flex-shrink: 0;
  flex-direction: column;
  gap: 8px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--sm-border-secondary);
}
.ontology-new-class-panel__header {
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
}
.ontology-new-class-panel__footer {
  border-bottom: none;
  border-top: 1px solid var(--sm-border-secondary);
}
.ontology-new-class-panel__body {
  display: flex;
  min-height: 0;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 8px;
  overflow-y: auto;
  padding: 16px;
}
.ontology-new-class-panel__iri {
  word-break: break-all;
}
.ontology-new-class-panel__chips,
.ontology-new-class-panel__property {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  align-items: center;
}
</style>
