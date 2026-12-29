package org.openmetadata.service.resources.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import jakarta.json.JsonPatch;
import java.util.List;
import java.util.Set;
import org.openmetadata.schema.CreateEntity;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.BadRequestException;

/** The registry accepts create requests on POST/PUT and entity fields on PATCH. */
public enum RegistryWriteContract {
  APPLICATION("aiApplication", "createAIApplication"),
  MODEL("llmModel", "createLLMModel"),
  SERVER("mcpServer", "createMcpServer"),
  PROMPT("promptTemplate", "createPromptTemplate"),
  SKILL("aiSkill", "createAISkill");

  private static final String SCHEMA_BASE = "https://open-metadata.org/schema/";
  private final Schema entitySchema;
  private final Schema createSchema;

  RegistryWriteContract(String entity, String request) {
    final SchemaRegistry schemas =
        SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            builder ->
                builder.schemaIdResolvers(
                    ids -> ids.mapPrefix(SCHEMA_BASE, "classpath:json/schema/")));
    entitySchema =
        schemas.getSchema(SchemaLocation.of(SCHEMA_BASE + "entity/ai/" + entity + ".json"));
    createSchema =
        schemas.getSchema(SchemaLocation.of(SCHEMA_BASE + "api/ai/" + request + ".json"));
  }

  public void validateCreate(final CreateEntity request) {
    createSchema.validate(JsonUtils.valueToTree(request)).stream()
        .findFirst()
        .ifPresent(RegistryWriteContract::reject);
  }

  public void validatePatch(
      final EntityInterface<?> original, final EntityInterface<?> updated, final JsonPatch patch) {
    final Set<String> fields = JsonUtils.extractPatchedFields(patch);
    final JsonNode document = JsonUtils.valueToTree(updated);
    final List<Error> errors =
        entitySchema.validate(document).stream()
            .filter(error -> fields.contains(topLevelField(error)))
            .toList();
    if (!errors.isEmpty()) {
      // Stored assets may predate a constraint. Permit an edit that leaves its violation untouched.
      final JsonNode previous = JsonUtils.valueToTree(original);
      final Set<Error> existing = Set.copyOf(entitySchema.validate(previous));
      errors.stream()
          .filter(error -> !wasAlreadyInvalid(error, document, previous, existing))
          .findFirst()
          .ifPresent(RegistryWriteContract::reject);
    }
  }

  private static boolean wasAlreadyInvalid(
      Error error, JsonNode document, JsonNode previous, Set<Error> existing) {
    final String path =
        error.getProperty() == null
            ? error.getInstanceLocation().toString()
            : error.getInstanceLocation().append(error.getProperty()).toString();
    return existing.contains(error) && document.at(path).equals(previous.at(path));
  }

  private static String topLevelField(Error error) {
    final var path = error.getInstanceLocation();
    return path.getNameCount() == 0 ? error.getProperty() : path.getName(0);
  }

  private static void reject(Error error) {
    // Some validator messages quote the rejected input (which can contain credentials).
    final String reason =
        switch (error.getKeyword()) {
          case "minimum",
              "maximum",
              "minLength",
              "maxLength",
              "minItems",
              "maxItems",
              "required",
              "type",
              "enum",
              "additionalProperties",
              "unevaluatedProperties" -> error.getMessage();
          default -> "does not satisfy " + error.getKeyword();
        };
    throw new BadRequestException("Invalid field " + error.getInstanceLocation() + " " + reason);
  }
}
