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
 * Official Data Marketplace URL contract at the current official tip
 * (openmetadata-ui constants.ts ROUTES.DATA_MARKETPLACE / DOMAIN /
 * DATA_PRODUCT / DOMAIN_VERSION, RouterUtils getDomainPath /
 * getDataProductDetailsPath / getDomainVersionsPath, and generic
 * getVersionPath(EntityType.DATA_PRODUCT, fqn, version[, tab])).
 *
 * Classic live IA primaries are /data-marketplace, /domain, /dataProduct.
 * Leftover /governance/domains and /governance/data-products paths are
 * compatibility only and must redirect onto these builders.
 */
import { getEncodedFqn } from '@/utils/fqnPaths';

export const MARKETPLACE_OVERVIEW_PATH = '/data-marketplace';
export const DOMAIN_LIST_PATH = '/domain';
export const DATA_PRODUCT_LIST_PATH = '/dataProduct';

export function getDomainDetailsPath(fqn: string, tab?: string, subTab = 'all'): string {
  const encoded = getEncodedFqn(fqn);
  const base = '/domain/' + encoded;
  if (tab === 'activity_feed') {
    return base + '/' + tab + '/' + subTab;
  }
  if (tab) {
    return base + '/' + tab;
  }
  return base;
}

export function getDomainVersionPath(fqn: string, version: string): string {
  return '/domain/' + getEncodedFqn(fqn) + '/versions/' + version;
}

export function getDataProductDetailsPath(fqn: string, tab?: string, subTab = 'all'): string {
  const encoded = getEncodedFqn(fqn);
  const base = '/dataProduct/' + encoded;
  if (tab === 'activity_feed') {
    return base + '/' + tab + '/' + subTab;
  }
  if (tab) {
    return base + '/' + tab;
  }
  return base;
}

export function getDataProductVersionPath(fqn: string, version: string, tab?: string): string {
  const base = '/dataProduct/' + getEncodedFqn(fqn) + '/versions/' + version;
  return tab ? base + '/' + tab : base;
}
