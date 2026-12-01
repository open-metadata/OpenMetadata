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
import {
  DATAPRODUCT_DEFAULT_QUICK_FILTERS,
  DATAPRODUCT_FILTERS,
  DOMAIN_DEFAULT_QUICK_FILTERS,
  DOMAIN_FILTERS,
  EntityFields,
  domainBuildESQuery,
  domainRootBaseFilter,
  hasActiveSearchOrFilter,
  mapListingAggregations,
} from './marketplaceListingFilters';

describe('marketplaceListingFilters (official Domain/DataProduct constants + domainBuildESQuery)', () => {
  it('uses official domain quick-filter keys and listing filters', () => {
    expect(DOMAIN_DEFAULT_QUICK_FILTERS).toEqual([
      EntityFields.OWNERS,
      EntityFields.CLASSIFICATION_TAGS,
      EntityFields.GLOSSARY_TERMS,
      EntityFields.DOMAIN_TYPE,
    ]);
    expect(DOMAIN_FILTERS.map((item) => item.key)).toEqual(DOMAIN_DEFAULT_QUICK_FILTERS);
  });

  it('uses official data-product default keys and the mounted listing filter set', () => {
    expect(DATAPRODUCT_DEFAULT_QUICK_FILTERS).toEqual([
      EntityFields.OWNERS,
      EntityFields.DOMAINS,
      EntityFields.DATA_PRODUCT_TYPE,
      EntityFields.CERTIFICATION,
      EntityFields.CLASSIFICATION_TAGS,
      EntityFields.GLOSSARY_TERMS,
    ]);
    expect(DATAPRODUCT_FILTERS.map((item) => item.key)).toEqual([
      EntityFields.OWNERS,
      EntityFields.DOMAINS,
      EntityFields.DATA_PRODUCT_TYPE,
      EntityFields.VISIBILITY,
      EntityFields.PORTFOLIO_PRIORITY,
      EntityFields.CERTIFICATION,
      EntityFields.CLASSIFICATION_TAGS,
      EntityFields.GLOSSARY_TERMS,
    ]);
  });

  it('builds the official root-domain base filter and merges term/terms filters', () => {
    const base = JSON.stringify(domainRootBaseFilter());
    const query = domainBuildESQuery(
      { ownerDisplayName: ['Pat'], classificationTags: ['PII', 'Tier.Tier1'] },
      base,
    ) as { query: { bool: { must: unknown[]; must_not: unknown[] } } };
    expect(query.query.bool.must_not).toEqual([{ exists: { field: 'parent' } }]);
    expect(query.query.bool.must).toEqual([
      { term: { ownerDisplayName: 'Pat' } },
      { terms: { classificationTags: ['PII', 'Tier.Tier1'] } },
    ]);
  });

  it('treats a search query or any selected filter as an active search/filter', () => {
    expect(hasActiveSearchOrFilter('', {})).toBe(false);
    expect(hasActiveSearchOrFilter('  ', { ownerDisplayName: [] })).toBe(false);
    expect(hasActiveSearchOrFilter('eng', {})).toBe(true);
    expect(hasActiveSearchOrFilter('', { ownerDisplayName: ['Pat'] })).toBe(true);
  });

  it('maps official sterms# aggregations onto field keys', () => {
    const mapped = mapListingAggregations({
      aggregations: {
        'sterms#ownerDisplayName': {
          buckets: [{ key: 'Pat', doc_count: 3 }, { key: '', doc_count: 1 }],
        },
        'sterms#domainType.keyword': { buckets: [{ key: 'Source-aligned', doc_count: 2 }] },
      },
    });
    expect(mapped).toEqual({
      ownerDisplayName: [{ key: 'Pat', count: 3 }],
      'domainType.keyword': [{ key: 'Source-aligned', count: 2 }],
    });
  });
});
