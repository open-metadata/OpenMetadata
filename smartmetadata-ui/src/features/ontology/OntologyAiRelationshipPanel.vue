<!--
  Official OntologyAiRelationshipPanel: propose typed relationships for
  isolated concepts, then persist an accepted proposal as a Draft.
-->
<script setup lang="ts">
import { computed, ref } from 'vue';
import { Alert, Button, Input, Typography, message } from 'ant-design-vue';
import { useI18n } from 'vue-i18n';
import { createOntologyChangeSet, suggestOntologyRelationships } from '@/api/ontologyEdit';
import type { OntologyGraphData } from '@/features/ontology/ontologyGraph';
import type { OntologyRelationshipSuggestion } from '@/types/ontologyEdit';
import OntologyAiSuggestionCard from './OntologyAiSuggestionCard.vue';
import {
  buildOntologyAiScope,
  glossaryFqn,
  proposalChangeSet,
  relationshipDraftOperation,
  type OntologyAiGlossary,
  type OntologyAiRelationshipType,
} from './ontologyAiAssistant';

const props = defineProps<{
  canCreateDraft: boolean;
  glossary: OntologyAiGlossary;
  graphData: OntologyGraphData | null;
  relationshipTypes: OntologyAiRelationshipType[];
}>();

const { t } = useI18n();
const instructions = ref('');
const suggestions = ref<OntologyRelationshipSuggestion[]>([]);
const isGenerating = ref(false);
const acceptingId = ref<string | undefined>();
const hasGenerated = ref(false);
const scope = computed(() =>
  buildOntologyAiScope(props.graphData, props.glossary.id, props.relationshipTypes),
);
const canGenerate = computed(
  () =>
    scope.value.sourceTermIds.length > 0 &&
    scope.value.candidateTermIds.length > 0 &&
    scope.value.relationshipTypeIds.length > 0,
);

const entityLabel = (entity: unknown): string => {
  const rec = entity && typeof entity === 'object' ? (entity as { displayName?: string; name?: string; id?: string }) : {};
  return rec.displayName ?? rec.name ?? rec.id ?? '';
};

async function handleGenerate(): Promise<void> {
  isGenerating.value = true;
  try {
    const result = await suggestOntologyRelationships({
      candidateTermIds: scope.value.candidateTermIds,
      glossary: glossaryFqn(props.glossary),
      instructions: instructions.value.trim() || undefined,
      maxSuggestions: 10,
      relationshipTypeIds: scope.value.relationshipTypeIds,
      sourceTermIds: scope.value.sourceTermIds,
    });
    suggestions.value = result.suggestions;
    hasGenerated.value = true;
  } catch {
    message.error(t('server.unexpected-error'));
  } finally {
    isGenerating.value = false;
  }
}

async function handleAccept(suggestion: OntologyRelationshipSuggestion): Promise<void> {
  acceptingId.value = suggestion.id;
  try {
    const request = proposalChangeSet(
      props.glossary,
      suggestion.id,
      t('label.ai-relationship-proposal'),
      t('message.ontology-ai-proposal-draft-description'),
      relationshipDraftOperation(suggestion),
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

function suggestionTitle(suggestion: OntologyRelationshipSuggestion): string {
  const relationship = suggestion.operation.relationship as Record<string, unknown> | undefined;
  return relationship
    ? `${entityLabel(relationship.fromTerm)} → ${entityLabel(relationship.toTerm)}`
    : t('label.relationship');
}

function suggestionSubtitle(suggestion: OntologyRelationshipSuggestion): string {
  const relationship = suggestion.operation.relationship as Record<string, unknown> | undefined;
  return relationship ? entityLabel(relationship.relationshipType) : t('label.relationship-type');
}
</script>

<template>
  <div class="ontology-ai-panel">
    <div>
      <Typography.Title :level="4">{{ t('label.relationship-suggestions') }}</Typography.Title>
      <Typography.Paragraph type="secondary">
        {{ t('message.ontology-ai-relationship-description') }}
      </Typography.Paragraph>
    </div>
    <label class="ontology-ai-field">
      <span>{{ t('label.instructions') }}</span>
      <Input.TextArea
        v-model:value="instructions"
        :rows="3"
        :placeholder="t('message.ontology-ai-instructions-placeholder')"
        :aria-label="t('label.instructions')"
      />
    </label>
    <Alert v-if="!canGenerate" type="warning" :message="t('message.ontology-ai-relationship-scope-empty')" />
    <div>
      <Button
        type="primary"
        data-testid="generate-relationship-suggestions"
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
        :subtitle="suggestionSubtitle(suggestion)"
        :test-id="`relationship-suggestion-${suggestion.id}`"
        :title="suggestionTitle(suggestion)"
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
