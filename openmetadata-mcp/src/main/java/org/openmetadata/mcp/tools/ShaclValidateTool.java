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
import java.util.Optional;
import java.util.function.Supplier;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.RdfValidationService;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.listaccess.AccessScope;

/** Runs SHACL validation against an entity subgraph or an explicitly requested full graph. */
public class ShaclValidateTool extends RdfMcpTool<ShaclValidateTool.Result> {

  /**
   * Mirrors {@link RdfValidationService.ValidationResult} but bounds the report body.
   *
   * <p>The service caps the graph it loads at 100k triples; it does not cap the report it produces
   * from them. A badly-conforming graph can therefore serialize a report well past the dispatch cap,
   * at which point the whole response - including {@code conforms} and {@code violationCount}, the
   * two fields a caller actually needs - was replaced by a data-less stub. Bounding only the report
   * keeps the verdict intact even when the detail does not fit.
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Result(
      String scope,
      String entityUri,
      boolean conforms,
      int violationCount,
      String format,
      String mediaType,
      String report,
      boolean truncated,
      int byteCount) {}

  public ShaclValidateTool() {
    super();
  }

  ShaclValidateTool(Supplier<RdfRepository> repositorySupplier) {
    super(repositorySupplier);
  }

  /**
   * Stays admin-only: {@code fullGraph=true} loads up to 100k triples into memory, and the REST
   * {@code /v1/rdf/validate} is admin-only too. The query permission is meant for bounded SELECTs.
   */
  @Override
  protected void authorize(
      final Authorizer authorizer,
      final CatalogSecurityContext securityContext,
      final Map<String, Object> params) {
    authorizer.authorizeAdmin(securityContext);
  }

  @Override
  protected Result executeAuthorized(
      final CatalogSecurityContext securityContext, final Map<String, Object> params)
      throws IOException {
    McpToolParameters parameters = McpToolParameters.from(params);
    RdfRepository repository = repository();
    Optional<String> entityUri = resolveEntityUri(parameters, repository.getBaseUri());
    requireExplicitFullGraph(parameters, entityUri);
    AccessScope scope = callerScope(securityContext);

    int maxBytes =
        RdfBody.clamp(
            parameters.integer("maxBytes", RdfBody.maxBytes()),
            RdfBody.MIN_BYTES,
            RdfBody.maxBytes());
    RdfValidationService.ValidationResult validation =
        guardedRead(
            securityContext,
            () ->
                new RdfValidationService(repository)
                    .validate(entityUri.orElse(null), parameters.optionalString("format"), scope));
    RdfBody.Bounded report = RdfBody.bound(validation.report(), maxBytes);

    return new Result(
        validation.scope(),
        validation.entityUri(),
        validation.conforms(),
        validation.violationCount(),
        validation.format(),
        validation.mediaType(),
        report.value(),
        report.truncated(),
        report.byteCount());
  }

  private static Optional<String> resolveEntityUri(McpToolParameters parameters, String baseUri) {
    String explicitUri = parameters.optionalString("entityUri");
    Optional<McpEntityReference> entity = McpEntityReference.optional(parameters);
    if (!McpToolParameters.isBlank(explicitUri) && entity.isPresent()) {
      throw new IllegalArgumentException(
          "Use either 'entityUri' or 'entityId' with 'entityType', not both");
    }
    return McpToolParameters.isBlank(explicitUri)
        ? entity.map(reference -> reference.uri(baseUri))
        : Optional.of(explicitUri);
  }

  private static void requireExplicitFullGraph(
      McpToolParameters parameters, Optional<String> entityUri) {
    if (entityUri.isEmpty() && !parameters.booleanValue("fullGraph")) {
      throw new IllegalArgumentException(
          "Full-graph SHACL validation requires fullGraph=true because it loads the entire triplestore into memory");
    }
  }
}
