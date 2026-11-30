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
import { describe, expect, it } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import type { CollaborationTask } from '@/types/collaboration';
import TaskListV1 from './TaskListV1.vue';

function task(id: string, name: string): CollaborationTask {
  return {
    id,
    name,
    displayName: name,
    status: 'Open',
    assignees: [],
    comments: [],
  };
}

async function mountList(props: Record<string, unknown>) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/tasks/:id', name: 'task', component: { template: '<div />' } },
      { path: '/', component: { template: '<div />' } },
    ],
  });
  const pinia = createPinia();
  setActivePinia(pinia);
  await router.push('/');
  await router.isReady();
  return mount(TaskListV1, {
    props: {
      emptyPlaceholderText: 'Great News',
      emptyPlaceholderDescription: 'You have no open tasks right now. Enjoy a task-free moment!',
      ...props,
    },
    global: { plugins: [pinia, router, Antd, createTestI18n()] },
  });
}

describe('TaskListV1', () => {
  it('shows the official empty placeholder when the list is empty and not loading', async () => {
    const wrapper = await mountList({ taskList: [], isLoading: false });
    expect(wrapper.get('[data-testid="no-data-placeholder-container"]').text()).toContain('Great News');
    expect(wrapper.get('[data-testid="no-data-placeholder"]').text()).toContain(
      'You have no open tasks right now. Enjoy a task-free moment!',
    );
    wrapper.unmount();
  });

  it('auto-selects the first task when none is selected, and clicks emit taskClick', async () => {
    const first = task('t1', 'One');
    const second = task('t2', 'Two');
    const wrapper = await mountList({ taskList: [first, second] });
    await flushPromises();
    expect(wrapper.emitted('taskClick')?.[0]?.[0]).toEqual(first);
    const cards = wrapper.findAll('[data-testid="task-feed-card"]');
    expect(cards).toHaveLength(2);
    await cards[1].trigger('click');
    expect(wrapper.emitted('taskClick')?.[1]?.[0]).toEqual(second);
    wrapper.unmount();
  });

  it('shows a loader instead of the empty placeholder while a fetch is in flight', async () => {
    const wrapper = await mountList({ taskList: [], isLoading: true });
    expect(wrapper.find('[data-testid="task-list-loading"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="no-data-placeholder-container"]').exists()).toBe(false);
    wrapper.unmount();
  });
});
