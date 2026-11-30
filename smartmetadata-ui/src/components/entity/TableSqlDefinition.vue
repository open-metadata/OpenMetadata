<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.

  Official TableTabsUtils dbt / view-definition tab children: QueryViewer
  (product SmSqlQueryViewer) plus the official dbt source-project + path title.
-->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { Typography } from 'ant-design-vue';
import SmSqlQueryViewer from '@/components/quality/SmSqlQueryViewer.vue';
import type { AssetDetail } from '@/types/api';
import { dbtSqlQuery } from '@/catalog/tableDetails';
import { NO_DATA_PLACEHOLDER } from '@/utils/notifications/alertConstants';

const props = defineProps<{
  kind: 'dbt' | 'view';
  asset: AssetDetail;
  active?: boolean;
}>();

const { t } = useI18n();

const sql = computed(() =>
  props.kind === 'dbt' ? dbtSqlQuery(props.asset) : (props.asset.schemaDefinition ?? ''),
);
</script>

<template>
  <div :data-testid="kind === 'dbt' ? 'table-dbt-tab' : 'table-view-definition-tab'">
    <div v-if="kind === 'dbt'" class="table-sql-definition__dbt-title">
      <Typography.Text type="secondary">{{ t('label.dbt-source-project') }}: </Typography.Text>
      <Typography.Text data-testid="dbt-source-project-id">
        {{ asset.dataModel?.dbtSourceProject || NO_DATA_PLACEHOLDER }}
      </Typography.Text>
      <span class="table-sql-definition__sep" aria-hidden="true" />
      <Typography.Text type="secondary">{{ t('label.path') }}: </Typography.Text>
      <Typography.Text>{{ asset.dataModel?.path || NO_DATA_PLACEHOLDER }}</Typography.Text>
    </div>
    <SmSqlQueryViewer :sql-query="sql" />
  </div>
</template>

<style scoped>
.table-sql-definition__dbt-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sm-spacing-sm);
  margin-bottom: var(--sm-spacing-md);
}
.table-sql-definition__sep {
  width: 1px;
  align-self: stretch;
  background: var(--sm-border);
}
</style>
