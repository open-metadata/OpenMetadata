/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { flushPromises, mount } from '@vue/test-utils';
import Antd from 'ant-design-vue';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import EntityListShell from './EntityListShell.vue';

const columns = [
  { title: 'Name', dataIndex: 'name', key: 'name' },
  { title: 'Email', dataIndex: 'email', key: 'email' },
];

async function mountShell(props: Record<string, unknown> = {}, slots: Record<string, string> = {}) {
  const wrapper = mount(EntityListShell, {
    props: {
      title: 'Users',
      lead: 'GET /api/v1/users',
      columns,
      dataSource: [],
      tableTestId: 'admin-users-table',
      ...props,
    },
    slots,
    global: { plugins: [Antd, createTestI18n()] },
  });
  await flushPromises();
  return wrapper;
}

const getLearningResourcesByContext = vi.fn();

vi.mock('@/api/learningResources', () => ({
  getLearningResourcesByContext: (...args: unknown[]) => getLearningResourcesByContext(...args),
}));

describe('EntityListShell', () => {
  beforeEach(() => {
    getLearningResourcesByContext.mockReset().mockResolvedValue({ data: [{}], total: 1 });
  });

  it('renders title, lead, empty state, and refresh', async () => {
    const wrapper = await mountShell();
    expect(wrapper.get('[data-testid="entity-list-heading"]').text()).toBe('Users');
    expect(wrapper.get('[data-testid="entity-list-sub"]').text()).toContain('GET /api/v1/users');
    expect(wrapper.find('[data-testid="entity-list-empty"]').exists()).toBe(true);
    expect(wrapper.get('[data-testid="entity-list-empty"]').text()).toContain('No data');
    expect(wrapper.get('[data-testid="entity-list-empty"]').text()).toContain('just give it a spin');
    expect(wrapper.find('[data-testid="admin-users-table"]').exists()).toBe(false);
    expect(wrapper.get('[data-testid="entity-list-refresh"]').text()).toBe('Refresh');
    expect(wrapper.get('[data-testid="entity-list-refresh"]').attributes('aria-label')).toBe(
      'Reload this list',
    );
  });

  it('renders Beta badge and learning icon like PageHeader (Fix1 header contract)', async () => {
    const wrapper = await mountShell({
      isBeta: true,
      learningPageId: 'learning-page',
    });
    expect(wrapper.get('[data-testid="entity-list-beta"]').text()).toBe('Beta');
    expect(wrapper.find('[data-testid="learning-icon"]').exists()).toBe(true);
    // PageHeader's contract renders the Beta badge inside the h5, so the
    // heading text contains the title plus the badge; the badge itself is
    // asserted exactly above, and the title exactly in the plain test.
    expect(wrapper.get('[data-testid="entity-list-heading"]').text()).toContain('Users');
  });

  it('shows rows, error, and search when provided', async () => {
    const wrapper = await mountShell({
      showSearch: true,
      searchValue: 'alice',
      searchPlaceholder: 'Search users (user index)',
      error: 'boom',
      dataSource: [{ id: 'u1', name: 'alice', email: 'alice@example.com' }],
      total: 12,
    });
    expect(wrapper.find('[data-testid="entity-list-empty"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="admin-users-table"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('alice');
    expect(wrapper.get('[data-testid="entity-list-error"]').text()).toContain('boom');
    expect(wrapper.get('[data-testid="entity-list-count"]').text()).toBe('1 shown of 12');
    const search = wrapper.get('[data-testid="entity-list-search"]');
    expect((search.element as HTMLInputElement).value || search.html()).toContain('alice');
  });

  it('emits refresh, next, and prev from the footer chrome', async () => {
    const wrapper = await mountShell({
      showSearch: true,
      searchValue: 'q',
      hasNext: true,
      hasPrev: true,
      dataSource: [{ id: 'u1', name: 'alice' }],
    });
    expect(wrapper.find('[data-testid="entity-list-search"]').exists()).toBe(true);
    await wrapper.get('[data-testid="entity-list-refresh"]').trigger('click');
    await wrapper.get('[data-testid="entity-list-next"]').trigger('click');
    await wrapper.get('[data-testid="entity-list-prev"]').trigger('click');
    expect(wrapper.emitted('refresh')).toHaveLength(1);
    expect(wrapper.emitted('next')).toHaveLength(1);
    expect(wrapper.emitted('prev')).toHaveLength(1);
  });

  it('hides next/prev until a cursor or offset page exists', async () => {
    const wrapper = await mountShell({ dataSource: [{ id: '1', name: 'a' }] });
    expect(wrapper.find('[data-testid="entity-list-next"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="entity-list-prev"]').exists()).toBe(false);
  });

  it('hides title and lead when hideHeading is set', async () => {
    const wrapper = await mountShell({ hideHeading: true });
    expect(wrapper.find('[data-testid="entity-list-heading"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="entity-list-sub"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="entity-list-empty"]').exists()).toBe(true);
  });

  it('renders actions and filters slots', async () => {
    const wrapper = await mountShell(
      {},
      {
        actions: '<button data-testid="create-user">Create user</button>',
        filters: '<label>Admins</label>',
      },
    );
    expect(wrapper.get('[data-testid="create-user"]').text()).toBe('Create user');
    expect(wrapper.text()).toContain('Admins');
  });

  it('adds an overflow actions menu that emits view', async () => {
    const wrapper = await mountShell({
      showRowActions: true,
      dataSource: [{ id: 'u1', name: 'alice' }],
    });
    const overflow = wrapper.get('[data-testid="row-overflow-u1"]');
    await overflow.trigger('click');
    await flushPromises();
    const view = document.querySelector('[data-testid="row-overflow-view"]');
    expect(view?.textContent).toContain('View');
    expect(document.querySelector('[data-testid="row-overflow-edit"]')).toBeNull();
    expect(document.querySelector('[data-testid="row-overflow-delete"]')).toBeNull();
    (view as HTMLElement | null)?.click();
    await flushPromises();
    expect(wrapper.emitted('view')?.[0]?.[0]).toEqual({ id: 'u1', name: 'alice' });
  });

  it('emits edit and delete from the overflow menu without also emitting view', async () => {
    const wrapper = await mountShell({
      showRowActions: true,
      showEditAction: true,
      showDeleteAction: true,
      dataSource: [{ id: 'u1', name: 'alice' }],
    });
    await wrapper.get('[data-testid="row-overflow-u1"]').trigger('click');
    await flushPromises();
    const edit = [...document.querySelectorAll<HTMLElement>('[data-testid="row-overflow-edit"]')].at(-1);
    const del = [...document.querySelectorAll<HTMLElement>('[data-testid="row-overflow-delete"]')].at(-1);
    expect(edit?.textContent).toContain('Edit');
    expect(del?.textContent).toContain('Delete');
    edit?.click();
    await flushPromises();
    expect(wrapper.emitted('edit')?.[0]?.[0]).toEqual({ id: 'u1', name: 'alice' });
    expect(wrapper.emitted('view')).toBeUndefined();
    await wrapper.get('[data-testid="row-overflow-u1"]').trigger('click');
    await flushPromises();
    [...document.querySelectorAll<HTMLElement>('[data-testid="row-overflow-delete"]')].at(-1)?.click();
    await flushPromises();
    expect(wrapper.emitted('delete')?.[0]?.[0]).toEqual({ id: 'u1', name: 'alice' });
    expect(wrapper.emitted('view')).toBeUndefined();
  });

  it('shows Load more instead of the pager in infinite-scroll mode', async () => {
    const wrapper = await mountShell({
      showLoadMore: true,
      hasMore: true,
      hasNext: true,
      dataSource: [{ id: '1', name: 'a' }],
      total: 3,
    });
    expect(wrapper.find('[data-testid="entity-list-load-more"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="entity-list-next"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="entity-list-prev"]').exists()).toBe(false);
    await wrapper.get('[data-testid="entity-list-load-more"]').trigger('click');
    expect(wrapper.emitted('loadMore')).toHaveLength(1);
  });

  it('hides Load more on the last page', async () => {
    const wrapper = await mountShell({
      showLoadMore: true,
      hasMore: false,
      dataSource: [{ id: '1', name: 'a' }],
    });
    expect(wrapper.find('[data-testid="entity-list-load-more"]').exists()).toBe(false);
  });

  it('hides a row delete entry when rowCanDelete refuses that row', async () => {
    // Earlier tests leave their (open) dropdown overlays in the document;
    // drop them so the absence assertion below reads this test's menu only.
    document
      .querySelectorAll('[data-testid="row-overflow-delete"]')
      .forEach((el) => el.remove());
    const wrapper = await mountShell({
      showRowActions: true,
      showDeleteAction: true,
      dataSource: [
        { id: 'u1', name: 'alice' },
        { id: 'u2', name: 'bob' },
      ],
      rowCanDelete: (record: unknown) => (record as { id: string }).id === 'u1',
    });
    await wrapper.get('[data-testid="row-overflow-u2"]').trigger('click');
    await flushPromises();
    expect(document.querySelector('[data-testid="row-overflow-delete"]')).toBeNull();
    await wrapper.get('[data-testid="row-overflow-u1"]').trigger('click');
    await flushPromises();
    const del = [...document.querySelectorAll<HTMLElement>('[data-testid="row-overflow-delete"]')].at(-1);
    expect(del?.textContent).toContain('Delete');
  });

  it('renders numeric pagination instead of prev/next when numericPaging is on', async () => {
    const wrapper = await mountShell({
      numericPaging: true,
      total: 25,
      currentPage: 1,
      pageSize: 10,
      dataSource: [{ id: '1', name: 'a' }],
    });
    expect(wrapper.find('[data-testid="entity-list-pagination"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="entity-list-next"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="entity-list-prev"]').exists()).toBe(false);
    await wrapper.find('.ant-pagination-item-2').trigger('click');
    await flushPromises();
    expect(wrapper.emitted('pageChange')).toEqual([[2]]);
  });

  it('renders no breadcrumb when none is passed', async () => {
    const wrapper = await mountShell();
    expect(wrapper.find('[data-testid="entity-list-breadcrumb"]').exists()).toBe(false);
  });

  it('renders a breadcrumb trail inside the Card above the header when passed', async () => {
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/settings', name: 'admin-settings', component: { template: '<div>hub</div>' } },
        { path: '/settings/access', name: 'settings-category', component: { template: '<div>cat</div>' } },
        { path: '/', name: 'home', component: { template: '<div>home</div>' } },
      ],
    });
    await router.push('/');
    await router.isReady();
    const wrapper = mount(EntityListShell, {
      props: {
        title: 'Roles',
        columns,
        dataSource: [],
        tableTestId: 'admin-roles-table',
        breadcrumbs: [
          { label: 'Settings', to: { name: 'admin-settings' } },
          { label: 'Access Control', to: { name: 'settings-category' } },
          { label: 'Roles' },
        ],
      },
      global: { plugins: [Antd, createTestI18n(), router] },
    });
    await flushPromises();
    const breadcrumb = wrapper.get('[data-testid="entity-list-breadcrumb"]');
    expect(breadcrumb.text()).toContain('Settings');
    expect(breadcrumb.text()).toContain('Access Control');
    expect(breadcrumb.text()).toContain('Roles');
    // The trail sits above the header, and the last item is plain text.
    const shellHtml = wrapper.get('[data-testid="entity-list-shell"]').html();
    expect(shellHtml.indexOf('entity-list-breadcrumb')).toBeLessThan(
      shellHtml.indexOf('entity-list-heading'),
    );
    expect(wrapper.find('[data-testid="entity-list-crumb-2"]').exists()).toBe(false);
    await wrapper.get('[data-testid="entity-list-crumb-0"]').trigger('click');
    await flushPromises();
    expect(router.currentRoute.value.name).toBe('admin-settings');
  });

  it('hides numeric pagination when the total is zero', async () => {
    const wrapper = await mountShell({ numericPaging: true, total: 0, currentPage: 1, pageSize: 10 });
    expect(wrapper.find('[data-testid="entity-list-pagination"]').exists()).toBe(false);
  });
  it('official empty slot replaces the default Empty without changing other callers', async () => {
    const wrapper = mount(EntityListShell, {
      props: {
        title: 'Domains',
        columns: [{ title: 'Name', dataIndex: 'name', key: 'name' }],
        dataSource: [],
        tableTestId: 'demo-table',
      },
      slots: {
        empty: '<div data-testid="entity-list-empty">No Domains Yet</div>',
      },
      global: { plugins: [Antd, createTestI18n()], stubs: { RouterLink: true } },
    });
    expect(wrapper.get('[data-testid="entity-list-empty"]').text()).toContain('No Domains Yet');
    expect(wrapper.get('[data-testid="entity-list-empty"]').text()).not.toContain('just give it a spin');
  });

  it('showContentWhenEmpty still renders the content slot when the list is empty', async () => {
    const wrapper = mount(EntityListShell, {
      props: {
        title: 'Domains',
        columns: [{ title: 'Name', dataIndex: 'name', key: 'name' }],
        dataSource: [],
        tableTestId: 'demo-table',
        showContentWhenEmpty: true,
      },
      slots: {
        content: '<div data-testid="domains-tree">tree</div>',
      },
      global: { plugins: [Antd, createTestI18n()], stubs: { RouterLink: true } },
    });
    expect(wrapper.find('[data-testid="domains-tree"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="entity-list-empty"]').exists()).toBe(false);
  });

});
