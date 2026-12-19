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

package org.openmetadata.sdk.services.ontology;

import java.util.UUID;
import org.openmetadata.schema.api.data.DeclineOntologyDefinitions;
import org.openmetadata.schema.api.data.MatchOntologyDeclinedDefinitions;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionMatches;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionPage;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/** Typed SDK client for the definitions declined for an ontology. */
public final class OntologyDeclinedDefinitionService {
  private final HttpClient httpClient;

  public OntologyDeclinedDefinitionService(final HttpClient httpClient) {
    this.httpClient = httpClient;
  }

  public OntologyDeclinedDefinitionPage decline(
      final UUID ontologyId, final DeclineOntologyDefinitions request)
      throws OpenMetadataException {
    return httpClient.execute(
        HttpMethod.POST, path(ontologyId), request, OntologyDeclinedDefinitionPage.class);
  }

  public OntologyDeclinedDefinitionPage list(
      final UUID ontologyId, final Integer limit, final String after) throws OpenMetadataException {
    final RequestOptions.Builder options = RequestOptions.builder();
    if (limit != null) {
      options.queryParam("limit", String.valueOf(limit));
    }
    if (after != null) {
      options.queryParam("after", after);
    }
    return httpClient.execute(
        HttpMethod.GET,
        path(ontologyId),
        null,
        OntologyDeclinedDefinitionPage.class,
        options.build());
  }

  public OntologyDeclinedDefinitionMatches match(
      final UUID ontologyId, final MatchOntologyDeclinedDefinitions request)
      throws OpenMetadataException {
    return httpClient.execute(
        HttpMethod.POST,
        path(ontologyId) + "/match",
        request,
        OntologyDeclinedDefinitionMatches.class);
  }

  private static String path(final UUID ontologyId) {
    return "/v1/ontologies/" + ontologyId + "/declinedDefinitions";
  }
}
