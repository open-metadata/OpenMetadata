<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
  Official EntityHeader follow + Voting chrome for domain and data-product
  detail headers. Same StatItem pattern as DataAssetsHeader.
-->
<script setup lang="ts">
import { DislikeOutlined, LikeOutlined, StarFilled, StarOutlined } from '@ant-design/icons-vue';
import { useI18n } from 'vue-i18n';
import StatItem from '@/components/shared/StatItem.vue';
import type { VoteType } from '@/api/votes';

defineProps<{
  isFollowing: boolean;
  followLoading?: boolean;
  followDisabled?: boolean;
  voteStatus?: VoteType | '';
  voteLoading?: boolean;
  voteDisabled?: boolean;
  upVotes?: number;
  downVotes?: number;
}>();

const emit = defineEmits<{
  'toggle-follow': [];
  'toggle-vote': [direction: 'votedUp' | 'votedDown'];
}>();

const { t } = useI18n();
</script>

<template>
  <div class="marketplace-follow-vote" data-testid="marketplace-follow-vote">
    <StatItem
      :icon="isFollowing ? StarFilled : StarOutlined"
      :tooltip="isFollowing ? t('label.un-follow') : t('label.follow')"
      :sr-label="isFollowing ? t('label.un-follow') : t('label.follow')"
      test-id="follow-button"
      :loading="followLoading"
      :disabled="followDisabled"
      :is-active="isFollowing"
      @click="emit('toggle-follow')"
    />
    <StatItem
      :icon="LikeOutlined"
      :count="upVotes ?? 0"
      :tooltip="t('label.up-vote')"
      test-id="up-vote-button"
      count-test-id="up-vote-count"
      :loading="voteLoading"
      :disabled="voteDisabled"
      :is-active="voteStatus === 'votedUp'"
      @click="emit('toggle-vote', 'votedUp')"
    />
    <StatItem
      :icon="DislikeOutlined"
      :count="downVotes ?? 0"
      :tooltip="t('label.down-vote')"
      test-id="down-vote-button"
      count-test-id="down-vote-count"
      :loading="voteLoading"
      :disabled="voteDisabled"
      :is-active="voteStatus === 'votedDown'"
      @click="emit('toggle-vote', 'votedDown')"
    />
  </div>
</template>

<style scoped>
.marketplace-follow-vote {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
</style>
