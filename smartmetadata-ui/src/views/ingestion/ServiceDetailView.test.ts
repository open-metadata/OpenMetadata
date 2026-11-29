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
import Antd, { Tooltip, message } from 'ant-design-vue';
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import { useAuthStore } from '@/stores/auth';
import { createTestI18n } from '@/test/i18n';
import DeleteEntityModal from '@/features/crud/DeleteEntityModal.vue';
import EntityDetailShell from '@/features/crud/EntityDetailShell.vue';
import ServiceInsightsTab from '@/components/ingestion/ServiceInsightsTab.vue';
import ServiceDetailView from './ServiceDetailView.vue';
import {
  DEFAULT_CONFIG,
  jsonResponse,
  mounted,
  mountView,
  permissionBody,
  stubFetch,
  type FetchCall,
} from './ServiceDetailView.testHarness';

describe('ServiceDetailView', () => {
  const calls: FetchCall[] = [];
  beforeEach(() => {
    calls.length = 0;
    stubFetch(calls);
  });

  afterEach(() => {
    for (const wrapper of mounted.splice(0)) {
      wrapper.unmount();
    }
    vi.unstubAllGlobals();
    document.body.innerHTML = '';
  });

  it('points the breadcrumb parent at the Services overview (DESIGN §6.7 row 1)', async () => {
    const { wrapper } = await mountView();
    const shell = wrapper.findComponent(EntityDetailShell);
    expect(shell.exists()).toBe(true);
    const breadcrumbs = shell.props('breadcrumbs') as Array<{
      label: string;
      to?: Record<string, unknown>;
    }>;
    expect(breadcrumbs).toHaveLength(2);
    expect(breadcrumbs[0].label).toBe('Services');
    expect(breadcrumbs[0].to).toEqual({
      name: 'settings-category',
      params: { category: 'services' },
    });
    expect(breadcrumbs[1].to).toBeUndefined();
  });

  it('lists the service agents filtered by service FQN with the metadata agentType', async () => {
    const { wrapper } = await mountView();
    expect(wrapper.find('[data-testid="agent-card-pg.warehouse.daily"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('daily');
    expect(calls.some((call) => call.url.includes('/api/v1/services/ingestionPipelines'))).toBe(true);
    expect(calls.some((call) => call.url.includes('service=pg.warehouse'))).toBe(true);
    expect(calls.some((call) => call.url.includes('agentType=metadata'))).toBe(true);
    // The tab count badge carries the pipelines total on every tab.
    expect(wrapper.find('[data-testid="service-tab-agents-count"]').text()).toBe('1');
    // No statuses recorded: the card pill reports No status, not a stale state.
    expect(wrapper.find('[data-testid="pipeline-status"]').text()).toBe('No status');
    // The pipeline is enabled: no paused badge replaces the pill.
    expect(wrapper.find('[data-testid="paused-pipeline-badge"]').exists()).toBe(false);
  });

  it('offers flag-driven agent kinds in the add-agent menu (P-38, retargeted to D-7)', async () => {
    const { wrapper, router } = await mountView();
    await wrapper.find('[data-testid="add-new-ingestion-button"]').trigger('click');
    await flushPromises();
    const menu = document.body.querySelector('.ant-dropdown-menu');
    expect(menu).not.toBeNull();
    expect(menu!.textContent).toContain('Add Metadata Agent');
    expect(menu!.textContent).toContain('Add Usage Agent');
    expect(menu!.textContent).toContain('Add Lineage Agent');
    expect(menu!.textContent).toContain('Add Profiler Agent');
    expect(menu!.textContent).toContain('Add Auto Classification Agent');
    expect(menu!.textContent).toContain('Add dbt Agent');
    expect(menu!.textContent).not.toContain('TestSuite');
    const usageItem = document.body.querySelector<HTMLElement>('[data-testid="agent-item-usage"]');
    expect(usageItem).not.toBeNull();
    usageItem!.click();
    await flushPromises();
    expect(router.currentRoute.value.name).toBe('ingestion-service-add-ingestion');
    expect(router.currentRoute.value.params.ingestionType).toBe('usage');
  });

  it('shows the shared card actions in the agent overflow menu (P-38, retargeted to D-4)', async () => {
    const { wrapper } = await mountView();
    await wrapper.find('[data-testid="more-actions"]').trigger('click');
    await flushPromises();
    expect(document.querySelector('[data-testid="actions-dropdown"]')).not.toBeNull();
    expect(document.querySelector('[data-testid="pause-button"]')).not.toBeNull();
    expect(document.querySelector('[data-testid="re-deploy-button"]')).not.toBeNull();
    expect(document.querySelector('[data-testid="edit-button"]')).not.toBeNull();
    expect(document.querySelector('[data-testid="delete-button"]')).not.toBeNull();
    // The card variant carries no View item: the card itself is the entry point.
    expect(document.querySelector('[data-testid="row-overflow-view"]')).toBeNull();
    expect(document.querySelector('[data-testid="row-overflow-edit"]')).toBeNull();
  });

  it('shows the empty state when there are no agents (P-38, retargeted to D-4)', async () => {
    stubFetch(calls, { pipelines: [], pipelinesTotal: 0 });
    const { wrapper } = await mountView();
    expect(wrapper.text()).toContain('No agents set up yet');
    expect(wrapper.find('[data-testid="agent-group-empty-placeholder"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="add-new-ingestion-button"]').exists()).toBe(true);
  });

  it('routes Edit to the standalone connection page instead of a modal', async () => {
    const { wrapper, router } = await mountView();
    await wrapper.find('[data-testid="edit-service"]').trigger('click');
    await flushPromises();
    expect(router.currentRoute.value.name).toBe('ingestion-service-connection');
    expect(router.currentRoute.value.params).toMatchObject({ serviceCategory: 'databaseServices', fqn: 'pg.warehouse' });
  });

  it('offers test connection on the connection tab', async () => {
    const { wrapper } = await mountView();
    expect(wrapper.find('[data-testid="test-service-connection"]').exists()).toBe(true);
  });

  it('renders registry tabs Insights, Databases, Agents, Connection — no overview or versions tab', async () => {
    const { wrapper } = await mountView();
    // Ant Tabs does not forward TabPane testids (Stage 5 lesson), so assert
    // the count pills (which do carry testids) plus the force-rendered
    // main-tab content and the absence of the removed surfaces.
    expect(wrapper.text()).toContain('Insights');
    expect(wrapper.text()).toContain('Connection');
    expect(wrapper.find('[data-testid="service-tab-databases-count"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="service-tab-agents-count"]').text()).toBe('1');
    expect(wrapper.text()).not.toContain('Overview');
    expect(wrapper.text()).not.toContain('Pipelines');
    expect(wrapper.find('[data-testid="description-container"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="service-versions-table"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="service-connection-json"]').exists()).toBe(false);
  });

  it('falls back to the first visible tab for an invalid path tab', async () => {
    const { wrapper, router } = await mountView({ tab: 'nope' });
    expect(router.currentRoute.value.params.tab).toBe('nope');
    expect(router.currentRoute.value.query.tab).toBeUndefined();
    const activeTab = wrapper.find('.ant-tabs-tab-active');
    expect(activeTab.text()).toContain('Insights');
  });

  it('switching tabs uses the official path tab and clears other query params', async () => {
    const { wrapper, router } = await mountView({ tab: 'agents' });
    await router.replace({ query: { schema: 'foo', currentPage: '2' } });
    await flushPromises();
    const tabs = wrapper.findAll('.ant-tabs-tab');
    const insights = tabs.find((tab) => tab.text().includes('Insights'));
    expect(insights).toBeDefined();
    await insights!.trigger('click');
    await flushPromises();
    expect(router.currentRoute.value.params.tab).toBe('insights');
    expect(router.currentRoute.value.query).toEqual({});
  });

  it('hides the Agents tab from a non-owner non-admin user', async () => {
    const pinia = createPinia();
    setActivePinia(pinia);
    useAuthStore().user = { id: 'u9', name: 'mallory', isAdmin: false };
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        {
          path: '/service/:serviceCategory/:fqn/:tab?/:subTab?',
          name: 'service-detail',
          component: ServiceDetailView,
          props: true,
        },
      ],
    });
    await router.push('/service/databaseServices/pg.warehouse');
    await router.isReady();
    const wrapper = mount(ServiceDetailView, {
      props: { serviceCategory: 'databaseServices', fqn: 'pg.warehouse' },
      attachTo: document.body,
      global: { plugins: [pinia, router, Antd, createTestI18n()] },
    });
    mounted.push(wrapper);
    await flushPromises();
    expect(wrapper.find('[data-testid="service-tab-agents-count"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="metadata-agents-view"]').exists()).toBe(false);
  });

  it('shows the Trigger AutoPilot button and triggers with the service entity link', async () => {
    const { wrapper } = await mountView();
    const button = wrapper.find('[data-testid="trigger-auto-pilot-application-button"]');
    expect(button.exists()).toBe(true);
    expect(button.text()).toContain('Trigger AutoPilot');
    expect((button.element as HTMLButtonElement).disabled).toBe(false);
    const instancesBefore = calls.filter((call) =>
      call.url.includes('/api/v1/governance/workflowInstances'),
    ).length;
    expect(instancesBefore).toBe(1);
    await button.trigger('click');
    await flushPromises();
    const triggerCalls = calls.filter((call) => call.url.includes('/api/v1/apps/trigger/'));
    expect(triggerCalls).toHaveLength(1);
    expect(triggerCalls[0].method).toBe('POST');
    expect(triggerCalls[0].url).toContain('/api/v1/apps/trigger/AutoPilotApplication');
    expect(JSON.parse(triggerCalls[0].body ?? '{}')).toEqual({
      entityLink: '<#E::databaseService::pg.warehouse>',
    });
    // A successful trigger refetches the instance states.
    expect(
      calls.filter((call) => call.url.includes('/api/v1/governance/workflowInstances')).length,
    ).toBe(2);
  });

  it('requests the AutoPilot Trigger bit from the app resource, never application (D-S8)', async () => {
    // Official ResourceEntity.APPLICATION is 'app': the server 400s
    // GET /permissions/application, so the literal must not regress.
    // endsWith keeps the positive check exact — '/permissions/app' is a
    // prefix of '/permissions/application', so includes() would pass on
    // the regressed URL too.
    const { wrapper } = await mountView();
    expect(wrapper.find('[data-testid="trigger-auto-pilot-application-button"]').exists()).toBe(true);
    expect(calls.some((call) => call.url.endsWith('/api/v1/permissions/app'))).toBe(true);
    expect(calls.some((call) => call.url.includes('/api/v1/permissions/application'))).toBe(false);
  });

  it('disables the trigger button while an AutoPilot run is in flight', async () => {
    stubFetch(calls, {
      workflowInstances: [{ id: 'i1', status: 'RUNNING', startedAt: 1700000000000 }],
    });
    const { wrapper } = await mountView();
    const button = wrapper.find('[data-testid="trigger-auto-pilot-application-button"]');
    expect(button.exists()).toBe(true);
    expect((button.element as HTMLButtonElement).disabled).toBe(true);
    const tooltips = wrapper.findAllComponents(Tooltip);
    expect(
      tooltips.some((tooltip) =>
        String(tooltip.props('title') ?? '').includes('already running'),
      ),
    ).toBe(true);
  });

  it('fetches the first instance states and threads workflowStatesData to the Insights tab', async () => {
    stubFetch(calls, {
      workflowInstances: [{ id: 'i1', status: 'RUNNING', startedAt: 1700000000000 }],
      workflowInstanceStates: [
        { id: 's1', status: 'SUCCESS', workflowInstanceId: 'i1', stage: { name: 'RunMetadataIngestion' } },
      ],
    });
    const { wrapper } = await mountView();
    const stateCalls = calls.filter((call) =>
      call.url.includes('/api/v1/governance/workflowInstanceStates/AutoPilotWorkflow/i1'),
    );
    expect(stateCalls).toHaveLength(1);
    expect(stateCalls[0].url).toContain('startTs=');
    expect(stateCalls[0].url).toContain('endTs=');
    const tab = wrapper.findComponent(ServiceInsightsTab);
    expect(tab.exists()).toBe(true);
    expect(tab.props('workflowStatesData')).toEqual({
      mainInstanceState: { id: 'i1', status: 'RUNNING', startedAt: 1700000000000 },
      subInstanceStates: [
        {
          id: 's1',
          status: 'SUCCESS',
          workflowInstanceId: 'i1',
          stage: { name: 'RunMetadataIngestion' },
        },
      ],
    });
    expect(tab.props('liveAutoPilotStatus')).toEqual({
      id: 'i1',
      status: 'RUNNING',
      startedAt: 1700000000000,
    });
  });

  it('skips the states fetch when no AutoPilot instances exist', async () => {
    stubFetch(calls, { workflowInstances: [] });
    await mountView();
    expect(
      calls.some((call) => call.url.includes('/api/v1/governance/workflowInstanceStates/')),
    ).toBe(false);
  });

  it('keeps the trigger button enabled when the states fetch fails (fail-open)', async () => {
    stubFetch(calls, {
      workflowInstances: [{ id: 'i1', status: 'RUNNING', startedAt: 1700000000000 }],
      workflowInstanceStates: 'error',
    });
    const { wrapper } = await mountView();
    const button = wrapper.find('[data-testid="trigger-auto-pilot-application-button"]');
    expect(button.exists()).toBe(true);
    expect((button.element as HTMLButtonElement).disabled).toBe(false);
  });

  it('hides the trigger button when the APPLICATION Trigger bit is denied', async () => {
    stubFetch(calls, { applicationTrigger: false });
    const { wrapper } = await mountView();
    expect(wrapper.find('[data-testid="trigger-auto-pilot-application-button"]').exists()).toBe(false);
  });

  it('hides the trigger button for security services', async () => {
    stubFetch(calls);
    const { wrapper } = await mountView({ kind: 'security' });
    expect(wrapper.find('[data-testid="trigger-auto-pilot-application-button"]').exists()).toBe(false);
  });

  it('keeps the trigger button enabled when the instance fetch fails (fail-open)', async () => {
    stubFetch(calls, { workflowInstances: 'error' });
    const { wrapper } = await mountView();
    const button = wrapper.find('[data-testid="trigger-auto-pilot-application-button"]');
    expect(button.exists()).toBe(true);
    expect((button.element as HTMLButtonElement).disabled).toBe(false);
  });

  it('survives a failed trigger without trapping the button in a loading state', async () => {
    stubFetch(calls, { triggerStatus: 500 });
    const { wrapper } = await mountView();
    const button = wrapper.find('[data-testid="trigger-auto-pilot-application-button"]');
    await button.trigger('click');
    await flushPromises();
    expect((button.element as HTMLButtonElement).disabled).toBe(false);
    expect(calls.some((call) => call.url.includes('/api/v1/apps/trigger/'))).toBe(true);
  });

  it('deletes the test-connection workflow exactly once (hard) when triggering fails', async () => {
    // ADR:2026-11-11-test-connection-workflow-hard-delete-cleanup — the
    // trigger catch deletes the workflow and clears the id, so the outer
    // catch must not delete it a second time; the delete is hard so the
    // fixed `<Type>.testConnection` name is freed for the next run.
    const localCalls: { method: string; url: string }[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input);
        const method = init?.method ?? 'GET';
        localCalls.push({ method, url });
        if (url.includes('/progress/service/')) {
          return new Response('no tracking', { status: 503 });
        }
        if (url.includes('/api/v1/services/databaseServices/s1') || url.includes('/api/v1/services/databaseServices/name/pg.warehouse')) {
          return jsonResponse({
            id: 's1',
            name: 'mydb',
            displayName: 'My DB',
            fullyQualifiedName: 'mysql.mydb',
            serviceType: 'Mysql',
            connection: { config: { type: 'Mysql', hostPort: 'db.example:3306' } },
          });
        }
        if (url.includes('/api/v1/permissions/databaseService/name/')) {
          return jsonResponse(permissionBody('databaseService', ['EditAll', 'Delete', 'ViewAll']));
        }
        if (url.includes('/api/v1/services/ingestionPipelines/status')) {
          return jsonResponse({ code: 200, platform: 'airflow' });
        }
        if (url.includes('/api/v1/services/testConnectionDefinitions/name/Mysql.testConnectionDefinition')) {
          return jsonResponse({
            name: 'Mysql',
            steps: [{ name: 'CheckAccess', description: 'reach', mandatory: true }],
          });
        }
        if (url.includes('/api/v1/automations/workflows/trigger/')) {
          return new Response('bad request', { status: 400 });
        }
        if (url.includes('/api/v1/automations/workflows') && method === 'POST') {
          return jsonResponse({ id: 'w1', status: 'Pending' });
        }
        return new Response('not found', { status: 404 });
      }),
    );
    const { wrapper } = await mountView({ tab: 'connection' });
    await wrapper.find('[data-testid="test-service-connection"]').trigger('click');
    await flushPromises();
    const deletes = localCalls.filter((call) => call.method === 'DELETE');
    expect(deletes).toHaveLength(1);
    expect(deletes[0].url).toContain('/api/v1/automations/workflows/w1');
    expect(deletes[0].url).toContain('hardDelete=true');
    expect(wrapper.find('[data-testid="test-connection-error"]').exists()).toBe(true);
  });

  it('renders the test steps and deletes the workflow once (hard) on success', async () => {
    const localCalls: { method: string; url: string }[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input);
        const method = init?.method ?? 'GET';
        localCalls.push({ method, url });
        if (url.includes('/progress/service/')) {
          return new Response('no tracking', { status: 503 });
        }
        if (url.includes('/api/v1/services/databaseServices/s1') || url.includes('/api/v1/services/databaseServices/name/pg.warehouse')) {
          return jsonResponse({
            id: 's1',
            name: 'mydb',
            displayName: 'My DB',
            fullyQualifiedName: 'mysql.mydb',
            serviceType: 'Mysql',
            connection: { config: { type: 'Mysql', hostPort: 'db.example:3306' } },
          });
        }
        if (url.includes('/api/v1/permissions/databaseService/name/')) {
          return jsonResponse(permissionBody('databaseService', ['EditAll', 'Delete', 'ViewAll']));
        }
        if (url.includes('/api/v1/services/ingestionPipelines/status')) {
          return jsonResponse({ code: 200, platform: 'airflow' });
        }
        if (url.includes('/api/v1/services/testConnectionDefinitions/name/Mysql.testConnectionDefinition')) {
          return jsonResponse({
            name: 'Mysql',
            steps: [{ name: 'CheckAccess', description: 'reach', mandatory: true }],
          });
        }
        if (url.includes('/api/v1/automations/workflows/trigger/')) {
          return jsonResponse({ code: 200, status: 'success', reason: '{}' });
        }
        if (url.includes('/api/v1/automations/workflows/w1')) {
          if (method === 'DELETE') {
            return jsonResponse({});
          }
          return jsonResponse({
            id: 'w1',
            status: 'Successful',
            response: {
              status: 'Successful',
              steps: [
                {
                  name: 'CheckAccess',
                  mandatory: true,
                  passed: true,
                  status: 'Passed',
                  resultSummary: 'connection established',
                },
              ],
            },
          });
        }
        if (url.includes('/api/v1/automations/workflows') && method === 'POST') {
          return jsonResponse({ id: 'w1', status: 'Pending' });
        }
        return new Response('not found', { status: 404 });
      }),
    );
    const { wrapper } = await mountView({ tab: 'connection' });
    await wrapper.find('[data-testid="test-service-connection"]').trigger('click');
    await new Promise((resolve) => setTimeout(resolve, 3500));
    await flushPromises();
    expect(wrapper.find('[data-testid="test-connection-steps-table"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('CheckAccess');
    expect(wrapper.text()).toContain('connection established');
    const deletes = localCalls.filter((call) => call.method === 'DELETE');
    expect(deletes).toHaveLength(1);
    expect(deletes[0].url).toContain('hardDelete=true');
  });

  it('fetches the main-tab children by service FQN and badges the total', async () => {
    stubFetch(calls, {
      childRows: [
        { id: 'd1', name: 'db1', fullyQualifiedName: 'pg.warehouse.db1' },
        { id: 'd2', name: 'db2', fullyQualifiedName: 'pg.warehouse.db2' },
      ],
    });
    const { wrapper } = await mountView();
    const childCall = calls.find((call) => call.url.includes('/api/v1/databases'));
    expect(childCall).toBeDefined();
    expect(childCall!.url).toContain('service=pg.warehouse');
    expect(childCall!.url).toContain('include=non-deleted');
    expect(wrapper.find('[data-testid="service-tab-databases-count"]').text()).toBe('2');
    expect(wrapper.text()).toContain('db1');
    expect(wrapper.text()).toContain('db2');
  });

  it('follows and unfollows through the changeDescription merge', async () => {
    stubFetch(calls, { serviceFollowers: [] });
    const { wrapper } = await mountView();
    const button = wrapper.find('[data-testid="service-follow-button"]');
    expect(button.exists()).toBe(true);
    expect(button.text()).toContain('Follow');
    await button.trigger('click');
    await flushPromises();
    expect(calls.some((call) => call.method === 'PUT' && call.url.includes('/followers'))).toBe(true);
    expect(wrapper.find('[data-testid="service-follow-button"]').text()).toContain('Unfollow');
    await wrapper.find('[data-testid="service-follow-button"]').trigger('click');
    await flushPromises();
    expect(
      calls.some((call) => call.method === 'DELETE' && call.url.includes('/followers/u1')),
    ).toBe(true);
    expect(wrapper.find('[data-testid="service-follow-button"]').text()).toContain('Follow');
  });

  it('navigates to the version page from the header version button', async () => {
    stubFetch(calls, { serviceVersion: 0.3 });
    const { wrapper, router } = await mountView();
    const button = wrapper.find('[data-testid="service-version-button"]');
    expect(button.exists()).toBe(true);
    expect(button.text()).toContain('v0.3');
    await button.trigger('click');
    await flushPromises();
    expect(router.currentRoute.value.name).toBe('ingestion-service-version');
    expect(router.currentRoute.value.params).toMatchObject({
      serviceCategory: 'databaseServices',
      fqn: 'pg.warehouse',
      version: '0.3',
    });
  });

  it('omits the version button when the service carries no version', async () => {
    const { wrapper } = await mountView();
    expect(wrapper.find('[data-testid="service-version-button"]').exists()).toBe(false);
  });

  it('renames the display name through a /displayName patch', async () => {
    const { wrapper } = await mountView();
    await wrapper.find('[data-testid="service-rename-button"]').trigger('click');
    await flushPromises();
    const input = document.body.querySelector<HTMLInputElement>(
      '[data-testid="service-rename-display-name"]',
    );
    expect(input).not.toBeNull();
    input!.value = 'Renamed Warehouse';
    input!.dispatchEvent(new Event('input', { bubbles: true }));
    await flushPromises();
    const ok = document.body.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement | null;
    expect(ok).not.toBeNull();
    ok!.click();
    await flushPromises();
    const patch = calls.find(
      (call) => call.method === 'PATCH' && (call.url.includes('/api/v1/services/databaseServices/s1') || call.url.includes('/api/v1/services/databaseServices/name/pg.warehouse')),
    );
    expect(patch).toBeDefined();
    expect(JSON.parse(patch!.body ?? '[]')).toEqual([
      { op: 'replace', path: '/displayName', value: 'Renamed Warehouse' },
    ]);
    expect(wrapper.find('[data-testid="entity-detail-shell"]').text()).toContain('Renamed Warehouse');
  });

  it('merges only the displayName from the rename response, keeping the rest of the service', async () => {
    stubFetch(calls, { patchEchoPartial: true });
    const { wrapper } = await mountView();
    await wrapper.find('[data-testid="service-rename-button"]').trigger('click');
    await flushPromises();
    const input = document.body.querySelector<HTMLInputElement>(
      '[data-testid="service-rename-display-name"]',
    );
    input!.value = 'Renamed Warehouse';
    input!.dispatchEvent(new Event('input', { bubbles: true }));
    await flushPromises();
    (document.body.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement).click();
    await flushPromises();
    const shell = wrapper.find('[data-testid="entity-detail-shell"]');
    expect(shell.text()).toContain('Renamed Warehouse');
    // A whole-object replace would drop the name and FQN the partial
    // echo does not carry; the merge keeps the subtitle intact.
    expect(shell.text()).toContain('warehouse · pg.warehouse');
  });

  it('clears the display name with a replace-empty patch, never a remove', async () => {
    const { wrapper } = await mountView();
    await wrapper.find('[data-testid="service-rename-button"]').trigger('click');
    await flushPromises();
    const input = document.body.querySelector<HTMLInputElement>(
      '[data-testid="service-rename-display-name"]',
    );
    expect(input).not.toBeNull();
    input!.value = '';
    input!.dispatchEvent(new Event('input', { bubbles: true }));
    await flushPromises();
    const ok = document.body.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement | null;
    expect(ok).not.toBeNull();
    ok!.click();
    await flushPromises();
    const patch = calls.find(
      (call) => call.method === 'PATCH' && (call.url.includes('/api/v1/services/databaseServices/s1') || call.url.includes('/api/v1/services/databaseServices/name/pg.warehouse')),
    );
    expect(patch).toBeDefined();
    expect(JSON.parse(patch!.body ?? '[]')).toEqual([
      { op: 'replace', path: '/displayName', value: '' },
    ]);
  });

  it('toasts the pin follow error naming the service when following fails', async () => {
    stubFetch(calls, { serviceFollowers: [], followFails: true });
    const errorSpy = vi.spyOn(message, 'error').mockImplementation(() => ({}) as never);
    const { wrapper } = await mountView();
    await wrapper.find('[data-testid="service-follow-button"]').trigger('click');
    await flushPromises();
    expect(errorSpy).toHaveBeenCalledWith('Error while following Warehouse');
    expect(wrapper.find('[data-testid="service-follow-button"]').text()).toContain('Follow');
    errorSpy.mockRestore();
  });

  it('hides the follow button for messaging services', async () => {
    stubFetch(calls);
    const { wrapper } = await mountView({ kind: 'messaging' });
    expect(wrapper.find('[data-testid="service-follow-button"]').exists()).toBe(false);
  });

  it('hides the follow button for a deleted database service', async () => {
    stubFetch(calls, { serviceDeleted: true });
    const { wrapper } = await mountView();
    expect(wrapper.find('[data-testid="service-follow-button"]').exists()).toBe(false);
  });

  it('opens the run-history drawer from view history and closes it', async () => {
    const { wrapper } = await mountView();
    await wrapper.find('[data-testid="view-run-history-button"]').trigger('click');
    await flushPromises();
    expect(document.body.querySelector('[data-testid="run-history-drawer"]')).not.toBeNull();
    const close = document.body.querySelector<HTMLElement>('.ant-drawer-close');
    expect(close).not.toBeNull();
    close!.click();
    await flushPromises();
    expect(document.body.querySelector('[data-testid="run-history-drawer"]')).toBeNull();
  });

  it('wraps the service page in PageLayout without a page-level card', async () => {
    const { wrapper } = await mountView();
    expect(wrapper.find('[data-testid="page-layout"]').exists()).toBe(true);
    const shell = wrapper.get('[data-testid="entity-detail-shell"]');
    expect(shell.classes()).toContain('entity-detail-shell--unframed');
    expect(shell.classes()).not.toContain('ant-card');
  });

  it('stacks the raw-logs modal above the open run-history drawer', async () => {
    const { wrapper } = await mountView();
    expect(document.body.querySelector('[data-testid="ingestion-logs-modal"]')).toBeNull();
    await wrapper.find('[data-testid="view-run-history-button"]').trigger('click');
    await flushPromises();
    expect(document.body.querySelector('[data-testid="run-history-drawer"]')).not.toBeNull();
    // The raw-logs control stays disabled until the orchestrator probe
    // settles; wait for that official-aligned enabled state, then click.
    await vi.waitFor(() => {
      const button = document.body.querySelector<HTMLButtonElement>('[data-testid="raw-logs-button"]');
      expect(button).not.toBeNull();
      expect(button!.disabled).toBe(false);
    });
    // The drawer also fetches run history; wait for that to settle so
    // the click lands on the live button node, not a replaced one.
    await flushPromises();
    const rawLogs = document.body.querySelector<HTMLButtonElement>('[data-testid="raw-logs-button"]');
    expect(rawLogs).not.toBeNull();
    expect(rawLogs!.disabled).toBe(false);
    rawLogs!.click();
    await flushPromises();
    await vi.waitFor(() => {
      const modal =
        document.body.querySelector('[data-testid="ingestion-logs-modal"]') ||
        document.body.querySelector('[data-testid="log-viewer-search"]') ||
        document.body.querySelector('.ant-modal-wrap');
      expect(modal).not.toBeNull();
    });
    expect(document.body.querySelector('[data-testid="run-history-drawer"]')).not.toBeNull();
    const modalWrap = document.body.querySelector('.ant-modal-wrap') as HTMLElement | null;
    const drawer = document.body.querySelector('.ant-drawer') as HTMLElement | null;
    expect(modalWrap).not.toBeNull();
    expect(drawer).not.toBeNull();
    const modalZ = Number(modalWrap!.style.zIndex || getComputedStyle(modalWrap!).zIndex);
    const drawerZ = Number(drawer!.style.zIndex || getComputedStyle(drawer!).zIndex);
    expect(modalZ).toBeGreaterThan(drawerZ);
  });

  it('renders the structured connection details and attributes card on the connection tab', async () => {
    const { wrapper } = await mountView({ tab: 'connection' });
    expect(wrapper.find('[data-testid="service-connection-details"]').exists()).toBe(true);
    // Values render in readonly inputs, not as text: the stored host
    // shows through its input value.
    const inputs = wrapper.findAll('[data-testid="input-field"]');
    expect(inputs.some((input) => (input.element as HTMLInputElement).value === 'localhost:5432')).toBe(
      true,
    );
    expect(wrapper.find('[data-testid="service-attributes-card"]').exists()).toBe(true);
  });
});

describe('ServiceDetailView delete/restore (D-C14)', () => {
  interface DeleteFixture {
    deleted: boolean;
    gone: boolean;
    permissionOps: string[];
    restoreStatus: number;
    permissionStatus: number;
    deleteStatus: number;
    neverConfirm: boolean;
    calls: FetchCall[];
  }

  function serviceBody(fixture: DeleteFixture): Record<string, unknown> {
    return {
      id: 's1',
      name: 'warehouse',
      displayName: 'Warehouse',
      fullyQualifiedName: 'pg.warehouse',
      serviceType: 'Postgres',
      deleted: fixture.deleted,
      connection: { config: { ...DEFAULT_CONFIG } },
    };
  }

  function stubDeleteFetch(fixture: DeleteFixture): void {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input);
        const method = init?.method ?? 'GET';
        fixture.calls.push({ method, url, body: String(init?.body ?? '') });
        if (url.includes('/progress/service/')) {
          return new Response('no tracking', { status: 503 });
        }
        if (url.includes('/api/v1/permissions/databaseService/name/')) {
          if (fixture.permissionStatus !== 200) {
            return new Response('boom', { status: fixture.permissionStatus });
          }
          return jsonResponse(permissionBody('databaseService', fixture.permissionOps));
        }
        if (url.includes('/api/v1/permissions/ingestionPipeline')) {
          return jsonResponse(permissionBody('ingestionPipeline', ['Create']));
        }
        if (url.includes('/api/v1/permissions/app')) {
          return jsonResponse(permissionBody('app', []));
        }
        if (url.includes('/api/v1/services/databaseServices/async/s1') && method === 'DELETE') {
          if (fixture.deleteStatus !== 200) {
            return new Response('delete exploded', { status: fixture.deleteStatus });
          }
          const params = new URL(url).searchParams;
          if (!fixture.neverConfirm) {
            if (params.get('hardDelete') === 'true') {
              fixture.gone = true;
            } else {
              fixture.deleted = true;
            }
          }
          return jsonResponse({ jobId: 'j1', message: 'Delete job started' });
        }
        if (url.includes('/api/v1/services/databaseServices/restore') && method === 'PUT') {
          if (fixture.restoreStatus !== 200) {
            return new Response('boom', { status: fixture.restoreStatus });
          }
          fixture.deleted = false;
          return jsonResponse(serviceBody(fixture));
        }
        if (url.includes('/api/v1/services/databaseServices/s1') || url.includes('/api/v1/services/databaseServices/name/pg.warehouse')) {
          if (fixture.gone) {
            return new Response('not found', { status: 404 });
          }
          return jsonResponse(serviceBody(fixture));
        }
        if (url.includes('/api/v1/services/ingestionPipelines/status')) {
          return jsonResponse({ code: 200, platform: 'airflow' });
        }
        if (url.includes('/api/v1/services/ingestionPipelines')) {
          return jsonResponse({ data: [], paging: { total: 0 } });
        }
        return new Response('not found', { status: 404 });
      }),
    );
  }

  function newFixture(overrides: Partial<DeleteFixture> = {}): DeleteFixture {
    return {
      deleted: false,
      gone: false,
      permissionOps: ['Delete', 'EditAll', 'ViewAll'],
      restoreStatus: 200,
      permissionStatus: 200,
      deleteStatus: 200,
      neverConfirm: false,
      calls: [],
      ...overrides,
    };
  }

  async function clickModalOk(): Promise<void> {
    const ok = document.body.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement | null;
    expect(ok).not.toBeNull();
    ok!.click();
    await flushPromises();
    await flushPromises();
  }

  beforeEach(() => {
    // A previous suite's body wipe orphans antd's message holder; destroy
    // it so the job-message toast assertions render into a live holder.
    message.destroy();
  });

  afterEach(() => {
    for (const wrapper of mounted.splice(0)) {
      wrapper.unmount();
    }
    vi.unstubAllGlobals();
    message.destroy();
    document.body.innerHTML = '';
  });

  it('fetches the service with include=all and shows the delete button when Delete is allowed', async () => {
    const fixture = newFixture();
    stubDeleteFetch(fixture);
    const { wrapper } = await mountView();
    expect(wrapper.find('[data-testid="delete-service"]').exists()).toBe(true);
    expect(
      fixture.calls.some(
        (call) =>
          (call.url.includes('/api/v1/services/databaseServices/s1') || call.url.includes('/api/v1/services/databaseServices/name/pg.warehouse')) &&
          call.url.includes('include=all'),
      ),
    ).toBe(true);
    expect(
      fixture.calls.some((call) =>
        call.url.includes('/api/v1/permissions/databaseService/name/pg.warehouse'),
      ),
    ).toBe(true);
  });

  it('omits the delete button entirely when Operation.Delete is denied', async () => {
    const fixture = newFixture({ permissionOps: ['EditAll', 'ViewAll'] });
    stubDeleteFetch(fixture);
    const { wrapper } = await mountView();
    expect(wrapper.find('[data-testid="delete-service"]').exists()).toBe(false);
  });

  it('soft-deletes through the async endpoint, stays, and shows the Deleted badge + restore', async () => {
    const fixture = newFixture();
    stubDeleteFetch(fixture);
    const { wrapper, router } = await mountView();
    await wrapper.find('[data-testid="delete-service"]').trigger('click');
    await flushPromises();
    expect(document.body.textContent).toContain('Delete "Warehouse" Database Service');
    expect(document.body.textContent).toContain(
      'Turn off this database service. You can restore it later.',
    );
    await clickModalOk();
    await flushPromises();
    const deletes = fixture.calls.filter((call) => call.method === 'DELETE');
    expect(deletes).toHaveLength(1);
    expect(deletes[0].url).toContain('/api/v1/services/databaseServices/async/s1');
    expect(deletes[0].url).toContain('hardDelete=false');
    expect(deletes[0].url).toContain('recursive=true');
    // The server's job message is toasted on submit (pin AsyncDeleteProvider).
    expect(document.body.textContent).toContain('Delete job started');
    expect(router.currentRoute.value.name).toBe('service-detail');
    expect(wrapper.find('[data-testid="entity-detail-deleted"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="restore-service"]').exists()).toBe(true);
  });

  it('hard-deletes through the async endpoint and navigates to the list', async () => {
    const fixture = newFixture();
    stubDeleteFetch(fixture);
    const { wrapper, router } = await mountView();
    await wrapper.find('[data-testid="delete-service"]').trigger('click');
    await flushPromises();
    const hard = document.body.querySelector('[data-testid="delete-option-hard"]') as HTMLElement | null;
    expect(hard).not.toBeNull();
    hard!.click();
    await flushPromises();
    await clickModalOk();
    await flushPromises();
    const deletes = fixture.calls.filter((call) => call.method === 'DELETE');
    expect(deletes).toHaveLength(1);
    expect(deletes[0].url).toContain('hardDelete=true');
    expect(deletes[0].url).toContain('recursive=true');
    expect(router.currentRoute.value.name).toBe('connections');
  });

  it('shows the hard-only variant for an already soft-deleted service', async () => {
    const fixture = newFixture({ deleted: true });
    stubDeleteFetch(fixture);
    const { wrapper } = await mountView();
    expect(wrapper.find('[data-testid="entity-detail-deleted"]').exists()).toBe(true);
    await wrapper.find('[data-testid="delete-service"]').trigger('click');
    await flushPromises();
    expect(document.body.querySelector('[data-testid="delete-type-options"]')).toBeNull();
    // Pin DeleteModal header for the hard-only variant: no quotes, no type.
    expect(document.body.textContent).toContain('Delete Warehouse');
    expect(document.body.textContent).not.toContain('Delete "Warehouse"');
    expect(document.body.textContent).toContain(
      "Delete this warehouse and all its metadata forever. This can't be undone.",
    );
    await clickModalOk();
    const deletes = fixture.calls.filter((call) => call.method === 'DELETE');
    expect(deletes).toHaveLength(1);
    expect(deletes[0].url).toContain('hardDelete=true');
  });

  it('restores a soft-deleted service and refetches so the badge clears', async () => {
    const fixture = newFixture({ deleted: true });
    stubDeleteFetch(fixture);
    const { wrapper } = await mountView();
    const restore = wrapper.find('[data-testid="restore-service"]');
    expect(restore.exists()).toBe(true);
    expect((restore.element as HTMLButtonElement).disabled).toBe(false);
    await restore.trigger('click');
    await flushPromises();
    expect(document.body.textContent).toContain('Restore Database Service');
    expect(document.body.textContent).toContain('Are you sure you want to restore warehouse?');
    await clickModalOk();
    await flushPromises();
    const restores = fixture.calls.filter(
      (call) => call.method === 'PUT' && call.url.includes('/restore'),
    );
    expect(restores).toHaveLength(1);
    expect(restores[0].url).toContain('/api/v1/services/databaseServices/restore');
    expect(JSON.parse(restores[0].body ?? '{}')).toEqual({ id: 's1' });
    expect(wrapper.find('[data-testid="entity-detail-deleted"]').exists()).toBe(false);
  });

  it('disables restore when EditAll is denied', async () => {
    const fixture = newFixture({ deleted: true, permissionOps: ['Delete', 'ViewAll'] });
    stubDeleteFetch(fixture);
    const { wrapper } = await mountView();
    const restore = wrapper.find('[data-testid="restore-service"]');
    expect(restore.exists()).toBe(true);
    expect((restore.element as HTMLButtonElement).disabled).toBe(true);
  });

  it('keeps the restore modal open when the restore fails', async () => {
    const fixture = newFixture({ deleted: true, restoreStatus: 500 });
    stubDeleteFetch(fixture);
    const { wrapper } = await mountView();
    await wrapper.find('[data-testid="restore-service"]').trigger('click');
    await flushPromises();
    await clickModalOk();
    await flushPromises();
    expect(document.body.textContent).toContain('Are you sure you want to restore warehouse?');
    expect(wrapper.find('[data-testid="entity-detail-deleted"]').exists()).toBe(true);
  });

  it('fails closed when the service-permission fetch fails: no delete entry, restore disabled', async () => {
    const fixture = newFixture({ deleted: true, permissionStatus: 500 });
    stubDeleteFetch(fixture);
    const { wrapper } = await mountView();
    expect(wrapper.find('[data-testid="delete-service"]').exists()).toBe(false);
    const restore = wrapper.find('[data-testid="restore-service"]');
    expect(restore.exists()).toBe(true);
    expect((restore.element as HTMLButtonElement).disabled).toBe(true);
  });

  it('warns and stays (soft) when the bounded re-read never confirms', async () => {
    const fixture = newFixture({ neverConfirm: true });
    stubDeleteFetch(fixture);
    const { wrapper, router } = await mountView();
    vi.useFakeTimers();
    try {
      await wrapper.find('[data-testid="delete-service"]').trigger('click');
      await flushPromises();
      await clickModalOk();
      // D-L2: the Delete button keeps spinning through the re-read.
      await vi.advanceTimersByTimeAsync(1000);
      await flushPromises();
      expect(wrapper.find('[data-testid="delete-service"]').classes()).toContain('ant-btn-loading');
      await vi.advanceTimersByTimeAsync(31000);
      await flushPromises();
      expect(document.body.textContent).toContain(
        'The deletion may not have finished yet; refresh to confirm.',
      );
      expect(router.currentRoute.value.name).toBe('service-detail');
      expect(wrapper.find('[data-testid="entity-detail-deleted"]').exists()).toBe(false);
      expect(wrapper.find('[data-testid="delete-service"]').classes()).not.toContain(
        'ant-btn-loading',
      );
    } finally {
      vi.useRealTimers();
    }
  });

  it('warns and navigates to the list (hard) when the bounded re-read never confirms', async () => {
    const fixture = newFixture({ neverConfirm: true });
    stubDeleteFetch(fixture);
    const { wrapper, router } = await mountView();
    vi.useFakeTimers();
    try {
      await wrapper.find('[data-testid="delete-service"]').trigger('click');
      await flushPromises();
      const hard = document.body.querySelector(
        '[data-testid="delete-option-hard"]',
      ) as HTMLElement | null;
      expect(hard).not.toBeNull();
      hard!.click();
      await flushPromises();
      await clickModalOk();
      await vi.advanceTimersByTimeAsync(32000);
      await flushPromises();
      expect(document.body.textContent).toContain(
        'The deletion may not have finished yet; refresh to confirm.',
      );
      expect(router.currentRoute.value.name).toBe('connections');
    } finally {
      vi.useRealTimers();
    }
  });

  it('toasts the server error, stays, and closes the modal when the delete submit fails', async () => {
    const fixture = newFixture({ deleteStatus: 500 });
    stubDeleteFetch(fixture);
    const { wrapper, router } = await mountView();
    await wrapper.find('[data-testid="delete-service"]').trigger('click');
    await flushPromises();
    await clickModalOk();
    await flushPromises();
    const deletes = fixture.calls.filter((call) => call.method === 'DELETE');
    expect(deletes).toHaveLength(1);
    expect(document.body.textContent).toContain('delete exploded');
    expect(router.currentRoute.value.name).toBe('service-detail');
    expect(wrapper.findComponent(DeleteEntityModal).props('open')).toBe(false);
    expect(wrapper.find('[data-testid="entity-detail-deleted"]').exists()).toBe(false);
  });
});
