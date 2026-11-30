/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { ref, watch, type Ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { message } from 'ant-design-vue';
import { listConversations } from '@/api/conversations';
import type { Conversation } from '@/types/collaboration';
import {
  FeedFilter,
  getConversationsEntityLink,
  getConversationsFilterType,
  getConversationsUserId,
} from './activityFeedScope';

/**
 * Official ActivityFeedProvider.getFeedData: listConversations with official
 * userId / filterType / includeFields / entityLink. No new endpoint.
 */
export function useActivityFeedConversations(options: {
  entityType: Ref<string>;
  fqn: Ref<string>;
  /** Official ActivityFeedProvider `user` (the profile user id). */
  profileUserId: Ref<string | undefined>;
  currentUserId: Ref<string | undefined>;
  feedFilter: Ref<FeedFilter | undefined>;
  active: Ref<boolean>;
  enabled: Ref<boolean>;
}) {
  const { t } = useI18n();
  const conversations = ref<Conversation[]>([]);
  const loading = ref(false);
  const loadFailed = ref(false);

  async function fetchConversations(active: { current: boolean }): Promise<void> {
    const feedFilterType = options.feedFilter.value ?? FeedFilter.ALL;
    const userId = getConversationsUserId(
      options.entityType.value,
      feedFilterType,
      options.profileUserId.value,
      options.currentUserId.value,
    );
    loading.value = true;
    loadFailed.value = false;
    try {
      const page = await listConversations({
        entityLink: getConversationsEntityLink(options.entityType.value, options.fqn.value),
        includeFields: true,
        filterType: getConversationsFilterType(feedFilterType, userId),
        userId,
      });
      if (!active.current) {
        return;
      }
      conversations.value = page.data;
    } catch (error) {
      if (!active.current) {
        return;
      }
      conversations.value = [];
      loadFailed.value = true;
      message.error(error instanceof Error ? error.message : t('server.entity-fetch-error', { entity: t('label.activity-feed') }));
    } finally {
      if (active.current) {
        loading.value = false;
      }
    }
  }

  watch(
    [
      () => options.entityType.value,
      () => options.fqn.value,
      () => options.profileUserId.value,
      () => options.currentUserId.value,
      () => options.feedFilter.value,
      () => options.active.value,
      () => options.enabled.value,
    ],
    (_curr, _prev, onCleanup) => {
      const request = { current: true };
      onCleanup(() => {
        request.current = false;
      });
      if (!options.active.value || !options.enabled.value) {
        loading.value = false;
        if (!options.active.value) {
          loadFailed.value = false;
        }
        return;
      }
      void fetchConversations(request);
    },
    { immediate: true },
  );

  return { conversations, loading, loadFailed };
}
