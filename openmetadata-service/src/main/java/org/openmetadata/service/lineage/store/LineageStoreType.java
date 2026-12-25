package org.openmetadata.service.lineage.store;

/** Where the edges of an answer were read from. */
public enum LineageStoreType {
  SQL,
  CACHE,
  /** Counted from the edges between assets when it is asked for. */
  COUNTED,
  SEARCH
}
