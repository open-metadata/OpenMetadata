/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import { officialTabFromParam } from '@/composables/glossaryTabs';
import {
  DATA_PRODUCT_TAB_ALIASES,
  DATA_PRODUCT_TAB_ORDER,
  DataProductTabs,
  DOMAIN_TAB_ALIASES,
  DOMAIN_TAB_ORDER,
  DomainTabs,
  TABLE_CARD_PAGE_SIZE,
  isOfficialDataProductRouteName,
  isOfficialDomainRouteName,
} from './marketplaceTabs';

describe('marketplaceTabs', () => {
  it('uses official EntityTabs keys and order for domains', () => {
    expect([...DOMAIN_TAB_ORDER]).toEqual([
      'documentation',
      'subdomains',
      'data_products',
      'activity_feed',
      'assets',
      'custom_properties',
      'data_observability',
    ]);
  });

  it('uses official EntityTabs keys and order for data products', () => {
    expect([...DATA_PRODUCT_TAB_ORDER]).toEqual([
      'documentation',
      'activity_feed',
      'input_output_ports',
      'assets',
      'contract',
      'data_observability',
      'custom_properties',
    ]);
  });

  it('maps leftover product tab aliases onto official keys', () => {
    expect(officialTabFromParam('overview', DOMAIN_TAB_ALIASES, DomainTabs.DOCUMENTATION)).toBe(
      'documentation',
    );
    expect(officialTabFromParam('subDomains', DOMAIN_TAB_ALIASES, DomainTabs.DOCUMENTATION)).toBe(
      'subdomains',
    );
    expect(officialTabFromParam('inputOutputPorts', DATA_PRODUCT_TAB_ALIASES, DataProductTabs.DOCUMENTATION)).toBe(
      'input_output_ports',
    );
    expect(officialTabFromParam('documentation', DOMAIN_TAB_ALIASES, DomainTabs.DOCUMENTATION)).toBe(
      'documentation',
    );
  });

  it('recognizes official route names and official list page size 9', () => {
    expect(isOfficialDomainRouteName('domain-official-tab')).toBe(true);
    expect(isOfficialDataProductRouteName('data-product-official-subtab')).toBe(true);
    expect(isOfficialDomainRouteName('leftover-governance-domain')).toBe(false);
    expect(TABLE_CARD_PAGE_SIZE).toBe(9);
  });
});
