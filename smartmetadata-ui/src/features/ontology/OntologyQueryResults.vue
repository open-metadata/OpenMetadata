<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official OntologyQueryResults (table / single-variable chips / raw,
 * plus a table-to-subgraph toggle when SPARQL bindings form a graph).
 * The official subgraph is built by OntologyQueryResultGraph.utils and
 * rendered on the existing official OntologyGraphCanvas path. Official
 * query-result clicks are no-ops (`onNodeClick` / `onNodeDoubleClick` /
 * `onPaneClick` are NO_OP; there is no official query-result edge
 * selection path). Layout is official Circular with edge labels shown.
 * No second G6 stack is introduced, and no new canvas API is invented.
 */
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Radio, Table, Tag, Typography } from 'ant-design-vue';
import type { RelationshipType } from '@/api/relationshipTypes';
import { getTermDisplayText, type RDFTerm, type SparqlPlaygroundResult } from '@/api/sparql';
import type { OntologyGraphData } from './ontologyGraph';
import { buildGraphFromSparqlBindings } from './OntologyQueryResultGraph.utils';
import OntologyGraphCanvas from './OntologyGraphCanvas.vue';
import type { OntologyGraphSettings } from '@/types/ontologyDataGraph';

const props = defineProps<{
  result: SparqlPlaygroundResult;
  graphData?: OntologyGraphData | null;
  relationTypes?: RelationshipType[];
}>();

const { t } = useI18n();
const resultView = ref<'table' | 'graph'>('table');

/** Official OntologyQueryResults: LayoutType.Circular + showEdgeLabels. */
const QUERY_RESULT_GRAPH_SETTINGS: OntologyGraphSettings = {
  layout: 'Circular',
  showEdgeLabels: true,
};

/** Official OntologyQueryResults NO_OP click handlers. */
function noop(_arg?: string): void {
  return undefined;
}

const resultTable = computed(() => {
  const rows = props.result.parsed?.results?.bindings ?? [];
  const variables = props.result.parsed?.head?.vars ?? [];
  return {
    rows,
    variables,
    keyedRows: rows.map((row, index) => ({ key: String(index), row })),
  };
});

const resultGraph = computed(() =>
  buildGraphFromSparqlBindings(
    resultTable.value.rows,
    resultTable.value.variables,
    props.graphData ?? null,
    props.relationTypes ?? [],
  ),
);

const hasResultGraph = computed(() => resultGraph.value.edges.length > 0);

const conceptResults = computed(() => {
  if (resultTable.value.variables.length !== 1) {
    return null;
  }
  const variable = resultTable.value.variables[0]!;
  return resultTable.value.keyedRows.map(({ key, row }) => ({
    key,
    value: getTermDisplayText(row[variable]),
  }));
});

watch(
  () => props.result,
  () => {
    resultView.value = 'table';
  },
);

const columns = computed(() =>
  resultTable.value.variables.map((variable) => ({
    title: variable,
    key: variable,
    dataIndex: variable,
    customRender: ({ record }: { record: Record<string, RDFTerm> }) => getTermDisplayText(record[variable]),
  })),
);
</script>

<template>
  <div data-testid="ontology-sparql-result" class="ontology-query-results">
    <div class="ontology-query-results__status">
      <Typography.Text data-testid="ontology-sparql-result-status">
        {{ resultTable.rows.length }} {{ t('label.result-plural').toLocaleLowerCase() }}
        <span aria-hidden="true"> · </span>
        {{ result.durationMs }} ms
      </Typography.Text>
      <Radio.Group
        v-if="hasResultGraph"
        v-model:value="resultView"
        size="small"
        button-style="solid"
        data-testid="ontology-sparql-result-view"
      >
        <Radio.Button value="table">{{ t('label.table') }}</Radio.Button>
        <Radio.Button value="graph">{{ t('label.graph') }}</Radio.Button>
      </Radio.Group>
    </div>
    <div
      v-if="resultView === 'graph' && hasResultGraph"
      data-testid="ontology-sparql-result-graph"
      class="ontology-query-results__graph"
    >
      <OntologyGraphCanvas
        :graph="resultGraph"
        :can-edit="false"
        :settings="QUERY_RESULT_GRAPH_SETTINGS"
        :on-node-click="noop"
        :on-node-double-click="noop"
        :on-pane-click="noop"
        :on-edge-click="noop"
      />
    </div>
    <div
      v-else-if="resultTable.variables.length > 0 && resultTable.rows.length === 0"
      data-testid="ontology-sparql-no-rows"
    >
      <Typography.Text type="secondary">{{ t('message.query-ran-without-results') }}</Typography.Text>
    </div>
    <div v-else-if="conceptResults" data-testid="ontology-sparql-chips" class="ontology-query-results__chips">
      <Tag v-for="item in conceptResults" :key="item.key">{{ item.value }}</Tag>
    </div>
    <Table
      v-else-if="resultTable.variables.length > 0"
      :columns="columns"
      :data-source="resultTable.rows"
      :pagination="false"
      size="small"
      row-key="__unused"
      data-testid="ontology-sparql-result-table"
      :row-class-name="() => ''"
    >
      <template #bodyCell="{ column, record }">
        {{ getTermDisplayText((record as Record<string, RDFTerm>)[String(column.key)]) }}
      </template>
    </Table>
    <pre v-else class="ontology-query-results__raw">{{ result.body }}</pre>
  </div>
</template>

<style scoped>
.ontology-query-results {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.ontology-query-results__status {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.ontology-query-results__chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.ontology-query-results__graph {
  height: 384px;
  overflow: hidden;
}
.ontology-query-results__raw {
  margin: 0;
  max-height: 384px;
  overflow: auto;
  font-family: monospace;
  font-size: 12px;
}
</style>
