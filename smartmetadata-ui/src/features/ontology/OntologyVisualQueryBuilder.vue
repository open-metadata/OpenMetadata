<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official OntologyVisualQueryBuilder: Find kind, relation, and target
 * compose an official SPARQL query, run it on the official scoped
 * endpoint, and can hand the text to the SPARQL console.
 */
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Select, Typography, message } from 'ant-design-vue';
import {
  runGlossarySparqlQuery,
  runOntologySparqlQuery,
  runSparqlQuery,
  type SparqlPlaygroundResult,
} from '@/api/sparql';
import type { RelationshipType } from '@/api/relationshipTypes';
import type { Ontology } from '@/types/ontology';
import type { OntologyGraphData, OntologyGraphNode } from '@/features/ontology/ontologyGraph';
import { useAuthStore } from '@/stores/auth';
import OntologyQueryResults from '@/features/ontology/OntologyQueryResults.vue';
import {
  buildVisualSparqlQuery,
  type VisualQueryFindKind,
  type VisualQueryTerm,
} from '@/features/ontology/visualSparqlQuery';

const props = defineProps<{
  ontology?: Ontology;
  graphData?: OntologyGraphData | null;
  relationTypes?: RelationshipType[];
  selectedGlossaryIds?: string[];
}>();

const emit = defineEmits<{
  editAsSparql: [query: string];
}>();

const { t } = useI18n();
const authStore = useAuthStore();
const isAdminUser = computed(() => authStore.user?.isAdmin === true);

const findKind = ref<VisualQueryFindKind>('concepts');
const relationName = ref<string | undefined>(undefined);
const targetId = ref<string | undefined>(undefined);
const running = ref(false);
const result = ref<SparqlPlaygroundResult | null>(null);
const errorMessage = ref<string | null>(null);

const findKinds: VisualQueryFindKind[] = ['concepts', 'metrics', 'any'];

const selectedRelation = computed(() =>
  (props.relationTypes ?? []).find((item) => item.name === relationName.value),
);

const targetTerms = computed((): VisualQueryTerm[] => {
  const glossaryIds = new Set(props.selectedGlossaryIds ?? []);
  return (props.graphData?.nodes ?? [])
    .filter((node): node is OntologyGraphNode => {
      const isTerm = node.type === 'glossaryTerm' || node.type === 'glossaryTermIsolated';
      return (
        isTerm &&
        !!node.fullyQualifiedName &&
        (glossaryIds.size === 0 || (!!node.glossaryId && glossaryIds.has(node.glossaryId)))
      );
    })
    .map((node) => ({
      id: node.id,
      name: node.label,
      displayName: node.label,
      fullyQualifiedName: node.fullyQualifiedName,
      glossaryId: node.glossaryId,
    }));
});

const selectedTarget = computed(() => targetTerms.value.find((term) => term.id === targetId.value));

const generatedQuery = computed(() => buildVisualSparqlQuery(selectedRelation.value, selectedTarget.value, findKind.value));

async function runGenerated(): Promise<void> {
  const nextQuery = generatedQuery.value;
  running.value = true;
  result.value = null;
  errorMessage.value = null;
  try {
    const queryParams = { query: nextQuery, format: 'json' as const, inference: 'none' as const };
    const glossaryId = props.selectedGlossaryIds?.[0];
    if (props.ontology?.id) {
      result.value = await runOntologySparqlQuery(props.ontology.id, queryParams);
    } else if (glossaryId) {
      result.value = await runGlossarySparqlQuery(glossaryId, queryParams);
    } else if (isAdminUser.value) {
      result.value = await runSparqlQuery(queryParams);
    } else {
      throw new Error(t('label.please-select-entity', { entity: t('label.glossary') }));
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : String(error);
    message.error(errorMessage.value);
  } finally {
    running.value = false;
  }
}
</script>

<template>
  <div class="ontology-visual-query-builder" data-testid="ontology-visual-query-builder">
    <div class="ontology-visual-query-builder__controls">
      <div>
        <Typography.Text>{{ t('label.find') }}</Typography.Text>
        <div>
          <Button
            v-for="kind in findKinds"
            :key="kind"
            size="small"
            :type="findKind === kind ? 'primary' : 'default'"
            :data-testid="`ontology-builder-find-${kind}`"
            @click="findKind = kind"
          >
            {{ kind === 'any' ? t('label.any-term') : kind === 'metrics' ? t('label.metric-plural') : t('label.concept-plural') }}
          </Button>
        </div>
      </div>
      <div>
        <Typography.Text>{{ t('label.relation') }}</Typography.Text>
        <Select
          v-model:value="relationName"
          allow-clear
          style="min-width: 200px"
          data-testid="ontology-builder-relation"
          :placeholder="t('label.relation')"
        >
          <Select.Option v-for="item in relationTypes ?? []" :key="item.name" :value="item.name">
            {{ item.displayName || item.name }}
          </Select.Option>
        </Select>
      </div>
      <div>
        <Typography.Text>{{ t('label.target') }}</Typography.Text>
        <Select
          v-model:value="targetId"
          allow-clear
          style="min-width: 200px"
          data-testid="ontology-builder-target"
          :placeholder="t('label.target')"
        >
          <Select.Option v-for="term in targetTerms" :key="term.id" :value="term.id">
            {{ term.displayName || term.name }}
          </Select.Option>
        </Select>
      </div>
      <Button type="primary" :loading="running" data-testid="ontology-builder-run" @click="runGenerated">
        {{ t('label.run') }}
      </Button>
      <Button data-testid="ontology-builder-edit-as-sparql" @click="emit('editAsSparql', generatedQuery)">
        {{ t('label.edit-as-sparql') }}
      </Button>
    </div>
    <pre data-testid="ontology-generated-sparql" class="ontology-visual-query-builder__sparql">{{ generatedQuery }}</pre>
    <div v-if="errorMessage" data-testid="ontology-sparql-error">
      <Typography.Text type="danger">{{ errorMessage }}</Typography.Text>
    </div>
    <div v-else-if="result" data-testid="ontology-builder-result">
      <OntologyQueryResults :result="result" :graph-data="graphData ?? null" :relation-types="relationTypes ?? []" />
    </div>
  </div>
</template>

<style scoped>
.ontology-visual-query-builder {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px;
}
.ontology-visual-query-builder__controls {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 12px;
}
.ontology-visual-query-builder__sparql {
  margin: 0;
  padding: 12px;
  font-family: monospace;
  font-size: 12px;
  background: var(--sm-content-bg);
  overflow: auto;
}
</style>
