/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { useAuthStore } from '@/stores/auth';
import { createTestI18n } from '@/test/i18n';
import type { LoginUser } from '@/types/api';
import type { CollaborationTask } from '@/types/collaboration';
import TaskFeedCard from './TaskFeedCard.vue';

const resolveTask = vi.fn();

vi.mock('@/api/tasks', () => ({
  resolveTask: (...args: unknown[]) => resolveTask(...args),
}));

const baseTask: CollaborationTask = {
  id: 't1',
  taskId: 'TASK-00012',
  name: 'Request description',
  displayName: 'Request description',
  status: 'Open',
  type: 'RequestDescription',
  createdAt: 1_700_000_000_000,
  createdBy: { id: 'u1', name: 'amy', displayName: 'Amy' },
  about: { id: 'e1', type: 'table', name: 'orders', displayName: 'orders' },
  assignees: [{ id: 'u2', name: 'bob', displayName: 'Bob' }],
  comments: [{ message: 'please take a look' }],
};

const assignedTagTask: CollaborationTask = {
  ...baseTask,
  id: 'task-id-1',
  type: 'TagUpdate',
  assignees: [{ id: 'current-user-id', type: 'user', name: 'current-user' }],
  suggestionPayload: {
    fieldPath: 'columns::shop_id::tags',
    currentTags: [],
    suggestedTags: ['PersonalData.SpecialCategory'],
    tagsToAdd: ['PersonalData.SpecialCategory'],
    tagsToRemove: [],
    suggestedValue:
      '[{"tagFQN":"PersonalData.SpecialCategory","source":"Classification","name":"SpecialCategory"}]',
  },
};

async function mountCard(task: CollaborationTask = baseTask, isActive = false, user?: LoginUser) {
  const pinia = createPinia();
  setActivePinia(pinia);
  if (user) {
    useAuthStore().user = user;
  }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/tasks/:id', name: 'task', component: { template: '<div />' } },
      { path: '/:pathMatch(.*)*', component: { template: '<div />' } },
    ],
  });
  await router.push('/');
  await router.isReady();
  const wrapper = mount(TaskFeedCard, {
    props: { task, isActive },
    global: { plugins: [pinia, router, Antd, createTestI18n()] },
  });
  return { wrapper, router };
}

describe('TaskFeedCard', () => {
  beforeEach(() => {
    resolveTask.mockReset();
  });

  it('renders the official display id and emits taskClick on the card, not on the id link', async () => {
    const { wrapper, router } = await mountCard(baseTask, true);
    expect(wrapper.get('[data-testid="task-feed-card"]').text()).toContain('#12');
    expect(wrapper.get('[data-testid="task-feed-card"]').classes()).toContain('task-feed-card--active');
    expect(wrapper.get('[data-testid="task-created-by"]').text()).toContain('Amy');
    expect(wrapper.get('[data-testid="entity-link"]').text()).toContain('orders');
    expect(wrapper.get('[data-testid="replies-count"]').text()).toContain('1');
    expect(wrapper.find('[data-testid="approve-button"]').exists()).toBe(false);

    await wrapper.get('[data-testid="task-feed-card"]').trigger('click');
    expect(wrapper.emitted('taskClick')?.[0]?.[0]).toEqual(baseTask);
    expect(router.currentRoute.value.name).not.toBe('task');

    await wrapper.get('[data-testid="redirect-task-button-link"]').trigger('click');
    await flushPromises();
    expect(router.currentRoute.value.name).toBe('task');
    expect(router.currentRoute.value.params.id).toBe('t1');
    wrapper.unmount();
  });

  it('approves and rejects an assigned task through the existing resolveTask client and emits afterClose', async () => {
    resolveTask.mockResolvedValueOnce({ ...assignedTagTask, status: 'Approved' });
    resolveTask.mockResolvedValueOnce({ ...assignedTagTask, status: 'Rejected' });
    const { wrapper } = await mountCard(assignedTagTask, false, {
      id: 'current-user-id',
      name: 'current-user',
    });

    expect(wrapper.get('[data-testid="approve-button"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="reject-button"]').exists()).toBe(true);

    await wrapper.get('[data-testid="approve-button"]').trigger('click');
    await flushPromises();
    expect(resolveTask).toHaveBeenCalledWith(
      assignedTagTask.id,
      expect.objectContaining({ resolutionType: 'Approved' }),
    );
    expect(wrapper.emitted('afterClose')).toHaveLength(1);
    expect(wrapper.emitted('taskClick')).toBeUndefined();

    await wrapper.get('[data-testid="reject-button"]').trigger('click');
    await flushPromises();
    expect(resolveTask).toHaveBeenCalledWith(
      assignedTagTask.id,
      expect.objectContaining({ resolutionType: 'Rejected' }),
    );
    expect(wrapper.emitted('afterClose')).toHaveLength(2);
    wrapper.unmount();
  });

  it('does not render approval actions for an empty suggestion', async () => {
    const { wrapper } = await mountCard(
      {
        ...assignedTagTask,
        suggestionPayload: {
          fieldPath: 'tags',
          currentTags: [],
          suggestedTags: [],
          tagsToAdd: [],
          tagsToRemove: [],
          suggestedValue: '',
        },
      },
      false,
      { id: 'current-user-id', name: 'current-user' },
    );
    expect(wrapper.find('[data-testid="approve-button"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="reject-button"]').exists()).toBe(false);
    wrapper.unmount();
  });

  it('requires opening a release review even when a quick transition is available', async () => {
    const { wrapper } = await mountCard(
      {
        ...assignedTagTask,
        type: 'RequestApproval',
        about: { id: 'release-id', type: 'ontologyRelease', name: 'r1' },
        rawPayload: { proposedChanges: { description: 'Captured definition' } },
        availableTransitions: [
          { id: 'approve', label: 'Approve', targetStageId: 'approved', targetTaskStatus: 'Approved' },
        ],
      },
      false,
      { id: 'current-user-id', name: 'current-user' },
    );
    expect(wrapper.find('[data-testid="approve-button"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="reject-button"]').exists()).toBe(false);
    wrapper.unmount();
  });

  it('preserves quick actions for non-ontology approval tasks', async () => {
    const { wrapper } = await mountCard(
      {
        ...assignedTagTask,
        type: 'RequestApproval',
        about: { id: 'glossary-id', type: 'glossary', name: 'g1' },
        suggestionPayload: {
          newDescription:
            '[{"tagFQN":"PersonalData.SpecialCategory","source":"Classification","name":"SpecialCategory"}]',
          suggestedValue:
            '[{"tagFQN":"PersonalData.SpecialCategory","source":"Classification","name":"SpecialCategory"}]',
          currentTags: [],
          suggestedTags: [],
          tagsToAdd: [],
          tagsToRemove: [],
        },
      },
      false,
      { id: 'current-user-id', name: 'current-user' },
    );
    expect(wrapper.find('[data-testid="approve-button"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="reject-button"]').exists()).toBe(true);
    wrapper.unmount();
  });
});
