<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
  Official ProfileExecutionSource (observability/profiler/ExecutionSource/ProfileExecutionSource.tsx):
  picks the latest profile, or the profile for the given timestamp, and
  shows its execution source; nothing when there is no profile, or no
  source on a table that is not sharded. The latest profile also shows
  its timestamp and offers the copy button; a historical one shows
  neither. Vue3 + ant-design-vue. No CCL React/CSS copy.
-->
<script setup lang="ts">
import { computed } from 'vue';
import { Typography } from 'ant-design-vue';
import type { ExecutionSource as ExecutionSourceType } from '@/types/quality';
import { formatContractDateTimeLong } from '@/utils/dataContract';
import ExecutionSource from './ExecutionSource.vue';

export interface ProfileExecutionSourceEntry {
  timestamp?: number;
  executionSource?: ExecutionSourceType;
}

const props = withDefaults(
  defineProps<{
    profiles?: ProfileExecutionSourceEntry[];
    timestamp?: number;
    isSharded?: boolean;
  }>(),
  {
    profiles: undefined,
    timestamp: undefined,
    isSharded: false,
  },
);

const profile = computed<ProfileExecutionSourceEntry | undefined>(() => {
  const profiles = props.profiles;
  if (!profiles || profiles.length === 0) {
    return undefined;
  }
  if (props.timestamp === undefined) {
    // Pin maxBy(profiles, 'timestamp').
    return profiles.reduce<ProfileExecutionSourceEntry | undefined>(
      (best, entry) =>
        best === undefined || (entry.timestamp ?? 0) > (best.timestamp ?? 0) ? entry : best,
      undefined,
    );
  }
  return profiles.find((entry) => entry.timestamp === props.timestamp);
});

const visible = computed(
  () => Boolean(profile.value) && (Boolean(profile.value?.executionSource) || props.isSharded),
);
</script>

<template>
  <div
    v-if="visible"
    class="profile-execution-source"
    :data-testid="timestamp === undefined ? 'latest-profile-execution-source' : 'historical-profile-execution-source'"
  >
    <ExecutionSource
      :copyable="timestamp === undefined"
      :is-sharded="isSharded"
      :source="profile?.executionSource"
    />
    <Typography.Text v-if="timestamp === undefined" type="secondary" class="profile-execution-source__time">
      {{ formatContractDateTimeLong(profile?.timestamp) }}
    </Typography.Text>
  </div>
</template>

<style scoped>
.profile-execution-source {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.profile-execution-source__time {
  font-size: 12px;
}
</style>
