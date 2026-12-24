package org.openmetadata.service.lineage.store;

/** Where the edges of an answer were read from. */
public enum LineageStoreType {
  SQL,
  CACHE,
  SEARCH
}
