<!--
  Official OntologyAiMappingPanel: propose mappings to named standards
  and persist an accepted proposal as a Draft. Dismissal stays local.
-->
<script setup lang="ts">
import { computed, ref } from 'vue';
import { Alert, Button, Input, Typography, message } from 'ant-design-vue';
import { useI18n } from 'vue-i18n';
import { createOntologyChangeSet, suggestOntologyMappings } from '@/api/ontologyEdit';
import type { OntologyGraphData } from '@/features/ontology/ontologyGraph';
import type { OntologyMappingSuggestion } from '@/types/ontologyEdit';
import OntologyAiSuggestionCard from './OntologyAiSuggestionCard.vue';
import {
  buildMappingSourceTermIds,
  glossaryFqn,
  mappingDraftOperation,
  proposalChangeSet,
  type OntologyAiGlossary,
} from './ontologyAiAssistant';

const props = defineProps<{
  canCreateDraft: boolean;
  glossary: OntologyAiGlossary;
  graphData: OntologyGraphData | null;
}>();

const { t } = useI18n();
const standardsText = ref('');
const instructions = ref('');
const suggestions = ref<OntologyMappingSuggestion[]>([]);
const isGenerating = ref(false);
const acceptingId = ref<string | undefined>();
const hasGenerated = ref(false);
const sourceTermIds = computed(() => buildMappingSourceTermIds(props.graphData, props.glossary.id));
const standards = computed(() =>
  Array.from(
    new Set(
      standardsText.value
        .split(',')
        .map((item) => item.trim())
        .filter(Boolean),
    ),
  ).slice(0, 10),
);
const canGenerate = computed(() => sourceTermIds.value.length > 0 && standards.value.length > 0);

async function handleGenerate(): Promise<void> {
  isGenerating.value = true;
  try {
    const result = await suggestOntologyMappings({
      glossary: glossaryFqn(props.glossary),
      instructions: instructions.value.trim() || undefined,
      maxSuggestions: 10,
      sourceTermIds: sourceTermIds.value,
      standards: standards.value,
    });
    suggestions.value = result.suggestions;
    hasGenerated.value = true;
  } catch {
    message.error(t('server.unexpected-error'));
  } finally {
    isGenerating.value = false;
  }
}

async function handleAccept(suggestion: OntologyMappingSuggestion): Promise<void> {
  acceptingId.value = suggestion.id;
  try {
    const request = proposalChangeSet(
      props.glossary,
      suggestion.id,
      t('label.ai-mapping-proposal'),
      t('message.ontology-ai-proposal-draft-description'),
      mappingDraftOperation(suggestion),
    );
    await createOntologyChangeSet(request);
    suggestions.value = suggestions.value.filter((item) => item.id !== suggestion.id);
    message.success(t('message.ontology-ai-draft-created'));
  } catch {
    message.error(t('server.unexpected-error'));
  } finally {
    acceptingId.value = undefined;
  }
}

function handleDismiss(id: string): void {
  suggestions.value = suggestions.value.filter((item) => item.id !== id);
}

function sourceLabel(suggestion: OntologyMappingSuggestion): string {
  const sourceId = typeof suggestion.operation.targetId === 'string' ? suggestion.operation.targetId : '';
  const sourceNode = props.graphData?.nodes.find((node) => {
    const loose = node as { termId?: string; entityRef?: { id?: string }; id: string };
    return (loose.termId ?? loose.entityRef?.id ?? loose.id) === sourceId;
  });
  return sourceNode?.label ?? t('label.concept');
}
</script>

<template>
  <div class="ontology-ai-panel">
    <div>
      <Typography.Title :level="4">{{ t('label.mapping-suggestions') }}</Typography.Title>
      <Typography.Paragraph type="secondary">
        {{ t('message.ontology-ai-mapping-description') }}
      </Typography.Paragraph>
    </div>
    <label class="ontology-ai-field">
      <span>{{ t('label.standard-plural') }}</span>
      <Input
        v-model:value="standardsText"
        :placeholder="t('message.ontology-ai-standards-placeholder')"
        :aria-label="t('label.standard-plural')"
      />
    </label>
    <label class="ontology-ai-field">
      <span>{{ t('label.instructions') }}</span>
      <Input.TextArea
        v-model:value="instructions"
        :rows="3"
        :placeholder="t('message.ontology-ai-instructions-placeholder')"
        :aria-label="t('label.instructions')"
      />
    </label>
    <Alert v-if="sourceTermIds.length === 0" type="warning" :message="t('message.ontology-ai-mapping-scope-empty')" />
    <div>
      <Button
        type="primary"
        data-testid="generate-mapping-suggestions"
        :disabled="!canGenerate"
        :loading="isGenerating"
        @click="handleGenerate"
      >
        {{ t('label.generate-suggestions') }}
      </Button>
    </div>
    <Alert v-if="hasGenerated && suggestions.length === 0" type="info" :message="t('message.ontology-ai-no-suggestions')" />
    <div class="ontology-ai-suggestions">
      <OntologyAiSuggestionCard
        v-for="suggestion in suggestions"
        :key="suggestion.id"
        :can-accept="canCreateDraft"
        :confidence="suggestion.confidence ?? 0"
        :is-accepting="acceptingId === suggestion.id"
        :rationale="suggestion.rationale ?? ''"
        :subtitle="typeof suggestion.operation.mapping === 'object' && suggestion.operation.mapping && 'conceptIri' in suggestion.operation.mapping ? String((suggestion.operation.mapping as { conceptIri?: string }).conceptIri ?? '') : ''"
        :test-id="`mapping-suggestion-${suggestion.id}`"
        :title="`${sourceLabel(suggestion)} → ${suggestion.targetLabel ?? ''}`"
        @accept="handleAccept(suggestion)"
        @dismiss="handleDismiss(suggestion.id)"
      />
    </div>
  </div>
</template>

<style scoped>
.ontology-ai-panel {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.ontology-ai-field {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.ontology-ai-suggestions {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 12px;
}
</style>
