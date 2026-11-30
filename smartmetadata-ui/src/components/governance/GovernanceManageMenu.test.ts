import { mount, flushPromises } from '@vue/test-utils';
import { describe, expect, it, vi } from 'vitest';
import { createI18n } from 'vue-i18n';
import GovernanceManageMenu, {
  type GovernanceManageMenuItem,
} from './GovernanceManageMenu.vue';

function mountMenu(items: GovernanceManageMenuItem[]) {
  const i18n = createI18n({
    legacy: false,
    locale: 'en-US',
    messages: {
      'en-US': {
        label: {
          'manage-entity': 'Manage {entity}',
        },
      },
    },
  });
  return mount(GovernanceManageMenu, {
    props: { items, entityLabel: 'glossary' },
    global: { plugins: [i18n] },
  });
}

describe('GovernanceManageMenu', () => {
  it('renders no button when there are no items', () => {
    const wrapper = mountMenu([]);
    expect(wrapper.find('[data-testid="manage-button"]').exists()).toBe(false);
    wrapper.unmount();
  });

  it('opens official item testids and invokes the matching handler', async () => {
    const onExport = vi.fn();
    const onDelete = vi.fn();
    const wrapper = mountMenu([
      { key: 'export-button', id: 'export-button', name: 'Export', onClick: onExport },
      { key: 'delete-button', id: 'delete-button', name: 'Delete', danger: true, onClick: onDelete },
    ]);
    await wrapper.find('[data-testid="manage-button"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="export-button"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="delete-button"]').exists()).toBe(true);
    await wrapper.find('[data-testid="export-button"]').trigger('click');
    expect(onExport).toHaveBeenCalledTimes(1);
    expect(onDelete).not.toHaveBeenCalled();
    wrapper.unmount();
  });
});
