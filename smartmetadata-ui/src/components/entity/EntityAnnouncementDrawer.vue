<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.

  Official AnnouncementDrawer for an entity: list by entityLink, add an
  announcement with description + start/end time.
-->
<script setup lang="ts">
import { ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, DatePicker, Drawer, Empty, Form, Input, Spin, message } from 'ant-design-vue';
import dayjs, { type Dayjs } from 'dayjs';
import { createAnnouncement, listAnnouncements } from '@/api/announcements';
import type { Announcement } from '@/types/collaboration';
import { getEntityFeedLink } from '@/utils/entityLink';

const props = defineProps<{
  open: boolean;
  entityType: string;
  fqn: string;
}>();

const emit = defineEmits<{ 'update:open': [open: boolean] }>();

const { t } = useI18n();

const loading = ref(false);
const items = ref<Announcement[]>([]);
const adding = ref(false);
const saving = ref(false);
const description = ref('');
const range = ref<[Dayjs, Dayjs] | null>(null);

const entityLink = () => getEntityFeedLink(props.entityType, props.fqn);

async function load(): Promise<void> {
  loading.value = true;
  try {
    const page = await listAnnouncements({ entityLink: entityLink(), limit: 100 });
    items.value = page.data;
  } catch (error) {
    items.value = [];
    message.error(error instanceof Error ? error.message : t('shared.loading'));
  } finally {
    loading.value = false;
  }
}

watch(
  () => [props.open, props.entityType, props.fqn] as const,
  ([open]) => {
    if (open) {
      adding.value = false;
      description.value = '';
      range.value = null;
      void load();
    }
  },
);

async function onCreate(): Promise<void> {
  if (!description.value.trim() || !range.value) {
    message.error(t('message.field-text-is-required', { fieldText: t('label.announcement-plural') }));
    return;
  }
  saving.value = true;
  try {
    await createAnnouncement({
      description: description.value.trim(),
      startTime: range.value[0].valueOf(),
      endTime: range.value[1].valueOf(),
      entityLink: entityLink(),
    });
    adding.value = false;
    description.value = '';
    range.value = null;
    message.success(t('asset.updated'));
    await load();
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.updateFailed'));
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <Drawer
    :open="open"
    :title="t('label.announcement-plural')"
    placement="right"
    :width="480"
    data-testid="announcement-drawer"
    @close="emit('update:open', false)"
  >
    <div class="announcement-drawer__toolbar">
      <Button type="primary" data-testid="add-announcement" @click="adding = !adding">
        {{ t('label.add') }}
      </Button>
    </div>
    <Form v-if="adding" layout="vertical" class="announcement-drawer__form">
      <Form.Item :label="t('asset.fields.description')" required>
        <Input.TextArea v-model:value="description" :rows="4" data-testid="announcement-description" />
      </Form.Item>
      <Form.Item :label="t('label.date-filter')" required>
        <DatePicker.RangePicker
          v-model:value="range"
          show-time
          data-testid="announcement-range"
          style="width: 100%"
        />
      </Form.Item>
      <Button type="primary" :loading="saving" data-testid="save-announcement" @click="onCreate">
        {{ t('label.save') }}
      </Button>
    </Form>
    <Spin :spinning="loading">
      <Empty v-if="!loading && items.length === 0" data-testid="announcement-empty" />
      <ul v-else class="announcement-drawer__list">
        <li v-for="item in items" :key="item.id" class="announcement-drawer__item" data-testid="announcement-card">
          <div>{{ item.description }}</div>
          <div class="announcement-drawer__meta">
            {{ item.startTime ? new Date(item.startTime).toLocaleString() : '' }}
            –
            {{ item.endTime ? new Date(item.endTime).toLocaleString() : '' }}
          </div>
        </li>
      </ul>
    </Spin>
  </Drawer>
</template>

<style scoped>
.announcement-drawer__toolbar {
  margin-bottom: var(--sm-spacing-md);
}
.announcement-drawer__form {
  margin-bottom: var(--sm-spacing-lg);
}
.announcement-drawer__list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.announcement-drawer__item {
  padding: var(--sm-spacing-sm) 0;
  border-bottom: 1px solid var(--sm-border);
}
.announcement-drawer__meta {
  font-size: 12px;
  color: var(--sm-text-tertiary);
}
</style>
