package org.openmetadata.mcp.tools;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.ValidatorUtil;

@Slf4j
public class LineageTool implements McpTool {
  private static final String FROM_ENTITY = "fromEntity";
  private static final String TO_ENTITY = "toEntity";
  private static final String FQN = "fqn";
  private static final String FULLY_QUALIFIED_NAME = "fullyQualifiedName";
  private static final String LINEAGE_DETAILS = "lineageDetails";
  private static final String COLUMNS_LINEAGE = "columnsLineage";
  private static final String DESCRIPTION = "description";
  private static final Set<String> SUPPORTED_PARAMETERS =
      Set.of(FROM_ENTITY, TO_ENTITY, LINEAGE_DETAILS, DESCRIPTION);
  private static final Set<String> SUPPORTED_DETAILS =
      Set.of(DESCRIPTION, COLUMNS_LINEAGE, "sqlQuery", "pipeline", "source", "tempLineageTables");

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer,
      CatalogSecurityContext catalogSecurityContext,
      Map<String, Object> params) {
    final AddLineage lineage = parseRequest(params);
    final EntityReference from = lineage.getEdge().getFromEntity();
    final EntityReference to = lineage.getEdge().getToEntity();
    authorizeReference(authorizer, catalogSecurityContext, from, MetadataOperation.EDIT_LINEAGE);
    authorizeReference(authorizer, catalogSecurityContext, to, MetadataOperation.EDIT_LINEAGE);

    authorizePipeline(authorizer, catalogSecurityContext, lineage.getEdge().getLineageDetails());

    LOG.info(
        "Creating lineage edge from {}.{} to {}.{}",
        from.getType(),
        from.getName(),
        to.getType(),
        to.getName());

    final String updatedBy = catalogSecurityContext.getUserPrincipal().getName();
    Entity.getLineageRepository().addLineage(lineage, updatedBy);
    return Map.of("result", "Lineage Edge created successfully");
  }

  private static void authorizePipeline(
      Authorizer authorizer, CatalogSecurityContext context, LineageDetails details) {
    final EntityReference pipeline = details.getPipeline();
    if (pipeline != null) {
      if (pipeline.getId() == null
          || !(Entity.PIPELINE.equals(pipeline.getType())
              || Entity.STORED_PROCEDURE.equals(pipeline.getType()))) {
        throw new IllegalArgumentException(
            "Parameter 'lineageDetails.pipeline' requires a pipeline or stored procedure ID");
      }
      authorizeReference(authorizer, context, pipeline, MetadataOperation.VIEW_BASIC);
    }
  }

  private static void authorizeReference(
      Authorizer authorizer,
      CatalogSecurityContext context,
      EntityReference reference,
      MetadataOperation operation) {
    authorizer.authorize(
        context,
        new OperationContext(reference.getType(), operation),
        new ResourceContext<>(reference.getType(), reference.getId(), reference.getName()));
  }

  private static AddLineage parseRequest(final Map<String, Object> params) {
    CommonUtils.rejectUnsupportedParameters(params, SUPPORTED_PARAMETERS);
    final LineageDetails details = parseDetails(params);
    final EntitiesEdge edge =
        new EntitiesEdge()
            .withFromEntity(resolveEndpoint(params.get(FROM_ENTITY), FROM_ENTITY))
            .withToEntity(resolveEndpoint(params.get(TO_ENTITY), TO_ENTITY))
            .withLineageDetails(details);
    final AddLineage request = new AddLineage().withEdge(edge);
    final String violations = ValidatorUtil.validate(request);
    if (violations != null) {
      throw new IllegalArgumentException("Invalid lineage parameters: " + violations);
    }
    return request;
  }

  private static LineageDetails parseDetails(final Map<String, Object> params) {
    final JsonNode fields =
        JsonUtils.readOrConvertValue(params.get(LINEAGE_DETAILS), JsonNode.class);
    final LineageDetails details = readDetailsObject(fields);
    validateSource(details.getSource());
    validateColumnMappings(fields, details);
    mergeDescription(details, CommonUtils.optString(params, DESCRIPTION));
    return details;
  }

  private static LineageDetails readDetailsObject(final JsonNode fields) {
    if (fields != null && !fields.isNull() && !fields.isObject()) {
      throw new IllegalArgumentException("Parameter 'lineageDetails' must be an object");
    }
    if (fields != null && fields.isObject()) {
      CommonUtils.rejectUnsupportedParameters(JsonUtils.getMap(fields), SUPPORTED_DETAILS);
    }
    return fields == null || fields.isNull()
        ? new LineageDetails()
        : JsonUtils.convertValue(fields, LineageDetails.class);
  }

  private static void validateSource(final LineageDetails.Source source) {
    if (source == null) {
      throw new IllegalArgumentException(
          "Parameter 'lineageDetails.source' must be a lineage source");
    }
    if (source == LineageDetails.Source.CHILD_ASSETS) {
      throw new IllegalArgumentException("Lineage source 'ChildAssets' is reserved for rollups");
    }
  }

  private static void validateColumnMappings(final JsonNode fields, final LineageDetails details) {
    // The repository retains existing mappings when columnsLineage is null and clears them for [].
    if (fields == null || !fields.has(COLUMNS_LINEAGE)) {
      details.setColumnsLineage(null);
    }
    if (!nullOrEmpty(details.getColumnsLineage())
        && details.getColumnsLineage().stream().anyMatch(LineageTool::invalidColumnMapping)) {
      throw new IllegalArgumentException(
          "Each columnsLineage entry needs fromColumns and toColumn");
    }
  }

  private static void mergeDescription(final LineageDetails details, final String description) {
    if (description != null) {
      if (details.getDescription() != null && !description.equals(details.getDescription())) {
        throw new IllegalArgumentException(
            "Parameters 'description' and 'lineageDetails.description' must agree");
      }
      details.setDescription(description);
    }
  }

  private static boolean invalidColumnMapping(final ColumnLineage mapping) {
    return mapping == null
        || nullOrEmpty(mapping.getToColumn())
        || mapping.getToColumn().isBlank()
        || nullOrEmpty(mapping.getFromColumns())
        || mapping.getFromColumns().stream()
            .anyMatch(column -> nullOrEmpty(column) || column.isBlank());
  }

  /**
   * Accepts an endpoint by {@code fqn} as well as by {@code id}.
   *
   * <p>This was the only tool addressed by UUID; every other one takes {@code (entityType, fqn)}. A
   * caller holding a search result, which names assets by FQN, had to spend a lookup resolving an
   * id - and that is why UUIDs could not simply be dropped from search hits. {@code fqn} is an alias
   * for {@code fullyQualifiedName}, the name every other tool uses.
   */
  private static EntityReference resolveEndpoint(Object raw, String paramName) {
    Map<String, Object> endpoint = asEndpointMap(raw, paramName);
    String type = (String) endpoint.get("type");
    Object fqn = endpoint.containsKey(FQN) ? endpoint.get(FQN) : endpoint.get(FULLY_QUALIFIED_NAME);
    if (type == null || (endpoint.get("id") == null && fqn == null)) {
      throw new IllegalArgumentException(
          String.format(
              "Parameter '%s' is required and must include 'type' plus either 'fqn' or 'id'."
                  + " Prefer 'fqn' - it is what search results return.",
              paramName));
    }
    EntityReference result;
    if (endpoint.get("id") != null) {
      endpoint.remove(FQN);
      result = JsonUtils.convertValue(endpoint, EntityReference.class);
    } else {
      result = Entity.getEntityReferenceByName(type, fqn.toString(), Include.NON_DELETED);
    }
    return result;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asEndpointMap(Object raw, String paramName) {
    if (!(raw instanceof Map)) {
      throw new IllegalArgumentException(
          String.format(
              "Parameter '%s' must be an object with 'type' and 'fqn' (or 'id')", paramName));
    }
    return new HashMap<>((Map<String, Object>) raw);
  }

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer,
      Limits limits,
      CatalogSecurityContext catalogSecurityContext,
      Map<String, Object> map)
      throws IOException {
    throw new UnsupportedOperationException("LineageTool does not require limit validation.");
  }
}
