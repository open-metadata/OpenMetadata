package org.openmetadata.service.jdbi3;

import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.schema.type.BusinessProcessDocumentSummary;
import org.openmetadata.schema.type.BusinessProcessDraftSummary;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.businessprocess.ElementLinks.Row;
import org.openmetadata.service.businessprocess.ElementLinks.Target;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityExtensionDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.ExtensionRecord;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.ExtensionRecordWithId;

/**
 * The rows a business process keeps beside its entity row. The published document is a summary row
 * that names a content row by hash, so each version of the entity keeps its bytes. The draft is one
 * summary row and one content row that every save overwrites. Links are one relationship row per
 * linked entity. A hard delete removes them all with the entity's other extension and relationship
 * rows.
 */
final class BusinessProcessStore {
  static final String PUBLISHED_EXTENSION = "businessProcess.currentDocument";
  private static final String PUBLISHED_SCHEMA = "businessProcessCurrentDocument";
  private static final String CONTENT_EXTENSION_PREFIX = "businessProcess.document.";
  private static final String CONTENT_SCHEMA = "businessProcessDocument";
  static final String DRAFT_EXTENSION = "businessProcess.draft";
  private static final String DRAFT_SCHEMA = "businessProcessDraft";
  static final String DRAFT_CONTENT_EXTENSION = "businessProcess.draftDocument";

  private record Content(String base64) {
    static Content of(byte[] bytes) {
      return new Content(Base64.getEncoder().encodeToString(bytes));
    }

    static byte[] bytes(String json) {
      return Base64.getDecoder().decode(JsonUtils.readValue(json, Content.class).base64());
    }
  }

  /** A draft's summary with its bytes. */
  record DraftDocument(BusinessProcessDraftSummary summary, byte[] bytes) {}

  private final BusinessProcessRepository repository;

  BusinessProcessStore(BusinessProcessRepository repository) {
    this.repository = repository;
  }

  private EntityExtensionDAO extensions() {
    return repository.getDaoCollection().entityExtensionDAO();
  }

  BusinessProcessDocumentSummary published(UUID id) {
    return read(
        extensions().getExtension(id, PUBLISHED_EXTENSION), BusinessProcessDocumentSummary.class);
  }

  Map<UUID, BusinessProcessDocumentSummary> published(Collection<UUID> ids) {
    return summaries(ids, PUBLISHED_EXTENSION, BusinessProcessDocumentSummary.class);
  }

  byte[] content(UUID id, String sha256) {
    return Content.bytes(extensions().getExtension(id, CONTENT_EXTENSION_PREFIX + sha256));
  }

  void publish(UUID id, BusinessProcessDocumentSummary summary, byte[] bytes) {
    extensions()
        .insert(
            id,
            CONTENT_EXTENSION_PREFIX + summary.getSha256(),
            CONTENT_SCHEMA,
            JsonUtils.pojoToJson(Content.of(bytes)));
    extensions().insert(id, PUBLISHED_EXTENSION, PUBLISHED_SCHEMA, JsonUtils.pojoToJson(summary));
  }

  BusinessProcessDraftSummary draftSummary(UUID id) {
    return read(extensions().getExtension(id, DRAFT_EXTENSION), BusinessProcessDraftSummary.class);
  }

  Map<UUID, BusinessProcessDraftSummary> draftSummaries(Collection<UUID> ids) {
    return summaries(ids, DRAFT_EXTENSION, BusinessProcessDraftSummary.class);
  }

  /**
   * Both rows come from one statement, which no reader can run between the two writes of a save,
   * so the bytes always belong to the summary even when the reader holds no lock.
   */
  Optional<DraftDocument> savedDraft(UUID id) {
    Map<String, String> rows =
        extensions()
            .getExtensionsByKeys(id, List.of(DRAFT_EXTENSION, DRAFT_CONTENT_EXTENSION))
            .stream()
            .collect(
                Collectors.toMap(ExtensionRecord::extensionName, ExtensionRecord::extensionJson));
    return Optional.ofNullable(rows.get(DRAFT_EXTENSION))
        .map(
            summary ->
                new DraftDocument(
                    JsonUtils.readValue(summary, BusinessProcessDraftSummary.class),
                    Content.bytes(rows.get(DRAFT_CONTENT_EXTENSION))));
  }

  byte[] draftContent(UUID id) {
    return Content.bytes(extensions().getExtension(id, DRAFT_CONTENT_EXTENSION));
  }

  void saveDraft(UUID id, BusinessProcessDraftSummary summary, byte[] bytes) {
    extensions()
        .insert(
            id, DRAFT_CONTENT_EXTENSION, CONTENT_SCHEMA, JsonUtils.pojoToJson(Content.of(bytes)));
    saveDraftSummary(id, summary);
  }

  void saveDraftSummary(UUID id, BusinessProcessDraftSummary summary) {
    extensions().insert(id, DRAFT_EXTENSION, DRAFT_SCHEMA, JsonUtils.pojoToJson(summary));
  }

  /** Every link row of the business process, by the entity it links to. */
  Map<Target, Row> linkRows(UUID id) {
    return repository.findToRecords(id, Entity.BUSINESS_PROCESS, Relationship.USES, null).stream()
        .collect(
            Collectors.toMap(
                row -> new Target(row.getId(), row.getType()), row -> Row.read(row.getJson())));
  }

  void saveLinkRow(UUID id, Target target, Row row) {
    if (row.holdsNothing()) {
      repository.deleteRelationship(
          id, Entity.BUSINESS_PROCESS, target.id(), target.type(), Relationship.USES);
    } else {
      repository.addRelationship(
          id,
          target.id(),
          Entity.BUSINESS_PROCESS,
          target.type(),
          Relationship.USES,
          JsonUtils.pojoToJson(row),
          false);
    }
  }

  /** The link rows that point at {@code target}, by the business process that holds them. */
  Map<UUID, Row> rowsLinkingTo(EntityReference target) {
    return repository
        .findFromRecords(
            target.getId(), target.getType(), Relationship.USES, Entity.BUSINESS_PROCESS)
        .stream()
        .collect(Collectors.toMap(EntityRelationshipRecord::getId, row -> Row.read(row.getJson())));
  }

  /** The entities behind {@code targets}, by id: one batch per entity type, never one per row. */
  static Map<UUID, EntityReference> references(Collection<Target> targets, Include include) {
    return targets.stream()
        .collect(
            Collectors.groupingBy(
                Target::type, Collectors.mapping(Target::id, Collectors.toList())))
        .entrySet()
        .stream()
        .flatMap(
            ofType ->
                Entity.getEntityReferencesByIds(ofType.getKey(), ofType.getValue(), include)
                    .stream())
        .collect(Collectors.toMap(EntityReference::getId, Function.identity()));
  }

  private <T> Map<UUID, T> summaries(Collection<UUID> ids, String extension, Class<T> type) {
    List<String> keys = ids.stream().map(UUID::toString).toList();
    List<ExtensionRecordWithId> rows =
        keys.isEmpty() ? List.of() : extensions().getExtensionBatch(keys, extension);
    return rows.stream()
        .collect(
            Collectors.toMap(
                ExtensionRecordWithId::id, row -> JsonUtils.readValue(row.extensionJson(), type)));
  }

  private static <T> T read(String json, Class<T> type) {
    return json == null ? null : JsonUtils.readValue(json, type);
  }
}
