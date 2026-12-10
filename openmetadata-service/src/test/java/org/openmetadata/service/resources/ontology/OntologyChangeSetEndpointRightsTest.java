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

package org.openmetadata.service.resources.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Every endpoint of the change set resource, its own and the ones it inherits, states the right it
 * asks. A new endpoint fails this test until its row is added below, so whoever adds it decides
 * whether it may return operations and which right a caller needs first.
 */
class OntologyChangeSetEndpointRightsTest {
  private static final String DRAFT_READ = "draft read right";
  private static final String BASE = "/v1/ontologyChangeSets";

  /** The right each endpoint asks before it writes anything or answers, as HTTP method and path. */
  private static final Map<String, String> RIGHT_OF =
      Map.ofEntries(
          Map.entry("GET " + BASE, DRAFT_READ + " for every row"),
          Map.entry("POST " + BASE, "EditAll on the scope, then the right of each definition"),
          Map.entry("GET " + BASE + "/{id}", DRAFT_READ),
          Map.entry("GET " + BASE + "/{id}/versions", DRAFT_READ),
          Map.entry("GET " + BASE + "/{id}/versions/{version}", DRAFT_READ),
          Map.entry("GET " + BASE + "/history", DRAFT_READ + " for each change set, else dropped"),
          Map.entry("PUT " + BASE + "/{id}/operations", DRAFT_READ + ", then EditAll, then lease"),
          Map.entry("POST " + BASE + "/{id}/undo", DRAFT_READ + ", then EditAll, then lease"),
          Map.entry("POST " + BASE + "/{id}/redo", DRAFT_READ + ", then EditAll, then lease"),
          Map.entry("POST " + BASE + "/{id}/discard", DRAFT_READ + ", then EditAll, then lease"),
          Map.entry("POST " + BASE + "/{id}/submit", "EditAll on the scope, then lease"),
          Map.entry("POST " + BASE + "/{id}/apply", "EditAll on the scope, then lease"),
          Map.entry("DELETE " + BASE + "/{id}", DRAFT_READ + ", then Delete"),
          Map.entry("PUT " + BASE + "/restore", DRAFT_READ + ", then EditAll"),
          Map.entry("GET " + BASE + "/{id}/context", "ViewAll, and the answer holds no operations"),
          Map.entry(
              "GET " + BASE + "/name/{fqn}/context",
              "ViewAll, and the answer holds no operations"));

  @Test
  void everyEndpointOfTheResourceStatesItsRight() {
    assertEquals(RIGHT_OF.keySet(), endpointsOf(OntologyChangeSetResource.class).keySet());
  }

  @Test
  void everyRowNamesARight() {
    RIGHT_OF.forEach((endpoint, right) -> assertFalse(right.isBlank(), endpoint));
  }

  @Test
  void theResourceExposesNoEndpointTwice() {
    final Map<String, Integer> counts = new TreeMap<>();
    for (final Method method : OntologyChangeSetResource.class.getMethods()) {
      final String endpoint = endpointOf(method);
      if (endpoint != null) {
        counts.merge(endpoint, 1, Integer::sum);
      }
    }

    counts.forEach((endpoint, count) -> assertEquals(1, count, endpoint));
  }

  private static Map<String, Method> endpointsOf(final Class<?> resource) {
    final Map<String, Method> endpoints = new TreeMap<>();
    for (final Method method : resource.getMethods()) {
      final String endpoint = endpointOf(method);
      if (endpoint != null) {
        endpoints.put(endpoint, method);
      }
    }
    return endpoints;
  }

  private static String endpointOf(final Method method) {
    final String verb = verbOf(method);
    final Path own = method.getAnnotation(Path.class);
    final Path base = OntologyChangeSetResource.class.getAnnotation(Path.class);
    return verb == null ? null : verb + " " + base.value() + (own == null ? "" : own.value());
  }

  private static String verbOf(final Method method) {
    String verb = null;
    verb = method.isAnnotationPresent(GET.class) ? "GET" : verb;
    verb = method.isAnnotationPresent(POST.class) ? "POST" : verb;
    verb = method.isAnnotationPresent(PUT.class) ? "PUT" : verb;
    verb = method.isAnnotationPresent(DELETE.class) ? "DELETE" : verb;
    verb = method.isAnnotationPresent(PATCH.class) ? "PATCH" : verb;
    return verb;
  }
}
