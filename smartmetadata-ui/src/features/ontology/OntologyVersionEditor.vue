<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { Radio, Textarea } from 'ant-design-vue';
import { VersionBump } from '@/types/ontologyPublication';
import { nextSemanticVersion } from './OntologyReleasePanel.utils';

const props = defineProps<{
  baseVersion?: string;
  bump: VersionBump;
  notes: string;
  isDisabled: boolean;
}>();
const emit = defineEmits<{
  'update:bump': [VersionBump];
  'update:notes': [string];
}>();
const { t } = useI18n();
const preview = computed(() => nextSemanticVersion(props.baseVersion, props.bump));
const bumpOptions = [VersionBump.Patch, VersionBump.Minor, VersionBump.Major];
</script>

<template>
  <section class="version-editor">
    <Radio.Group :value="bump" :disabled="isDisabled" :aria-label="t('label.version')" @change="(e: { target: { value: VersionBump } }) => emit('update:bump', e.target.value)">
      <Radio v-for="option in bumpOptions" :key="option" :value="option" :data-testid="`ontology-publication-bump-${option}`">
        {{ option }}
      </Radio>
    </Radio.Group>
    <div data-testid="ontology-version-preview">{{ preview }}</div>
    <Textarea
      data-testid="ontology-release-notes"
      :value="notes"
      :disabled="isDisabled"
      :maxlength="16384"
      :rows="4"
      :placeholder="t('label.release-notes')"
      @update:value="(value: string) => emit('update:notes', value)"
    />
  </section>
</template>
