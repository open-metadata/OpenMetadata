<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official OntologyStudioQueryConsole: sample rail (shared suggestions
 * and templates, My queries), SPARQL editor, and official results.
 * Official executeQuery routes to /ontologies/:id/sparql,
 * /glossaries/:id/sparql, or admin-only /rdf/sparql. The official
 * editor is CodeMirror; the product already records a monospace
 * textarea for SPARQL (same idiom as SparqlQueryConsole).
 */
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Input, Space, Typography, message } from 'ant-design-vue';
import FormModal from '@/components/shared/FormModal.vue';
import {
  runGlossarySparqlQuery,
  runOntologySparqlQuery,
  runSparqlQuery,
  type SavedSparqlQuery,
  type SparqlPlaygroundResult,
} from '@/api/sparql';
import type { RelationshipType } from '@/api/relationshipTypes';
import type { OntologyGraphData } from '@/features/ontology/ontologyGraph';
import { useAuthStore } from '@/stores/auth';
import { useSparqlQueryLibrary } from '@/composables/useSparqlQueryLibrary';
import {
  buildOntologyQuerySuggestions,
  isCanonicalGlossaryQueryTemplate,
  NEW_NATIVE_ONTOLOGY_QUERY,
  NEW_ONTOLOGY_QUERY,
} from '@/features/ontology/ontologyQuerySuggestions';
import OntologyQueryResults from '@/features/ontology/OntologyQueryResults.vue';

const props = defineProps<{
  createQueryOnMount?: boolean;
  initialQuery?: string;
  graphData?: OntologyGraphData | null;
  relationTypes?: RelationshipType[];
  selectedGlossaryIds?: string[];
  selectedOntologyId?: string;
}>();

const emit = defineEmits<{
  queryCreated: [];
}>();

const { t } = useI18n();
const authStore = useAuthStore();
const isAdminUser = computed(() => authStore.user?.isAdmin === true);
const {
  isLoading,
  loadStatus,
  queryTemplates,
  savedQueries,
  deleteQueryTemplate,
  deleteSavedQuery,
  upsertQueryTemplate,
  upsertSavedQuery,
} = useSparqlQueryLibrary();

const querySuggestions = computed(() =>
  buildOntologyQuerySuggestions(props.graphData ?? null, props.selectedGlossaryIds ?? [], props.relationTypes ?? []),
);
const newQuery = computed(() => (props.selectedOntologyId ? NEW_NATIVE_ONTOLOGY_QUERY : NEW_ONTOLOGY_QUERY));
const query = ref(props.initialQuery ?? querySuggestions.value[0]?.query ?? newQuery.value);
const openedQuery = ref(query.value);
const activeQueryId = ref<string | undefined>(props.initialQuery ? 'draft' : querySuggestions.value[0]?.id);
const running = ref(false);
const result = ref<SparqlPlaygroundResult | null>(null);
const errorMessage = ref<string | null>(null);
const saveModalOpen = ref(false);
const saveName = ref('');
const saveTarget = ref<'personal' | 'template'>('personal');
const renameValue = ref<string | undefined>(undefined);
const hasCreatedOnMount = ref(false);
const isDirty = computed(() => query.value !== openedQuery.value);

function openQuery(id: string, text: string): void {
  query.value = text;
  openedQuery.value = text;
  activeQueryId.value = id;
}

watch(
  () => props.initialQuery,
  (text) => {
    if (!text) {
      return;
    }
    openQuery('draft', text);
    result.value = null;
    errorMessage.value = null;
  },
);

watch(querySuggestions, (suggestions) => {
  if (props.initialQuery || activeQueryId.value !== undefined || !suggestions[0]) {
    return;
  }
  openQuery(suggestions[0].id, suggestions[0].query);
});

async function executeQuery(nextQuery: string): Promise<void> {
  if (!nextQuery.trim()) {
    errorMessage.value = t('message.sparql-empty-query-error');
    return;
  }
  running.value = true;
  result.value = null;
  errorMessage.value = null;
  try {
    const queryParams = { query: nextQuery, format: 'json' as const, inference: 'none' as const };
    const glossaryId = props.selectedGlossaryIds?.[0];
    if (!glossaryId && !props.selectedOntologyId && !isAdminUser.value) {
      throw new Error(t('label.please-select-entity', { entity: t('label.glossary') }));
    }
    if (props.selectedOntologyId) {
      result.value = await runOntologySparqlQuery(props.selectedOntologyId, queryParams);
    } else if (glossaryId) {
      result.value = await runGlossarySparqlQuery(glossaryId, queryParams);
    } else {
      result.value = await runSparqlQuery(queryParams);
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : String(error);
    message.error(errorMessage.value);
  } finally {
    running.value = false;
  }
}

function runListedQuery(id: string, text: string): void {
  renameValue.value = undefined;
  openQuery(id, text);
  void executeQuery(text);
}

async function handleNewQuery(): Promise<void> {
  const id = crypto.randomUUID();
  const created = await upsertSavedQuery({
    id,
    name: t('label.untitled-query'),
    query: newQuery.value,
    format: 'json',
    inference: 'none',
    savedAt: Date.now(),
  });
  if (created) {
    openQuery(`saved-${id}`, newQuery.value);
    result.value = null;
    errorMessage.value = null;
    emit('queryCreated');
  }
}

watch(
  [() => props.createQueryOnMount, loadStatus],
  () => {
    if (!props.createQueryOnMount || hasCreatedOnMount.value || loadStatus.value !== 'ready') {
      return;
    }
    hasCreatedOnMount.value = true;
    void handleNewQuery();
  },
  { immediate: true },
);

const activeSavedQuery = computed(() => {
  const id = activeQueryId.value;
  if (!id?.startsWith('saved-')) {
    return undefined;
  }
  return savedQueries.value.find((item) => `saved-${item.id}` === id);
});

async function handleRenameCommit(): Promise<void> {
  const name = renameValue.value?.trim();
  if (!activeSavedQuery.value || !name) {
    return;
  }
  const saved = await upsertSavedQuery({ ...activeSavedQuery.value, name });
  if (saved) {
    renameValue.value = undefined;
  }
}

async function handleCommitSave(): Promise<void> {
  const name = saveName.value.trim();
  if (!name) {
    return;
  }
  const id = saveTarget.value === 'template' && activeQueryId.value?.startsWith('template-')
    ? activeQueryId.value.slice('template-'.length)
    : crypto.randomUUID();
  const savedQuery: SavedSparqlQuery = {
    id,
    name,
    query: query.value,
    format: 'json',
    inference: 'none',
    savedAt: Date.now(),
  };
  const saved =
    saveTarget.value === 'template' ? await upsertQueryTemplate(savedQuery) : await upsertSavedQuery(savedQuery);
  if (saved) {
    openQuery(saveTarget.value === 'template' ? `template-${id}` : `saved-${id}`, query.value);
    saveModalOpen.value = false;
    message.success(t('message.sparql-query-saved'));
  }
}

async function handleUpdateSavedQuery(): Promise<void> {
  if (!activeSavedQuery.value) {
    return;
  }
  const saved = await upsertSavedQuery({ ...activeSavedQuery.value, query: query.value, savedAt: Date.now() });
  if (saved) {
    openedQuery.value = query.value;
    message.success(t('message.sparql-query-saved'));
  }
}

const visibleTemplates = computed(() =>
  queryTemplates.value.filter((template) => !props.selectedOntologyId || !isCanonicalGlossaryQueryTemplate(template)),
);

defineExpose({ handleNewQuery });
</script>

<template>
  <div class="ontology-studio-query-console" data-testid="ontology-studio-query-console">
    <aside class="ontology-query-rail" data-testid="ontology-query-sample-rail" :data-library-state="loadStatus">
      <div class="ontology-query-rail__header">
        <Typography.Text strong>{{ t('label.query-plural') }}</Typography.Text>
        <Button type="link" data-testid="ontology-query-new" @click="handleNewQuery">
          {{ t('label.new-entity', { entity: t('label.query') }) }}
        </Button>
      </div>
      <Typography.Text v-if="loadStatus === 'error'" type="danger" role="alert">
        {{ t('server.unexpected-error') }}
      </Typography.Text>
      <template v-else>
        <section>
          <Typography.Text strong>{{ t('label.shared-queries') }}</Typography.Text>
          <Typography.Paragraph type="secondary">{{ t('message.shared-queries-description') }}</Typography.Paragraph>
          <div data-testid="ontology-query-template-list">
            <div v-if="!isLoading && !querySuggestions.length && !visibleTemplates.length">
              {{ t('message.no-query-available') }}
            </div>
            <button
              v-for="suggestion in querySuggestions"
              :key="suggestion.id"
              type="button"
              :data-testid="`ontology-query-suggestion-${suggestion.id}`"
              @click="runListedQuery(suggestion.id, suggestion.query)"
            >
              {{ suggestion.label }}
            </button>
            <div v-for="template in visibleTemplates" :key="template.id" class="ontology-query-rail__item">
              <button
                type="button"
                :data-testid="`ontology-query-template-${template.id}`"
                @click="runListedQuery(`template-${template.id}`, template.query)"
              >
                {{ template.name }}
              </button>
              <template v-if="isAdminUser">
                <Button
                  size="small"
                  type="link"
                  :data-testid="`ontology-query-template-edit-${template.id}`"
                  @click="openQuery(`template-${template.id}`, template.query)"
                >
                  {{ t('label.edit') }}
                </Button>
                <Button
                  size="small"
                  type="link"
                  :data-testid="`ontology-query-template-delete-${template.id}`"
                  @click="deleteQueryTemplate(template.id)"
                >
                  {{ t('label.delete') }}
                </Button>
              </template>
            </div>
          </div>
        </section>
        <section>
          <Typography.Text strong>{{ t('label.my-queries') }}</Typography.Text>
          <Typography.Paragraph type="secondary">{{ t('message.sparql-private-queries-description') }}</Typography.Paragraph>
          <div data-testid="ontology-query-saved-list">
            <div v-if="!savedQueries.length">{{ t('message.my-queries-empty') }}</div>
            <div v-for="saved in savedQueries" :key="saved.id" class="ontology-query-rail__item">
              <button
                type="button"
                :data-testid="`ontology-query-saved-${saved.id}`"
                @click="runListedQuery(`saved-${saved.id}`, saved.query)"
              >
                {{ saved.name }}
              </button>
              <Button
                size="small"
                type="link"
                :data-testid="`ontology-query-saved-rename-${saved.id}`"
                @click="renameValue = saved.name; openQuery(`saved-${saved.id}`, saved.query)"
              >
                {{ t('label.rename') }}
              </Button>
              <Button
                size="small"
                type="link"
                :data-testid="`ontology-query-saved-delete-${saved.id}`"
                @click="deleteSavedQuery(saved.id)"
              >
                {{ t('label.delete') }}
              </Button>
            </div>
          </div>
        </section>
      </template>
    </aside>
    <div class="ontology-query-main">
      <div class="ontology-query-header">
        <template v-if="renameValue !== undefined && activeSavedQuery">
          <Input v-model:value="renameValue" data-testid="ontology-query-title" />
          <Button data-testid="ontology-query-rename-save" @click="handleRenameCommit">{{ t('label.save') }}</Button>
        </template>
        <Typography.Text v-else data-testid="ontology-query-title">
          {{ activeSavedQuery?.name || t('label.query') }}
        </Typography.Text>
        <Space>
          <Button v-if="isDirty" data-testid="ontology-query-discard" @click="query = openedQuery">
            {{ t('label.discard') }}
          </Button>
          <Button v-if="activeSavedQuery && isDirty" data-testid="ontology-query-update" @click="handleUpdateSavedQuery">
            {{ t('label.save-changes') }}
          </Button>
          <Button data-testid="ontology-query-save" @click="saveTarget = 'personal'; saveName = activeSavedQuery?.name ?? ''; saveModalOpen = true">
            {{ activeSavedQuery ? t('label.save-as-new') : t('label.save-as-my-query') }}
          </Button>
          <Button v-if="isAdminUser" data-testid="ontology-query-save-template" @click="saveTarget = 'template'; saveName = ''; saveModalOpen = true">
            {{ t('label.save-as-sample-query') }}
          </Button>
          <Button type="primary" :loading="running" data-testid="ontology-sparql-run" @click="executeQuery(query)">
            {{ t('label.run') }}
          </Button>
        </Space>
      </div>
      <textarea
        v-model="query"
        class="ontology-query-editor"
        data-testid="ontology-sparql-editor"
        spellcheck="false"
        @input="activeQueryId = activeQueryId || 'draft'"
      />
      <div class="ontology-query-results-pane">
        <div v-if="errorMessage" data-testid="ontology-sparql-error">
          <Typography.Text type="danger">{{ errorMessage }}</Typography.Text>
        </div>
        <OntologyQueryResults v-else-if="result" :result="result" :graph-data="graphData ?? null" :relation-types="relationTypes ?? []" />
        <div v-else data-testid="ontology-sparql-results-empty">
          <Typography.Text type="secondary">{{ t('label.no-results-yet') }}</Typography.Text>
          <Typography.Paragraph type="secondary">{{ t('message.run-query-to-see-results') }}</Typography.Paragraph>
        </div>
      </div>
    </div>
    <FormModal
      :open="saveModalOpen"
      :title="t('label.save')"
      data-testid="ontology-query-save-modal"
      @ok="handleCommitSave"
      @cancel="saveModalOpen = false"
    >
      <Input v-model:value="saveName" data-testid="ontology-query-save-name" />
    </FormModal>
  </div>
</template>

<style scoped>
.ontology-studio-query-console {
  display: flex;
  min-height: 480px;
  border: 1px solid var(--sm-border-secondary);
  background: var(--sm-bg-container);
}
.ontology-query-rail {
  width: 260px;
  flex-shrink: 0;
  border-right: 1px solid var(--sm-border-secondary);
  padding: 0 0 16px;
  overflow: auto;
}
.ontology-query-rail__header,
.ontology-query-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-height: 48px;
  padding: 0 12px;
  border-bottom: 1px solid var(--sm-border-secondary);
}
.ontology-query-rail section {
  padding: 12px;
}
.ontology-query-rail button[type='button'] {
  display: block;
  width: 100%;
  text-align: left;
  background: transparent;
  border: 0;
  cursor: pointer;
  padding: 4px 0;
}
.ontology-query-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
.ontology-query-editor {
  height: 200px;
  border: 0;
  border-bottom: 1px solid var(--sm-border-secondary);
  resize: vertical;
  font-family: monospace;
  font-size: 13px;
  padding: 12px;
}
.ontology-query-results-pane {
  flex: 1;
  overflow: auto;
  padding: 16px;
}
</style>
