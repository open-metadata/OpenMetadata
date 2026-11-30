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
import Antd, { Tabs } from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createTestI18n } from '@/test/i18n';
import { approvalFixture } from '@/components/governance/workflowBuilder/testHarness';
import WorkflowDetailView from './WorkflowDetailView.vue';

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function stubFetch(definitionStatus = 200): void {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.includes('/v1/governance/workflowDefinitions/name/')) {
        if (definitionStatus !== 200) {
          return jsonResponse({ message: 'error' }, definitionStatus);
        }
        return jsonResponse(approvalFixture());
      }
      if (url.includes('/v1/governance/workflowInstances')) {
        return jsonResponse({
          data: [
            {
              id: 'run-1',
              status: 'FINISHED',
              startedAt: 1_700_000_000_000,
              endedAt: 1_700_000_090_000,
              variables: {
                global_relatedEntity: '<#E::table::svc.db.schema.orders>',
              },
            },
          ],
          paging: { total: 1 },
        });
      }
      if (url.includes('/v1/metadata/types/fields/workflowTriggerFields')) {
        return jsonResponse({ common: [], entitySpecific: {} });
      }
      return jsonResponse({ data: [], paging: { total: 0 } });
    }),
  );
}

async function mountDetail(path: string, definitionStatus = 200) {
  stubFetch(definitionStatus);
  const pinia = createPinia();
  setActivePinia(pinia);
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/workflows', name: 'workflows', component: { template: '<div>list</div>' } },
      {
        path: '/workflows/:fqn',
        redirect: (to) => ({
          name: 'workflow-detail',
          params: { fqn: to.params.fqn, tab: 'workflow' },
          query: to.query,
          hash: to.hash,
        }),
      },
      {
        path: '/workflows/:fqn/:tab',
        name: 'workflow-detail',
        component: WorkflowDetailView,
      },
      {
        path: '/assets/:entityType/:fqn',
        name: 'asset',
        component: { template: '<div />' },
      },
    ],
  });
  await router.push(path);
  await router.isReady();
  const wrapper = mount(WorkflowDetailView, {
    global: { plugins: [pinia, router, Antd, createTestI18n()] },
  });
  await flushPromises();
  return { wrapper, router };
}

describe('WorkflowDetailView', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    document.body.innerHTML = '';
    localStorage.clear();
  });

  it('renders the builder header, tabs and canvas nodes', { timeout: 15000 }, async () => {
    const { wrapper } = await mountDetail('/workflows/approve-glossary-term/workflow');
    expect(wrapper.find('[data-testid="workflow-detail"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="workflow-title"]').text()).toBe(
      'Approve Glossary Term',
    );
    expect(wrapper.find('[data-testid="workflow-builder-tab"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="workflow-builder-tab"]').text()).toContain(
      'Workflow Builder',
    );
    expect(wrapper.text()).toContain('Execution History');
    expect(wrapper.findAll('.vue-flow__node')).toHaveLength(4);
    // View mode: the Edit button is offered, the edit controls are not.
    expect(wrapper.find('[data-testid="edit-workflow-button"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="save-workflow-button"]').exists()).toBe(false);
  });

  it('shows the edit controls in edit mode', { timeout: 15000 }, async () => {
    const { wrapper } = await mountDetail(
      '/workflows/approve-glossary-term/workflow?mode=edit',
    );
    expect(wrapper.find('[data-testid="edit-workflow-button"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="cancel-workflow-button"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="test-workflow-button"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="save-workflow-button"]').exists()).toBe(true);
  });

  it('loads execution history on the history tab without changing the URL', { timeout: 15000 }, async () => {
    const { wrapper, router } = await mountDetail(
      '/workflows/approve-glossary-term/workflow',
    );
    const before = router.currentRoute.value.fullPath;
    await wrapper.find('[data-testid="workflow-execution-history"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="workflow-status-badge-run-1"]').text()).toBe(
      'Success',
    );
    expect(wrapper.find('[data-testid="related-entity-link"]').text()).toBe('orders');
    expect(router.currentRoute.value.fullPath).toBe(before);
    expect(router.currentRoute.value.params.tab).toBe('workflow');
    await wrapper.find('[data-testid="workflow-builder-tab"]').trigger('click');
    await flushPromises();
    expect(wrapper.findAll('.vue-flow__node')).toHaveLength(4);
    expect(router.currentRoute.value.fullPath).toBe(before);
  });

  it('opens the start-node configuration when a canvas node is clicked', { timeout: 15000 }, async () => {
    const { wrapper } = await mountDetail(
      '/workflows/approve-glossary-term/workflow?mode=edit',
    );
    const nodes = wrapper.findAll('.vue-flow__node');
    expect(nodes.length).toBe(4);
    await nodes[0].trigger('click');
    await flushPromises();
    // The sidebar is an antd Drawer teleported to document.body.
    expect(document.body.querySelector('[data-testid="node-config-title"]')).not.toBeNull();
    expect(
      document.body.querySelector('[data-testid="node-config-title"]')?.textContent,
    ).toBe('Start Node Configuration');
  });

  it('renders on the official /workflows/:fqn/:tab path with default tab workflow', { timeout: 15000 }, async () => {
    const { wrapper, router } = await mountDetail(
      '/workflows/approve-glossary-term/workflow',
    );
    expect(router.currentRoute.value.params.tab).toBe('workflow');
    expect(router.currentRoute.value.params.fqn).toBe('approve-glossary-term');
    expect(wrapper.findAll('.vue-flow__node')).toHaveLength(4);
    expect(wrapper.find('[data-testid="workflow-builder-tab"]').exists()).toBe(true);
    const tabs = wrapper.findComponent(Tabs);
    expect(tabs.props('activeKey')).toBe('workflow-builder');
  });

  it('redirects the tab-less /workflows/:fqn path onto official tab workflow', { timeout: 15000 }, async () => {
    const { wrapper, router } = await mountDetail('/workflows/approve-glossary-term');
    expect(router.currentRoute.value.name).toBe('workflow-detail');
    expect(router.currentRoute.value.params).toMatchObject({
      fqn: 'approve-glossary-term',
      tab: 'workflow',
    });
    expect(wrapper.find('[data-testid="workflow-builder-tab"]').exists()).toBe(true);
  });

  it('ignores an unused official URL tab such as configuration and still shows the builder', { timeout: 15000 }, async () => {
    // Official WorkflowDetailsTabs.CONFIGURATION exists, but no official
    // page reads params.tab or renders a configuration tab
    // (WorkflowBuilder.tsx uses useFqn() only).
    const { wrapper, router } = await mountDetail(
      '/workflows/approve-glossary-term/configuration',
    );
    expect(router.currentRoute.value.params.tab).toBe('configuration');
    const tabs = wrapper.findComponent(Tabs);
    expect(tabs.props('activeKey')).toBe('workflow-builder');
    expect(wrapper.findAll('.vue-flow__node')).toHaveLength(4);
    await wrapper.find('[data-testid="workflow-execution-history"]').trigger('click');
    await flushPromises();
    expect(router.currentRoute.value.params.tab).toBe('configuration');
    expect(wrapper.find('[data-testid="workflow-status-badge-run-1"]').text()).toBe(
      'Success',
    );
  });

  it('renders no back link: the shell breadcrumb replaces it', { timeout: 15000 }, async () => {
    const { wrapper } = await mountDetail('/workflows/approve-glossary-term/workflow');
    expect(wrapper.find('[data-testid="workflow-detail-back"]').exists()).toBe(false);
  });

  it('keeps the tabs as internal state with the official values and no configuration tab', { timeout: 15000 }, async () => {
    // Vitest transforms import.meta.url away from a file: URL, so
    // resolve from the working directory (referencedKeys.test.ts).
    const { readFileSync } = await import('node:fs');
    const { join } = await import('node:path');
    const source = readFileSync(
      join(process.cwd(), 'src/views/governance/WorkflowDetailView.vue'),
      'utf8',
    );
    expect(source).not.toContain('params.tab');
    expect(source).not.toContain("'configuration'");
    expect(source).toContain("key=\"workflow-builder\"");
    expect(source).toContain("key=\"execution-history\"");
    const { wrapper } = await mountDetail('/workflows/approve-glossary-term/workflow');
    const tabs = wrapper.findComponent(Tabs);
    expect(tabs.props('activeKey')).toBe('workflow-builder');
  });

  it('renders the forbidden card when the definition load is forbidden', { timeout: 15000 }, async () => {
    const { wrapper } = await mountDetail(
      '/workflows/approve-glossary-term/workflow',
      403,
    );
    expect(wrapper.find('[data-testid="workflow-detail-forbidden"]').exists()).toBe(true);
  });

  it('renders an error card with a retry when the definition load fails', { timeout: 15000 }, async () => {
    const { wrapper } = await mountDetail(
      '/workflows/approve-glossary-term/workflow',
      500,
    );
    expect(wrapper.find('[data-testid="workflow-detail-error"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="workflow-detail-reload"]').exists()).toBe(true);
  });

  it('renders the single-item Classic breadcrumb above the header', { timeout: 15000 }, async () => {
    const { wrapper } = await mountDetail('/workflows/approve-glossary-term/workflow');
    // Pin Classic (WorkflowBuilder :552-562): one crumb, the list label
    // linked to the official list path — no Settings/category prefix.
    const crumb = wrapper.find('[data-testid="sm-breadcrumb"]');
    expect(crumb.exists()).toBe(true);
    expect(crumb.findAll('li')).toHaveLength(1);
    const links = crumb.findAll('a');
    expect(links).toHaveLength(1);
    expect(links[0].text()).toBe('Workflows');
    expect(links[0].attributes('href')).toBe('/workflows');
    // Above the header: the breadcrumb precedes the workflow title in
    // document order (pin renderPage renders TitleBreadcrumb first).
    const title = wrapper.find('[data-testid="workflow-title"]');
    expect(title.exists()).toBe(true);
    expect(
      crumb.element.compareDocumentPosition(title.element) &
        Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
  });

  it('renders the same single-item breadcrumb above the load-error card', { timeout: 15000 }, async () => {
    const { wrapper } = await mountDetail(
      '/workflows/approve-glossary-term/workflow',
      500,
    );
    expect(wrapper.find('[data-testid="workflow-detail-error"]').exists()).toBe(true);
    const crumb = wrapper.find('[data-testid="sm-breadcrumb"]');
    expect(crumb.findAll('li')).toHaveLength(1);
    const links = crumb.findAll('a');
    expect(links).toHaveLength(1);
    expect(links[0].text()).toBe('Workflows');
    expect(links[0].attributes('href')).toBe('/workflows');
  });
});
