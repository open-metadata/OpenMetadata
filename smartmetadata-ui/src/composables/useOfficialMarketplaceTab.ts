/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { type Ref, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { officialTabFromParam } from '@/composables/glossaryTabs';
import {
  DATA_PRODUCT_TAB_ALIASES,
  DataProductTabs,
  DOMAIN_TAB_ALIASES,
  DomainTabs,
  isOfficialDataProductRouteName,
  isOfficialDomainRouteName,
} from '@/catalog/marketplaceTabs';

type MarketplaceKind = 'domain' | 'dataProduct';

/**
 * Keeps a domain or data-product tab in sync with official
 * `/domain/:fqn/:tab/:subTab` and `/dataProduct/:fqn/:tab/:subTab`
 * URL segments. Leftover `/governance/...` routes without a tab
 * param keep the tab in component state only.
 */
export function useOfficialMarketplaceTab(kind: MarketplaceKind): { activeTab: Ref<string> } {
  const route = useRoute();
  const router = useRouter();
  const defaultTab =
    kind === 'domain' ? DomainTabs.DOCUMENTATION : DataProductTabs.DOCUMENTATION;
  const aliases = kind === 'domain' ? DOMAIN_TAB_ALIASES : DATA_PRODUCT_TAB_ALIASES;
  const isOfficial = kind === 'domain' ? isOfficialDomainRouteName : isOfficialDataProductRouteName;
  const tabRouteName = kind === 'domain' ? 'domain-official-tab' : 'data-product-official-tab';
  const subtabRouteName =
    kind === 'domain' ? 'domain-official-subtab' : 'data-product-official-subtab';

  const activeTab = ref(officialTabFromParam(route.params.tab, aliases, defaultTab));

  watch(
    () => [route.params.tab, route.params.fqn, route.name] as const,
    () => {
      if (!isOfficial(route.name)) {
        return;
      }
      const next = officialTabFromParam(route.params.tab, aliases, defaultTab);
      if (next !== activeTab.value) {
        activeTab.value = next;
      }
    },
  );

  watch(activeTab, (tab) => {
    if (!isOfficial(route.name)) {
      return;
    }
    const fqn = route.params.fqn;
    if (typeof fqn !== 'string' || !fqn) {
      return;
    }
    const current = officialTabFromParam(route.params.tab, aliases, defaultTab);
    const subTab = typeof route.params.subTab === 'string' ? route.params.subTab : undefined;
    if (current === tab) {
      const onSubtabRoute = route.name === subtabRouteName;
      if (tab === 'activity_feed' && subTab && !onSubtabRoute) {
        void router.replace({ name: subtabRouteName, params: { fqn, tab, subTab } });
      }
      return;
    }
    if (tab === 'activity_feed' && subTab) {
      void router.replace({ name: subtabRouteName, params: { fqn, tab, subTab } });
      return;
    }
    void router.replace({ name: tabRouteName, params: { fqn, tab } });
  });

  return { activeTab };
}
