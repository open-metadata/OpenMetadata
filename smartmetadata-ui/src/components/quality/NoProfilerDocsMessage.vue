<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.

  Official Transi18next for message.no-profiler-card-message-with-link
  (TableProfilerChart / SingleColumnProfile). Official renderElement is
  an empty <a href={DATA_QUALITY_PROFILER_WORKFLOW_DOCS}>; react-i18next
  fills it with the inner text of <0>here</0> / <0>这里</0>. Vue i18n-t
  would replace that inner text, so this uses splitTransElement (the
  product Transi18next idiom) after t() so the official word stays the
  visible link label.
-->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { splitTransElement } from '@/utils/emptyPlaceholder';

const PROFILER_WORKFLOW_DOCS =
  'https://docs.open-metadata.org/latest/how-to-guides/data-quality-observability/profiler/workflow';

const { t } = useI18n();

const message = computed(() => t('message.no-profiler-card-message-with-link'));
const parts = computed(() => splitTransElement(String(message.value)));
</script>

<template>
  <span data-testid="no-profiler-card-message">
    <template v-if="parts">
      {{ parts.before }}<a
        :href="PROFILER_WORKFLOW_DOCS"
        target="_blank"
        rel="noreferrer"
        :aria-label="t('label.documentation')"
        data-testid="no-profiler-docs-link"
      >{{ parts.inner }}</a>{{ parts.after }}
    </template>
    <template v-else>{{ message }}</template>
  </span>
</template>
