package org.openmetadata.service.search.vector;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.MetricExpression;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.data.APICollection;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.clients.llm.LlmConfigHolder;
import org.openmetadata.service.search.OntologyTermSearch;
import org.openmetadata.service.search.SearchIndexUtils;
import org.openmetadata.service.search.indexes.ContextMemoryIndex;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import org.openmetadata.service.search.vector.client.EmbeddingUnavailableException;
import org.openmetadata.service.search.vector.client.VertexAIEmbeddingClient;
import org.openmetadata.service.search.vector.utils.TextChunkManager;
import org.openmetadata.service.util.FullyQualifiedName;

@Slf4j
@UtilityClass
public class VectorDocBuilder {

  /**
   * Schema version of the denormalized chunk document (issue #862/#858). Stamped on every chunk doc
   * as {@code docVersion} and mirrored on the chunk index mapping as {@code _meta.chunkDocVersion}.
   * Bump this whenever {@link #buildDenormalizedFields} materializes a new field or changes an existing one
   * so {@code AbstractVectorIndexService} triggers an additive {@code PUT _mapping} and an
   * embedding-reuse backfill on the next Search Reindex — without forcing a re-embed (the
   * fingerprint is deliberately left untouched, see {@link #computeFingerprintForEntity}).
   */
  public static final int CHUNK_DOC_VERSION = 10;

  /** Version 9 introduced the complete access fields. Description-only updates leave those intact. */
  static final int MIN_RBAC_CHUNK_DOC_VERSION = 9;

  public static final String ACCESS_FINGERPRINT_FIELD = "accessFingerprint";
  static final String DESCRIPTION_MARKUP_FINGERPRINT_FIELD = "descriptionMarkupFingerprint";
  private static final String TAGS = "tags";
  private static final String DOMAINS = "domains";
  private static final String TIER = "tier";
  private static final String CERTIFICATION = "certification";
  private static final String TAG_LABEL = "tagLabel";
  private static final String TAG_FQN = "tagFQN";
  private static final String POLICY_TAGS = "policyTags";
  private static final String REVIEWERS = "reviewers";
  private static final String ID = "id";
  private static final String FULLY_QUALIFIED_NAME = "fullyQualifiedName";

  /** The chunk fields, as dotted paths, that hold the names of the domains an entity is in. */
  public static final List<String> DOMAIN_NAME_FIELDS =
      List.of(DOMAINS + "." + FULLY_QUALIFIED_NAME);

  /**
   * The chunk fields, as dotted paths, that hold the names of the tags and glossary terms on an
   * entity, its tier and certification, and those on its columns.
   */
  public static final List<String> LABEL_NAME_FIELDS =
      List.of(
          TAGS + "." + TAG_FQN,
          POLICY_TAGS,
          TIER + "." + TAG_FQN,
          CERTIFICATION + "." + TAG_LABEL + "." + TAG_FQN);

  /** The chunk field, as a dotted path, that holds the ids of an entity's reviewers. */
  public static final String REVIEWER_ID_FIELD = REVIEWERS + "." + ID;

  private static final String CONTEXT_SEPARATOR = " | ";
  private static final String CHUNK_FOOTER_FORMAT = " | chunk %d/%d";

  /**
   * Upper bound on the denormalized {@code description} copied onto each chunk doc. The full body
   * text is already embedded and searchable via {@code textToEmbed}; the {@code description} field
   * exists only so the shard-fair lexical clauses (which target {@code description}) can match on
   * chunk docs, so a hard cap keeps chunk {@code _source} growth bounded on pathological bodies.
   */
  static final int MAX_CHUNK_DESCRIPTION_CHARS = 5000;

  /**
   * Upper bound on the metric expression code copied onto a metric's chunk docs. A metric summary
   * without its definition tells a caller almost nothing, so semantic_search returns the expression
   * directly rather than forcing a per-result detail fetch; the cap keeps a pathological query body
   * from crowding results out of the response budget.
   */
  static final int MAX_CHUNK_METRIC_CODE_CHARS = 1000;

  /** Sentinel unit meaning "see customUnitOfMeasurement" rather than a unit in its own right. */
  private static final String UNIT_OF_MEASUREMENT_OTHER = "OTHER";

  /**
   * Source of the per-chunk embedding vector. The normal write path calls the embedding client;
   * the docVersion-migration path reuses vectors already stored on the chunk docs so a mapping-only
   * change never incurs embedding-provider cost.
   */
  @FunctionalInterface
  interface ChunkEmbeddingSource {
    float[] embeddingFor(int chunkIndex, String textToEmbed);
  }

  /**
   * Strategy for producing the semantic "body text" of an entity that will be chunked and fed to
   * the embedding model. The default implementation concatenates {@code description} and, for
   * tables, the column names — which works for every entity type whose semantic payload lives in
   * {@code description}. Entity types whose payload is spread across other fields (for example
   * Collate's {@code ContextMemory}, with title/question/answer/summary) can provide a typed
   * extractor via {@link #registerBodyTextExtractor(String, BodyTextExtractor)} so the embedding
   * pipeline uses their fields instead of an empty description.
   */
  @FunctionalInterface
  public interface BodyTextExtractor {
    /**
     * Returns the body text for the given entity, or {@code null} to fall back to the default
     * behavior. Implementations should be fast and side-effect free; they run on the hot path of
     * every create/update and every reembed iteration.
     */
    String extract(EntityInterface<?> entity);
  }

  private static final Map<String, BodyTextExtractor> BODY_TEXT_EXTRACTORS =
      new ConcurrentHashMap<>();

  private static final int MAX_CHILD_NAMES_IN_CONTEXT = 20;

  /**
   * Child-entity enumeration spec for container-like types. When an entity has children on the
   * object (populated during reindexing via {@code fields=*}), their names are joined into a
   * short natural-language phrase and appended to the semantic body, so queries match against
   * what a container actually contains. The cast inside each getter is guarded by the map key:
   * an entry keyed by {@link Entity#DATABASE} is only consulted for {@link Database} entities.
   */
  private record SemanticChildrenSpec(
      Function<EntityInterface<?>, List<EntityReference>> childGetter, String phrasePrefix) {}

  private static final Map<String, SemanticChildrenSpec> SEMANTIC_CHILDREN_SPECS =
      Map.of(
          Entity.DATABASE,
              new SemanticChildrenSpec(
                  e -> ((Database) e).getDatabaseSchemas(), "Contains schemas"),
          Entity.DATABASE_SCHEMA,
              new SemanticChildrenSpec(e -> ((DatabaseSchema) e).getTables(), "Contains tables"),
          Entity.API_COLLECTION,
              new SemanticChildrenSpec(
                  e -> ((APICollection) e).getApiEndpoints(), "Contains endpoints"),
          Entity.CONTAINER,
              new SemanticChildrenSpec(e -> ((Container) e).getChildren(), "Contains"),
          Entity.DATA_PRODUCT,
              new SemanticChildrenSpec(e -> ((DataProduct) e).getAssets(), "Contains assets"));

  /**
   * Entity-type-specific enrichments appended to {@link #buildSemanticMetaLightText} after the
   * shared subject/type phrase. Table-driven so new type enrichers are one map entry rather than
   * another {@code instanceof} branch.
   */
  private static final Map<String, BiConsumer<List<String>, EntityInterface<?>>>
      SEMANTIC_ENRICHERS =
          Map.of(
              Entity.GLOSSARY_TERM,
                  (phrases, e) -> appendGlossaryTermPhrases(phrases, (GlossaryTerm) e),
              Entity.METRIC, (phrases, e) -> appendMetricPhrases(phrases, (Metric) e));

  /**
   * Register a custom {@link BodyTextExtractor} for an entity type. The registry is consulted by
   * {@link #buildBodyText(EntityInterface, String)} before the default description-based logic,
   * so callers can cleanly override body text for their own entity types without patching this
   * class. Registration is idempotent (last writer wins) and thread-safe.
   */
  public static void registerBodyTextExtractor(String entityType, BodyTextExtractor extractor) {
    if (entityType == null || entityType.isBlank() || extractor == null) {
      return;
    }
    BODY_TEXT_EXTRACTORS.put(entityType, extractor);
  }

  /**
   * Build one standalone embedding document per body chunk (issue #4789). Each doc carries its own
   * per-chunk {@code embedding}/{@code textToEmbed}/{@code textToLLMContext} plus {@code chunkIndex},
   * a shared {@code parentId}/{@code fingerprint}, and the KNN filter fields (entityType, deleted,
   * tags, domains, tier) so the docs can live in the dedicated {@code dataAssetEmbeddings} chunk
   * index and still be filtered by the vector query. Callers index each doc under the id
   * {@code <parentId>_<chunkIndex>}.
   */
  public static List<Map<String, Object>> fromEntity(
      EntityInterface<?> entity, EmbeddingClient embeddingClient) {
    return fromEntity(entity, embeddingClient, null);
  }

  public static List<Map<String, Object>> fromEntity(
      EntityInterface<?> entity, EmbeddingClient embeddingClient, String ontologyBody) {
    if (embeddingClient == null || !embeddingClient.isAvailable()) {
      // Signal the outage explicitly rather than returning an empty list, which callers cannot
      // distinguish from "entity has no chunks" and would treat as a delete of existing vectors.
      throw new EmbeddingUnavailableException(
          "Embedding provider unavailable; skipping chunk build for " + entity.getId());
    }
    return fromEntity(
        entity, (index, textToEmbed) -> embeddingClient.embed(textToEmbed), ontologyBody);
  }

  /**
   * Rebuild an entity's chunk docs reusing already-computed embeddings keyed by chunk index, so a
   * docVersion-only mapping upgrade re-materializes the denormalized fields with <b>zero</b>
   * embedding-provider cost (issue #862 versioned rollout). Callers must supply a vector for every
   * chunk index the re-chunked body produces; a missing vector throws {@link IllegalStateException}
   * so the service layer can fall back to a full re-embed.
   */
  public static List<Map<String, Object>> fromEntityReusingEmbeddings(
      EntityInterface<?> entity, Map<Integer, float[]> reuseEmbeddings) {
    return fromEntityReusingEmbeddings(entity, reuseEmbeddings, null);
  }

  static List<Map<String, Object>> fromEntityReusingEmbeddings(
      EntityInterface<?> entity, Map<Integer, float[]> reuseEmbeddings, String ontologyBody) {
    return fromEntity(
        entity,
        (index, textToEmbed) -> {
          float[] vector = reuseEmbeddings.get(index);
          if (vector == null) {
            throw new IllegalStateException(
                "No reusable embedding for chunk " + index + " of entity " + entity.getId());
          }
          return vector;
        },
        ontologyBody);
  }

  private static List<Map<String, Object>> fromEntity(
      EntityInterface<?> entity, ChunkEmbeddingSource embeddingSource, String ontologyBody) {
    List<Map<String, Object>> docs = buildChunkFields(entity, embeddingSource, ontologyBody);
    if (entity instanceof GlossaryTerm term) {
      List<Map<String, Object>> relatedTermDocs = buildRelatedTermRefs(term);
      if (!relatedTermDocs.isEmpty()) {
        for (Map<String, Object> doc : docs) {
          doc.put("relatedTerms", relatedTermDocs);
        }
      }
    }
    return docs;
  }

  private static List<Map<String, Object>> buildRelatedTermRefs(GlossaryTerm term) {
    List<Map<String, Object>> refs = new ArrayList<>();
    List<TermRelation> relatedTerms =
        term.getRelatedTerms() != null ? term.getRelatedTerms() : Collections.emptyList();
    for (TermRelation rel : relatedTerms) {
      EntityReference ref = rel.getTerm();
      if (ref != null) {
        Map<String, Object> refMap = new HashMap<>();
        if (ref.getId() != null) refMap.put("id", ref.getId().toString());
        if (ref.getName() != null) refMap.put("name", ref.getName());
        if (ref.getType() != null) refMap.put("type", ref.getType());
        if (ref.getFullyQualifiedName() != null) {
          refMap.put("fullyQualifiedName", ref.getFullyQualifiedName());
        }
        refs.add(refMap);
      }
    }
    return refs;
  }

  private record ChunkContext(
      EntityInterface<?> entity,
      String entityType,
      String parentId,
      String fingerprint,
      String metaLight,
      String semanticMetaLight,
      List<String> chunks,
      List<String> semanticChunks,
      Map<String, Object> denormalizedFields) {}

  /** One embedding-field map per body chunk. See {@link #fromEntity} for the doc shape. */
  public static List<Map<String, Object>> buildChunkFields(
      EntityInterface<?> entity, EmbeddingClient embeddingClient) {
    return buildChunkFields(
        entity, (index, textToEmbed) -> embeddingClient.embed(textToEmbed), null);
  }

  private static List<Map<String, Object>> buildChunkFields(
      EntityInterface<?> entity, ChunkEmbeddingSource embeddingSource, String ontologyBody) {
    EntityReference reference = entity.getEntityReference();
    String entityType = reference == null ? null : reference.getType();
    final String body = ontologyBody == null ? buildBodyText(entity, entityType) : ontologyBody;
    final String semanticBody = semanticBodyFor(entity, entityType, body);
    ChunkContext ctx =
        new ChunkContext(
            entity,
            entityType,
            entity.getId().toString(),
            computeFingerprintForEntity(entity, body, semanticBody),
            buildMetaLightText(entity, entityType),
            buildSemanticMetaLightText(entity, entityType),
            TextChunkManager.chunk(body),
            TextChunkManager.chunk(semanticBody),
            // Denormalized keyword/filter fields are entity-level constants — build them once and
            // share them across every chunk instead of recomputing (reflection, HTML strip,
            // fqnParts,
            // column/owner iteration) per chunk.
            buildDenormalizedFields(entity, entityType));
    List<Map<String, Object>> docs = new ArrayList<>(ctx.chunks().size());
    for (int index = 0; index < ctx.chunks().size(); index++) {
      docs.add(buildChunkDoc(ctx, index, embeddingSource));
    }
    return docs;
  }

  private static Map<String, Object> buildChunkDoc(
      ChunkContext ctx, int index, ChunkEmbeddingSource embeddingSource) {
    int chunkCount = ctx.chunks().size();
    String semanticChunk = semanticChunkFor(ctx.chunks(), ctx.semanticChunks(), index);
    String textToEmbed = joinSemanticParts(ctx.semanticMetaLight(), semanticChunk);
    // Passage readers match the indexed text using the separator and footer.
    // ADR:2026-11-26-mcp-article-passages-match-indexed-chunks
    String textToLLMContext =
        ctx.metaLight() + ctx.chunks().get(index) + chunkFooter(index, chunkCount);
    // Shallow-copy the shared entity-level fields, then overlay this chunk's per-chunk fields.
    Map<String, Object> fields = new HashMap<>(ctx.denormalizedFields());
    fields.put("embedding", embeddingSource.embeddingFor(index, textToEmbed));
    fields.put("textToLLMContext", textToLLMContext);
    fields.put("textToEmbed", textToEmbed);
    fields.put("chunkIndex", index);
    fields.put("chunkCount", chunkCount);
    fields.put("parentId", ctx.parentId());
    fields.put("fingerprint", ctx.fingerprint());
    return fields;
  }

  public static String chunkTextSuffix(String text, int index, int count) {
    return CONTEXT_SEPARATOR + text + chunkFooter(index, count);
  }

  private static String chunkFooter(int index, int count) {
    return String.format(CHUNK_FOOTER_FORMAT, index + 1, count);
  }

  /**
   * The embedded body for chunk doc {@code index}. One doc is written per context chunk, but the
   * semantic body is chunked on its own and can need one more chunk than the context body (its
   * labels and child-name phrase differ in length). The last doc carries that overflow so no
   * semantic text is silently left out of the embedding.
   */
  static String semanticChunkFor(List<String> chunks, List<String> semanticChunks, int index) {
    if (index >= semanticChunks.size()) {
      return "";
    }
    int end = index == chunks.size() - 1 ? semanticChunks.size() : index + 1;
    return String.join(" ", semanticChunks.subList(index, end));
  }

  /**
   * Build, <b>once per entity</b>, the keyword, filter and identity fields every chunk doc needs to
   * be self-sufficient (issues #862/#858); {@link #buildChunkDoc} copies this map onto each chunk.
   * Chunk docs live in a dedicated {@code dynamic:false} index co-aliased with the entity indices,
   * so unlike the legacy entity-doc path every field the read side scores, filters or displays on
   * must be copied here:
   *
   * <ul>
   *   <li>KNN filter fields ({@code entityType}, {@code deleted}, {@code tags}/{@code domains}/
   *       {@code tier}) — the original chunk-doc contract.
   *   <li>Lexical parity: {@code description} (capped), {@code fqnParts} and {@code synonyms} so the
   *       shard-fair keyword clauses match on every chunk, not only on chunk 0's spliced entity
   *       doc. Column names are deliberately not denormalized here: every chunk would carry the
   *       entity's whole column list, and {@code textToEmbed} already carries them per chunk.
   *   <li>Filter parity: {@code owners}, {@code serviceType}, {@code service}/{@code database}/
   *       {@code databaseSchema} and {@code certification} so NLQ filters on those facets no longer
   *       exclude every chunk doc.
   *   <li>Display parity for metrics: {@code metricExpression} (capped), {@code metricType},
   *       {@code granularity} and {@code unitOfMeasurement}, the fields that tell two similarly
   *       named metrics apart. All four already feed {@code textToEmbed}, so they were searchable
   *       but invisible in results until a caller made a second per-result detail fetch.
   * </ul>
   *
   * <p>Every field here is already covered by the fingerprint (via {@code metaLight}/{@code body}),
   * so denormalizing them does not change the fingerprint; the {@link #CHUNK_DOC_VERSION} marker is
   * what drives the additive backfill. A memory's status and anchor are the exception: they filter
   * rather than describe, so the chunk header records them for the restamp check instead.
   */
  private static Map<String, Object> buildDenormalizedFields(
      EntityInterface<?> entity, String entityType) {
    Map<String, Object> fields = new HashMap<>();
    fields.put("entityType", entityType);
    fields.put("docVersion", CHUNK_DOC_VERSION);
    putIfPresent(fields, "name", entity.getName());
    putIfPresent(fields, "fullyQualifiedName", entity.getFullyQualifiedName());
    putIfPresent(fields, "displayName", entity.getDisplayName());

    String description = entity.getDescription();
    putIfPresent(
        fields, DESCRIPTION_MARKUP_FINGERPRINT_FIELD, descriptionMarkupFingerprint(description));
    if (SearchIndexUtils.hasDescription(description)) {
      // An image or mention can be the entire description and leave no plain text.
      String text = removeHtml(description);
      fields.put(
          "description", capText(text.isBlank() ? description : text, MAX_CHUNK_DESCRIPTION_CHARS));
    }
    Set<String> fqnParts = fqnParts(entity.getFullyQualifiedName());
    if (!fqnParts.isEmpty()) {
      fields.put("fqnParts", new ArrayList<>(fqnParts));
    }

    accessFields(entity)
        .forEach(
            (field, value) -> {
              if (value != null) {
                fields.put(field, value);
              }
            });
    addReferenceField(fields, entity, "database", "getDatabase");
    addReferenceField(fields, entity, "databaseSchema", "getDatabaseSchema");

    if (entity instanceof GlossaryTerm term
        && term.getSynonyms() != null
        && !term.getSynonyms().isEmpty()) {
      fields.put("synonyms", new ArrayList<>(term.getSynonyms()));
    }
    if (entity instanceof Metric metric) {
      addMetricFields(fields, metric);
    }
    if (entity instanceof ContextMemory memory) {
      addContextMemoryFields(fields, memory);
    }
    if (entity instanceof ContextFile file) {
      // With its nulls, as the entity document stamps them.
      fields.putAll(ContextMemoryIndex.shareConfigFields(file.getShareConfig()));
    }
    return fields;
  }

  /**
   * The chunk fields access control filters on, from the entity as it is now, together with the
   * {@link #ACCESS_FINGERPRINT_FIELD} that records them. They are every value the fingerprint
   * covers but the entity type, which an entity never changes, so a chunk these are written over is
   * current when the fingerprint says so. A field the entity has no value for maps to null, so
   * writing these over a stored chunk also clears a value the entity no longer has. Inherited
   * owners, domains and tags are the entity's own once its repository resolved them, so a child
   * with a value of its own keeps it.
   */
  public static Map<String, Object> accessFields(EntityInterface<?> entity) {
    String tier = extractTierLabel(entity);
    String certification = extractCertificationLabel(entity);
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("deleted", Boolean.TRUE.equals(entity.getDeleted()));
    fields.put("serviceType", extractServiceType(entity));
    fields.put("service", referenceValue(entity, "getService"));
    fields.put(TAGS, nullIfEmpty(tagFqnObjects(entity)));
    fields.put(DOMAINS, nullIfEmpty(domainNameObjects(entity)));
    fields.put(TIER, tier == null ? null : Map.of(TAG_FQN, tier));
    fields.put(
        CERTIFICATION,
        certification == null ? null : Map.of(TAG_LABEL, Map.of(TAG_FQN, certification)));
    fields.put("owners", nullIfEmpty(ownerNameObjects(entity)));
    fields.put(REVIEWERS, nullIfEmpty(reviewerIdObjects(entity)));
    fields.put(POLICY_TAGS, nullIfEmpty(SearchIndexUtils.policyTagFqns(entity)));
    if (entity instanceof ContextFile file) {
      fields.putAll(ContextMemoryIndex.shareConfigFields(file.getShareConfig()));
    }
    fields.put(ACCESS_FINGERPRINT_FIELD, computeAccessFingerprint(entity));
    return fields;
  }

  private static <T> List<T> nullIfEmpty(List<T> values) {
    return values.isEmpty() ? null : values;
  }

  /**
   * The metric facts a caller needs to tell "Daily Active Users" from "Monthly Active Users"
   * without fetching either in full: the expression, and the three enums that qualify it.
   */
  private static void addMetricFields(Map<String, Object> fields, Metric metric) {
    Map<String, Object> expression = metricExpressionObject(metric.getMetricExpression());
    if (!expression.isEmpty()) {
      fields.put("metricExpression", expression);
    }
    putIfPresent(fields, "metricType", enumValue(metric.getMetricType()));
    putIfPresent(fields, "granularity", enumValue(metric.getGranularity()));
    // Store the raw enum, not the resolved custom text: this field is a filterable keyword and the
    // entity indices (also members of the dataAssetEmbeddings alias) hold the enum under the same
    // name. Diverging would make a facet filter match one index and silently miss the other. The
    // read side resolves OTHER -> customUnitOfMeasurement for display.
    putIfPresent(fields, "unitOfMeasurement", enumValue(metric.getUnitOfMeasurement()));
    putIfPresent(fields, "customUnitOfMeasurement", metric.getCustomUnitOfMeasurement());
  }

  /**
   * Besides the privacy and lifecycle fields every memory query filters on, a memory chunk carries
   * its kind — scope, type and pin — so a caller that asks for some kinds (Collate's per-question
   * recall: UserGlobal, not Preference, not pinned) is answered by the vector leg too (v8).
   */
  private static void addContextMemoryFields(Map<String, Object> fields, ContextMemory memory) {
    fields.putAll(ContextMemoryIndex.shareConfigFields(memory));
    putIfPresent(fields, ContextMemoryIndex.FIELD_STATUS, ContextMemoryIndex.statusValue(memory));
    putIfPresent(
        fields, ContextMemoryIndex.FIELD_MEMORY_SCOPE, ContextMemoryIndex.memoryScopeValue(memory));
    putIfPresent(
        fields, ContextMemoryIndex.FIELD_MEMORY_TYPE, ContextMemoryIndex.memoryTypeValue(memory));
    fields.put(ContextMemoryIndex.FIELD_PINNED, Boolean.TRUE.equals(memory.getPinned()));
  }

  /**
   * The metric's expression as a {@code {language, code}} object, mirroring the shape the metric
   * entity index stores so a chunk hit and an entity-doc hit look the same to the read side.
   */
  private static Map<String, Object> metricExpressionObject(MetricExpression expression) {
    Map<String, Object> fields = new HashMap<>();
    if (expression != null && !nullOrEmpty(expression.getCode())) {
      fields.put("code", capText(expression.getCode(), MAX_CHUNK_METRIC_CODE_CHARS));
      putIfPresent(fields, "language", enumValue(expression.getLanguage()));
    }
    return fields;
  }

  /**
   * The unit as it should read in the embedded text: {@code OTHER} means the real unit lives in
   * {@code customUnitOfMeasurement}, and embedding the literal "OTHER" would teach the model
   * nothing. The denormalized keyword field keeps the raw enum instead — see
   * {@link #addMetricFields}.
   */
  private static String unitOfMeasurement(Metric metric) {
    String unit = enumValue(metric.getUnitOfMeasurement());
    return UNIT_OF_MEASUREMENT_OTHER.equals(unit) && metric.getCustomUnitOfMeasurement() != null
        ? metric.getCustomUnitOfMeasurement()
        : unit;
  }

  private static String enumValue(Object value) {
    return value == null ? null : value.toString();
  }

  private static String capText(String text, int maxChars) {
    return text.length() <= maxChars ? text : text.substring(0, maxChars);
  }

  /**
   * Mirror of {@code SearchIndex#getFQNParts}: the hierarchical FQN parts minus the entity's own
   * name, so a query for a parent (service/database/schema) name matches chunk docs the same way it
   * matches entity docs.
   */
  private static Set<String> fqnParts(String fqn) {
    if (fqn == null || fqn.isBlank()) {
      return Collections.emptySet();
    }
    String[] parts = FullyQualifiedName.split(fqn);
    String entityName = parts[parts.length - 1];
    Set<String> result = new LinkedHashSet<>();
    for (String part : FullyQualifiedName.getAllParts(fqn)) {
      if (!part.equals(entityName)) {
        result.add(part);
      }
    }
    return result;
  }

  /**
   * Owners as {@code {name, id, type}}. {@code id} and {@code type} are required so RBAC policy
   * pushdown and context memory visibility match owners on nested {@code owners.id} and {@code
   * owners.type} identically to the entity indices.
   */
  private static List<Map<String, Object>> ownerNameObjects(EntityInterface<?> entity) {
    List<Map<String, Object>> owners = new ArrayList<>();
    List<EntityReference> ownerRefs =
        entity.getOwners() != null ? entity.getOwners() : Collections.emptyList();
    for (EntityReference owner : ownerRefs) {
      Map<String, Object> ownerFields = new HashMap<>();
      putIfPresent(ownerFields, "name", owner.getName());
      if (owner.getId() != null) {
        ownerFields.put("id", owner.getId().toString());
      }
      putIfPresent(ownerFields, "type", owner.getType());
      if (!ownerFields.isEmpty()) {
        owners.add(ownerFields);
      }
    }
    return owners;
  }

  private static List<Map<String, Object>> reviewerIdObjects(EntityInterface<?> entity) {
    List<Map<String, Object>> reviewers = new ArrayList<>();
    List<EntityReference> reviewerRefs =
        entity.getReviewers() != null ? entity.getReviewers() : Collections.emptyList();
    for (EntityReference reviewer : reviewerRefs) {
      if (reviewer.getId() != null) {
        reviewers.add(Map.of(ID, reviewer.getId().toString()));
      }
    }
    return reviewers;
  }

  /**
   * Reflectively read a container reference ({@code getService}/{@code getDatabase}/
   * {@code getDatabaseSchema}) and copy its {@code id}/{@code name}/{@code displayName} onto the
   * chunk doc, so NLQ and RBAC service/database/schema filters match. The getter is only present on
   * the entity types that have it; absence is a no-op.
   */
  private static void addReferenceField(
      Map<String, Object> fields, EntityInterface<?> entity, String key, String getter) {
    Map<String, Object> value = referenceValue(entity, getter);
    if (value != null) {
      fields.put(key, value);
    }
  }

  /** The reference {@code getter} returns as a chunk stores it, or null when there is none. */
  private static Map<String, Object> referenceValue(EntityInterface<?> entity, String getter) {
    Map<String, Object> value = new HashMap<>();
    try {
      Method method = entity.getClass().getMethod(getter);
      if (method.invoke(entity) instanceof EntityReference ref) {
        if (ref.getId() != null) {
          value.put("id", ref.getId().toString());
        }
        putIfPresent(value, "name", ref.getName());
        putIfPresent(value, "displayName", ref.getDisplayName());
      }
    } catch (NoSuchMethodException e) {
      // Expected: this entity type has no such reference; nothing to denormalize.
    } catch (ReflectiveOperationException e) {
      // A getter that exists but failed (e.g. threw) is a real problem worth surfacing.
      LOG.debug(
          "Failed to denormalize {} for entity {}: {}", getter, entity.getId(), e.getMessage());
    }
    return value.isEmpty() ? null : value;
  }

  // Removing the last image or changing a mention can leave the embedded text unchanged.
  // Compare a compact marker so the chunk header need not load the full HTML.
  static String descriptionMarkupFingerprint(String description) {
    return description != null && description.indexOf('<') >= 0
        ? TextChunkManager.computeFingerprint(description)
        : null;
  }

  private static void putIfPresent(Map<String, Object> fields, String key, String value) {
    if (value != null && !value.isBlank()) {
      fields.put(key, value);
    }
  }

  private static List<Map<String, Object>> tagFqnObjects(EntityInterface<?> entity) {
    List<Map<String, Object>> tags = new ArrayList<>();
    List<TagLabel> tagLabels =
        entity.getTags() != null ? entity.getTags() : Collections.emptyList();
    for (TagLabel tag : tagLabels) {
      if (tag.getTagFQN() != null) {
        tags.add(Map.of(TAG_FQN, tag.getTagFQN()));
      }
    }
    return tags;
  }

  private static List<Map<String, Object>> domainNameObjects(EntityInterface<?> entity) {
    List<Map<String, Object>> domains = new ArrayList<>();
    List<EntityReference> domainRefs =
        entity.getDomains() != null ? entity.getDomains() : Collections.emptyList();
    for (EntityReference domain : domainRefs) {
      Map<String, Object> domainFields = new HashMap<>();
      if (domain.getId() != null) {
        domainFields.put(ID, domain.getId().toString());
      }
      putIfPresent(domainFields, "name", domain.getName());
      putIfPresent(domainFields, FULLY_QUALIFIED_NAME, domain.getFullyQualifiedName());
      if (!domainFields.isEmpty()) {
        domains.add(domainFields);
      }
    }
    return domains;
  }

  /**
   * Generate embedding fields to merge into an entity's search index document. Returns a map with:
   * embedding, textToLLMContext, textToEmbed, chunkIndex, chunkCount, parentId, fingerprint.
   *
   * <p>{@code textToLLMContext} preserves the legacy rich-context format (empty fields rendered as
   * {@code []}) and is consumed by agent tooling as LLM context. {@code textToEmbed} is
   * the compact variant that omits empty fields and is the actual input fed to the embedding
   * model.
   */
  public static Map<String, Object> buildEmbeddingFields(
      EntityInterface<?> entity, EmbeddingClient embeddingClient) {
    return buildEmbeddingFields(entity, embeddingClient, null);
  }

  public static Map<String, Object> buildEmbeddingFields(
      EntityInterface<?> entity, EmbeddingClient embeddingClient, String ontologyBody) {
    String parentId = entity.getId().toString();
    String entityType = entity.getEntityReference().getType();

    String metaLight = buildMetaLightText(entity, entityType);
    String body = ontologyBody == null ? buildBodyText(entity, entityType) : ontologyBody;
    String semanticMetaLight = buildSemanticMetaLightText(entity, entityType);
    String semanticBody = semanticBodyFor(entity, entityType, body);
    String fingerprint = computeFingerprintForEntity(entity, body, semanticBody);

    List<String> chunks = TextChunkManager.chunk(body);
    int chunkCount = chunks.size();
    List<String> semanticChunks = TextChunkManager.chunk(semanticBody);

    String contTag = "";
    String textToLLMContext =
        String.format("%s%s%s | chunk %d/%d", metaLight, contTag, chunks.get(0), 1, chunkCount);
    String semanticBodyChunk = semanticChunkFor(chunks, semanticChunks, 0);
    String textToEmbed = joinSemanticParts(semanticMetaLight, semanticBodyChunk);

    float[] embedding = embeddingClient.embed(textToEmbed);

    Map<String, Object> fields = new HashMap<>();
    fields.put("embedding", embedding);
    fields.put("textToLLMContext", textToLLMContext);
    fields.put("textToEmbed", textToEmbed);
    fields.put("chunkIndex", 0);
    fields.put("chunkCount", chunkCount);
    fields.put("parentId", parentId);
    fields.put("fingerprint", fingerprint);

    return fields;
  }

  /** The embedding fields an entity document carries; the {@code _source} a reindex reuses. */
  static final List<String> EMBEDDING_SOURCE_FIELDS =
      List.of(
          "fingerprint",
          "embedding",
          "textToLLMContext",
          "textToEmbed",
          "chunkIndex",
          "chunkCount",
          "parentId");

  /**
   * The legacy entity-doc embedding payload extracted from a chunk document: only the embedding
   * fields, never the chunk doc's trimmed filter fields (tags/domains/tier), which would clobber
   * the entity doc's rich versions of those fields on partial update.
   */
  public static Map<String, Object> legacyEmbeddingFields(Map<String, Object> chunkDoc) {
    Map<String, Object> fields = new HashMap<>();
    for (String key : EMBEDDING_SOURCE_FIELDS) {
      Object value = chunkDoc.get(key);
      if (value != null) {
        fields.put(key, value);
      }
    }
    return fields;
  }

  public static String computeFingerprintForEntity(EntityInterface<?> entity) {
    String entityType = entity.getEntityReference().getType();
    return computeFingerprintForEntity(entity, buildBodyText(entity, entityType));
  }

  public static String computeFingerprintForEntity(EntityInterface<?> entity, String body) {
    final String entityType = entity.getEntityReference().getType();
    final String semanticBody = semanticBodyFor(entity, entityType, body);
    return computeFingerprintForEntity(entity, body, semanticBody);
  }

  private static String computeFingerprintForEntity(
      EntityInterface<?> entity, String body, String semanticBody) {
    String metaLight = buildMetaLightText(entity, entity.getEntityReference().getType());
    // Live writers, staged rebuilds and ontology release checks share the process's embedding
    // configuration.
    String prefix = VertexAIEmbeddingClient.fingerprintPrefix(LlmConfigHolder.get());
    final boolean chunksChanged =
        TextChunkManager.hasChangedChunks(body)
            || (!Objects.equals(body, semanticBody)
                && TextChunkManager.hasChangedChunks(semanticBody));
    final String chunkingVersion = chunksChanged ? "chunkUnitsV1|" : "";
    return TextChunkManager.computeFingerprint(
        chunkingVersion + prefix + metaLight + "|" + body + shareConfigPart(entity));
  }

  /**
   * Hash of every RBAC-relevant metadata field materialized onto a chunk document, tracked
   * separately from the text embedding {@code fingerprint} so revoking a reviewer, changing an
   * owner/domain, or tagging a child column/task/schema field triggers a zero-embedding {@code
   * RESTAMP} instead of leaving stale authorization metadata on v9 chunks.
   */
  public static String computeAccessFingerprint(EntityInterface<?> entity) {
    EntityReference ref = entity.getEntityReference();
    StringBuilder sb = new StringBuilder(256);
    sb.append(ref == null ? "" : stringOrEmpty(ref.getType()))
        .append('|')
        .append(Boolean.TRUE.equals(entity.getDeleted()))
        .append('|')
        .append(stringOrEmpty(extractServiceType(entity)))
        .append('|')
        .append(stringOrEmpty(extractServiceId(entity)))
        .append('|')
        .append(stringOrEmpty(extractTierLabel(entity)))
        .append('|')
        .append(stringOrEmpty(extractCertificationLabel(entity)))
        .append('|')
        .append(sortedOwnerTuples(entity))
        .append('|')
        .append(sortedDomainTuples(entity))
        .append('|')
        .append(sortedReviewerIds(entity))
        .append('|')
        .append(sortedPolicyTagFqns(entity));
    if (entity instanceof ContextFile file) {
      sb.append(shareConfigPart(ContextMemoryIndex.shareConfigFields(file.getShareConfig())));
    }
    return TextChunkManager.computeFingerprint(sb.toString());
  }

  private static String extractServiceId(EntityInterface<?> entity) {
    String id = null;
    try {
      Method method = entity.getClass().getMethod("getService");
      Object result = method.invoke(entity);
      if (result instanceof EntityReference ref && ref.getId() != null) {
        id = ref.getId().toString();
      }
    } catch (ReflectiveOperationException ignored) {
      // Expected for entity types without a parent service reference.
    }
    return id;
  }

  private static String sortedOwnerTuples(EntityInterface<?> entity) {
    List<EntityReference> owners =
        entity.getOwners() != null ? entity.getOwners() : Collections.emptyList();
    return owners.stream()
        .map(
            owner ->
                (owner.getId() == null ? "" : owner.getId().toString())
                    + ":"
                    + stringOrEmpty(owner.getType())
                    + ":"
                    + stringOrEmpty(owner.getName()))
        .sorted()
        .collect(Collectors.joining(","));
  }

  private static String sortedDomainTuples(EntityInterface<?> entity) {
    List<EntityReference> domains =
        entity.getDomains() != null ? entity.getDomains() : Collections.emptyList();
    return domains.stream()
        .map(
            domain ->
                (domain.getId() == null ? "" : domain.getId().toString())
                    + ":"
                    + stringOrEmpty(domain.getFullyQualifiedName())
                    + ":"
                    + stringOrEmpty(domain.getName()))
        .sorted()
        .collect(Collectors.joining(","));
  }

  private static String sortedReviewerIds(EntityInterface<?> entity) {
    List<EntityReference> reviewers =
        entity.getReviewers() != null ? entity.getReviewers() : Collections.emptyList();
    return reviewers.stream()
        .map(reviewer -> reviewer.getId() == null ? "" : reviewer.getId().toString())
        .filter(id -> !id.isEmpty())
        .sorted()
        .collect(Collectors.joining(","));
  }

  private static String sortedPolicyTagFqns(EntityInterface<?> entity) {
    return SearchIndexUtils.policyTagFqns(entity).stream()
        .sorted()
        .collect(Collectors.joining(","));
  }

  /**
   * Share config remains in the fingerprint for compatibility with existing chunk documents.
   * Status and anchor are filter metadata; tracking them separately avoids paid re-embedding.
   */
  private static String shareConfigPart(EntityInterface<?> entity) {
    return entity instanceof ContextMemory memory
        ? shareConfigPart(ContextMemoryIndex.shareConfigFields(memory))
        : "";
  }

  @SuppressWarnings("unchecked")
  private static String shareConfigPart(Map<String, Object> shareConfig) {
    final String sharedWithIds =
        ((List<String>) shareConfig.get(ContextMemorySearchVisibility.FIELD_SHARED_WITH_IDS))
            .stream().sorted().collect(Collectors.joining(","));
    return "|"
        + shareConfig.get(ContextMemorySearchVisibility.FIELD_VISIBILITY)
        + "|"
        + sharedWithIds;
  }

  static String buildMetaLightText(EntityInterface<?> entity, String entityType) {
    boolean isGlossary = entity instanceof Glossary;
    boolean isGlossaryTerm = entity instanceof GlossaryTerm;
    boolean isMetric = entity instanceof Metric;

    List<TagLabel> tagsPojo = entity.getTags() != null ? entity.getTags() : Collections.emptyList();

    List<String> classificationTagFqns =
        tagsPojo.stream()
            .filter(tag -> tag.getSource() == null || !"Glossary".equals(tag.getSource().value()))
            .filter(tag -> !tag.getTagFQN().startsWith("Tier."))
            .map(TagLabel::getTagFQN)
            .collect(Collectors.toList());
    List<String> glossaryTermFqns =
        tagsPojo.stream()
            .filter(tag -> tag.getSource() != null && "Glossary".equals(tag.getSource().value()))
            .map(TagLabel::getTagFQN)
            .collect(Collectors.toList());

    List<EntityReference> ownersPojo =
        entity.getOwners() != null ? entity.getOwners() : Collections.emptyList();
    List<String> ownerNames =
        ownersPojo.stream()
            .map(
                owner -> {
                  String type = owner.getType();
                  String name = owner.getName();
                  if (type != null && name != null) {
                    return type.toLowerCase() + "." + name;
                  }
                  return name;
                })
            .filter(Objects::nonNull)
            .collect(Collectors.toList());

    List<EntityReference> domainsPojo =
        entity.getDomains() != null ? entity.getDomains() : Collections.emptyList();
    List<String> domainFqns =
        domainsPojo.stream()
            .map(EntityReference::getFullyQualifiedName)
            .filter(Objects::nonNull)
            .collect(Collectors.toList());

    List<String> parts = new ArrayList<>();
    parts.add("name: " + orEmpty(entity.getName()));
    parts.add("displayName: " + orEmpty(entity.getDisplayName()));
    parts.add("entityType: " + entityType);
    parts.add("serviceType: " + orEmpty(extractServiceType(entity)));
    parts.add("fullyQualifiedName: " + orEmpty(entity.getFullyQualifiedName()));

    if (isGlossaryTerm) {
      GlossaryTerm term = (GlossaryTerm) entity;
      List<String> synonyms =
          term.getSynonyms() != null ? term.getSynonyms() : Collections.emptyList();
      parts.add("synonyms: " + joinOrEmpty(synonyms));
      List<TermRelation> relatedTerms =
          term.getRelatedTerms() != null ? term.getRelatedTerms() : Collections.emptyList();
      List<String> relatedTermFqns =
          relatedTerms.stream()
              .map(tr -> tr.getTerm().getFullyQualifiedName())
              .filter(Objects::nonNull)
              .collect(Collectors.toList());
      parts.add("relatedTerms: " + joinOrEmpty(relatedTermFqns));
    }

    if (isMetric) {
      Metric metric = (Metric) entity;
      if (metric.getMetricType() != null) {
        parts.add("metricType: " + metric.getMetricType().value());
      }
      if (metric.getUnitOfMeasurement() != null) {
        parts.add("unitOfMeasurement: " + unitOfMeasurement(metric));
      }
      if (metric.getGranularity() != null) {
        parts.add("granularity: " + metric.getGranularity().toString());
      }
      MetricExpression metricExpression = metric.getMetricExpression();
      if (metricExpression != null && metricExpression.getCode() != null) {
        String lang =
            metricExpression.getLanguage() != null ? metricExpression.getLanguage().toString() : "";
        parts.add(String.format("metricCode: ```%s\n%s\n```", lang, metricExpression.getCode()));
      }
      List<EntityReference> relatedMetrics =
          metric.getRelatedMetrics() != null ? metric.getRelatedMetrics() : Collections.emptyList();
      if (!relatedMetrics.isEmpty()) {
        List<String> relatedMetricFqns =
            relatedMetrics.stream()
                .map(EntityReference::getFullyQualifiedName)
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
        parts.add("relatedMetrics: " + joinOrEmpty(relatedMetricFqns));
      }
    }

    if (!isGlossary && !isGlossaryTerm) {
      parts.add("tier: " + orEmpty(extractTierLabel(entity)));
      parts.add("certification: " + orEmpty(extractCertificationLabel(entity)));
    }

    parts.add("domains: " + joinOrEmpty(domainFqns));
    parts.add("tags: " + joinOrEmpty(classificationTagFqns));

    if (!isGlossary && !isGlossaryTerm) {
      parts.add("Associated glossary terms: " + joinOrEmpty(glossaryTermFqns));
    }

    parts.add("owners: " + joinOrEmpty(ownerNames));

    parts.add("customProperties: " + customPropertiesText(entity.getExtension()));

    // The article reader matches this separator as part of the stored chunk suffix.
    // ADR:2026-11-26-mcp-article-passages-match-indexed-chunks
    return String.join("; ", parts) + CONTEXT_SEPARATOR;
  }

  /**
   * The same custom properties reach this method as a {@code Map} in the entity's input order on the
   * live write path and as an {@code ObjectNode} in database order on a reindex. Rendering both as
   * JSON with sorted top-level keys gives them one fingerprint, so a reindex does not pay to
   * re-embed an unchanged entity; a reindexed extension whose keys were already sorted renders as
   * it did before. ADR:2026-11-11-reindex-reuses-an-embedding-only-when-its-fingerprint-matches
   */
  static String customPropertiesText(Object extension) {
    String text = extension == null ? "" : String.valueOf(extension);
    if (extension != null && JsonUtils.valueToTree(extension) instanceof ObjectNode properties) {
      ObjectNode sorted = JsonUtils.getObjectNode();
      properties.properties().stream()
          .sorted(Map.Entry.comparingByKey())
          .forEach(property -> sorted.set(property.getKey(), property.getValue()));
      text = sorted.toString();
    }
    return text.isBlank() ? "[]" : text;
  }

  static String buildBodyText(EntityInterface<?> entity, String entityType) {
    if (OntologyTermSearch.isTerm(entityType)) {
      return OntologyTermSearch.embeddingBody(entity, VectorDocBuilder::removeHtml);
    }
    if (entityType != null) {
      BodyTextExtractor customExtractor = BODY_TEXT_EXTRACTORS.get(entityType);
      if (customExtractor != null) {
        try {
          String custom = customExtractor.extract(entity);
          if (custom != null) {
            return custom;
          }
        } catch (Exception e) {
          LOG.warn(
              "Custom BodyTextExtractor failed for [{}], falling back to default", entityType, e);
        }
      }
    }

    List<String> bodyParts = new ArrayList<>();
    bodyParts.add("description: " + removeHtml(orEmpty(entity.getDescription())));

    if (entity instanceof Table table) {
      bodyParts.add("columns: " + columnsToString(table.getColumns()));
    }
    // Topics reuse the "columns:" label so consumers that parse a hit's column section (CAIP's
    // HybridSearchTool keeps it when trimming a long context) read schema fields the same way.
    // A topic without fields gets no section, keeping its fingerprint (and embedding) unchanged.
    // ADR:2026-11-11-chunk-llm-context-lists-child-fields-under-columns
    String schemaFields = schemaFieldsText(entity);
    if (!schemaFields.isEmpty()) {
      bodyParts.add("columns: " + schemaFields);
    }

    return String.join("; ", bodyParts);
  }

  /**
   * Natural-language metadata for the semantic embedding input. Emits content as sentence-like
   * phrases without {@code key: value;} label scaffolding, and drops high-noise/low-signal fields
   * (FQN, entityType, serviceType, owners, customProperties, chunk marker) so the pooled vector
   * isn't dominated by structural tokens that appear in every document.
   */
  static String buildSemanticMetaLightText(EntityInterface<?> entity, String entityType) {
    boolean isGlossary = entity instanceof Glossary;
    boolean isGlossaryTerm = entity instanceof GlossaryTerm;

    List<String> phrases = new ArrayList<>();
    appendSubjectPhrase(phrases, entity, entityType);

    BiConsumer<List<String>, EntityInterface<?>> enricher =
        entityType == null ? null : SEMANTIC_ENRICHERS.get(entityType);
    if (enricher != null) {
      enricher.accept(phrases, entity);
    }

    appendTagPhrases(phrases, entity, isGlossary, isGlossaryTerm);
    appendDomainPhrase(phrases, entity);

    if (!isGlossary && !isGlossaryTerm) {
      appendTierAndCertificationPhrases(phrases, entity);
    }

    return String.join(". ", phrases);
  }

  private static void appendSubjectPhrase(
      List<String> phrases, EntityInterface<?> entity, String entityType) {
    String name = entity.getName();
    String displayName = entity.getDisplayName();
    String subject = null;
    if (displayName != null && !displayName.isBlank() && !displayName.equals(name)) {
      subject = (name == null || name.isBlank()) ? displayName : displayName + " (" + name + ")";
    } else if (name != null && !name.isBlank()) {
      subject = name;
    }
    String typeLabel = humanizeEntityType(entityType);
    if (!typeLabel.isEmpty() && subject != null) {
      phrases.add(typeLabel + " " + subject);
    } else if (!typeLabel.isEmpty()) {
      phrases.add(typeLabel);
    } else if (subject != null) {
      phrases.add(subject);
    }
  }

  private static void appendTierAndCertificationPhrases(
      List<String> phrases, EntityInterface<?> entity) {
    String tier = extractTierLabel(entity);
    if (tier != null) {
      phrases.add(tier.replace('.', ' '));
    }
    String cert = extractCertificationLabel(entity);
    if (cert != null) {
      phrases.add(cert.replace('.', ' '));
    }
  }

  private static void appendGlossaryTermPhrases(List<String> phrases, GlossaryTerm term) {
    List<String> synonyms = term.getSynonyms();
    if (synonyms != null && !synonyms.isEmpty()) {
      phrases.add("Also known as " + String.join(", ", synonyms));
    }
    List<TermRelation> relatedTerms = term.getRelatedTerms();
    if (relatedTerms != null && !relatedTerms.isEmpty()) {
      List<String> relatedNames =
          relatedTerms.stream()
              .map(tr -> tr.getTerm() == null ? null : tr.getTerm().getName())
              .filter(Objects::nonNull)
              .collect(Collectors.toList());
      if (!relatedNames.isEmpty()) {
        phrases.add("Related to " + String.join(", ", relatedNames));
      }
    }
  }

  private static void appendMetricPhrases(List<String> phrases, Metric metric) {
    List<String> parts = new ArrayList<>();
    if (metric.getMetricType() != null) {
      parts.add(metric.getMetricType().value() + " metric");
    }
    if (metric.getUnitOfMeasurement() != null) {
      parts.add("measured in " + unitOfMeasurement(metric));
    }
    if (metric.getGranularity() != null) {
      parts.add("granularity " + metric.getGranularity());
    }
    if (!parts.isEmpty()) {
      phrases.add(String.join(", ", parts));
    }
    MetricExpression expr = metric.getMetricExpression();
    if (expr != null && expr.getCode() != null) {
      phrases.add(expr.getCode());
    }
  }

  private static void appendTagPhrases(
      List<String> phrases, EntityInterface<?> entity, boolean isGlossary, boolean isGlossaryTerm) {
    List<TagLabel> tagsPojo = entity.getTags() != null ? entity.getTags() : Collections.emptyList();
    List<String> classificationTagNames =
        tagsPojo.stream()
            .filter(tag -> tag.getSource() == null || !"Glossary".equals(tag.getSource().value()))
            .filter(tag -> !tag.getTagFQN().startsWith("Tier."))
            .map(tag -> tag.getTagFQN().replace('.', ' '))
            .collect(Collectors.toList());
    if (!classificationTagNames.isEmpty()) {
      phrases.add("Tagged as " + String.join(", ", classificationTagNames));
    }
    if (!isGlossary && !isGlossaryTerm) {
      List<String> glossaryTermNames =
          tagsPojo.stream()
              .filter(tag -> tag.getSource() != null && "Glossary".equals(tag.getSource().value()))
              .map(tag -> tag.getName() != null ? tag.getName() : tag.getTagFQN())
              .collect(Collectors.toList());
      if (!glossaryTermNames.isEmpty()) {
        phrases.add("Related glossary terms " + String.join(", ", glossaryTermNames));
      }
    }
  }

  private static void appendDomainPhrase(List<String> phrases, EntityInterface<?> entity) {
    List<EntityReference> domainsPojo =
        entity.getDomains() != null ? entity.getDomains() : Collections.emptyList();
    List<String> domainNames =
        domainsPojo.stream()
            .map(d -> d.getDisplayName() != null ? d.getDisplayName() : d.getName())
            .filter(Objects::nonNull)
            .collect(Collectors.toList());
    if (!domainNames.isEmpty()) {
      phrases.add("In domain " + String.join(", ", domainNames));
    }
  }

  private static String joinSemanticParts(String metaLight, String body) {
    if (metaLight.isEmpty()) {
      return body;
    }
    if (body.isEmpty()) {
      return metaLight;
    }
    return metaLight + ". " + body;
  }

  private static String semanticBodyFor(
      final EntityInterface<?> entity, final String entityType, final String body) {
    // Reuse the ontology release body and avoid fetching the file's canonical snapshot again.
    return OntologyTermSearch.isTerm(entityType) || entity instanceof ContextFile
        ? body
        : buildSemanticBodyText(entity, entityType);
  }

  static String buildSemanticBodyText(EntityInterface<?> entity, String entityType) {
    if (OntologyTermSearch.isTerm(entityType)) {
      return buildBodyText(entity, entityType);
    }
    if (entityType != null) {
      BodyTextExtractor customExtractor = BODY_TEXT_EXTRACTORS.get(entityType);
      if (customExtractor != null) {
        try {
          String custom = customExtractor.extract(entity);
          if (custom != null) {
            return custom;
          }
        } catch (Exception e) {
          LOG.warn(
              "Custom BodyTextExtractor failed for [{}], falling back to default", entityType, e);
        }
      }
    }

    List<String> bodyParts = new ArrayList<>();
    String description = removeHtml(entity.getDescription() == null ? "" : entity.getDescription());
    if (!description.isEmpty()) {
      bodyParts.add(description);
    }

    if (entity instanceof Table table) {
      List<Column> columns = table.getColumns();
      if (columns != null && !columns.isEmpty()) {
        bodyParts.add("Columns include " + columnsToString(columns));
      }
    }
    String schemaFields = schemaFieldsText(entity);
    if (!schemaFields.isEmpty()) {
      bodyParts.add("Fields include " + schemaFields);
    }

    String childContext = buildChildContextPhrase(entity, entityType);
    if (childContext != null) {
      bodyParts.add(childContext);
    }

    return String.join(". ", bodyParts);
  }

  /**
   * Convert an entity type identifier into a natural-language label by inserting spaces at every
   * lowercase→uppercase boundary. {@code dataProduct} becomes {@code "data Product"},
   * {@code databaseSchema} becomes {@code "database Schema"}, {@code table} stays {@code "table"}.
   * Returns an empty string for null or blank input so callers can trivially skip the prefix.
   */
  static String humanizeEntityType(String entityType) {
    if (entityType == null || entityType.isBlank()) {
      return "";
    }
    return entityType.replaceAll("([a-z])([A-Z])", "$1 $2");
  }

  /**
   * Produce a "Contains X, Y, Z" phrase listing the names of a container entity's direct
   * children (database schemas, tables, endpoints, charts, etc.). The per-type getter is looked
   * up in {@link #SEMANTIC_CHILDREN_SPECS} as a typed method reference, so this stays
   * compile-time checked. Returns null when the entity is not a known container or when the
   * child list is empty.
   */
  static String buildChildContextPhrase(EntityInterface<?> entity, String entityType) {
    if (entityType == null) {
      return null;
    }
    SemanticChildrenSpec spec = SEMANTIC_CHILDREN_SPECS.get(entityType);
    if (spec == null) {
      return null;
    }
    List<String> childNames = readChildNames(spec.childGetter().apply(entity));
    if (childNames.isEmpty()) {
      return null;
    }
    List<String> limited =
        childNames.size() > MAX_CHILD_NAMES_IN_CONTEXT
            ? childNames.subList(0, MAX_CHILD_NAMES_IN_CONTEXT)
            : childNames;
    return spec.phrasePrefix() + " " + String.join(", ", limited);
  }

  private static List<String> readChildNames(List<EntityReference> refs) {
    if (refs == null || refs.isEmpty()) {
      return Collections.emptyList();
    }
    List<String> names = new ArrayList<>(refs.size());
    for (EntityReference ref : refs) {
      String displayName = ref.getDisplayName();
      String name = displayName != null && !displayName.isBlank() ? displayName : ref.getName();
      if (name != null && !name.isBlank()) {
        names.add(name);
      }
    }
    return names;
  }

  static String extractServiceType(EntityInterface<?> entity) {
    try {
      Method method = entity.getClass().getMethod("getServiceType");
      Object result = method.invoke(entity);
      return result != null ? result.toString() : null;
    } catch (Exception e) {
      return null;
    }
  }

  static String extractTierLabel(EntityInterface<?> entity) {
    if (entity.getTags() == null) return null;
    for (TagLabel tag : entity.getTags()) {
      if (tag.getTagFQN() != null && tag.getTagFQN().startsWith("Tier.")) {
        return tag.getTagFQN();
      }
    }
    return null;
  }

  static String extractCertificationLabel(EntityInterface<?> entity) {
    AssetCertification cert = entity.getCertification();
    if (cert != null && cert.getTagLabel() != null) {
      return cert.getTagLabel().getTagFQN();
    }
    return null;
  }

  public static String removeHtml(String text) {
    if (text == null || text.isEmpty()) return "";
    return text.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
  }

  static String orEmpty(Object value) {
    return (value == null || String.valueOf(value).isBlank()) ? "[]" : String.valueOf(value);
  }

  static String stringOrEmpty(String value) {
    return value != null ? value : "";
  }

  static String joinOrEmpty(List<String> values) {
    if (values == null || values.isEmpty()) return "[]";
    return String.join(", ", values);
  }

  /**
   * A table's columns in the {@code name (description)} format, nested child columns flattened
   * depth-first as dotted paths from the top-level column (as {@link #schemaFieldsText} does for a
   * topic) so a term that only appears on a nested column still reaches the embedded and lexical
   * text. A table without nested columns yields the same text as before the flattening.
   */
  static String columnsToString(List<Column> columns) {
    List<String> entries = new ArrayList<>();
    appendColumns(entries, null, columns);
    return entries.isEmpty() ? "[]" : String.join(", ", entries);
  }

  private static void appendColumns(List<String> entries, String parentPath, List<Column> columns) {
    if (!nullOrEmpty(columns)) {
      for (Column column : columns) {
        String path = parentPath == null ? column.getName() : parentPath + "." + column.getName();
        entries.add(nameWithDescription(path, column.getDescription()));
        appendColumns(entries, path, column.getChildren());
      }
    }
  }

  /**
   * A topic's message schema fields in the column format ({@code name (description)}), nested
   * fields flattened depth-first as dotted paths so a term that only appears on a nested field
   * still reaches the embedded and lexical text. Empty for any other entity or a schema-less topic.
   */
  static String schemaFieldsText(EntityInterface<?> entity) {
    List<String> entries = new ArrayList<>();
    if (entity instanceof Topic topic && topic.getMessageSchema() != null) {
      appendSchemaFields(entries, null, topic.getMessageSchema().getSchemaFields());
    }
    return String.join(", ", entries);
  }

  private static void appendSchemaFields(
      List<String> entries, String parentPath, List<Field> fields) {
    if (nullOrEmpty(fields)) {
      return;
    }
    for (Field field : fields) {
      String path = parentPath == null ? field.getName() : parentPath + "." + field.getName();
      entries.add(nameWithDescription(path, field.getDescription()));
      appendSchemaFields(entries, path, field.getChildren());
    }
  }

  private static String nameWithDescription(String name, String description) {
    String desc = description == null ? "" : description.trim();
    return desc.isEmpty() || "null".equalsIgnoreCase(desc) ? name : name + " (" + desc + ")";
  }
}
