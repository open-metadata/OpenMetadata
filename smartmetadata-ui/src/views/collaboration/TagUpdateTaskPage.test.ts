/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter, type Router } from 'vue-router';
import { createTestI18n } from '@/test/i18n';

const fetchEntityDetail = vi.fn();
const getResolvedTaskFormSchema = vi.fn();
const createTask = vi.fn();
const messageSuccess = vi.fn();
const messageError = vi.fn();

vi.mock('@/utils/taskEntityFetch', async () => {
  const actual = await vi.importActual<typeof import('@/utils/taskEntityFetch')>(
    '@/utils/taskEntityFetch',
  );
  return { ...actual, fetchEntityDetail: (...args: unknown[]) => fetchEntityDetail(...args) };
});

vi.mock('@/utils/taskFormSchema', async () => {
  const actual = await vi.importActual<typeof import('@/utils/taskFormSchema')>(
    '@/utils/taskFormSchema',
  );
  return {
    ...actual,
    getResolvedTaskFormSchema: (...args: unknown[]) => getResolvedTaskFormSchema(...args),
  };
});

vi.mock('@/api/tasks', () => ({
  createTask: (...args: unknown[]) => createTask(...args),
}));

vi.mock('@/utils/taskTags', () => ({
  searchClassificationTags: vi.fn().mockResolvedValue([]),
}));

vi.mock('@/utils/taskAssignees', () => ({
  fetchAssigneeOptions: vi.fn().mockResolvedValue([]),
}));

vi.mock('ant-design-vue', async () => {
  const actual = await vi.importActual<typeof import('ant-design-vue')>('ant-design-vue');
  return {
    ...actual,
    message: { success: (...args: unknown[]) => messageSuccess(...args), error: (...args: unknown[]) => messageError(...args) },
  };
});

import TagUpdateTaskPage from './TagUpdateTaskPage.vue';

const tableEntity = {
  id: 't1',
  name: 'orders',
  displayName: 'Orders',
  fullyQualifiedName: 'svc.db.schema.orders',
  description: 'Orders table',
  tags: [{ tagFQN: 'Tier.Gold' }],
  reviewers: [{ id: 'r1', name: 'reviewer.one', displayName: 'Reviewer One', type: 'user' }],
  columns: [{ name: 'amount', tags: [{ tagFQN: 'PII.Sensitive' }] }],
};

const tagSchema = {
  name: 'tag-update',
  taskType: 'TagUpdate',
  taskCategory: 'MetadataUpdate',
  formSchema: {
    type: 'object',
    properties: {
      tagsToAdd: { title: 'Tags' },
      fieldPath: {},
      currentTags: {},
      tagsToRemove: {},
      operation: { default: 'Add' },
    },
  },
  uiSchema: {
    tagsToAdd: { 'ui:widget': 'tagsTabs' },
    fieldPath: { 'ui:widget': 'hidden' },
    currentTags: { 'ui:widget': 'hidden' },
    tagsToRemove: { 'ui:widget': 'hidden' },
    operation: { 'ui:widget': 'hidden' },
  },
};

async function mountPage(path: string): Promise<{ wrapper: VueWrapper; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/request-tags/:entityType/:fqn',
        name: 'request-tags',
        component: TagUpdateTaskPage,
        props: (route) => ({
          mode: 'request',
          entityType: route.params.entityType,
          fqn: route.params.fqn,
        }),
      },
      {
        path: '/update-tags/:entityType/:fqn',
        name: 'update-tags',
        component: TagUpdateTaskPage,
        props: (route) => ({
          mode: 'update',
          entityType: route.params.entityType,
          fqn: route.params.fqn,
        }),
      },
      {
        path: '/table/:fqn/:tab?/:subTab?',
        name: 'asset-detail',
        component: { template: '<div data-testid="asset-detail" />' },
      },
      {
        path: '/glossary/:fqn/:tab?/:subTab?',
        name: 'glossary-official',
        component: { template: '<div data-testid="glossary-detail" />' },
      },
    ],
  });
  await router.push(path);
  await router.isReady();
  const wrapper = mount({ template: '<router-view />' }, {
    global: { plugins: [router, Antd, createTestI18n()] },
  });
  await flushPromises();
  await flushPromises();
  return { wrapper, router };
}

describe('TagUpdateTaskPage', () => {
  beforeEach(() => {
    fetchEntityDetail.mockReset();
    getResolvedTaskFormSchema.mockReset();
    createTask.mockReset();
    messageSuccess.mockReset();
    messageError.mockReset();
    fetchEntityDetail.mockResolvedValue(tableEntity);
    getResolvedTaskFormSchema.mockResolvedValue(tagSchema);
    createTask.mockResolvedValue({ id: 'task-1' });
  });

  it('loads the official request-tags form and creates a TagUpdate task', async () => {
    const { wrapper, router } = await mountPage('/request-tags/table/svc.db.schema.orders');
    expect(fetchEntityDetail).toHaveBeenCalledWith('table', 'svc.db.schema.orders');
    expect(getResolvedTaskFormSchema).toHaveBeenCalledWith('TagUpdate', 'MetadataUpdate');
    expect(wrapper.get('[data-testid="form-title"]').text()).toMatch(/Create .*Task|创建.*任务/i);
    expect(wrapper.get('[data-testid="title"]').attributes('disabled') !== undefined || wrapper.get('[data-testid="title"]').element.hasAttribute('disabled')).toBe(true);
    expect((wrapper.get('[data-testid="title"]').element as HTMLInputElement).value).toContain('Request tags for table');
    expect(wrapper.get('[data-testid="assignees"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="submit-tag-request"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="task-entity-preview"]').text()).toContain('Orders');

    await wrapper.get('[data-testid="form-container"]').trigger('submit');
    await flushPromises();

    expect(createTask).toHaveBeenCalledTimes(1);
    const body = createTask.mock.calls[0][0] as Record<string, unknown>;
    expect(body).toMatchObject({
      category: 'MetadataUpdate',
      type: 'TagUpdate',
      priority: 'Medium',
      assignees: ['reviewer.one'],
    });
    expect(String(body.about)).toContain('table');
    expect(String(body.about)).toContain('svc.db.schema.orders');
    const payload = body.payload as Record<string, unknown>;
    expect(payload.operation).toBe('Add');
    expect(payload.currentTags).toEqual([]);
    expect(payload.fieldPath).toBeUndefined();
    expect(router.currentRoute.value.path).toBe('/table/svc.db.schema.orders/activity_feed/tasks');
    wrapper.unmount();
  });

  it('seeds update-tags current tags from the column path and uses Replace', async () => {
    const { wrapper, router } = await mountPage(
      '/update-tags/table/svc.db.schema.orders?field=columns&value=amount',
    );
    expect((wrapper.get('[data-testid="title"]').element as HTMLInputElement).value).toContain('Update tags for table');
    await wrapper.get('[data-testid="form-container"]').trigger('submit');
    await flushPromises();
    const payload = (createTask.mock.calls[0][0] as { payload: Record<string, unknown> }).payload;
    expect(payload.operation).toBe('Replace');
    expect(payload.currentTags).toEqual([{ tagFQN: 'PII.Sensitive' }]);
    expect(payload.fieldPath).toBe('columns.amount');
    expect(router.currentRoute.value.path).toBe('/table/svc.db.schema.orders/activity_feed/tasks');
    wrapper.unmount();
  });

  it('requires assignees before createTask', async () => {
    fetchEntityDetail.mockResolvedValue({ ...tableEntity, reviewers: [], owners: [] });
    const { wrapper } = await mountPage('/request-tags/table/svc.db.schema.orders');
    await wrapper.get('[data-testid="form-container"]').trigger('submit');
    await flushPromises();
    expect(createTask).not.toHaveBeenCalled();
    expect(messageError).toHaveBeenCalled();
    wrapper.unmount();
  });
});
