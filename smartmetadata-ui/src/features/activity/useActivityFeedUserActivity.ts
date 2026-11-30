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
import { getUserActivity } from '@/api/activity';
import type { ActivityEvent } from '@/types/collaboration';

/**
 * Official ActivityFeedTab ALL-tab user activity:
 * getUserActivity(userId, { days: 30, limit: 50 }) on GET /v1/activity/user/{userId}.
 */
export function useActivityFeedUserActivity(options: {
  userId: Ref<string | undefined>;
  active: Ref<boolean>;
  enabled: Ref<boolean>;
}) {
  const { t } = useI18n();
  const activity = ref<ActivityEvent[]>([]);
  const loading = ref(false);

  watch(
    [() => options.userId.value, () => options.active.value, () => options.enabled.value],
    ([userId, active, enabled], _prev, onCleanup) => {
      const request = { current: true };
      onCleanup(() => {
        request.current = false;
      });
      if (!userId || !active || !enabled) {
        loading.value = false;
        return;
      }
      loading.value = true;
      void getUserActivity(userId, { days: 30, limit: 50 })
        .then((page) => {
          if (request.current) {
            activity.value = page.data;
          }
        })
        .catch((error: unknown) => {
          if (request.current) {
            activity.value = [];
            message.error(error instanceof Error ? error.message : t('server.entity-fetch-error', { entity: t('label.activity-feed') }));
          }
        })
        .finally(() => {
          if (request.current) {
            loading.value = false;
          }
        });
    },
    { immediate: true },
  );

  return { activity, loading };
}
