<!--
  Official OntologyAiDomainPanel: describe a domain, generate a reviewable
  Draft payload, then persist it only after an explicit create.
-->
<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { Button, Card, Input, Typography, message } from 'ant-design-vue';
import { useI18n } from 'vue-i18n';
import { createOntologyChangeSet, generateOntologyDomainDraft } from '@/api/ontologyEdit';
import type { CreateOntologyChangeSetRequest } from '@/types/ontologyEdit';
import { glossaryFqn, type OntologyAiGlossary } from './ontologyAiAssistant';

const props = defineProps<{
  glossary: OntologyAiGlossary;
}>();

const { t } = useI18n();
const form = reactive({
  changeSetName: '',
  description: '',
  displayName: '',
  domainDescription: '',
});
const result = ref<{ displayName?: string; description?: string; operations?: unknown[]; raw?: CreateOntologyChangeSetRequest }>();
const isGenerating = ref(false);
const isCreating = ref(false);
const isCreated = ref(false);
const canGenerate = computed(() =>
  Object.values(form).every((value) => value.trim().length > 0),
);

function updateField(field: keyof typeof form, value: string): void {
  form[field] = value;
  result.value = undefined;
  isCreated.value = false;
}

async function handleGenerate(): Promise<void> {
  isGenerating.value = true;
  try {
    const generated = await generateOntologyDomainDraft({
      changeSetName: form.changeSetName.trim(),
      description: form.description.trim(),
      displayName: form.displayName.trim(),
      domainDescription: form.domainDescription.trim(),
      glossary: glossaryFqn(props.glossary),
      maxConcepts: 25,
    });
    const draft = (generated.draft ?? {}) as CreateOntologyChangeSetRequest;
    result.value = {
      displayName: draft.displayName,
      description: draft.description,
      operations: draft.operations,
      raw: draft,
    };
  } catch {
    message.error(t('server.unexpected-error'));
  } finally {
    isGenerating.value = false;
  }
}

async function handleCreateDraft(): Promise<void> {
  if (!result.value?.raw) {
    return;
  }
  isCreating.value = true;
  try {
    await createOntologyChangeSet(result.value.raw);
    isCreated.value = true;
    message.success(t('message.ontology-ai-draft-created'));
  } catch {
    message.error(t('server.unexpected-error'));
  } finally {
    isCreating.value = false;
  }
}
</script>

<template>
  <div class="ontology-ai-panel">
    <div>
      <Typography.Title :level="4">{{ t('label.domain-draft') }}</Typography.Title>
      <Typography.Paragraph type="secondary">
        {{ t('message.ontology-ai-domain-description') }}
      </Typography.Paragraph>
    </div>
    <div class="ontology-ai-domain-grid">
      <label class="ontology-ai-field">
        <span>{{ t('label.change-set-name') }}</span>
        <Input
          :value="form.changeSetName"
          :aria-label="t('label.change-set-name')"
          @update:value="updateField('changeSetName', $event)"
        />
      </label>
      <label class="ontology-ai-field">
        <span>{{ t('label.display-name') }}</span>
        <Input
          :value="form.displayName"
          :aria-label="t('label.display-name')"
          @update:value="updateField('displayName', $event)"
        />
      </label>
    </div>
    <label class="ontology-ai-field">
      <span>{{ t('label.draft-description') }}</span>
      <Input.TextArea
        :value="form.description"
        :rows="3"
        :aria-label="t('label.draft-description')"
        @update:value="updateField('description', $event)"
      />
    </label>
    <label class="ontology-ai-field">
      <span>{{ t('label.domain-description') }}</span>
      <Input.TextArea
        :value="form.domainDescription"
        :rows="5"
        :placeholder="t('message.ontology-ai-domain-placeholder')"
        :aria-label="t('label.domain-description')"
        @update:value="updateField('domainDescription', $event)"
      />
    </label>
    <div>
      <Button
        type="primary"
        data-testid="generate-domain-draft"
        :disabled="!canGenerate"
        :loading="isGenerating"
        @click="handleGenerate"
      >
        {{ t('label.generate-draft') }}
      </Button>
    </div>
    <Card v-if="result" data-testid="ontology-ai-domain-preview" size="small">
      <template #title>{{ result.displayName }}</template>
      <template #extra>
        {{ t('message.ontology-ai-domain-preview', { count: result.operations?.length ?? 0 }) }}
      </template>
      <Typography.Paragraph type="secondary">{{ result.description }}</Typography.Paragraph>
      <div class="ontology-ai-panel__footer">
        <Button
          type="primary"
          data-testid="create-generated-domain-draft"
          :disabled="isCreated"
          :loading="isCreating"
          @click="handleCreateDraft"
        >
          {{ isCreated ? t('label.draft-created') : t('label.create-draft') }}
        </Button>
      </div>
    </Card>
  </div>
</template>

<style scoped>
.ontology-ai-panel {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.ontology-ai-domain-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 16px;
}
.ontology-ai-field {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.ontology-ai-panel__footer {
  display: flex;
  justify-content: flex-end;
}
</style>
