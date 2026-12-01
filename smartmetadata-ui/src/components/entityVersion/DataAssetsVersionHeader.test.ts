/**
 * Official DataAssetsVersionHeader: empty tier is the no-tier label,
 * never the string "[object Object]".
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { mount } from '@vue/test-utils';
import { createI18n } from 'vue-i18n';
import DataAssetsVersionHeader from './DataAssetsVersionHeader.vue';
import type { AssetDetail } from '@/types/api';

function mountHeader(props: Record<string, unknown> = {}) {
  const i18n = createI18n({
    legacy: false,
    locale: 'en-US',
    messages: {
      'en-US': {
        label: {
          'no-entity': 'No {entity}',
          'domain-plural': 'Domains',
          'owner-plural': 'Owners',
          tier: 'Tier',
          deleted: 'Deleted',
          'exit-version-history': 'Exit version history',
          'partition-plural': 'Partitions',
          'replication-factor': 'Replication Factor',
        },
      },
    },
  });
  return mount(DataAssetsVersionHeader, {
    props: {
      version: '0.2',
      displayName: { type: 'plain', text: 'fact_work_order' },
      currentVersionData: { name: 'fact_work_order', fullyQualifiedName: 'svc.db.schema.fact_work_order' } as AssetDetail,
      entityType: 'table',
      ...props,
    },
    global: {
      plugins: [i18n],
      stubs: {
        SmBreadcrumb: true,
        ServiceLogo: true,
        VersionDiffText: {
          props: ['diff'],
          template: '<span class="stub-diff">{{ typeof diff === "object" ? (diff.text || "diff") : diff }}</span>',
        },
      },
    },
  });
}

describe('DataAssetsVersionHeader', () => {
  it('renders the official no-tier label instead of [object Object]', () => {
    const wrapper = mountHeader({
      tierDisplayName: { type: 'plain', text: '' },
    });
    const tier = wrapper.get('[data-testid="Tier"]');
    expect(tier.text()).toContain('No Tier');
    expect(wrapper.text()).not.toContain('[object Object]');
    expect(wrapper.get('[data-testid="domain"]').text()).toContain('No Domains');
    expect(wrapper.get('[data-testid="owner-label"]').text()).toContain('No Owners');
  });

  it('renders a plain tier label through the diff text', () => {
    const wrapper = mountHeader({
      tierDisplayName: { type: 'plain', text: 'Tier1' },
    });
    expect(wrapper.get('[data-testid="Tier"]').text()).toContain('Tier1');
    expect(wrapper.get('[data-testid="Tier"]').text()).not.toContain('No Tier');
  });

  it('uses the official 87.5 / 12.5 header split and extraInfo slot', () => {
    const wrapper = mountHeader({
      entityType: 'topic',
      currentVersionData: {
        name: 'events',
        partitions: 3,
        replicationFactor: 2,
      },
    });
    expect(wrapper.find('.data-assets-version-header__main').exists()).toBe(true);
    expect(wrapper.find('.data-assets-version-header__actions').exists()).toBe(true);
    expect(wrapper.findAll('[data-testid="version-extra-info"]').length).toBeGreaterThan(0);
    expect(wrapper.text()).toContain('Partitions');
    wrapper.unmount();
  });

  it('keeps the exit-version button in the 12.5% column without a wrapping column gap', () => {
    const source = readFileSync(
      join(dirname(fileURLToPath(import.meta.url)), 'DataAssetsVersionHeader.vue'),
      'utf8',
    );
    // Official gutter does not add a column gap on top of 87.5% + 12.5%.
    // Assert the stylesheet contract: jsdom does not apply scoped SFC flex-basis.
    expect(source).toContain('flex: 0 0 12.5%');
    expect(source).toContain('column-gap: 0');
    expect(source).toMatch(/justify-content:\s*flex-end/);
    const wrapper = mountHeader();
    const button = wrapper.get('[data-testid="version-button"]');
    expect(button.text()).toContain('0.2');
    expect(button.classes()).toContain('data-assets-version-header__exit');
    expect(button.element.closest('.data-assets-version-header__actions')).not.toBeNull();
    wrapper.unmount();
  });
});
