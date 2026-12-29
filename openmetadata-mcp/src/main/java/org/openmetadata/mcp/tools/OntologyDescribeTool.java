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

package org.openmetadata.mcp.tools;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.service.rdf.OntologyDocument;
import org.openmetadata.service.rdf.RdfIriValidator;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.RdfSerializationFormat;
import org.openmetadata.service.rdf.storage.AccessFilterExactness;
import org.openmetadata.service.rdf.storage.SparqlReadResult;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.listaccess.AccessScope;

/** Returns the canonical ontology, one of its terms, or a DESCRIBE of one graph resource. */
public class OntologyDescribeTool extends RdfMcpTool<OntologyDescribeTool.Result> {
  private static final String RESOURCE_PARAMETER = "resource";
  private static final String TERM_PARAMETER = "term";
  private static final String TERM_SCOPE = "term";

  public OntologyDescribeTool() {
    super();
  }

  OntologyDescribeTool(Supplier<RdfRepository> repositorySupplier) {
    super(repositorySupplier);
  }

  OntologyDescribeTool(
      Supplier<RdfRepository> repositorySupplier,
      Supplier<RdfProjectionState> projectionStateSupplier) {
    super(repositorySupplier, projectionStateSupplier);
  }

  /**
   * {@code truncated} / {@code byteCount} mirror {@code SparqlQueryTool.Result}. Truncating the body
   * here preserves result metadata when the full ontology exceeds the dispatch cap. Prefer
   * {@code term} for one class or property of the ontology over pulling the whole document; with
   * scope {@code term}, {@code resource} carries the term's resolved IRI.
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Result(
      String scope,
      String resource,
      String format,
      String mediaType,
      String body,
      boolean truncated,
      int byteCount,
      String warning) {
    public Result {
      body = Objects.requireNonNullElse(body, "");
    }
  }

  /**
   * The bundled ontology is the same static file the unauthenticated {@code GET /v1/rdf/ontology}
   * serves, so it and any {@code term} cut from it need no permission. A {@code resource} DESCRIBE
   * reads instance data and does.
   */
  @Override
  protected void authorize(
      final Authorizer authorizer,
      final CatalogSecurityContext securityContext,
      final Map<String, Object> params) {
    if (!McpToolParameters.isBlank(
        McpToolParameters.from(params).optionalString(RESOURCE_PARAMETER))) {
      super.authorize(authorizer, securityContext, params);
    }
  }

  @Override
  protected Result executeAuthorized(
      final CatalogSecurityContext securityContext, final Map<String, Object> params)
      throws IOException {
    McpToolParameters parameters = McpToolParameters.from(params);
    String resource = parameters.optionalString(RESOURCE_PARAMETER);
    String term = parameters.optionalString(TERM_PARAMETER);
    RdfSerializationFormat format =
        RdfSerializationFormat.parse(parameters.optionalString("format"));

    int maxBytes =
        RdfBody.clamp(
            parameters.integer("maxBytes", RdfBody.maxBytes()),
            RdfBody.MIN_BYTES,
            RdfBody.maxBytes());

    return McpToolParameters.isBlank(term)
        ? resourceOrFullOntology(securityContext, resource, format, maxBytes)
        : term(requireNoResource(term, resource), format, maxBytes);
  }

  private Result resourceOrFullOntology(
      CatalogSecurityContext securityContext,
      String resource,
      RdfSerializationFormat format,
      int maxBytes) {
    return McpToolParameters.isBlank(resource)
        ? fullOntology(format, maxBytes)
        : describe(securityContext, validateResource(resource), format, maxBytes);
  }

  private static Result term(String term, RdfSerializationFormat format, int maxBytes) {
    OntologyDocument.TermEntry entry =
        OntologyDocument.describeTerm(term, format.externalName())
            .orElseThrow(
                () ->
                    new IllegalArgumentException(
                        "'term' is not declared in the OpenMetadata ontology: " + term));
    RdfBody.Bounded body = RdfBody.bound(entry.document().body(), maxBytes);
    return new Result(
        TERM_SCOPE,
        entry.iri(),
        entry.document().format(),
        entry.document().mediaType(),
        body.value(),
        body.truncated(),
        body.byteCount(),
        null);
  }

  private static String requireNoResource(String term, String resource) {
    if (!McpToolParameters.isBlank(resource)) {
      throw new IllegalArgumentException("Pass either 'term' or 'resource', not both");
    }
    return term;
  }

  private Result fullOntology(RdfSerializationFormat format, int maxBytes) {
    OntologyDocument.SerializedOntology ontology =
        OntologyDocument.serialize(format.externalName());
    RdfBody.Bounded body = RdfBody.bound(ontology.body(), maxBytes);
    return new Result(
        "full-ontology",
        null,
        ontology.format(),
        ontology.mediaType(),
        body.value(),
        body.truncated(),
        body.byteCount(),
        null);
  }

  private Result describe(
      CatalogSecurityContext securityContext,
      String resource,
      RdfSerializationFormat format,
      int maxBytes) {
    AccessScope scope = callerScope(securityContext);
    RdfRepository repository = repository();
    // The guard call stays outside any catch: QueryCapacityException and QueryTimeoutException
    // carry their own 429/503 classification, and folding them into an IllegalStateException here
    // would report a busy or slow triplestore as an opaque server error.
    SparqlReadResult response =
        guardedGraphRead(
            securityContext, scope, () -> runDescribe(repository, resource, format, scope));
    RdfBody.Bounded body = RdfBody.bound(response.body(), maxBytes);
    return new Result(
        "describe",
        resource,
        format.externalName(),
        format.mediaType(),
        body.value(),
        body.truncated(),
        body.byteCount(),
        accessWarning(response.exact()));
  }

  private static SparqlReadResult runDescribe(
      RdfRepository repository, String resource, RdfSerializationFormat format, AccessScope scope) {
    try {
      return AccessFilterExactness.observe(
          scope,
          () ->
              repository.executeSparqlQueryDirect(
                  "DESCRIBE <" + resource + ">", format.mediaType(), scope));
    } catch (RuntimeException exception) {
      throw new IllegalStateException("Ontology DESCRIBE failed for " + resource, exception);
    }
  }

  private static String validateResource(String requestedResource) {
    String resource = RdfIriValidator.validateEntityIri(requestedResource);
    if (resource == null) {
      throw new IllegalArgumentException("'resource' must be a valid absolute http(s) IRI");
    }
    return resource;
  }
}
