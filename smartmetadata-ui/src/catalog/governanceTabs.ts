/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0.
 */
/**
 * Data-driven governance tab registry, following the Stage 2
 * exploreTabs / entityDetailTabs pattern. Tab rows are data, never
 * if-else branches in views: a view looks its entity up here and renders
 * the supported tabs, leaving unsupported ones as honest residuals.
 *
 * Official prototypes (read-only reference, openmetadata-ui):
 * GlossaryPage/GlossaryV1, TagsPage, CustomizableDomainPage,
 * CustomizableDataProductPage, MetricsPage, PoliciesPage, RolesPage.
 * A tab is marked supported only when the product view actually wires
 * it; anything else carries a residual reason and must not be rendered
 * as if it worked.
 */
export interface GovernanceTab {
  key: string;
  /** i18n key for the tab label. */
  labelKey: string;
  supported: boolean;
  /** Why the tab is residual; absent for supported tabs. */
  residualReason?: string;
}

export type GovernanceEntity =
  | 'glossary'
  | 'glossaryTerm'
  | 'classification'
  | 'tag'
  | 'domain'
  | 'dataProduct'
  | 'metric'
  | 'policy'
  | 'role';

export const GOVERNANCE_ENTITY_TABS: Record<GovernanceEntity, GovernanceTab[]> = {
  glossary: [
    { key: 'terms', labelKey: 'governance.glossaries.termsTab', supported: true },
    { key: 'review', labelKey: 'governance.glossaries.reviewTab', supported: true },
    {
      key: 'relations_graph',
      labelKey: 'governance.glossaries.relationsTab',
      supported: true,
    },
    {
      key: 'activity_feed',
      labelKey: 'governance.glossaries.activityTab',
      supported: true,
    },
  ],
  glossaryTerm: [
    { key: 'overview', labelKey: 'asset.tabs.overview', supported: true },
    { key: 'glossary_terms', labelKey: 'asset.tabs.glossaryTerms', supported: true },
    { key: 'assets', labelKey: 'asset.tabs.assets', supported: true },
    { key: 'activity_feed', labelKey: 'asset.tabs.activityFeed', supported: true },
    { key: 'relations_graph', labelKey: 'asset.tabs.relationsGraph', supported: true },
    { key: 'custom_properties', labelKey: 'asset.tabs.customProperties', supported: true },
    { key: 'data_observability', labelKey: 'asset.tabs.dataObservability', supported: true },
  ],
  // Official ClassificationDetails has no tab IA. Disable is a
  // field/action on the classification and its tags, not a tab.
  classification: [],
  tag: [
    { key: 'overview', labelKey: 'asset.tabs.overview', supported: true },
    { key: 'assets', labelKey: 'asset.tabs.assets', supported: true },
    { key: 'activity_feed', labelKey: 'asset.tabs.activityFeed', supported: true },
    { key: 'data_observability', labelKey: 'asset.tabs.dataObservability', supported: true },
  ],
  domain: [
    { key: 'assets', labelKey: 'governance.domains.assetsTab', supported: true },
    {
      key: 'details',
      labelKey: 'governance.domains.detailsTab',
      supported: false,
      residualReason: 'Only the assets tab is wired; the generic entity detail tabs are not.',
    },
  ],
  dataProduct: [
    { key: 'assets', labelKey: 'governance.dataProducts.assetsTab', supported: true },
    {
      key: 'details',
      labelKey: 'governance.dataProducts.detailsTab',
      supported: false,
      residualReason: 'Only the assets tab is wired; the generic entity detail tabs are not.',
    },
  ],
  metric: [
    { key: 'overview', labelKey: 'asset.tabs.overview', supported: true },
    { key: 'lineage', labelKey: 'asset.tabs.lineage', supported: true },
    { key: 'assets', labelKey: 'asset.tabs.assets', supported: true },
    { key: 'activity_feed', labelKey: 'asset.tabs.activityFeed', supported: true },
    { key: 'custom_properties', labelKey: 'asset.tabs.customProperties', supported: true },
  ],
  policy: [
    { key: 'rules', labelKey: 'admin.policies.rulesTab', supported: true },
    {
      key: 'addRule',
      labelKey: 'admin.policies.addRuleTab',
      supported: false,
      residualReason: 'Rule add/edit lives inside the detail edit form; there is no standalone AddRule/EditRule route.',
    },
  ],
  role: [
    { key: 'details', labelKey: 'admin.roles.detailsTab', supported: true },
    { key: 'policies', labelKey: 'admin.roles.policies', supported: true },
    {
      key: 'permissions',
      labelKey: 'admin.roles.permissionsTab',
      supported: false,
      residualReason: 'Permission filtering is a pass-through placeholder; the session user carries no role field.',
    },
  ],
};

export function governanceTabsFor(entity: GovernanceEntity): GovernanceTab[] {
  return GOVERNANCE_ENTITY_TABS[entity] ?? [];
}

export function supportedGovernanceTabs(entity: GovernanceEntity): GovernanceTab[] {
  return governanceTabsFor(entity).filter((tab) => tab.supported);
}

export function residualGovernanceTabs(entity: GovernanceEntity): GovernanceTab[] {
  return governanceTabsFor(entity).filter((tab) => !tab.supported);
}
