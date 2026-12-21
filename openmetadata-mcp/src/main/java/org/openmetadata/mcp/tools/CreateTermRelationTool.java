package org.openmetadata.mcp.tools;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriInfo;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.glassfish.jersey.internal.MapPropertiesDelegate;
import org.glassfish.jersey.server.ContainerRequest;
import org.openmetadata.schema.api.configuration.OpenMetadataBaseUrlConfiguration;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.RelationProvenance;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfigHolder;
import org.openmetadata.service.resources.CollectionRegistry;
import org.openmetadata.service.resources.glossary.GlossaryTermResource;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.RestUtil;

final class CreateTermRelationTool {
  private static final Set<String> FIELDS = Set.of("sourceTermId", "targetTermId", "relationType");

  Map<String, Object> execute(
      final Authorizer authorizer,
      final CatalogSecurityContext context,
      final Map<String, Object> values) {
    final Request request = parse(values);
    final String caller = callerName(context);
    requireView(authorizer, context, request.source());
    requireView(authorizer, context, request.target());
    final GlossaryTermResource resource =
        CollectionRegistry.getInstance().getResource(GlossaryTermResource.class);
    try (final Response response =
        resource.addTermRelation(uriInfo(context), context, request.source(), request.relation())) {
      return confirmation(response, caller);
    }
  }

  private record Request(UUID source, UUID target, String type) {
    TermRelation relation() {
      return new TermRelation()
          .withTerm(new EntityReference().withType(Entity.GLOSSARY_TERM).withId(target))
          .withRelationType(type)
          .withProvenance(RelationProvenance.AI_SUGGESTED);
    }
  }

  private static Request parse(final Map<String, Object> values) {
    if (values == null || !FIELDS.equals(values.keySet())) {
      throw new IllegalArgumentException(
          "Provide only sourceTermId, targetTermId and relationType");
    }
    final McpToolParameters params = McpToolParameters.from(values);
    final UUID source = id(params.requiredString("sourceTermId"));
    final UUID target = id(params.requiredString("targetTermId"));
    final String type = params.requiredString("relationType");
    if (!type.matches("[a-zA-Z][a-zA-Z0-9]*")) {
      throw new IllegalArgumentException("Invalid relationType");
    }
    return new Request(source, target, type);
  }

  private static String callerName(final CatalogSecurityContext context) {
    if (context == null
        || context.getUserPrincipal() == null
        || McpToolParameters.isBlank(context.getUserPrincipal().getName())) {
      throw new IllegalStateException("A caller is required for a term suggestion");
    }
    return context.getUserPrincipal().getName();
  }

  private static UUID id(final String value) {
    final UUID id = UUID.fromString(value);
    if (!id.toString().equalsIgnoreCase(value)) {
      throw new IllegalArgumentException("Expected a full UUID");
    }
    return id;
  }

  private static void requireView(
      final Authorizer authorizer, final CatalogSecurityContext context, final UUID id) {
    authorizer.authorize(
        context,
        new OperationContext(Entity.GLOSSARY_TERM, MetadataOperation.VIEW_ALL),
        new ResourceContext<>(Entity.GLOSSARY_TERM, id, null));
  }

  // Return only the source identity. An existing term can contain other, restricted relations.
  static Map<String, Object> confirmation(final Response response, final String caller) {
    if (response.getStatusInfo().getFamily() != Response.Status.Family.SUCCESSFUL) {
      throw new WebApplicationException(response);
    }
    final GlossaryTerm term = (GlossaryTerm) response.getEntity();
    final Map<String, Object> result = new LinkedHashMap<>();
    result.put("id", term.getId().toString());
    result.put("version", term.getVersion());
    final String pending = response.getHeaderString(RestUtil.PENDING_CHANGE_HEADER);
    if (pending != null) {
      McpResponseUtils.markHeld(result, UUID.fromString(pending));
    } else {
      result.put("_operation", appliedOperation(response, term, caller));
    }
    return result;
  }

  static EventType changeType(final Response response) {
    final String header = response.getHeaderString(RestUtil.CHANGE_CUSTOM_HEADER);
    return header == null ? EventType.ENTITY_UPDATED : EventType.fromValue(header);
  }

  private static String appliedOperation(
      final Response response, final GlossaryTerm term, final String caller) {
    final EventType event = changeType(response);
    final boolean unchanged = event == EventType.ENTITY_NO_CHANGE;
    if (!unchanged) {
      McpChangeEventUtil.publishChangeEvent(term, event, caller);
    }
    return unchanged ? "unchanged" : "updated";
  }

  private static UriInfo uriInfo(final CatalogSecurityContext context) {
    final String base =
        SettingsCache.getSetting(
                SettingsType.OPEN_METADATA_BASE_URL_CONFIGURATION,
                OpenMetadataBaseUrlConfiguration.class)
            .getOpenMetadataUrl();
    if (base == null || base.isBlank()) {
      throw new IllegalStateException("OpenMetadata public base URL is not configured");
    }
    final String apiRoot = OpenMetadataApplicationConfigHolder.getInstance().getApiRootPath();
    final URI uri = UriBuilder.fromUri(base).path(apiRoot).path("/").build();
    return new ContainerRequest(uri, uri, "POST", context, new MapPropertiesDelegate())
        .getUriInfo();
  }
}
