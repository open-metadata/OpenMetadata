package org.openmetadata.mcp.tools;

import static org.openmetadata.service.secrets.masker.PasswordEntityMasker.PASSWORD_MASK;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.data.MetricGroup;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.services.ServiceType;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.channel.DestinationSecrets;
import org.openmetadata.service.alerting.channel.ProfileWebhookSecrets;
import org.openmetadata.service.apps.AppConfigurationSecrets;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.ServiceEntityRepository;
import org.openmetadata.service.resources.services.ingestionpipelines.IngestionPipelineSecrets;
import org.openmetadata.service.secrets.SecretsManager;
import org.openmetadata.service.secrets.masker.EntityMasker;
import org.openmetadata.service.secrets.masker.EntityMaskerFactory;
import org.openmetadata.service.secrets.masker.McpServerMasker;
import org.openmetadata.service.secrets.masker.WorkflowDefinitionMasker;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ServiceConnectionAccess;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;

public final class McpResponseUtils {
  private static final String FERNET_TOKEN_START = "gAAAAA";
  private static final Set<String> NOISE_FIELDS =
      Set.of(
          "version",
          "updatedAt",
          "updatedBy",
          "changeDescription",
          "incrementalChangeDescription",
          "followers",
          "votes",
          "sourceHash");

  // Wide fields a patch can change as a whole: adding one column records "columns", adding one
  // custom property records "extension". The compact patch reply names them in "changed" but
  // never echoes their value.
  private static final Set<String> BULK_FIELDS =
      Set.of(
          "columns",
          "extension",
          "schema",
          "storedProcedureCode",
          "queryUsedIn",
          "tableConstraints",
          "joins",
          "schemaDefinition",
          "viewDefinition",
          "dataModel",
          "tasks",
          "features",
          "mlFeatures",
          "children",
          "charts",
          "dataModels",
          "sampleData",
          "tableProfilerConfig",
          "customMetrics",
          "fields",
          "messageSchema",
          "requestSchema",
          "responseSchema");

  private static final List<String> IDENTITY_FIELDS = List.of("id", "name", "fullyQualifiedName");

  private static final String CREATED = "created";
  private static final String VERSION_KEY = "version";
  private static final String UPDATED_AT_KEY = "updatedAt";
  private static final String ENTITY_TYPE_KEY = "entityType";
  private static final String CHANGED_KEY = "changed";
  private static final String UPDATED = "updated";
  private static final String OPERATION_KEY = "_operation";
  private static final String CONNECTION_KEY = "connection";
  private static final String DELETED_KEY = "deleted";
  private static final String PENDING_APPROVAL = "pendingApproval";
  private static final String CHANGE_REQUEST_ID_KEY = "changeRequestId";

  private McpResponseUtils() {}

  /**
   * Returns {@code entity} with the secrets the REST resource masks replaced by the mask, so an MCP
   * response or change event does not carry them: a workflow definition's sink credentials, a
   * service's connection config, an ingestion pipeline's source config (an application pipeline's
   * {@code appConfig} and {@code appPrivateConfig} are left out), an automations workflow's
   * request, an alert's webhook credentials, an app's configuration secrets, and a user's
   * authentication mechanism. That last one is dropped rather than masked: the masker does not type
   * every authentication mechanism, and no agent task needs any user's credentials. A metric
   * group's member list is dropped too, as REST drops it: members are listed only through {@code
   * /v1/metricGroups/{id}/metrics}, which leaves out the metrics the caller cannot view. Every other
   * entity type, and the rest of an app, has its encrypted values and secret references masked
   * ({@link #withStoredSecretsMasked}).
   *
   * <p>The mask applies to every caller, bots included: REST hands a bot the decrypted value, and no
   * agent task needs it. REST decrypts before masking; masking the stored value gives the same
   * result, since encryption and the masker walk the same {@code @PasswordField} getters. Each mask
   * runs on a copy, so the entity the repository returned keeps its values.
   * ADR:2026-10-20-mcp-responses-mask-stored-credentials
   */
  public static EntityInterface<?> maskSecrets(EntityInterface<?> entity) {
    // MCP tools read and write entities by a runtime entityType string, so the concrete type is
    // only known from the instance.
    EntityMasker masker = EntityMaskerFactory.getEntityMasker();
    return switch (entity) {
      case McpServer server -> maskedCopy(server, McpServerMasker::mask);
      case App app -> withStoredSecretsMasked(
          AppConfigurationSecrets.masked(JsonUtils.deepCopy(app, App.class)));
      case WorkflowDefinition definition -> WorkflowDefinitionMasker.mask(definition);
      case IngestionPipeline pipeline -> maskedCopy(
          pipeline,
          copy -> {
            masker.maskIngestionPipeline(copy);
            IngestionPipelineSecrets.removeApplicationConfig(copy);
          });
      case User user -> maskedCopy(
          user, copy -> ProfileWebhookSecrets.mask(copy.withAuthenticationMechanism(null)));
      case Team team -> maskedCopy(team, ProfileWebhookSecrets::mask);
      case MetricGroup group -> maskedCopy(group, copy -> copy.setMetrics(null));
      case Workflow workflow -> masker.maskWorkflow(JsonUtils.deepCopy(workflow, Workflow.class));
      case EventSubscription subscription -> maskWebhookSecrets(subscription);
      case ServiceEntityInterface service -> maskConnection(service, masker);
      default -> withStoredSecretsMasked(entity);
    };
  }

  /**
   * An entity type with no masker here, such as one a distribution adds, can still hold secrets the
   * way the server stores them: encrypted, or as a secrets manager reference. Neither is meant for
   * any caller, so each such value is served as the mask. The entity is rebuilt only when one is
   * found. ADR:2026-10-20-mcp-responses-mask-stored-credentials (v4)
   */
  static EntityInterface<?> withStoredSecretsMasked(EntityInterface<?> entity) {
    final JsonNode tree = JsonUtils.valueToTree(entity);
    return maskStoredSecrets(tree) ? JsonUtils.treeToValue(tree, entity.getClass()) : entity;
  }

  private static boolean maskStoredSecrets(JsonNode node) {
    boolean masked = false;
    if (node instanceof ObjectNode object) {
      for (Map.Entry<String, JsonNode> field : object.properties()) {
        masked |= maskSlot(field.getValue(), field::setValue);
      }
    } else if (node instanceof ArrayNode array) {
      for (int index = 0; index < array.size(); index++) {
        final int slot = index;
        masked |= maskSlot(array.get(slot), value -> array.set(slot, value));
      }
    }
    return masked;
  }

  private static boolean maskSlot(JsonNode value, Consumer<JsonNode> replace) {
    final boolean secret = isStoredSecret(value);
    if (secret) {
      replace.accept(TextNode.valueOf(PASSWORD_MASK));
    }
    return secret || maskStoredSecrets(value);
  }

  // The shapes the server stores, so text that merely starts with the same word stays: a Fernet
  // token always begins with its version byte and a zero timestamp prefix, and a secret reference
  // holds no whitespace.
  private static boolean isStoredSecret(JsonNode value) {
    final String text = value.isTextual() ? value.textValue() : "";
    return text.startsWith(Fernet.FERNET_PREFIX + FERNET_TOKEN_START)
        || (text.startsWith(SecretsManager.SECRET_FIELD_PREFIX)
            && text.chars().noneMatch(Character::isWhitespace));
  }

  /**
   * Hides a service connection before masking, so a legacy config cannot prevent a viewer from
   * reading ordinary service details. Test suites have only a placeholder connection.
   * ADR:2026-10-26-service-connection-visibility-follows-edit-permission
   */
  public static EntityInterface<?> maskSecretsForCaller(
      final EntityInterface<?> entity,
      final Authorizer authorizer,
      final SecurityContext securityContext,
      final ResourceContextInterface resourceContext) {
    final EntityInterface<?> result;
    if (entity instanceof ServiceEntityInterface service
        && service.getConnection() != null
        && Entity.getEntityRepository(Entity.getEntityTypeFromObject(entity))
            instanceof ServiceEntityRepository<?, ?>
        && !ServiceConnectionAccess.canEditConnection(
            authorizer, securityContext, resourceContext)) {
      final Map<String, Object> visible = JsonUtils.getMap(service);
      visible.remove(CONNECTION_KEY);
      result = JsonUtils.convertValue(visible, entity.getClass());
    } else {
      result = maskSecrets(entity);
    }
    return result;
  }

  private static EntityInterface<?> maskConnection(
      ServiceEntityInterface service, EntityMasker masker) {
    EntityInterface<?> masked = service;
    // TestSuite implements ServiceEntityInterface with a placeholder connection and has no service
    // repository; it holds nothing to mask.
    if (service.getConnection() != null
        && Entity.getEntityRepository(Entity.getEntityTypeFromObject(service))
            instanceof ServiceEntityRepository<?, ?> repository) {
      ServiceType serviceType = repository.getServiceType();
      masked =
          maskedCopy(
              service,
              copy ->
                  copy.getConnection()
                      .setConfig(
                          masker.maskServiceConnectionConfig(
                              copy.getConnection().getConfig(),
                              copy.getServiceType().value(),
                              serviceType)));
    }
    return masked;
  }

  private static EventSubscription maskWebhookSecrets(EventSubscription subscription) {
    return DestinationSecrets.mask(subscription);
  }

  @SuppressWarnings("unchecked")
  private static <T extends EntityInterface<?>> T maskedCopy(T entity, Consumer<T> mask) {
    T copy = (T) JsonUtils.deepCopy(entity, entity.getClass());
    mask.accept(copy);
    return copy;
  }

  public static Map<String, Object> compact(EntityInterface<?> entity, EventType changeType) {
    Map<String, Object> doc = JsonUtils.getMap(maskSecrets(entity));
    NOISE_FIELDS.forEach(doc::remove);
    if (Boolean.FALSE.equals(doc.get(DELETED_KEY))) {
      doc.remove(DELETED_KEY);
    }
    doc.put(OPERATION_KEY, EventType.ENTITY_CREATED.equals(changeType) ? CREATED : UPDATED);
    return doc;
  }

  /**
   * A confirmation of the patch rather than the patched entity: identity, the new version, which
   * fields changed, and the new value of each changed top-level field. Values are read from the
   * masked entity, so secret masks and visibility redaction still hold. A nested change ({@code
   * columns.x.tags}) or a bulk field is reported by name only; {@code get_entity_details} reads the
   * full entity.
   *
   * <p>A held write or a no-op returns the stored entity, whose change description belongs to the
   * previous version, so {@code ENTITY_NO_CHANGE} reports no changed fields.
   * ADR:2026-11-17-mcp-patch-entity-returns-compact-confirmation
   */
  public static Map<String, Object> compactPatch(
      final EntityInterface<?> entity, final String entityType, final EventType changeType) {
    final Map<String, Object> masked = JsonUtils.getMap(maskSecrets(entity));
    final Map<String, Object> doc = confirmation(entity, entityType, masked);
    final List<String> changed =
        EventType.ENTITY_NO_CHANGE.equals(changeType)
            ? List.of()
            : changedFields(entity.getChangeDescription());
    if (!changed.isEmpty()) {
      doc.put(CHANGED_KEY, changed);
      changed.stream()
          .filter(name -> !name.contains(".") && !BULK_FIELDS.contains(name))
          .forEach(name -> putIfPresent(doc, name, masked.get(name)));
    }
    return doc;
  }

  private static Map<String, Object> confirmation(
      final EntityInterface<?> entity, final String entityType, final Map<String, Object> masked) {
    final Map<String, Object> doc = new LinkedHashMap<>();
    IDENTITY_FIELDS.forEach(key -> putIfPresent(doc, key, masked.get(key)));
    doc.put(ENTITY_TYPE_KEY, entityType);
    doc.put(VERSION_KEY, entity.getVersion());
    putIfPresent(doc, UPDATED_AT_KEY, entity.getUpdatedAt());
    if (Boolean.TRUE.equals(masked.get(DELETED_KEY))) {
      doc.put(DELETED_KEY, Boolean.TRUE);
    }
    doc.put(OPERATION_KEY, UPDATED);
    return doc;
  }

  /**
   * Relabels {@code doc} when an approval workflow held the write as {@code changeRequestId}, the
   * id REST sends in {@code X-OpenMetadata-Pending-Change}. The entity in it is the published one,
   * so "updated" and its last change's field list would report a write that has not happened.
   * ADR:2026-11-13-an-mcp-write-an-approval-workflow-holds-answers-pending-approval
   */
  public static Map<String, Object> markHeld(Map<String, Object> doc, UUID changeRequestId) {
    if (changeRequestId != null) {
      doc.put(OPERATION_KEY, PENDING_APPROVAL);
      doc.put(CHANGE_REQUEST_ID_KEY, changeRequestId.toString());
      doc.remove(CHANGED_KEY);
    }
    return doc;
  }

  private static List<String> changedFields(ChangeDescription change) {
    Set<String> names = new LinkedHashSet<>();
    if (change != null) {
      collectNames(change.getFieldsAdded(), names);
      collectNames(change.getFieldsUpdated(), names);
      collectNames(change.getFieldsDeleted(), names);
    }
    return new ArrayList<>(names);
  }

  private static void collectNames(List<FieldChange> changes, Set<String> names) {
    if (changes != null) {
      changes.stream().map(FieldChange::getName).filter(Objects::nonNull).forEach(names::add);
    }
  }

  private static void putIfPresent(
      final Map<String, Object> doc, final String key, final Object value) {
    if (value != null) {
      doc.put(key, value);
    }
  }
}
