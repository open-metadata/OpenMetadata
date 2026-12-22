package org.openmetadata.service.rdf.translator;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.apache.jena.datatypes.xsd.XSDDatatype;
import org.apache.jena.rdf.model.Literal;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.sys.JenaSystem;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;
import org.apache.jena.vocabulary.SKOS;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.service.Entity;
import org.openmetadata.service.rdf.RdfOwnedResources;
import org.openmetadata.service.rdf.RdfUtils;
import org.openmetadata.service.search.SearchIndexUtils;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Maps all entity properties to RDF triples based on context definitions
 */
@Slf4j
public class RdfPropertyMapper {

  private static final int MAX_UNMAPPED_JSON_LITERAL_CHARS = 32_768;
  private static final int MAX_MERGED_CONTEXT_ENTRIES = 50;
  private static final String TIER_CLASSIFICATION_PREFIX = "Tier.";
  private static final String CLASSIFICATION_SOURCE = "Classification";
  private static final String GLOSSARY_SOURCE = "Glossary";

  // Common namespace URIs
  private static final String OM_NS = "https://open-metadata.org/ontology/";
  private static final String DCT_NS = "http://purl.org/dc/terms/";
  private static final String DCAT_NS = "http://www.w3.org/ns/dcat#";
  private static final String PROV_NS = "http://www.w3.org/ns/prov#";
  private static final String FOAF_NS = "http://xmlns.com/foaf/0.1/";
  private static final String VOID_NS = "http://rdfs.org/ns/void#";
  private static final String CSVW_NS = "http://www.w3.org/ns/csvw#";
  private static final String DPROD_NS = "https://ekgf.github.io/dprod/";

  // Properties that should be mapped to structured RDF instead of JSON literals
  private static final Set<String> STRUCTURED_PROPERTIES =
      Set.of("lifeCycle", "customProperties", "extension", "certification");

  // Properties that never belong in the graph, for four reasons:
  //   1. Audit/helper data with no place in the graph: changeDescription, votes.
  //   2. Authentication material, which must not become SPARQL-queryable metadata:
  //      identityProviderSubject is the IdP's 'sub' claim, stored only to bind an account to one
  //      provider identity. It carries no discovery value and is an identity correlator. Contrast
  //      user email, which reaches the graph only through a deliberate foaf:mbox mapping. The
  //      CREDENTIAL_PROPERTIES below carry stored secrets: a service's connection, a pipeline's
  //      source config and server connection, a user's password hash or bot token.
  //      ADR:2026-10-30-the-rdf-projection-never-carries-stored-secrets
  //   3. Per-user UI state with no metadata meaning: isFirstTimeUser only decides whether the
  //      first-login welcome screen shows.
  //   4. Glossary term properties are governance metadata with no IRI; glossary RDF stays SKOS
  //      only.
  //      ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values
  //
  // These must not be fetched at all — see isIndexableEntityField.
  static final Set<String> CREDENTIAL_PROPERTIES =
      Set.of(
          "identityProviderSubject",
          "connection",
          "sourceConfig",
          "openMetadataServerConnection",
          "authenticationMechanism");
  // History embeds package content. The relationship writer projects skill links as edges;
  // an opaque JSON literal containing the entire reference list would bypass target visibility.
  private static final Set<String> SKILL_NON_GRAPH_PROPERTIES =
      Set.of(
          "instructions",
          "files",
          "changeDescription",
          "incrementalChangeDescription",
          "usedByAgents",
          "dataSources");

  private static final Set<String> NON_GRAPH_PROPERTIES =
      Stream.concat(
              Stream.of(
                  "changeDescription",
                  "votes",
                  "isFirstTimeUser",
                  "propertyDefinitions",
                  "propertyValues",
                  "effectiveProperties"),
              CREDENTIAL_PROPERTIES.stream())
          .collect(Collectors.toUnmodifiableSet());

  // Fields the graph carries but the entity read must not load: the RDF projection loads the
  // latest test result and incident status from their tables itself (RdfQualityEvidence), where
  // a test case read would look the result up in search first, and masks them as the API does.
  private static final Set<String> EVIDENCE_LOADED_PROPERTIES =
      Set.of("testCaseResult", "incidentStatus");

  // Properties that DO belong in the graph but are emitted by a dedicated structured-emission step
  // (emitStructuredProperties) rather than the generic field loop, so the generic loop must not
  // also write them as opaque JSON literals: tableConstraints (RdfTableKeyMapper needs the
  // parent table FQN to mint constrained-column URIs), profile (RdfQualityMapper literal facts),
  // pipelineStatus (RdfActivityMapper prov:Activity), usageSummary (RdfUsageMapper usage-count
  // triples), testCaseResult and incidentStatus (RdfTestResultMapper, the latest result and the
  // open incident).
  //
  // Skipping the generic loop is NOT a reason to skip fetching them: the dedicated mappers read the
  // same entity JSON, so a field that is not loaded silently emits nothing.
  private static final Set<String> DEDICATED_MAPPER_PROPERTIES =
      Set.of(
          "tableConstraints",
          "profile",
          "pipelineStatus",
          "usageSummary",
          "testCaseResult",
          "incidentStatus");

  // The generic field-mapping loop skips both groups, for the two different reasons above.
  private static final Set<String> IGNORED_PROPERTIES =
      Stream.concat(NON_GRAPH_PROPERTIES.stream(), DEDICATED_MAPPER_PROPERTIES.stream())
          .collect(Collectors.toUnmodifiableSet());

  // Lineage properties that need special handling
  private static final Set<String> LINEAGE_PROPERTIES =
      Set.of("upstreamEdges", "downstreamEdges", "lineage");

  static {
    // Jena 6.2.0 cannot bootstrap itself from a vocabulary constant. Dereferencing RDF.type
    // below reaches NodeFactory.<clinit>, which calls JenaSystem.init() from inside that
    // nested initializer; InitJenaCore then runs TypeMapper.reset() against datatype
    // constants that are still null and dies with an NPE. NodeFactory stays permanently
    // unusable for the life of the JVM ("Could not initialize class
    // org.apache.jena.graph.NodeFactory"), which takes every later Jena call - glossary RDF
    // import, ontology export, the translator - down with it. Reproduced on jena-core +
    // jena-arq 6.2.0 alone; Jena 5.6.0 bootstraps from the same first touch without error.
    // Entering through JenaSystem.init() instead completes subsystem init while nothing is
    // half-built.
    //
    // OpenMetadataApplication.run() calls JenaSystem.init() too, and that covers the server
    // whichever class reaches Jena first. This one is not redundant with it: it covers JVMs
    // that never boot the application - unit tests, tooling, and the forked probe in
    // RdfJenaBootstrapTest, which loads this class directly and fails without this block.
    // JenaSystem.init() is idempotent, so having both costs nothing. Remove both together
    // when Jena fixes the initialization order upstream.
    JenaSystem.init();
  }

  // Direct URI-valued predicates the translator emits from an entity. These
  // are the predicates whose VALUE can change (or shrink to empty) between
  // writes of the same entity — e.g. tags removed, owner changed, domain
  // unset — without any relationship-hook firing. JenaFusekiStorage.storeEntity
  // uses this set (unioned with the predicates actually emitted in the current
  // model) to scope its DELETE, so old values get cleaned up while
  // hook-managed predicates (om:upstream/om:downstream, om:owns/contains/…, etc.) stay
  // intact. Add to this set when a new URI-valued direct predicate is
  // introduced in this class; the unit test
  // RdfTranslatorManagedPredicatesTest will fail otherwise.
  public static final Set<String> TRANSLATOR_MANAGED_DIRECT_PREDICATES =
      Set.of(
          // Identity / typing
          RDF.type.getURI(),
          // Owner / attribution
          OM_NS + "hasOwner",
          PROV_NS + "wasAttributedTo",
          // Tags / glossary terms / tier (all addTagLabel paths)
          OM_NS + "hasTag",
          OM_NS + "hasGlossaryTerm",
          OM_NS + "hasTier",
          // Domain / data product. om:domains is no longer emitted; keeping it here lets the next
          // write of an entity delete the triples older releases projected.
          OM_NS + "belongsToDomain",
          OM_NS + "domains",
          OM_NS + "hasDataProduct",
          // Team membership from a user's teams and a team's users, which a write can empty.
          OM_NS + "memberOf",
          OM_NS + "hasMember",
          // Source provenance (translator only, not a hook)
          DCT_NS + "source",
          OM_NS + "sourceUrl",
          // Structured sub-resources attached to the entity: the entity's link to each must be
          // replaced when the sub-resource changes or disappears.
          OM_NS + "hasLifeCycle",
          OM_NS + "hasCertification",
          OM_NS + "hasExtension",
          OM_NS + "hasCustomProperty",
          OM_NS + "hasColumn",
          OM_NS + "hasConstraint",
          "http://www.w3.org/ns/dqv#hasQualityMeasurement",
          // A test case's target, latest result and open incident, which a later write can drop.
          OM_NS + "testsEntity",
          OM_NS + "testsColumn",
          OM_NS + "hasTestResult",
          OM_NS + "hasOpenIncident",
          // Remove stale roles from unreleased glossary realizations on the next entity write.
          OM_NS + "hasPrimaryStore",
          OM_NS + "hasDerivedAsset",
          OM_NS + "hasReplica");

  private final String baseUri;
  private final ObjectMapper objectMapper;
  private final Map<String, Object> contextCache;
  // Contexts are static after startup, so each context array is flattened once per
  // mapper rather than once per entity.
  private final Cache<String, Map<String, Object>> mergedContextCache =
      Caffeine.newBuilder().maximumSize(MAX_MERGED_CONTEXT_ENTRIES).build();
  private final LiveReferenceFilter liveReferences;
  private final RdfTableKeyMapper keyMapper;

  public RdfPropertyMapper(
      String baseUri, ObjectMapper objectMapper, Map<String, Object> contextCache) {
    this(baseUri, objectMapper, contextCache, LiveTagLookup.database(), ReferenceScope.LIVE);
  }

  public RdfPropertyMapper(
      String baseUri,
      ObjectMapper objectMapper,
      Map<String, Object> contextCache,
      LiveTagLookup tagLookup,
      ReferenceScope referenceScope) {
    this.baseUri = Objects.requireNonNull(baseUri, "baseUri");
    this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    this.contextCache = Map.copyOf(Objects.requireNonNull(contextCache, "contextCache"));
    this.liveReferences =
        new LiveReferenceFilter(
            this.baseUri,
            Objects.requireNonNull(tagLookup, "tagLookup"),
            Objects.requireNonNull(referenceScope, "referenceScope"));
    this.keyMapper = new RdfTableKeyMapper(this.baseUri);
  }

  public static boolean isIgnoredEntityField(String fieldName) {
    return IGNORED_PROPERTIES.contains(fieldName);
  }

  /**
   * Whether a field must be loaded onto the entity before it is translated to RDF.
   *
   * <p>Deliberately not the negation of {@link #isIgnoredEntityField(String)}: that answers "does
   * the generic field loop emit this as a JSON literal", and the dedicated-mapper fields answer no
   * to it while still needing to be fetched. Selecting index fields with the wrong predicate
   * starves {@code emitStructuredProperties} and silently drops table constraints, profiles,
   * pipeline status and usage from the graph.
   */
  public static boolean isIndexableEntityField(String fieldName) {
    return !NON_GRAPH_PROPERTIES.contains(fieldName)
        && !EVIDENCE_LOADED_PROPERTIES.contains(fieldName);
  }

  /**
   * Convert all entity properties to RDF triples based on context mappings
   */
  public void mapEntityToRdf(EntityInterface<?> entity, Resource entityResource, Model model) {
    JsonNode entityJson = document(Objects.requireNonNull(entity, "entity"));
    liveReferences.apply(entityJson);
    mapDocumentToRdf(entity, entityJson, liveReferences.lookup(), entityResource, model);
  }

  /**
   * Maps a reindex page entity whose labels {@code labels} resolved for the whole page, from the
   * document {@link #document} built for it.
   */
  void mapEntityToRdf(
      EntityInterface<?> entity,
      JsonNode entityJson,
      LiveTagLookup labels,
      Resource entityResource,
      Model model) {
    liveReferences.apply(entityJson, labels);
    mapDocumentToRdf(entity, entityJson, labels, entityResource, model);
  }

  ObjectNode document(EntityInterface<?> entity) {
    final ObjectNode document = objectMapper.valueToTree(entity);
    document.remove(CREDENTIAL_PROPERTIES);
    if (entity instanceof AISkill
        || Entity.AI_SKILL.equals(entity.getEntityReference().getType())) {
      document.remove(SKILL_NON_GRAPH_PROPERTIES);
    }
    return document;
  }

  public static boolean isIndexableEntityField(String entityType, String fieldName) {
    return isIndexableEntityField(fieldName)
        && !(Entity.AI_SKILL.equals(entityType) && SKILL_NON_GRAPH_PROPERTIES.contains(fieldName));
  }

  /**
   * Resolves together the labels of a page's documents and the tables its test cases test, so the
   * page links each test case to its table without a lookup per test case.
   */
  LiveTagLookup resolveLabelsTogether(Map<EntityInterface<?>, JsonNode> documents) {
    final Set<String> testedTables = new HashSet<>();
    documents.forEach(
        (entity, document) -> {
          if (isTestCase(entity)) {
            RdfTestResultMapper.testedTableFqn(document).ifPresent(testedTables::add);
          }
        });
    return liveReferences.resolveTogether(
        documents.values(),
        testedTables.isEmpty() ? Map.of() : Map.of(Entity.TABLE, Set.copyOf(testedTables)));
  }

  private static boolean isTestCase(EntityInterface<?> entity) {
    return Entity.TEST_CASE.equals(entity.getEntityReference().getType());
  }

  private void mapDocumentToRdf(
      EntityInterface<?> entity,
      JsonNode entityJson,
      LiveTagLookup liveEntities,
      Resource entityResource,
      Model model) {
    EntityInterface<?> requiredEntity = Objects.requireNonNull(entity, "entity");
    Resource requiredResource = Objects.requireNonNull(entityResource, "entityResource");
    Model requiredModel = Objects.requireNonNull(model, "model");
    String entityType = requiredEntity.getEntityReference().getType();
    String contextName = getContextName(entityType);
    Object context = contextCache.get(contextName);

    switch (context) {
      case List<?> contextArray -> processArrayContext(
          contextName, contextArray, entityJson, requiredResource, requiredModel);
      case Map<?, ?> contextMap -> processContextMappings(
          toStringObjectMap(contextMap), entityJson, requiredResource, requiredModel);
      case null -> throw new IllegalStateException(
          "JSON-LD context is not loaded for " + entityType);
      default -> throw new IllegalStateException(
          "Unsupported JSON-LD context type: " + context.getClass().getName());
    }

    emitStructuredProperties(requiredEntity, entityJson, requiredResource, requiredModel);
    if (isTestCase(requiredEntity)) {
      RdfTestResultMapper.emit(
          entityJson,
          liveEntities,
          new RdfTestResultMapper.MappingTarget(requiredResource, requiredModel),
          baseUri);
    }
    addStandardProperties(requiredEntity, requiredResource, requiredModel);
  }

  private void emitStructuredProperties(
      EntityInterface<?> entity, JsonNode entityJson, Resource entityResource, Model model) {
    if (Entity.TABLE.equals(entity.getEntityReference().getType())) {
      keyMapper.emitColumnLevelKey(
          entityJson, entity.getFullyQualifiedName(), entityResource, model);
    }
    RdfJsonNode.array(entityJson, "tableConstraints")
        .ifPresent(
            constraints ->
                keyMapper.emitDeclared(
                    entityJson,
                    constraints,
                    entity.getFullyQualifiedName(),
                    entityResource,
                    model));
    RdfJsonNode.object(entityJson, "profile")
        .ifPresent(profile -> RdfQualityMapper.emitTableProfile(profile, entityResource, model));
    RdfJsonNode.object(entityJson, "pipelineStatus")
        .ifPresent(
            status ->
                RdfActivityMapper.emitPipelineActivity(
                    status, entity.getFullyQualifiedName(), entityResource, baseUri, model));
    RdfJsonNode.object(entityJson, "usageSummary")
        .ifPresent(usage -> RdfUsageMapper.emitUsageSummary(usage, entityResource, model));
  }

  private void processArrayContext(
      String contextName,
      List<?> contextArray,
      JsonNode entityJson,
      Resource entityResource,
      Model model) {
    processContextMappings(
        mergedContextCache.get(contextName, key -> flattenContext(contextArray)),
        entityJson,
        entityResource,
        model);
  }

  private static Map<String, Object> flattenContext(List<?> contextArray) {
    // Flatten all context maps in the array into one combined map BEFORE iterating
    // entity fields, so each field gets resolved against the union of mappings
    // exactly once. Without this, processContextMappings runs per-context-map and
    // the same field can be emitted multiple times: e.g. `owners` is mapped in
    // base.jsonld (→ om:hasOwner) but absent from `dataAsset-complete`, so the
    // second pass falls through to processUnmappedField and emits an extra
    // `om:owners` predicate alongside om:hasOwner — duplicate triples for the
    // same logical relationship. Later contexts win on key conflicts (standard
    // JSON-LD context-merge semantics).
    Map<String, Object> mergedContext = new HashMap<>();
    for (Object contextItem : contextArray) {
      if (contextItem instanceof Map<?, ?> contextMap) {
        mergedContext.putAll(toStringObjectMap(contextMap));
      }
    }
    return mergedContext;
  }

  private static Map<String, Object> toStringObjectMap(Map<?, ?> source) {
    Map<String, Object> result = new HashMap<>();
    source.forEach(
        (key, value) -> {
          if (key instanceof String name) {
            result.put(name, value);
          }
        });
    return result;
  }

  // Fields that are handled separately with typed predicates (not via JSON-LD context)
  private static final Set<String> TYPED_RELATION_FIELDS = Set.of("relatedTerms");

  // Fields where the array contains EntityReferences. When the field also has a
  // JSON-LD context mapping the mapped path emits clean `om:<predicate> <ref>`
  // triples and the unmapped path's JSON-string literal would be redundant noise.
  // For fields without a context mapping the unmapped path is the ONLY path, so we
  // can't simply skip — we expand each array element as an entity reference using
  // an `om:<fieldName>` predicate so the data isn't lost.
  private static final Set<String> ENTITY_REFERENCE_ARRAY_FIELDS =
      Set.of("owners", "followers", "reviewers", "voters", "experts", "dataProducts");

  private void processContextMappings(
      Map<String, Object> contextMap, JsonNode entityJson, Resource entityResource, Model model) {
    // Iterate through all fields in the entity JSON
    Iterator<Map.Entry<String, JsonNode>> fields = entityJson.fields();
    while (fields.hasNext()) {
      Map.Entry<String, JsonNode> field = fields.next();
      String fieldName = field.getKey();
      JsonNode fieldValue = field.getValue();

      // Skip internal fields and JSON-LD specific fields
      if (fieldName.startsWith("@")
          || fieldName.equals("href")
          || fieldName.equals("id")
          || fieldName.equals("type")) {
        continue;
      }

      // Skip fields that are handled separately with typed predicates
      // (e.g., relatedTerms which use typed relations like broader, synonym, etc.)
      if (TYPED_RELATION_FIELDS.contains(fieldName) || IGNORED_PROPERTIES.contains(fieldName)) {
        continue;
      }

      // Structured properties (certification, lifeCycle, etc.) are handled before the JSON-LD
      // context lookup so they get proper RDF triples even when no context entry exists for them.
      if (STRUCTURED_PROPERTIES.contains(fieldName)
          && fieldValue != null
          && !fieldValue.isNull()
          && (fieldValue.isObject() || fieldValue.isArray())) {
        if (fieldValue.isArray()) {
          addStructuredArrayProperty(fieldName, fieldValue, entityResource, model);
        } else {
          addStructuredProperty(fieldName, fieldValue, entityResource, model);
        }
        continue;
      }

      // Look up the mapping in context
      Object mapping = contextMap.get(fieldName);
      if (mapping != null) {
        processFieldMapping(fieldName, fieldValue, mapping, entityResource, model);
      } else {
        // If no mapping found, use default om: namespace
        processUnmappedField(fieldName, fieldValue, entityResource, model);
      }
    }
  }

  private void processFieldMapping(
      String fieldName, JsonNode fieldValue, Object mapping, Resource entityResource, Model model) {
    if (fieldValue == null || fieldValue.isNull() || fieldValue.isMissingNode()) {
      return;
    }

    // PROV-O attribution: emit prov:wasAttributedTo for each owner in addition to
    // the standard om:owners triples. Lets external SPARQL clients query attribution
    // using the W3C PROV-O vocabulary instead of OpenMetadata-specific predicates.
    if ("owners".equals(fieldName) && fieldValue.isArray()) {
      addProvAttribution(entityResource, fieldValue, model);
    }

    // Check if this is a lineage property that needs special handling
    if (LINEAGE_PROPERTIES.contains(fieldName)) {
      addLineageProperty(fieldName, fieldValue, entityResource, model);
      return;
    }

    // Check if this is a structured property that needs special handling
    if (STRUCTURED_PROPERTIES.contains(fieldName) && fieldValue.isObject()) {
      addStructuredProperty(fieldName, fieldValue, entityResource, model);
      return;
    }

    if ("columns".equals(fieldName) && fieldValue.isArray()) {
      emitColumns(fieldValue, entityResource, model);
      return;
    }

    if (mapping instanceof String) {
      // Simple property mapping: "name": "rdfs:label"
      addSimpleProperty(entityResource, (String) mapping, fieldValue, model);

    } else if (mapping instanceof Map<?, ?> complexMapping) {
      String propertyId = stringValue(complexMapping.get("@id"));
      String propertyType = stringValue(complexMapping.get("@type"));
      String container = stringValue(complexMapping.get("@container"));

      if (propertyId != null) {
        if ("@id".equals(propertyType)) {
          // Check for structured property references
          if (STRUCTURED_PROPERTIES.contains(fieldName)) {
            addStructuredProperty(fieldName, fieldValue, entityResource, model);
          } else {
            // This is a reference to another entity
            addEntityReference(entityResource, propertyId, fieldValue, model);
          }
        } else if ("@json".equals(propertyType)) {
          // Store as JSON literal (fallback for properties not yet converted)
          addJsonProperty(entityResource, propertyId, fieldValue, model);
        } else if (container != null) {
          // Handle containers (lists, sets)
          if (STRUCTURED_PROPERTIES.contains(fieldName) && fieldValue.isArray()) {
            addStructuredArrayProperty(fieldName, fieldValue, entityResource, model);
          } else {
            addContainerProperty(entityResource, propertyId, fieldValue, container, model);
          }
        } else {
          // Regular typed property
          addTypedProperty(entityResource, propertyId, fieldValue, propertyType, model);
        }
      }
    }
  }

  private static String stringValue(Object value) {
    return value instanceof String text ? text : null;
  }

  private void processUnmappedField(
      String fieldName, JsonNode fieldValue, Resource entityResource, Model model) {
    // PROV-O attribution mirror — fires here too because not every entity context
    // declares the owners field, in which case it falls through to the unmapped path
    // and bypasses processFieldMapping.
    if ("owners".equals(fieldName) && fieldValue.isArray()) {
      addProvAttribution(entityResource, fieldValue, model);
    }

    // EntityReference arrays: don't dump the raw JSON as a literal. If the array is
    // empty there's nothing to emit. Otherwise expand each element through
    // addEntityReference so the data still lands as proper `om:<fieldName> <ref>`
    // triples even when no JSON-LD context maps the field. For fields the mapped
    // path also handles (e.g. owners), this is a no-op because the same triples
    // were already added — Jena's Model dedupes identical triples.
    if (ENTITY_REFERENCE_ARRAY_FIELDS.contains(fieldName) && fieldValue.isArray()) {
      if (fieldValue.isEmpty()) {
        return;
      }
      addEntityReference(entityResource, OM_NS + fieldName, fieldValue, model);
      return;
    }

    // Skip empty arrays / objects — emitting "[]" or "{}" string literals creates
    // noise without providing useful information.
    if ((fieldValue.isArray() && fieldValue.isEmpty())
        || (fieldValue.isObject() && fieldValue.isEmpty())) {
      return;
    }

    // Create property in om: namespace
    String propertyUri = OM_NS + fieldName;
    Property property = model.createProperty(propertyUri);

    if (fieldValue.isTextual()) {
      entityResource.addProperty(property, fieldValue.asText());
    } else if (fieldValue.isNumber()) {
      addNumericProperty(entityResource, property, fieldValue, model);
    } else if (fieldValue.isBoolean()) {
      entityResource.addProperty(property, model.createTypedLiteral(fieldValue.asBoolean()));
    } else if (fieldValue.isArray() || fieldValue.isObject()) {
      // Store complex types as JSON, bounded: an unmapped blob (a wide table's columns,
      // a large sampleData payload) is stringified whole and would otherwise put megabytes
      // into one literal, inflating every write request for a value nothing queries.
      String serialized = fieldValue.toString();
      if (serialized.length() > MAX_UNMAPPED_JSON_LITERAL_CHARS) {
        LOG.debug(
            "Skipping unmapped field {} - serialized JSON is {} chars, above the {} cap",
            fieldName,
            serialized.length(),
            MAX_UNMAPPED_JSON_LITERAL_CHARS);
        return;
      }
      entityResource.addProperty(
          property, model.createTypedLiteral(serialized, XSDDatatype.XSDstring));
    }
  }

  private void addSimpleProperty(
      Resource resource, String propertyMapping, JsonNode value, Model model) {
    if (value.isNull() || value.isMissingNode()) {
      return;
    }

    Property property = createProperty(propertyMapping, model);

    if (value.isTextual()) {
      resource.addProperty(property, value.asText());
    } else if (value.isNumber()) {
      addNumericProperty(resource, property, value, model);
    } else if (value.isBoolean()) {
      resource.addProperty(property, model.createTypedLiteral(value.asBoolean()));
    }
  }

  private void addProvAttribution(Resource entityResource, JsonNode owners, Model model) {
    Property attributedTo = model.createProperty(PROV_NS, "wasAttributedTo");
    for (JsonNode owner : owners) {
      if (owner.isObject() && owner.has("id") && owner.has("type")) {
        String ownerUri =
            baseUri + "entity/" + owner.get("type").asText() + "/" + owner.get("id").asText();
        entityResource.addProperty(attributedTo, model.createResource(ownerUri));
      }
    }
  }

  private void addEntityReference(
      Resource resource, String propertyId, JsonNode value, Model model) {
    Property property = createProperty(propertyId, model);

    if (value.isObject() && value.has("id") && value.has("type")) {
      // Create reference to the entity (EntityReference)
      String refType = value.get("type").asText();
      String refId = value.get("id").asText();
      String refUri = baseUri + "entity/" + refType + "/" + refId;

      Resource refResource = model.createResource(refUri);
      resource.addProperty(property, refResource);

      // Also add type information for the reference
      refResource.addProperty(RDF.type, createTypeResource(refType, model));

      // Add basic properties of the reference
      if (value.has("name")) {
        refResource.addProperty(RDFS.label, value.get("name").asText());
      }
      if (value.has("fullyQualifiedName")) {
        refResource.addProperty(
            model.createProperty(OM_NS, "fullyQualifiedName"),
            value.get("fullyQualifiedName").asText());
      }

    } else if (value.isObject() && value.has("tagFQN")) {
      // Handle TagLabel objects
      addTagLabel(resource, property, value, model);

    } else if (value.isArray()) {
      // Handle array of references
      for (JsonNode item : value) {
        addEntityReference(resource, propertyId, item, model);
      }
    }
  }

  private void addTagLabel(Resource resource, Property property, JsonNode tagLabel, Model model) {
    String tagFqn = tagLabel.get("tagFQN").asText();
    String source =
        tagLabel.has("source") ? tagLabel.get("source").asText() : CLASSIFICATION_SOURCE;
    boolean isGlossary = GLOSSARY_SOURCE.equalsIgnoreCase(source);

    Resource tagResource = resolveTagResource(tagFqn, source, tagLabel, model);
    resource.addProperty(property, tagResource);

    if (isGlossary) {
      tagResource.addProperty(RDF.type, createTypeResource("glossaryTerm", model));
      tagResource.addProperty(RDF.type, model.createResource(SKOS.getURI() + "Concept"));
      resource.addProperty(model.createProperty(OM_NS, "hasGlossaryTerm"), tagResource);
    } else {
      tagResource.addProperty(RDF.type, createTypeResource("tag", model));
      tagResource.addProperty(RDF.type, model.createResource(OM_NS + "Tag"));
      if (tagFqn.startsWith(TIER_CLASSIFICATION_PREFIX)) {
        resource.addProperty(model.createProperty(OM_NS, "hasTier"), tagResource);
      }
    }

    tagResource.addProperty(model.createProperty(OM_NS, "tagFQN"), tagFqn);
    tagResource.addProperty(model.createProperty(OM_NS, "tagSource"), source);
    if (tagLabel.has("name")) {
      tagResource.addProperty(RDFS.label, tagLabel.get("name").asText());
    }
    if (tagLabel.has("displayName")) {
      tagResource.addProperty(SKOS.prefLabel, tagLabel.get("displayName").asText());
    }
    if (tagLabel.has("labelType")) {
      tagResource.addProperty(
          model.createProperty(OM_NS, "labelType"), tagLabel.get("labelType").asText());
    }
    if (tagLabel.has("state")) {
      tagResource.addProperty(
          model.createProperty(OM_NS, "tagState"), tagLabel.get("state").asText());
    }
    if (tagLabel.has("description")) {
      tagResource.addProperty(
          model.createProperty(DCT_NS, "description"), tagLabel.get("description").asText());
    }
  }

  /**
   * Resolves a TagLabel to the canonical entity URI, so SPARQL traversals reach the tag's metadata,
   * owners, classification, etc. {@link LiveReferenceFilter} has already resolved every live label
   * of the entity; a label mapped on its own falls back to its href, then to a deterministic
   * synthetic URI.
   *
   * <p>The synthetic fallback URL-encodes the FQN path so tag names that the entity schema permits
   * (spaces and {@code { } | ^ \}) cannot produce an IRI that violates RFC 3986. {@code
   * RdfEntityDiffService} converts each statement IRI with {@link java.net.URI#create(String)},
   * which throws on those characters and would otherwise abort the diff response.
   */
  private Resource resolveTagResource(
      String tagFqn, String source, JsonNode tagLabel, Model model) {
    String entityType =
        GLOSSARY_SOURCE.equalsIgnoreCase(source) ? Entity.GLOSSARY_TERM : Entity.TAG;
    String resourceUri =
        RdfJsonNode.field(tagLabel, LiveReferenceFilter.LABEL_IRI)
            .filter(JsonNode::isTextual)
            .map(JsonNode::asText)
            .or(
                () ->
                    tryResolveUuidFromHref(tagLabel)
                        .map(id -> baseUri + "entity/" + entityType + "/" + id))
            .orElseGet(
                () ->
                    baseUri
                        + "tag/"
                        + URLEncoder.encode(tagFqn.replace(".", "/"), StandardCharsets.UTF_8));
    return model.createResource(resourceUri);
  }

  private Optional<String> extractCertificationLevel(String tagFqn) {
    if (nullOrEmpty(tagFqn) || tagFqn.isBlank()) {
      return Optional.empty();
    }
    try {
      String[] parts = FullyQualifiedName.split(tagFqn);
      return parts.length < 2
          ? Optional.empty()
          : Optional.of(FullyQualifiedName.unquoteName(parts[parts.length - 1]));
    } catch (RuntimeException exception) {
      LOG.debug("Could not extract certification level from FQN {}", tagFqn);
      return Optional.empty();
    }
  }

  private Optional<UUID> tryResolveUuidFromHref(JsonNode tagLabel) {
    return RdfJsonNode.field(tagLabel, "href")
        .filter(JsonNode::isTextual)
        .map(JsonNode::asText)
        .filter(href -> !nullOrEmpty(href) && !href.isBlank())
        .flatMap(RdfPropertyMapper::uuidFromHref);
  }

  private static Optional<UUID> uuidFromHref(String href) {
    Optional<UUID> identifier = Optional.empty();
    try {
      String path = URI.create(href).getPath();
      if (!nullOrEmpty(path) && !path.isBlank()) {
        String finalSegment = path.substring(path.lastIndexOf('/') + 1);
        if (!finalSegment.isBlank()) {
          identifier = Optional.of(UUID.fromString(finalSegment));
        }
      }
    } catch (IllegalArgumentException ignored) {
      identifier = Optional.empty();
    }
    return identifier;
  }

  /**
   * Dispatches structured property handling based on field name. These properties are converted
   * from JSON literals to proper RDF structures for better queryability via SPARQL.
   */
  private void addStructuredProperty(
      String fieldName, JsonNode value, Resource entityResource, Model model) {
    switch (fieldName) {
      case "lifeCycle" -> addLifeCycle(value, entityResource, model);
      case "extension" -> addExtension(value, entityResource, model);
      case "certification" -> addCertification(value, entityResource, model);
      default -> LOG.warn("Unknown structured property: {}", fieldName);
    }
  }

  /**
   * Handles array-type structured properties (e.g., customProperties)
   */
  private void addStructuredArrayProperty(
      String fieldName, JsonNode value, Resource entityResource, Model model) {
    switch (fieldName) {
      case "customProperties" -> {
        Property property = model.createProperty(OM_NS, "hasCustomProperty");
        for (JsonNode item : value) {
          addCustomProperty(item, entityResource, property, model);
        }
      }
      default -> LOG.warn("Unknown structured array property: {}", fieldName);
    }
  }

  /**
   * Converts AssetCertification into a real RDF link. Emits {@code asset om:hasCertification} to
   * the resolved tag resource (canonical {@code entity/tag/{uuid}} when the tag can be looked up,
   * falling back to a synthetic {@code tag/{fqn}} URI only if lookup fails), plus the
   * certification level (last FQN segment) and the applied/expiry timestamps as typed literals —
   * instead of dumping the whole JSON as a string literal under {@code om:certification}.
   */
  private void addCertification(JsonNode certification, Resource entityResource, Model model) {
    if (certification == null || certification.isNull() || !certification.has("tagLabel")) {
      return;
    }
    JsonNode tagLabel = certification.get("tagLabel");
    if (!tagLabel.has("tagFQN")) {
      return;
    }
    String tagFqn = tagLabel.get("tagFQN").asText();
    String source =
        tagLabel.has("source") ? tagLabel.get("source").asText() : CLASSIFICATION_SOURCE;
    boolean isGlossary = GLOSSARY_SOURCE.equalsIgnoreCase(source);
    Resource tagResource = resolveTagResource(tagFqn, source, tagLabel, model);

    // Mirror addTagLabel's typing so SPARQL queries can find certification
    // targets the same way they find any other tag/glossary term — by source
    // (glossaryTerm vs tag), with skos:Concept on glossary-backed targets and
    // om:Tag on classification-backed ones.
    if (isGlossary) {
      tagResource.addProperty(RDF.type, createTypeResource("glossaryTerm", model));
      tagResource.addProperty(RDF.type, model.createResource(SKOS.getURI() + "Concept"));
    } else {
      tagResource.addProperty(RDF.type, createTypeResource("tag", model));
      tagResource.addProperty(RDF.type, model.createResource(OM_NS + "Tag"));
    }
    tagResource.addProperty(model.createProperty(OM_NS, "tagFQN"), tagFqn);
    tagResource.addProperty(model.createProperty(OM_NS, "tagSource"), source);
    if (tagLabel.has("name")) {
      tagResource.addProperty(RDFS.label, tagLabel.get("name").asText());
    }

    entityResource.addProperty(model.createProperty(OM_NS, "hasCertification"), tagResource);
    extractCertificationLevel(tagFqn)
        .ifPresent(
            level ->
                entityResource.addProperty(
                    model.createProperty(OM_NS, "certificationLevel"), level));
    if (certification.has("appliedDate") && certification.get("appliedDate").isNumber()) {
      entityResource.addProperty(
          model.createProperty(OM_NS, "certificationAppliedAt"),
          model.createTypedLiteral(certification.get("appliedDate").asLong()));
    }
    if (certification.has("expiryDate") && certification.get("expiryDate").isNumber()) {
      entityResource.addProperty(
          model.createProperty(OM_NS, "certificationExpiresAt"),
          model.createTypedLiteral(certification.get("expiryDate").asLong()));
    }
  }

  /**
   * Converts LifeCycle to structured RDF triples. Enables SPARQL queries like: "Find all entities
   * last accessed before date X" or "Find entities created by user Y"
   */
  private void addLifeCycle(JsonNode lifeCycle, Resource entityResource, Model model) {
    // Create a resource for lifecycle (use entityId so numeric-leading UUIDs don't truncate)
    String lifeCycleUri = baseUri + "lifecycle/" + entityId(entityResource);
    Resource lifeCycleNode = model.createResource(lifeCycleUri);

    // Link entity to lifecycle
    Property hasLifeCycle = model.createProperty(OM_NS, "hasLifeCycle");
    Property belongsToEntity = model.createProperty(OM_NS, "belongsToEntity");
    entityResource.addProperty(hasLifeCycle, lifeCycleNode);
    lifeCycleNode.addProperty(belongsToEntity, entityResource);

    // Add type
    lifeCycleNode.addProperty(RDF.type, model.createResource(OM_NS + "LifeCycle"));

    // Add created access details
    RdfJsonNode.object(lifeCycle, "created")
        .ifPresent(
            details ->
                addAccessDetails(
                    details, lifeCycleNode, entityResource, "lifecycleCreated", model));

    // Add updated access details
    RdfJsonNode.object(lifeCycle, "updated")
        .ifPresent(
            details ->
                addAccessDetails(
                    details, lifeCycleNode, entityResource, "lifecycleUpdated", model));

    // Add accessed details
    RdfJsonNode.object(lifeCycle, "accessed")
        .ifPresent(
            details ->
                addAccessDetails(
                    details, lifeCycleNode, entityResource, "lifecycleAccessed", model));
  }

  /**
   * Adds access details (timestamp, user, process) as structured RDF
   */
  private void addAccessDetails(
      JsonNode accessDetails, Resource lifeCycleNode, String propertyName, Model model) {
    addAccessDetails(accessDetails, lifeCycleNode, null, propertyName, model);
  }

  private void addAccessDetails(
      JsonNode accessDetails,
      Resource lifeCycleNode,
      Resource entityResource,
      String propertyName,
      Model model) {
    if (accessDetails == null || accessDetails.isNull()) {
      return;
    }
    // Create access details node
    String accessUri = lifeCycleNode.getURI() + "/" + propertyName;
    Resource accessNode = model.createResource(accessUri);

    // Link lifecycle to access details and materialize 1-hop ownership to entity
    Property accessProp = model.createProperty(OM_NS, propertyName);
    lifeCycleNode.addProperty(accessProp, accessNode);
    if (entityResource != null) {
      accessNode.addProperty(model.createProperty(OM_NS, "belongsToEntity"), entityResource);
    }

    // Add type
    accessNode.addProperty(RDF.type, model.createResource(OM_NS + "AccessDetails"));

    // Add timestamp
    if (accessDetails.has("timestamp")) {
      accessNode.addProperty(
          model.createProperty(OM_NS, "accessTimestamp"),
          RdfJsonNode.epochDateTime(accessDetails.get("timestamp")));
    }

    // Add accessedBy (user reference)
    if (accessDetails.has("accessedBy") && accessDetails.get("accessedBy").has("id")) {
      JsonNode user = accessDetails.get("accessedBy");
      String userType = user.has("type") ? user.get("type").asText() : "user";
      String userUri = baseUri + "entity/" + userType + "/" + user.get("id").asText();
      accessNode.addProperty(
          model.createProperty(OM_NS, "accessedBy"), model.createResource(userUri));
    }

    // Add accessedByAProcess (pipeline reference)
    if (accessDetails.has("accessedByAProcess")
        && accessDetails.get("accessedByAProcess").has("id")) {
      JsonNode process = accessDetails.get("accessedByAProcess");
      String processType = process.has("type") ? process.get("type").asText() : "pipeline";
      String processUri = baseUri + "entity/" + processType + "/" + process.get("id").asText();
      accessNode.addProperty(
          model.createProperty(OM_NS, "accessedByProcess"), model.createResource(processUri));
    }
  }

  /** Projects a custom-property definition with a stable identity for rebuilds and live replay. */
  private void addCustomProperty(
      JsonNode customProp, Resource entityResource, Property linkProperty, Model model) {
    if (customProp == null || customProp.isNull()) {
      return;
    }

    String propertyName = customProp.required("name").asText();
    String propUri =
        baseUri
            + "customProperty/"
            + entityId(entityResource)
            + "/"
            + URLEncoder.encode(propertyName, StandardCharsets.UTF_8);
    Resource propNode = model.createResource(propUri);

    entityResource.addProperty(linkProperty, propNode);
    propNode.addProperty(model.createProperty(OM_NS, "belongsToEntity"), entityResource);
    propNode.addProperty(RDF.type, model.createResource(OM_NS + "CustomProperty"));
    propNode.addProperty(model.createProperty(OM_NS, "propertyName"), propertyName);

    // Add property value (convert to string for queryability)
    if (customProp.has("value") && !customProp.get("value").isNull()) {
      JsonNode val = customProp.get("value");
      String valueStr = val.isTextual() ? val.asText() : val.toString();
      propNode.addProperty(model.createProperty(OM_NS, "propertyValue"), valueStr);
    }

    // Add property type if available
    if (customProp.has("propertyType")) {
      JsonNode typeNode = customProp.get("propertyType");
      if (typeNode.has("name")) {
        propNode.addProperty(
            model.createProperty(OM_NS, "propertyType"), typeNode.get("name").asText());
      }
    }
  }

  /**
   * Converts Extension data to structured RDF triples. Extensions are key-value pairs that can be
   * queried via SPARQL.
   */
  private void addExtension(JsonNode extension, Resource entityResource, Model model) {
    if (extension == null || extension.isNull()) {
      return;
    }

    String extUri = baseUri + "extension/" + entityId(entityResource);
    Resource extNode = model.createResource(extUri);

    // Link entity to extension
    Property hasExtension = model.createProperty(OM_NS, "hasExtension");
    entityResource.addProperty(hasExtension, extNode);
    extNode.addProperty(model.createProperty(OM_NS, "belongsToEntity"), entityResource);

    // Add type
    extNode.addProperty(RDF.type, model.createResource(OM_NS + "Extension"));

    extension
        .fields()
        .forEachRemaining(field -> addExtensionValue(extNode, entityResource, field, model));
  }

  private static String entityId(Resource entityResource) {
    // Jena's XML local-name split can discard an all-numeric UUID entirely.
    String entityUri = entityResource.getURI();
    return entityUri.substring(entityUri.lastIndexOf('/') + 1);
  }

  private void addExtensionValue(
      Resource extension, Resource entityResource, Map.Entry<String, JsonNode> field, Model model) {
    // User-defined keys are data, not additions to the OpenMetadata vocabulary.
    String key = URLEncoder.encode(field.getKey(), StandardCharsets.UTF_8);
    Resource entry = model.createResource(extension.getURI() + "/property/" + key);
    extension.addProperty(model.createProperty(OM_NS, "hasExtensionProperty"), entry);
    entry.addProperty(model.createProperty(OM_NS, "belongsToEntity"), entityResource);
    entry.addProperty(RDF.type, model.createResource(OM_NS + "ExtensionProperty"));
    entry.addProperty(model.createProperty(OM_NS, "extensionKey"), field.getKey());
    Property valueProperty = model.createProperty(OM_NS, "extensionValue");
    JsonNode value = field.getValue();
    if (value.isNumber()) {
      entry.addLiteral(valueProperty, model.createTypedLiteral(value.numberValue()));
    } else if (value.isBoolean()) {
      entry.addLiteral(valueProperty, value.booleanValue());
    } else {
      entry.addProperty(valueProperty, value.isTextual() ? value.asText() : value.toString());
    }
  }

  /**
   * Handles lineage properties (upstreamEdges, downstreamEdges, lineage). Converts lineage edges to
   * proper RDF triples using PROV-O vocabulary for provenance tracking. Enables SPARQL queries
   * like: "Find all upstream tables of dashboard X" or "What pipelines create table Y"
   */
  private void addLineageProperty(
      String fieldName, JsonNode value, Resource entityResource, Model model) {
    if (value == null || value.isNull()) {
      return;
    }

    switch (fieldName) {
      case "upstreamEdges" -> {
        if (value.isArray()) {
          for (JsonNode edge : value) {
            addLineageEdge(edge, entityResource, "upstream", model);
          }
        }
      }
      case "downstreamEdges" -> {
        if (value.isArray()) {
          for (JsonNode edge : value) {
            addLineageEdge(edge, entityResource, "downstream", model);
          }
        }
      }
      case "lineage" -> {
        // Handle full lineage object if present
        if (value.isObject()) {
          addFullLineage(value, entityResource, model);
        }
      }
    }
  }

  /**
   * Adds a single lineage edge as RDF triples. Uses PROV-O vocabulary: -
   * prov:wasDerivedFrom for upstream relationships - prov:wasInfluencedBy for downstream
   * relationships
   */
  private void addLineageEdge(
      JsonNode edge, Resource entityResource, String direction, Model model) {
    if (edge == null || edge.isNull()) {
      return;
    }

    // Get the related entity (fromEntity for upstream, toEntity for downstream)
    String relatedEntityField = "upstream".equals(direction) ? "fromEntity" : "toEntity";
    JsonNode relatedEntityNode = edge.get(relatedEntityField);

    Resource relatedEntityResource = null;
    if (relatedEntityNode != null) {
      if (relatedEntityNode.isTextual()) {
        // UUID string
        String relatedEntityUri = baseUri + "entity/unknown/" + relatedEntityNode.asText();
        relatedEntityResource = model.createResource(relatedEntityUri);
      } else if (relatedEntityNode.isObject() && relatedEntityNode.has("id")) {
        // EntityReference object
        String entityType =
            relatedEntityNode.has("type") ? relatedEntityNode.get("type").asText() : "entity";
        String entityId = relatedEntityNode.get("id").asText();
        String relatedEntityUri = baseUri + "entity/" + entityType + "/" + entityId;
        relatedEntityResource = model.createResource(relatedEntityUri);

        // Add type to the related entity
        relatedEntityResource.addProperty(RDF.type, createTypeResource(entityType, model));

        // Add name if available
        if (relatedEntityNode.has("name")) {
          relatedEntityResource.addProperty(RDFS.label, relatedEntityNode.get("name").asText());
        }
        if (relatedEntityNode.has("fullyQualifiedName")) {
          relatedEntityResource.addProperty(
              model.createProperty(OM_NS, "fullyQualifiedName"),
              relatedEntityNode.get("fullyQualifiedName").asText());
        }
      }
    }

    if (relatedEntityResource != null) {
      // Add the lineage relationship using PROV-O vocabulary
      if ("upstream".equals(direction)) {
        // This entity was derived from the upstream entity
        Property derivedFrom = model.createProperty(PROV_NS, "wasDerivedFrom");
        entityResource.addProperty(derivedFrom, relatedEntityResource);

        // Also add OpenMetadata-specific property for easier querying
        Property upstream = model.createProperty(OM_NS, "upstream");
        entityResource.addProperty(upstream, relatedEntityResource);
      } else {
        // This entity influenced the downstream entity
        Property influenced = model.createProperty(PROV_NS, "wasInfluencedBy");
        relatedEntityResource.addProperty(influenced, entityResource);

        // Also add OpenMetadata-specific property for easier querying
        Property downstream = model.createProperty(OM_NS, "downstream");
        entityResource.addProperty(downstream, relatedEntityResource);
      }

      // Add lineage details if present
      if (edge.has("lineageDetails") && !edge.get("lineageDetails").isNull()) {
        addLineageDetails(edge.get("lineageDetails"), entityResource, relatedEntityResource, model);
      }
    }
  }

  /**
   * Adds lineage details (SQL query, pipeline, column lineage) as structured RDF
   */
  private void addLineageDetails(
      JsonNode details, Resource fromEntity, Resource toEntity, Model model) {
    // Create a lineage details resource
    String detailsUri =
        baseUri
            + "lineageDetails/"
            + fromEntity.getLocalName()
            + "/"
            + toEntity.getLocalName()
            + "/"
            + UUID.randomUUID();
    Resource detailsResource = model.createResource(detailsUri);

    // Link from entity to lineage details
    Property hasLineageDetails = model.createProperty(OM_NS, "hasLineageDetails");
    fromEntity.addProperty(hasLineageDetails, detailsResource);

    // Add type
    detailsResource.addProperty(RDF.type, model.createResource(OM_NS + "LineageDetails"));

    // Add SQL query
    if (details.has("sqlQuery") && !details.get("sqlQuery").isNull()) {
      detailsResource.addProperty(
          model.createProperty(OM_NS, "sqlQuery"), details.get("sqlQuery").asText());
    }

    // Add lineage source type
    if (details.has("source") && !details.get("source").isNull()) {
      detailsResource.addProperty(
          model.createProperty(OM_NS, "lineageSource"), details.get("source").asText());
    }

    // Add description
    if (details.has("description") && !details.get("description").isNull()) {
      detailsResource.addProperty(
          model.createProperty(DCT_NS, "description"), details.get("description").asText());
    }

    // Add pipeline reference
    if (details.has("pipeline") && details.get("pipeline").has("id")) {
      JsonNode pipeline = details.get("pipeline");
      String pipelineType = pipeline.has("type") ? pipeline.get("type").asText() : "pipeline";
      String pipelineUri = baseUri + "entity/" + pipelineType + "/" + pipeline.get("id").asText();
      Resource pipelineResource = model.createResource(pipelineUri);

      // Link lineage to pipeline using PROV-O
      detailsResource.addProperty(
          model.createProperty(PROV_NS, "wasGeneratedBy"), pipelineResource);

      // Add pipeline type
      pipelineResource.addProperty(RDF.type, createTypeResource(pipelineType, model));
    }

    // Add column lineage
    if (details.has("columnsLineage") && details.get("columnsLineage").isArray()) {
      addColumnLineage(details.get("columnsLineage"), detailsResource, model);
    }

    // Add timestamps
    if (details.has("createdAt") && !details.get("createdAt").isNull()) {
      detailsResource.addProperty(
          model.createProperty(DCT_NS, "created"),
          RdfJsonNode.epochDateTime(details.get("createdAt")));
    }
    if (details.has("updatedAt") && !details.get("updatedAt").isNull()) {
      detailsResource.addProperty(
          model.createProperty(DCT_NS, "modified"),
          RdfJsonNode.epochDateTime(details.get("updatedAt")));
    }

    // Add creator/updater
    if (details.has("createdBy") && !details.get("createdBy").isNull()) {
      detailsResource.addProperty(
          model.createProperty(OM_NS, "lineageCreatedBy"), details.get("createdBy").asText());
    }
    if (details.has("updatedBy") && !details.get("updatedBy").isNull()) {
      detailsResource.addProperty(
          model.createProperty(OM_NS, "lineageUpdatedBy"), details.get("updatedBy").asText());
    }
  }

  /**
   * Adds column-level lineage as structured RDF. Enables SPARQL queries like: "Which columns feed
   * into column X" or "What transformation is applied to column Y".
   *
   * <p>Source and destination columns are emitted as URI references via om:fromColumn /
   * om:toColumn so that SPARQL property paths can join them with om:Column resources minted on the
   * Table side. The original FQN string is preserved as om:fromColumnFqn / om:toColumnFqn for
   * back-compatibility with consumers that match by string FQN.
   */
  private void addColumnLineage(
      JsonNode columnsLineage, Resource lineageDetailsResource, Model model) {
    Property hasColumnLineage = model.createProperty(OM_NS, "hasColumnLineage");
    Property fromColumn = model.createProperty(OM_NS, "fromColumn");
    Property toColumn = model.createProperty(OM_NS, "toColumn");
    Property fromColumnFqn = model.createProperty(OM_NS, "fromColumnFqn");
    Property toColumnFqn = model.createProperty(OM_NS, "toColumnFqn");

    for (JsonNode colLineage : columnsLineage) {
      String colLineageUri =
          lineageDetailsResource.getURI() + "/columnLineage/" + UUID.randomUUID();
      Resource colLineageResource = model.createResource(colLineageUri);

      lineageDetailsResource.addProperty(hasColumnLineage, colLineageResource);
      colLineageResource.addProperty(RDF.type, model.createResource(OM_NS + "ColumnLineage"));

      if (colLineage.has("fromColumns") && colLineage.get("fromColumns").isArray()) {
        for (JsonNode fromCol : colLineage.get("fromColumns")) {
          linkColumn(colLineageResource, fromColumn, fromColumnFqn, fromCol, model);
        }
      }

      if (colLineage.has("toColumn") && !colLineage.get("toColumn").isNull()) {
        linkColumn(colLineageResource, toColumn, toColumnFqn, colLineage.get("toColumn"), model);
      }

      if (colLineage.has("function") && !colLineage.get("function").isNull()) {
        colLineageResource.addProperty(
            model.createProperty(OM_NS, "transformFunction"), colLineage.get("function").asText());
      }
    }
  }

  private void linkColumn(
      Resource colLineageResource,
      Property uriProperty,
      Property fqnProperty,
      JsonNode columnFqnNode,
      Model model) {
    String fqn = columnFqnNode.asText();
    if (fqn == null || fqn.isEmpty()) {
      return;
    }
    colLineageResource.addProperty(fqnProperty, fqn);
    String columnUri = RdfUtils.columnUri(baseUri, fqn);
    if (columnUri == null) {
      return;
    }
    Resource columnResource = model.createResource(columnUri);
    columnResource.addProperty(RDF.type, model.createResource(OM_NS + "Column"));
    columnResource.addProperty(model.createProperty(OM_NS, "fullyQualifiedName"), fqn);
    colLineageResource.addProperty(uriProperty, columnResource);
  }

  /**
   * Handles full lineage object (entity + nodes + upstreamEdges + downstreamEdges)
   */
  private void addFullLineage(JsonNode lineage, Resource entityResource, Model model) {
    // Process upstream edges
    if (lineage.has("upstreamEdges") && lineage.get("upstreamEdges").isArray()) {
      for (JsonNode edge : lineage.get("upstreamEdges")) {
        addLineageEdge(edge, entityResource, "upstream", model);
      }
    }

    // Process downstream edges
    if (lineage.has("downstreamEdges") && lineage.get("downstreamEdges").isArray()) {
      for (JsonNode edge : lineage.get("downstreamEdges")) {
        addLineageEdge(edge, entityResource, "downstream", model);
      }
    }

    // Process lineage nodes (other entities in the lineage graph)
    if (lineage.has("nodes") && lineage.get("nodes").isArray()) {
      Property hasLineageNode = model.createProperty(OM_NS, "hasLineageNode");
      for (JsonNode node : lineage.get("nodes")) {
        if (node.has("id") && node.has("type")) {
          String nodeUri =
              baseUri + "entity/" + node.get("type").asText() + "/" + node.get("id").asText();
          Resource nodeResource = model.createResource(nodeUri);
          entityResource.addProperty(hasLineageNode, nodeResource);

          // Add type to the node
          nodeResource.addProperty(RDF.type, createTypeResource(node.get("type").asText(), model));

          // Add name if available
          if (node.has("name")) {
            nodeResource.addProperty(RDFS.label, node.get("name").asText());
          }
        }
      }
    }
  }

  private void addJsonProperty(Resource resource, String propertyId, JsonNode value, Model model) {
    if (!value.isNull()) {
      Property property = createProperty(propertyId, model);
      resource.addProperty(
          property, model.createTypedLiteral(value.toString(), XSDDatatype.XSDstring));
    }
  }

  private void addContainerProperty(
      Resource resource, String propertyId, JsonNode value, String container, Model model) {
    if (value.isArray()) {
      Property property = createProperty(propertyId, model);

      if ("@list".equals(container)) {
        resource.addProperty(property, listOf(resource, property, listItems(value, model), model));
      } else {
        // @set or default - add multiple values
        for (JsonNode item : value) {
          if (item.isTextual()) {
            resource.addProperty(property, item.asText());
          } else if (item.isObject()) {
            addEntityReference(resource, propertyId, item, model);
          }
        }
      }
    }
  }

  private List<RDFNode> listItems(JsonNode value, Model model) {
    List<RDFNode> items = new ArrayList<>();
    for (JsonNode item : value) {
      if (item.isTextual()) {
        items.add(model.createLiteral(item.asText()));
      } else if (item.isObject() && item.has("id")) {
        items.add(
            model.createResource(
                baseUri + "entity/" + item.get("type").asText() + "/" + item.get("id").asText()));
      }
    }
    return items;
  }

  /**
   * Builds the RDF list from named cells instead of blank nodes. Every projection of the same list
   * names the same cells, so a live write can compare them with what the store holds, and a write
   * that replaces or drops the list can find its cells and delete them
   * ({@link RdfOwnedResources#ownedTriplesPattern()}).
   */
  private static RDFNode listOf(
      Resource owner, Property property, List<RDFNode> items, Model model) {
    RDFNode rest = RDF.nil;
    for (int index = items.size() - 1; index >= 0; index--) {
      Resource cell =
          model.createResource(
              RdfOwnedResources.listCellIri(owner.getURI(), property.getURI(), index));
      cell.addProperty(RDF.first, items.get(index));
      cell.addProperty(RDF.rest, rest);
      rest = cell;
    }
    return rest;
  }

  /**
   * Emit each Column in an entity's columns array (Table, DashboardDataModel, Worksheet, etc.) as
   * a first-class named resource and link the owning entity to it via om:hasColumn, plus a direct
   * 1-hop om:belongsToEntity edge from every column (and nested child column at any depth) back to
   * the owning entity for O(1) ownership and visibility resolution. URIs are derived from the
   * Column's FQN so that lineage edges (om:fromColumn / om:toColumn) resolve to the same resource.
   */
  private void emitColumns(JsonNode columns, Resource entityResource, Model model) {
    Property hasColumn = model.createProperty(OM_NS, "hasColumn");
    Property belongsToEntity = model.createProperty(OM_NS, "belongsToEntity");
    for (JsonNode column : columns) {
      if (!column.isObject() || !column.has("fullyQualifiedName")) {
        continue;
      }
      Resource columnResource = buildColumnResource(column, model);
      if (columnResource != null) {
        entityResource.addProperty(hasColumn, columnResource);
        columnResource.addProperty(belongsToEntity, entityResource);
        if (column.has("children") && column.get("children").isArray()) {
          emitColumnChildren(column.get("children"), columnResource, entityResource, model);
        }
      }
    }
  }

  private void emitColumnChildren(
      JsonNode children, Resource parentColumn, Resource entityResource, Model model) {
    Property hasChild = model.createProperty(OM_NS, "hasChildColumn");
    Property belongsToEntity = model.createProperty(OM_NS, "belongsToEntity");
    for (JsonNode child : children) {
      if (!child.isObject() || !child.has("fullyQualifiedName")) {
        continue;
      }
      Resource childResource = buildColumnResource(child, model);
      if (childResource != null) {
        parentColumn.addProperty(hasChild, childResource);
        childResource.addProperty(belongsToEntity, entityResource);
        if (child.has("children") && child.get("children").isArray()) {
          emitColumnChildren(child.get("children"), childResource, entityResource, model);
        }
      }
    }
  }

  private Resource buildColumnResource(JsonNode column, Model model) {
    String fqn = column.get("fullyQualifiedName").asText();
    String columnUri = RdfUtils.columnUri(baseUri, fqn);
    if (columnUri == null) {
      return null;
    }
    Resource columnResource = model.createResource(columnUri);
    columnResource.addProperty(RDF.type, model.createResource(OM_NS + "Column"));
    columnResource.addProperty(model.createProperty(OM_NS, "fullyQualifiedName"), fqn);
    if (column.has("name") && !column.get("name").isNull()) {
      columnResource.addProperty(RDFS.label, column.get("name").asText());
    }
    if (column.has("dataType") && !column.get("dataType").isNull()) {
      columnResource.addProperty(
          model.createProperty(OM_NS, "columnDataType"), column.get("dataType").asText());
    }
    if (column.has("description") && !column.get("description").isNull()) {
      columnResource.addProperty(
          model.createProperty(OM_NS, "columnDescription"), column.get("description").asText());
    }
    if (column.has("ordinalPosition") && column.get("ordinalPosition").isNumber()) {
      columnResource.addProperty(
          model.createProperty(OM_NS, "ordinalPosition"),
          model.createTypedLiteral(column.get("ordinalPosition").asInt()));
    }
    if (column.has("constraint") && !column.get("constraint").isNull()) {
      applyColumnConstraint(columnResource, column.get("constraint").asText(), model);
    }
    if (column.has("profile") && !column.get("profile").isNull()) {
      RdfQualityMapper.emitColumnProfile(column.get("profile"), columnResource, model);
    }
    emitColumnTags(column, columnResource, model);
    return columnResource;
  }

  private void emitColumnTags(JsonNode column, Resource columnResource, Model model) {
    RdfJsonNode.array(column, "tags")
        .ifPresent(tags -> addEntityReference(columnResource, OM_NS + "hasTag", tags, model));
  }

  private void applyColumnConstraint(Resource columnResource, String constraint, Model model) {
    Property isPrimaryKey = model.createProperty(OM_NS, "isPrimaryKey");
    Property isNullable = model.createProperty(OM_NS, "isNullable");
    Property isUnique = model.createProperty(OM_NS, "isUnique");
    switch (constraint) {
      case "PRIMARY_KEY" -> {
        columnResource.addProperty(isPrimaryKey, model.createTypedLiteral(true));
        columnResource.addProperty(isNullable, model.createTypedLiteral(false));
        columnResource.addProperty(isUnique, model.createTypedLiteral(true));
      }
      case "UNIQUE" -> columnResource.addProperty(isUnique, model.createTypedLiteral(true));
      case "NOT_NULL_UNIQUE" -> {
        columnResource.addProperty(isUnique, model.createTypedLiteral(true));
        columnResource.addProperty(isNullable, model.createTypedLiteral(false));
      }
      case "NOT_NULL" -> columnResource.addProperty(isNullable, model.createTypedLiteral(false));
      case "NULL" -> columnResource.addProperty(isNullable, model.createTypedLiteral(true));
      default -> {
        // Unknown / vendor-specific (DIST_KEY, SORT_KEY, etc.) — fall through; surfaced via
        // table-level constraints if relevant.
      }
    }
  }

  private void addTypedProperty(
      Resource resource, String propertyId, JsonNode value, String type, Model model) {
    Property property = createProperty(propertyId, model);

    if (type != null && type.startsWith("xsd:")) {
      String xsdType = type.substring(4);
      XSDDatatype datatype = getXSDDatatype(xsdType);

      if (datatype != null && !value.isNull()) {
        String literal = value.asText();
        // Skip blank xsd:string triples. An empty literal carries no real
        // information and downstream readers had to special-case it — most
        // visibly skos:prefLabel="" winning over rdfs:label in the glossary
        // term graph SPARQL. By not writing the triple at all, OPTIONAL
        // patterns and COALESCE on the read side behave correctly with no
        // extra logic.
        if (XSDDatatype.XSDstring.equals(datatype) && literal.isBlank()) {
          return;
        }
        resource.addProperty(property, typedLiteral(value, datatype, model));
      }
    } else {
      addSimpleProperty(resource, propertyId, value, model);
    }
  }

  // Entity times such as updatedAt are epoch millis; written as text they are not valid dates.
  private static Literal typedLiteral(JsonNode value, XSDDatatype datatype, Model model) {
    return XSDDatatype.XSDdateTime.equals(datatype) && value.isNumber()
        ? RdfJsonNode.epochDateTime(value)
        : model.createTypedLiteral(value.asText(), datatype);
  }

  private void addNumericProperty(
      Resource resource, Property property, JsonNode value, Model model) {
    if (value.isInt()) {
      resource.addProperty(property, model.createTypedLiteral(value.asInt()));
    } else if (value.isLong()) {
      resource.addProperty(property, model.createTypedLiteral(value.asLong()));
    } else if (value.isDouble()) {
      resource.addProperty(property, model.createTypedLiteral(value.asDouble()));
    }
  }

  private void addStandardProperties(EntityInterface<?> entity, Resource resource, Model model) {
    // Add timestamps. updatedAt is epoch millis on the entity; convert to an
    // ISO-8601 instant before tagging it as xsd:dateTime so the lexical form is
    // valid (a long literal would be a malformed xsd:dateTime).
    if (entity.getUpdatedAt() != null) {
      String iso = Instant.ofEpochMilli(entity.getUpdatedAt()).toString();
      resource.addProperty(
          model.createProperty(DCT_NS, "modified"),
          model.createTypedLiteral(iso, XSDDatatype.XSDdateTime));
    }

    // PROV-O soft-delete: when the entity is marked deleted, expose its updatedAt
    // as the invalidation timestamp so timeline-aware queries can filter on it.
    if (Boolean.TRUE.equals(entity.getDeleted()) && entity.getUpdatedAt() != null) {
      resource.addProperty(
          model.createProperty(PROV_NS, "invalidatedAtTime"),
          model.createTypedLiteral(
              Instant.ofEpochMilli(entity.getUpdatedAt()).toString(), XSDDatatype.XSDdateTime));
    }

    // Add version
    if (entity.getVersion() != null) {
      resource.addProperty(
          model.createProperty(DCAT_NS, "version"), model.createTypedLiteral(entity.getVersion()));
    }

    // Project the complete canonical policy-tag set (root + nested child tags across all
    // nested-tag entity types) so Fuseki AuthIndex matches ES/OS/Vector Policy AST evaluation.
    List<String> policyTags = SearchIndexUtils.policyTagFqns(entity);
    if (!policyTags.isEmpty()) {
      Property policyTagProperty = model.createProperty(OM_NS, "policyTagFQN");
      for (String tagFqn : policyTags) {
        resource.addProperty(policyTagProperty, tagFqn);
      }
    }

    // Project serviceAttributes.environment as a direct string literal so Fuseki AuthIndex can
    // index and propagate matchAnyServiceEnvironment(...) without parsing JSON literals.
    if (entity instanceof ServiceEntityInterface serviceEntity
        && serviceEntity.getServiceAttributes() != null
        && serviceEntity.getServiceAttributes().getEnvironment() != null) {
      String environment = serviceEntity.getServiceAttributes().getEnvironment().value();
      if (environment != null && !environment.isBlank()) {
        resource.addProperty(model.createProperty(OM_NS, "serviceEnvironment"), environment);
      }
    }
  }

  private Property createProperty(String propertyMapping, Model model) {
    if (propertyMapping.contains(":")) {
      String[] parts = propertyMapping.split(":", 2);
      String prefix = parts[0];
      String localName = parts[1];

      String namespace = getNamespace(prefix);
      if (namespace != null) {
        return model.createProperty(namespace, localName);
      }
    }

    // Default to creating property with full URI
    return model.createProperty(propertyMapping);
  }

  private String getNamespace(String prefix) {
    return switch (prefix) {
      case "om" -> OM_NS;
      case "dct" -> DCT_NS;
      case "dcat" -> DCAT_NS;
      case "prov" -> PROV_NS;
      case "foaf" -> FOAF_NS;
      case "rdfs" -> RDFS.getURI();
      case "skos" -> SKOS.getURI();
      case "void" -> VOID_NS;
      case "csvw" -> CSVW_NS;
      case "dprod" -> DPROD_NS;
      default -> null;
    };
  }

  private XSDDatatype getXSDDatatype(String type) {
    return switch (type) {
      case "string" -> XSDDatatype.XSDstring;
      case "boolean" -> XSDDatatype.XSDboolean;
      case "integer" -> XSDDatatype.XSDinteger;
      case "long" -> XSDDatatype.XSDlong;
      case "double" -> XSDDatatype.XSDdouble;
      case "float" -> XSDDatatype.XSDfloat;
      case "dateTime" -> XSDDatatype.XSDdateTime;
      case "date" -> XSDDatatype.XSDdate;
      case "decimal" -> XSDDatatype.XSDdecimal;
      default -> XSDDatatype.XSDstring;
    };
  }

  private String getContextName(String entityType) {
    // Shared with JsonLdTranslator. These were two divergent switches: 44 entity types
    // (testCase, domain, dataProduct, query, metric, the AI/automation types, ...) routed
    // to a real context on export but fell through to "base" here, so their fields were
    // written as opaque om:<field> JSON string literals instead of mapped predicates.
    return RdfContextRegistry.contextNameFor(entityType);
  }

  private String getRdfType(String entityType) {
    return RdfUtils.getRdfType(entityType);
  }

  private Resource createTypeResource(String entityType, Model model) {
    String curieOrUri = getRdfType(entityType);
    if (curieOrUri.startsWith("http://") || curieOrUri.startsWith("https://")) {
      return model.createResource(curieOrUri);
    }
    int separatorIndex = curieOrUri.indexOf(':');
    if (separatorIndex <= 0 || separatorIndex == curieOrUri.length() - 1) {
      return model.createResource(curieOrUri);
    }
    String namespace = getNamespace(curieOrUri.substring(0, separatorIndex));
    if (namespace == null) {
      return model.createResource(curieOrUri);
    }
    return model.createResource(namespace + curieOrUri.substring(separatorIndex + 1));
  }
}
