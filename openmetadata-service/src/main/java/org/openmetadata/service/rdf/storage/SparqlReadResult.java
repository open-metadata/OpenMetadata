/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.rdf.storage;

/**
 * The body of a SPARQL read and whether the access filter it ran under states the caller's access
 * exactly. A filter that is not exact selects no more than the caller may see, possibly less, so
 * {@code exact == false} means the answer may be incomplete for this caller. The graph filter has
 * no reviewer override, so an exact read can still lack an entity the caller reaches only as its
 * reviewer (ADR:2026-12-22-graph-reads-say-when-the-access-filter-may-hide-rows).
 */
public record SparqlReadResult(String body, boolean exact) {

  /** A read without an access filter, or under one that lists the caller's access exactly. */
  public static SparqlReadResult of(final String body) {
    return new SparqlReadResult(body, true);
  }
}
