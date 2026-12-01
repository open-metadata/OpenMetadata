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
 * Official listing quick-filter keys and ES query builder, ported from
 * openmetadata-ui constants/Domain.constants.ts, constants/DataProduct.constants.ts,
 * enums/AdvancedSearch.enum.ts EntityFields, and utils/DomainFilterUtils.ts
 * domainBuildESQuery, at in-repo official tip 99141a23.
 *
 * Domain chip bar uses DomainClassBase.getListingFilters() === DOMAIN_FILTERS,
 * which matches DOMAIN_DEFAULT_QUICK_FILTERS. Data-product chip bar uses
 * DataProductClassBase.getListingFilters() === DATAPRODUCT_FILTERS (includes
 * visibility and portfolio priority). URL / query-filter keys for data
 * products are DATAPRODUCT_DEFAULT_QUICK_FILTERS
 * (DataProductClassBase.getListingQuickFilterKeys).
 */

export const EntityFields = {
  OWNERS: 'ownerDisplayName',
  CLASSIFICATION_TAGS: 'classificationTags',
  GLOSSARY_TERMS: 'glossaryTags',
  DOMAIN_TYPE: 'domainType.keyword',
  DOMAINS: 'domains.displayName.keyword',
  DATA_PRODUCT_TYPE: 'dataProductType',
  CERTIFICATION: 'certification.tagLabel.tagFQN',
  VISIBILITY: 'visibility',
  PORTFOLIO_PRIORITY: 'portfolioPriority',
} as const;

export type EntityFieldKey = (typeof EntityFields)[keyof typeof EntityFields];

export interface ListingFilterConfig {
  /** Official i18n key, e.g. label.owner-plural. */
  label: string;
  key: string;
}

export const DOMAIN_DEFAULT_QUICK_FILTERS: string[] = [
  EntityFields.OWNERS,
  EntityFields.CLASSIFICATION_TAGS,
  EntityFields.GLOSSARY_TERMS,
  EntityFields.DOMAIN_TYPE,
];

export const DOMAIN_FILTERS: ListingFilterConfig[] = [
  { label: 'label.owner-plural', key: EntityFields.OWNERS },
  { label: 'label.tag-plural', key: EntityFields.CLASSIFICATION_TAGS },
  { label: 'label.glossary-term-plural', key: EntityFields.GLOSSARY_TERMS },
  { label: 'label.domain-type', key: EntityFields.DOMAIN_TYPE },
];

export const DATAPRODUCT_DEFAULT_QUICK_FILTERS: string[] = [
  EntityFields.OWNERS,
  EntityFields.DOMAINS,
  EntityFields.DATA_PRODUCT_TYPE,
  EntityFields.CERTIFICATION,
  EntityFields.CLASSIFICATION_TAGS,
  EntityFields.GLOSSARY_TERMS,
];

export const DATAPRODUCT_FILTERS: ListingFilterConfig[] = [
  { label: 'label.owner-plural', key: EntityFields.OWNERS },
  { label: 'label.domain-plural', key: EntityFields.DOMAINS },
  { label: 'label.type', key: EntityFields.DATA_PRODUCT_TYPE },
  { label: 'label.visibility', key: EntityFields.VISIBILITY },
  { label: 'label.portfolio-priority', key: EntityFields.PORTFOLIO_PRIORITY },
  { label: 'label.certification', key: EntityFields.CERTIFICATION },
  { label: 'label.tag-plural', key: EntityFields.CLASSIFICATION_TAGS },
  { label: 'label.glossary-term-plural', key: EntityFields.GLOSSARY_TERMS },
];

/**
 * Official useDomainListingData baseFilter: root domains only
 * (must_not exists parent). Product isDomainRestricted is documented
 * official-unmounted (store always false); this helper does not invent
 * a user-domain restriction.
 */
export function domainRootBaseFilter(): Record<string, unknown> {
  return {
    query: {
      bool: {
        must: [],
        must_not: [{ exists: { field: 'parent' } }],
      },
    },
  };
}

/** Official DomainFilterUtils.domainBuildESQuery. */
export function domainBuildESQuery(
  filters: Record<string, string[]>,
  baseFilter?: string,
): Record<string, unknown> {
  let query: Record<string, unknown> = baseFilter ? (JSON.parse(baseFilter) as Record<string, unknown>) : null as unknown as Record<string, unknown>;

  if (!query) {
    query = { query: { bool: { must: [] } } };
  }

  const queryNode = (query.query ?? {}) as Record<string, unknown>;
  if (!query.query) {
    query.query = queryNode;
    queryNode.bool = { must: [] };
  }
  const boolNode = (queryNode.bool ?? {}) as Record<string, unknown>;
  if (!queryNode.bool) {
    queryNode.bool = boolNode;
  }
  if (!Array.isArray(boolNode.must)) {
    boolNode.must = [];
  }
  const must = boolNode.must as unknown[];

  for (const [filterKey, values] of Object.entries(filters)) {
    if (!values || values.length === 0) {
      continue;
    }
    if (values.length === 1) {
      must.push({ term: { [filterKey]: values[0] } });
    } else {
      must.push({ terms: { [filterKey]: values } });
    }
  }

  return query;
}

/** Official hasActiveSearchOrFilter (atoms/shared/utils/hasActiveSearchOrFilter.ts). */
export function hasActiveSearchOrFilter(
  searchQuery: string | undefined,
  filters: Record<string, string[]>,
): boolean {
  const hasActiveFilters = Object.values(filters).some(
    (values) => Array.isArray(values) && values.length > 0,
  );
  return Boolean(searchQuery?.trim()) || Boolean(hasActiveFilters);
}

export interface ListingAggregationBucket {
  key: string;
  count: number;
}

/** Parse official ES aggregations (sterms#field.buckets) into a field map. */
export function mapListingAggregations(payload: unknown): Record<string, ListingAggregationBucket[]> {
  if (payload === null || typeof payload !== 'object') {
    return {};
  }
  const root = payload as Record<string, unknown>;
  const aggregations =
    root.aggregations !== null && typeof root.aggregations === 'object'
      ? (root.aggregations as Record<string, unknown>)
      : null;
  if (!aggregations) {
    return {};
  }
  const result: Record<string, ListingAggregationBucket[]> = {};
  for (const [rawName, rawNode] of Object.entries(aggregations)) {
    if (rawNode === null || typeof rawNode !== 'object') {
      continue;
    }
    const hash = rawName.indexOf('#');
    const name = hash >= 0 ? rawName.slice(hash + 1) : rawName;
    const node = rawNode as Record<string, unknown>;
    if (!Array.isArray(node.buckets)) {
      continue;
    }
    const buckets = node.buckets.flatMap((item) => {
      if (item === null || typeof item !== 'object') {
        return [];
      }
      const rec = item as Record<string, unknown>;
      const key = typeof rec.key === 'string' ? rec.key : rec.key !== undefined ? String(rec.key) : '';
      const count = typeof rec.doc_count === 'number' ? rec.doc_count : 0;
      return key ? [{ key, count }] : [];
    });
    if (buckets.length) {
      result[name] = buckets;
    }
  }
  return result;
}

export function selectedFiltersFromConfigs(
  configs: ListingFilterConfig[],
  filters: Record<string, string[]>,
): Array<{ key: string; label: string; values: string[] }> {
  return configs.flatMap((config) => {
    const values = filters[config.key] ?? [];
    return values.length > 0 ? [{ key: config.key, label: config.label, values }] : [];
  });
}
