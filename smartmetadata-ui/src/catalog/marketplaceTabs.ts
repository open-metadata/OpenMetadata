/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
/**
 * Official EntityTabs keys and leftover product aliases for Data
 * Marketplace domain and data-product detail URLs.
 *
 * Official DomainClassBase.getDomainDetailPageTabsIds and
 * DataProductClassBase.getDataProductDetailPageTabsIds at tip 99141a23.
 */

export const DomainTabs = {
  DOCUMENTATION: 'documentation',
  SUBDOMAINS: 'subdomains',
  DATA_PRODUCTS: 'data_products',
  ACTIVITY_FEED: 'activity_feed',
  ASSETS: 'assets',
  CUSTOM_PROPERTIES: 'custom_properties',
  DATA_OBSERVABILITY: 'data_observability',
} as const;

export const DOMAIN_TAB_ORDER = [
  DomainTabs.DOCUMENTATION,
  DomainTabs.SUBDOMAINS,
  DomainTabs.DATA_PRODUCTS,
  DomainTabs.ACTIVITY_FEED,
  DomainTabs.ASSETS,
  DomainTabs.CUSTOM_PROPERTIES,
  DomainTabs.DATA_OBSERVABILITY,
] as const;

/** Leftover product Vue keys → official EntityTabs path keys. */
export const DOMAIN_TAB_ALIASES: Record<string, string> = {
  overview: DomainTabs.DOCUMENTATION,
  subDomains: DomainTabs.SUBDOMAINS,
  activity: DomainTabs.ACTIVITY_FEED,
  customProperties: DomainTabs.CUSTOM_PROPERTIES,
};

export const DataProductTabs = {
  DOCUMENTATION: 'documentation',
  ACTIVITY_FEED: 'activity_feed',
  INPUT_OUTPUT_PORTS: 'input_output_ports',
  ASSETS: 'assets',
  CONTRACT: 'contract',
  DATA_OBSERVABILITY: 'data_observability',
  CUSTOM_PROPERTIES: 'custom_properties',
} as const;

export const DATA_PRODUCT_TAB_ORDER = [
  DataProductTabs.DOCUMENTATION,
  DataProductTabs.ACTIVITY_FEED,
  DataProductTabs.INPUT_OUTPUT_PORTS,
  DataProductTabs.ASSETS,
  DataProductTabs.CONTRACT,
  DataProductTabs.DATA_OBSERVABILITY,
  DataProductTabs.CUSTOM_PROPERTIES,
] as const;

export const DATA_PRODUCT_TAB_ALIASES: Record<string, string> = {
  overview: DataProductTabs.DOCUMENTATION,
  activity: DataProductTabs.ACTIVITY_FEED,
  inputOutputPorts: DataProductTabs.INPUT_OUTPUT_PORTS,
  customProperties: DataProductTabs.CUSTOM_PROPERTIES,
};

const OFFICIAL_DOMAIN_ROUTE_NAMES = new Set([
  'governance-domain',
  'domain-official-tab',
  'domain-official-subtab',
]);

const OFFICIAL_DATA_PRODUCT_ROUTE_NAMES = new Set([
  'governance-data-product',
  'data-product-official-tab',
  'data-product-official-subtab',
]);

export function isOfficialDomainRouteName(name: unknown): boolean {
  return typeof name === 'string' && OFFICIAL_DOMAIN_ROUTE_NAMES.has(name);
}

export function isOfficialDataProductRouteName(name: unknown): boolean {
  return typeof name === 'string' && OFFICIAL_DATA_PRODUCT_ROUTE_NAMES.has(name);
}

/** Official list page size (constants.ts TABLE_CARD_PAGE_SIZE). */
export const TABLE_CARD_PAGE_SIZE = 9;
