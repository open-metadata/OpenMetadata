/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements. See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License. You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.EventType.ENTITY_CREATED;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_ENTITY_STATUS;
import static org.openmetadata.service.Entity.FIELD_OWNERS;
import static org.openmetadata.service.Entity.FIELD_REVIEWERS;
import static org.openmetadata.service.Entity.FIELD_TAGS;
import static org.openmetadata.service.Entity.GLOSSARY;
import static org.openmetadata.service.Entity.GLOSSARY_TERM;
import static org.openmetadata.service.exception.CatalogExceptionMessage.invalidGlossaryTermMove;
import static org.openmetadata.service.resources.tags.TagLabelUtil.checkMutuallyExclusive;
import static org.openmetadata.service.resources.tags.TagLabelUtil.checkMutuallyExclusiveForParentAndSubField;
import static org.openmetadata.service.resources.tags.TagLabelUtil.checkMutuallyExclusiveForUserAppliedTags;
import static org.openmetadata.service.resources.tags.TagLabelUtil.getUniqueTags;
import static org.openmetadata.service.resources.tags.TagLabelUtil.isSystemGenerated;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchConstants.TAGS_FQN;
import static org.openmetadata.service.util.EntityUtil.compareTagLabel;
import static org.openmetadata.service.util.EntityUtil.entityReferenceMatch;
import static org.openmetadata.service.util.EntityUtil.getId;
import static org.openmetadata.service.util.EntityUtil.isNullOrEmptyChangeDescription;
import static org.openmetadata.service.util.EntityUtil.stringMatch;
import static org.openmetadata.service.util.EntityUtil.tagLabelMatch;
import static org.openmetadata.service.util.EntityUtil.termReferenceMatch;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.base.Suppliers;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.csv.CsvExportProgressCallback;
import org.openmetadata.csv.CsvImportProgressCallback;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.AddGlossaryToAssetsRequest;
import org.openmetadata.schema.api.ValidateGlossaryTagsRequest;
import org.openmetadata.schema.api.data.ConceptMapping;
import org.openmetadata.schema.api.data.GlossaryTermMoveCheck;
import org.openmetadata.schema.api.data.GlossaryTermPropertyImpact;
import org.openmetadata.schema.api.data.GlossaryTermRelationGraph;
import org.openmetadata.schema.api.data.GlossaryTermRelationGraphEdge;
import org.openmetadata.schema.api.data.GlossaryTermRelationGraphNode;
import org.openmetadata.schema.api.data.MoveGlossaryTermRequest;
import org.openmetadata.schema.api.data.OntologyAssetCluster;
import org.openmetadata.schema.api.data.OntologyDataGraph;
import org.openmetadata.schema.api.data.OntologyGraphTruncationReason;
import org.openmetadata.schema.api.data.OntologySummary;
import org.openmetadata.schema.api.data.TermReference;
import org.openmetadata.schema.api.data.UpdateTermRelation;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Edge;
import org.openmetadata.schema.type.EffectiveGlossaryTermProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.RelationProvenance;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.RelationshipCardinality;
import org.openmetadata.schema.type.RelationshipTypeUsage;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.schema.type.TermRelationMetadata;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.api.BulkResponse;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ResourceRegistry;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.glossary.GlossaryPropertyContainers;
import org.openmetadata.service.glossary.GlossaryPropertyPatchOperations;
import org.openmetadata.service.glossary.GlossaryPropertyScopeLock;
import org.openmetadata.service.glossary.GlossaryTermPropertyExport;
import org.openmetadata.service.glossary.GlossaryTermPropertyGuard;
import org.openmetadata.service.glossary.GlossaryTermPropertyGuard.PropertyWrite;
import org.openmetadata.service.glossary.GlossaryTermPropertyHistory;
import org.openmetadata.service.glossary.GlossaryTermPropertyImpacts;
import org.openmetadata.service.glossary.GlossaryTermPropertyImportValues.Imported;
import org.openmetadata.service.glossary.GlossaryTermPropertyImportValues.ReferenceLookup;
import org.openmetadata.service.glossary.GlossaryTermPropertyPass;
import org.openmetadata.service.glossary.GlossaryTermPropertyPermissions;
import org.openmetadata.service.glossary.GlossaryTermPropertyRemoval;
import org.openmetadata.service.glossary.GlossaryTermPropertyRemoval.Writer;
import org.openmetadata.service.glossary.GlossaryTermPropertyRules;
import org.openmetadata.service.glossary.GlossaryTermPropertyViews;
import org.openmetadata.service.governance.approval.ApprovalGate;
import org.openmetadata.service.governance.approval.ApprovalGate.Edit;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.OntologyRelationshipRow;
import org.openmetadata.service.jdbi3.OntologyDAO.OntologyLineageRow;
import org.openmetadata.service.jdbi3.OntologyDAO.OntologyQueryParameters;
import org.openmetadata.service.jdbi3.OntologyDAO.OntologyRelationRow;
import org.openmetadata.service.jdbi3.OntologyDAO.TermAssetCountRow;
import org.openmetadata.service.ontology.RelationshipTypeResolver;
import org.openmetadata.service.ontology.TermRelationMutator;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.resources.glossary.GlossaryTermResource;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.DefaultInheritedFieldEntitySearch;
import org.openmetadata.service.search.InheritedFieldEntitySearch;
import org.openmetadata.service.search.InheritedFieldEntitySearch.GlossaryTermAssetBucket;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldQuery;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldResult;
import org.openmetadata.service.search.PropagationDescriptor;
import org.openmetadata.service.search.TaggedAssetLookup;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.PatchRequester;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.AccessScope.SystemReason;
import org.openmetadata.service.security.listaccess.CallerScope;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.PolicyConditionUpdater;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.ChildFieldResolver;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.IntakeFormValidator;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RequestEntityCache;
import org.openmetadata.service.util.RestUtil;

@Slf4j
public class GlossaryTermRepository extends EntityRepository<GlossaryTerm> {
  // The type of a validation row for an asset search has no document for.
  private static final String NO_SEARCH_DOCUMENT_TYPE = "unknown";
  private static final String ES_MISSING_DATA =
      "Entity Details is unavailable in Elastic Search. Please reindex to get more Information.";
  private static final String PROPERTY_FIELDS = "propertyDefinitions,propertyValues";
  private static final String PROPERTY_VALUE_CHANGE_PREFIX =
      GlossaryPropertyPatchOperations.VALUES_FIELD + Entity.SEPARATOR;
  private static final String UPDATE_FIELDS =
      "conceptMappings,references,relatedTerms,synonyms,style," + PROPERTY_FIELDS;
  private static final String PATCH_FIELDS =
      "conceptMappings,references,relatedTerms,synonyms,style," + PROPERTY_FIELDS;
  private static final String PARENT_OF_RELATION_TYPE = "parentOf";
  private static final String ONTOLOGY_EDGE_ID_NAMESPACE = "ontology:";
  private static final int ONTOLOGY_RELATION_CANDIDATE_MULTIPLIER = 5;
  private static final int RELATION_ACCESS_BATCH_SIZE = 100;
  private static final int MAX_ONTOLOGY_RELATION_CANDIDATES = 2500;
  private static final Comparator<TermRelation> TERM_RELATION_ORDER =
      Comparator.comparing((TermRelation relation) -> relation.getTerm().getFullyQualifiedName())
          .thenComparing(TermRelation::getRelationType);

  private final TermRelationMetadataCodec termRelationMetadataCodec =
      new TermRelationMetadataCodec();
  private final RelationshipTypeResolver relationshipTypeResolver;
  private final GlossaryTermPropertyGuard propertyGuard;
  private final GlossaryTermPropertyPurge propertyPurge;
  private final GlossaryTermPropertyImpacts propertyImpacts;
  private InheritedFieldEntitySearch inheritedFieldEntitySearch;

  public GlossaryTermRepository() {
    this(true);
  }

  protected GlossaryTermRepository(boolean registerEntity) {
    super(
        GlossaryTermResource.COLLECTION_PATH,
        GLOSSARY_TERM,
        GlossaryTerm.class,
        Entity.getCollectionDAO().glossaryTermDAO(),
        PATCH_FIELDS,
        UPDATE_FIELDS,
        Set.of(),
        registerEntity);
    relationshipTypeResolver =
        new RelationshipTypeResolver(Entity.getCollectionDAO().relationshipTypeDAO());
    propertyGuard = new GlossaryTermPropertyGuard(Entity.getCollectionDAO());
    propertyPurge = new GlossaryTermPropertyPurge(this, Entity.getCollectionDAO());
    propertyImpacts = new GlossaryTermPropertyImpacts(Entity.getCollectionDAO());
    ResourceRegistry.authorizeFieldByChange(
        GLOSSARY_TERM, GlossaryPropertyPatchOperations.DEFINITIONS_FIELD);
    ResourceRegistry.authorizeFieldByChange(
        GLOSSARY_TERM, GlossaryPropertyPatchOperations.VALUES_FIELD);
    supportsSearch = true;
    renameAllowed = true;
    approvalTaskReviewsEntityStatus = true;
    fieldFetchers.put("parent", this::fetchAndSetParentOrGlossary);
    fieldFetchers.put("relatedTerms", this::fetchAndSetRelatedTerms);
    fieldFetchers.put("usageCount", this::fetchAndSetUsageCount);
    fieldFetchers.put("childrenCount", this::fetchAndSetChildrenCount);
    fieldFetchers.put("effectiveProperties", this::fetchAndSetEffectiveProperties);

    // Initialize inherited field search
    if (searchRepository != null) {
      inheritedFieldEntitySearch = new DefaultInheritedFieldEntitySearch(searchRepository);
    }
  }

  public ResultList<EntityReference> getGlossaryTermAssets(
      UUID glossaryTermId, int limit, int offset) {
    return getGlossaryTermAssets(glossaryTermId, limit, offset, null);
  }

  /** The assets, left out where {@code caller}'s search access policies deny them. */
  public ResultList<EntityReference> getGlossaryTermAssets(
      UUID glossaryTermId, int limit, int offset, SubjectContext caller) {
    GlossaryTerm term = get(null, glossaryTermId, getFields("id,fullyQualifiedName"));

    if (inheritedFieldEntitySearch == null) {
      LOG.warn("Search is unavailable for glossary term assets. Returning empty list.");
      return new ResultList<>(new ArrayList<>(), null, null, 0);
    }

    String fqn = term.getFullyQualifiedName();
    InheritedFieldQuery query =
        InheritedFieldQuery.forGlossaryTerm(fqn, offset, limit).forCaller(caller);

    InheritedFieldResult result =
        inheritedFieldEntitySearch.getEntitiesForField(
            query,
            () -> {
              LOG.warn("Search fallback for glossary term {} assets. Returning empty list.", fqn);
              return new InheritedFieldResult(new ArrayList<>(), 0);
            });

    return new ResultList<>(result.entities(), null, null, result.total());
  }

  public ResultList<EntityReference> getGlossaryTermAssetsByName(
      String termName, int limit, int offset) {
    return getGlossaryTermAssetsByName(termName, limit, offset, null);
  }

  public ResultList<EntityReference> getGlossaryTermAssetsByName(
      String termName, int limit, int offset, SubjectContext caller) {
    GlossaryTerm term = getByName(null, termName, getFields("id,fullyQualifiedName"));
    return getGlossaryTermAssets(term.getId(), limit, offset, caller);
  }

  public int getGlossaryTermAssetCount(String fullyQualifiedName) {
    return daoCollection
        .tagUsageDAO()
        .getDistinctTagTargetCount(TagSource.GLOSSARY.ordinal(), fullyQualifiedName);
  }

  /**
   * Each term's asset count, leaving out assets {@code caller}'s search access policies deny.
   */
  public Map<String, Integer> getAllGlossaryTermsWithAssetsCount(
      String parent, SubjectContext caller) {
    if (inheritedFieldEntitySearch == null) {
      LOG.warn("Search unavailable for glossary term asset counts");
      return new HashMap<>();
    }

    List<String> fqns;
    if (parent != null && !parent.isEmpty()) {
      fqns =
          daoCollection.glossaryTermDAO().getNestedTerms(parent).stream()
              .map(json -> JsonUtils.readTree(json).path("fullyQualifiedName").asText())
              .collect(Collectors.toList());
    } else {
      fqns =
          listAll(getFields("fullyQualifiedName"), new ListFilter(null)).stream()
              .map(GlossaryTerm::getFullyQualifiedName)
              .collect(Collectors.toList());
    }

    return inheritedFieldEntitySearch.getTagAssetCounts(fqns, caller);
  }

  public OntologyDataGraph getOntologyDataGraph(
      OntologyDataGraphRequest request, SubjectContext subjectContext) {
    final OntologyQueryParameters parameters =
        ontologyParameters(request.parent(), request.limit(), request.offset());
    final List<GlossaryTerm> seedTerms =
        ontologyTerms(daoCollection.ontologyDAO().listAssetTerms(parameters));
    return buildOntologyDataGraph(request, subjectContext, parameters, seedTerms);
  }

  private OntologyDataGraph buildOntologyDataGraph(
      OntologyDataGraphRequest request,
      SubjectContext subjectContext,
      OntologyQueryParameters parameters,
      List<GlossaryTerm> seedTerms) {
    final List<OntologyRelationRow> relations = ontologyRelations(seedTerms, parameters, request);
    final List<GlossaryTerm> terms = ontologyTermsWithContext(seedTerms, relations, request);
    final Map<String, GlossaryTermAssetBucket> assets =
        ontologyAssetBuckets(terms, request.assetPreviewSize(), subjectContext);
    final List<OntologyAssetCluster> clusters = ontologyClusters(terms, assets);
    final int total = daoCollection.ontologyDAO().countAssetTerms(parameters);
    return new OntologyDataGraph()
        .withClusters(clusters)
        .withSeedTermIds(visibleOntologySeedTermIds(seedTerms, clusters))
        .withEdges(ontologyEdges(relations, visibleOntologyTermIds(clusters)))
        .withLineageEdges(ontologyLineageEdges(clusters, request.limits().lineageEdgeLimit()))
        .withPaging(offsetPaging(request.offset(), request.limit(), total));
  }

  public OntologySummary getOntologySummary(String parent, int limit, int offset) {
    final OntologyQueryParameters parameters = ontologyParameters(parent, limit, offset);
    final OntologyDAO ontologyDAO = daoCollection.ontologyDAO();
    final int totalTerms = ontologyDAO.countTerms(parameters);
    final int isolatedTerms = ontologyDAO.countIsolatedTerms(parameters);
    final List<GlossaryTermRelationGraphNode> preview =
        isolatedTermPreview(ontologyDAO, parameters);
    return new OntologySummary()
        .withTotalTerms(totalTerms)
        .withTotalRelations(ontologyDAO.countRelations(parameters))
        .withIsolatedTerms(isolatedTerms)
        .withConnectedPercentage(connectedPercentage(totalTerms, isolatedTerms))
        .withIsolatedPreview(preview)
        .withPaging(offsetPaging(offset, limit, isolatedTerms));
  }

  private static OntologyQueryParameters ontologyParameters(String parent, int limit, int offset) {
    final String parentHash = nullOrEmpty(parent) ? null : FullyQualifiedName.buildHash(parent);
    final String parentPattern = parentHash == null ? null : parentHash + ".%";
    return new OntologyQueryParameters(parentHash, parentPattern, limit, offset);
  }

  private static List<GlossaryTerm> ontologyTerms(List<TermAssetCountRow> rows) {
    return listOrEmpty(rows).stream()
        .map(TermAssetCountRow::termJson)
        .map(json -> JsonUtils.readValue(json, GlossaryTerm.class))
        .toList();
  }

  private List<OntologyRelationRow> ontologyRelations(
      List<GlossaryTerm> seedTerms,
      OntologyQueryParameters parameters,
      OntologyDataGraphRequest request) {
    if (nullOrEmpty(seedTerms)) {
      return List.of();
    }
    final List<String> seedIds =
        seedTerms.stream().map(GlossaryTerm::getId).map(UUID::toString).toList();
    final int resultLimit = request.limits().edgeLimit();
    final int candidateLimit = ontologyRelationCandidateLimit(resultLimit);
    final OntologyDAO ontologyDAO = daoCollection.ontologyDAO();
    return boundedOntologyRelations(
        ontologyDAO.listOntologyRelationsFrom(seedIds, parameters, candidateLimit, resultLimit),
        ontologyDAO.listOntologyRelationsTo(seedIds, parameters, candidateLimit, resultLimit),
        resultLimit);
  }

  static int ontologyRelationCandidateLimit(int resultLimit) {
    return Math.min(
        MAX_ONTOLOGY_RELATION_CANDIDATES,
        Math.max(resultLimit, resultLimit * ONTOLOGY_RELATION_CANDIDATE_MULTIPLIER));
  }

  static List<OntologyRelationRow> boundedOntologyRelations(
      List<OntologyRelationRow> outgoing, List<OntologyRelationRow> incoming, int resultLimit) {
    return Stream.concat(listOrEmpty(outgoing).stream(), listOrEmpty(incoming).stream())
        .distinct()
        .sorted(
            Comparator.comparing(OntologyRelationRow::fromId)
                .thenComparing(OntologyRelationRow::toId)
                .thenComparingInt(OntologyRelationRow::relation))
        .limit(resultLimit)
        .toList();
  }

  private List<GlossaryTerm> ontologyTermsWithContext(
      List<GlossaryTerm> seedTerms,
      List<OntologyRelationRow> relations,
      OntologyDataGraphRequest request) {
    final List<UUID> contextIds =
        connectedOntologyTermIds(seedTerms, relations, request.limits().connectedTermLimit());
    if (nullOrEmpty(contextIds)) {
      return List.copyOf(listOrEmpty(seedTerms));
    }
    final List<GlossaryTerm> contextTerms =
        get(
            null,
            contextIds,
            getFields("id,name,displayName,fullyQualifiedName"),
            Include.NON_DELETED);
    final Map<UUID, GlossaryTerm> contextById =
        contextTerms.stream().collect(Collectors.toMap(GlossaryTerm::getId, term -> term));
    return Stream.concat(
            seedTerms.stream(), contextIds.stream().map(contextById::get).filter(Objects::nonNull))
        .toList();
  }

  static List<UUID> connectedOntologyTermIds(
      List<GlossaryTerm> seedTerms, List<OntologyRelationRow> relations, int limit) {
    final Set<UUID> seedIds =
        listOrEmpty(seedTerms).stream().map(GlossaryTerm::getId).collect(Collectors.toSet());
    return listOrEmpty(relations).stream()
        .flatMap(
            relation ->
                Stream.of(UUID.fromString(relation.fromId()), UUID.fromString(relation.toId())))
        .filter(id -> !seedIds.contains(id))
        .distinct()
        .limit(limit)
        .toList();
  }

  private Map<String, GlossaryTermAssetBucket> ontologyAssetBuckets(
      List<GlossaryTerm> terms, int previewSize, SubjectContext subjectContext) {
    if (inheritedFieldEntitySearch == null) {
      return Map.of();
    }
    return inheritedFieldEntitySearch
        .getAssetBucketsForTerms(
            terms.stream().map(GlossaryTerm::getFullyQualifiedName).toList(),
            previewSize,
            subjectContext)
        .stream()
        .collect(
            Collectors.toMap(GlossaryTermAssetBucket::termFullyQualifiedName, bucket -> bucket));
  }

  static List<OntologyAssetCluster> ontologyClusters(
      List<GlossaryTerm> terms, Map<String, GlossaryTermAssetBucket> assets) {
    final List<OntologyAssetCluster> clusters = new ArrayList<>();
    for (GlossaryTerm term : terms) {
      final GlossaryTermAssetBucket bucket = assets.get(term.getFullyQualifiedName());
      if (bucket != null && bucket.assetCount() > 0) {
        clusters.add(ontologyCluster(term, bucket));
      }
    }
    return List.copyOf(clusters);
  }

  private static OntologyAssetCluster ontologyCluster(
      GlossaryTerm term, GlossaryTermAssetBucket bucket) {
    return new OntologyAssetCluster()
        .withTerm(toOntologyGraphNode(term))
        .withAssetCount(bucket.assetCount())
        .withAssets(bucket.assets());
  }

  static List<GlossaryTerm> visibleOntologyTerms(
      List<GlossaryTerm> terms, List<OntologyAssetCluster> clusters) {
    final Set<UUID> visibleIds =
        clusters.stream().map(cluster -> cluster.getTerm().getId()).collect(Collectors.toSet());
    return terms.stream().filter(term -> visibleIds.contains(term.getId())).toList();
  }

  static List<UUID> visibleOntologySeedTermIds(
      List<GlossaryTerm> seedTerms, List<OntologyAssetCluster> clusters) {
    final Set<UUID> visibleIds = visibleOntologyTermIds(clusters);
    return listOrEmpty(seedTerms).stream()
        .map(GlossaryTerm::getId)
        .filter(visibleIds::contains)
        .toList();
  }

  private static Set<UUID> visibleOntologyTermIds(List<OntologyAssetCluster> clusters) {
    return clusters.stream()
        .map(OntologyAssetCluster::getTerm)
        .map(GlossaryTermRelationGraphNode::getId)
        .collect(Collectors.toSet());
  }

  private List<GlossaryTermRelationGraphEdge> ontologyEdges(
      List<OntologyRelationRow> relations, Set<UUID> visibleIds) {
    final Map<String, RelationshipType> relationshipTypes = relationshipTypesByName();
    return listOrEmpty(relations).stream()
        .filter(relation -> isVisibleOntologyRelation(relation, visibleIds))
        .map(relation -> toOntologyEdge(relation, relationshipTypes))
        .flatMap(Optional::stream)
        .toList();
  }

  private Map<String, RelationshipType> relationshipTypesByName() {
    return relationshipTypeResolver.list().stream()
        .collect(
            Collectors.toMap(
                RelationshipType::getName,
                relationshipType -> relationshipType,
                (first, ignored) -> first));
  }

  private static boolean isVisibleOntologyRelation(
      OntologyRelationRow relation, Set<UUID> visibleIds) {
    return visibleIds.contains(UUID.fromString(relation.fromId()))
        && visibleIds.contains(UUID.fromString(relation.toId()));
  }

  private Optional<GlossaryTermRelationGraphEdge> toOntologyEdge(
      OntologyRelationRow relation, Map<String, RelationshipType> relationshipTypes) {
    return relation.relation() == Relationship.CONTAINS.ordinal()
        ? Optional.of(toOntologyParentEdge(relation))
        : toOntologySemanticEdge(relation, relationshipTypes);
  }

  private Optional<GlossaryTermRelationGraphEdge> toOntologySemanticEdge(
      OntologyRelationRow relation, Map<String, RelationshipType> relationshipTypes) {
    final TermRelationMetadata metadata = termRelationMetadataCodec.decode(relation.json());
    final RelationshipType relationshipType = relationshipTypes.get(metadata.getRelationType());
    if (relationshipType == null) {
      LOG.warn(
          "Skipping ontology relation {} -> {} because type '{}' is not registered",
          relation.fromId(),
          relation.toId(),
          metadata.getRelationType());
    }
    final boolean recordsAuthoredType = metadata.getAuthoredRelationType() != null;
    return toOntologySemanticEdge(
        relation,
        metadata,
        relationshipType,
        !recordsAuthoredType && hasInversePartner(metadata, relationshipTypes));
  }

  /**
   * Whether the stored type takes part in a live inverse pair, in either direction. Canonical
   * storage flips the type to its inverse when it swaps endpoints, so a paired type already reads
   * correctly as stored. The either-direction check also covers a one-way declaration, where the
   * stored type declares no inverse but another type declares it as theirs: that row may already
   * be the flipped form, and flipping it back would break the relation that authored it.
   */
  static boolean hasInversePartner(
      TermRelationMetadata metadata, Map<String, RelationshipType> relationshipTypes) {
    final RelationshipType storedType = relationshipTypes.get(metadata.getRelationType());
    final boolean declaresLiveInverse =
        storedType != null
            && storedType.getInverse() != null
            && relationshipTypes.containsKey(storedType.getInverse().getName());
    final boolean declaredAsInverse =
        relationshipTypes.values().stream()
            .anyMatch(
                type ->
                    type.getInverse() != null
                        && metadata.getRelationType().equals(type.getInverse().getName()));
    return declaresLiveInverse || declaredAsInverse;
  }

  static Optional<GlossaryTermRelationGraphEdge> toOntologySemanticEdge(
      OntologyRelationRow relation,
      TermRelationMetadata metadata,
      RelationshipType relationshipType,
      boolean hasInversePartner) {
    return relationshipType == null
        ? Optional.empty()
        : Optional.of(semanticEdge(relation, metadata, relationshipType, hasInversePartner));
  }

  // Canonical storage sorts endpoints and flips the type to its inverse when it swaps them. A
  // directed type without an inverse partner keeps its authored type, so a swapped row would
  // render backwards; metadata still carries the authored source, restore that direction.
  // Whether storage flipped the type is recorded as authoredRelationType, so later inverse
  // edits cannot reverse an existing edge either way. Rows written before that was recorded
  // fall back to the live inverse configuration. Symmetric types read correctly as stored.
  private static GlossaryTermRelationGraphEdge semanticEdge(
      OntologyRelationRow relation,
      TermRelationMetadata metadata,
      RelationshipType relationshipType,
      boolean hasInversePartner) {
    final UUID storedFrom = UUID.fromString(relation.fromId());
    final UUID storedTo = UUID.fromString(relation.toId());
    final boolean swapped =
        swappedWithoutInverse(storedTo, metadata, relationshipType, hasInversePartner);
    return new GlossaryTermRelationGraphEdge()
        .withId(Objects.requireNonNullElseGet(metadata.getId(), () -> ontologyEdgeId(relation)))
        .withFrom(swapped ? storedTo : storedFrom)
        .withTo(swapped ? storedFrom : storedTo)
        .withRelationType(metadata.getRelationType())
        .withRelationshipType(relationshipType.getEntityReference())
        .withProvenance(metadata.getProvenance())
        .withStatus(metadata.getStatus())
        .withCreatedBy(metadata.getCreatedBy())
        .withCreatedAt(metadata.getCreatedAt());
  }

  private static boolean swappedWithoutInverse(
      UUID storedTo,
      TermRelationMetadata metadata,
      RelationshipType relationshipType,
      boolean hasInversePartner) {
    return storedTo.equals(metadata.getSourceTermId())
        && storageKeptAuthoredType(metadata, relationshipType, hasInversePartner);
  }

  private static boolean storageKeptAuthoredType(
      final TermRelationMetadata metadata,
      final RelationshipType relationshipType,
      final boolean hasInversePartner) {
    final boolean selfInverse =
        relationshipType.getInverse() != null
            && relationshipType.getName().equals(relationshipType.getInverse().getName());
    return metadata.getAuthoredRelationType() != null
        ? !selfInverse && metadata.getAuthoredRelationType().equals(metadata.getRelationType())
        : !hasInversePartner;
  }

  static GlossaryTermRelationGraphEdge toOntologyParentEdge(OntologyRelationRow relation) {
    return new GlossaryTermRelationGraphEdge()
        .withId(ontologyEdgeId(relation))
        .withFrom(UUID.fromString(relation.fromId()))
        .withTo(UUID.fromString(relation.toId()))
        .withRelationType(PARENT_OF_RELATION_TYPE)
        .withProvenance(RelationProvenance.MANUAL)
        .withStatus(EntityStatus.APPROVED);
  }

  private static UUID ontologyEdgeId(OntologyRelationRow relation) {
    final String seed =
        ONTOLOGY_EDGE_ID_NAMESPACE
            + relation.relation()
            + ':'
            + relation.fromId()
            + ':'
            + relation.toId();
    return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));
  }

  private List<Edge> ontologyLineageEdges(
      List<OntologyAssetCluster> clusters, int lineageEdgeLimit) {
    final List<String> assetIds = ontologyAssetIds(clusters);
    if (nullOrEmpty(assetIds)) {
      return List.of();
    }
    final int candidateLimit = ontologyRelationCandidateLimit(lineageEdgeLimit);
    final List<OntologyLineageRow> rows =
        daoCollection
            .ontologyDAO()
            .listLineageEdges(
                assetIds, Relationship.UPSTREAM.ordinal(), candidateLimit, lineageEdgeLimit);
    return toOntologyLineageEdges(rows);
  }

  static List<String> ontologyAssetIds(List<OntologyAssetCluster> clusters) {
    return clusters.stream()
        .flatMap(cluster -> cluster.getAssets().stream())
        .map(EntityReference::getId)
        .map(UUID::toString)
        .distinct()
        .toList();
  }

  static List<Edge> toOntologyLineageEdges(List<OntologyLineageRow> rows) {
    return rows.stream()
        .map(
            row ->
                new Edge()
                    .withFromEntity(UUID.fromString(row.fromId()))
                    .withToEntity(UUID.fromString(row.toId())))
        .toList();
  }

  public record OntologyDataGraphLimits(
      int connectedTermLimit, int edgeLimit, int lineageEdgeLimit) {}

  public record OntologyDataGraphRequest(
      String parent, int limit, int offset, int assetPreviewSize, OntologyDataGraphLimits limits) {}

  private static List<GlossaryTermRelationGraphNode> isolatedTermPreview(
      OntologyDAO ontologyDAO, OntologyQueryParameters parameters) {
    return ontologyDAO.listIsolatedTerms(parameters).stream()
        .map(json -> JsonUtils.readValue(json, GlossaryTerm.class))
        .map(GlossaryTermRepository::toOntologyGraphNode)
        .toList();
  }

  private static GlossaryTermRelationGraphNode toOntologyGraphNode(GlossaryTerm term) {
    return new GlossaryTermRelationGraphNode()
        .withId(term.getId())
        .withName(term.getName())
        .withFullyQualifiedName(term.getFullyQualifiedName())
        .withDisplayName(term.getDisplayName());
  }

  private static double connectedPercentage(int totalTerms, int isolatedTerms) {
    if (totalTerms == 0) {
      return 0;
    }
    final double connected = (totalTerms - isolatedTerms) * 100.0 / totalTerms;
    return Math.round(connected * 10.0) / 10.0;
  }

  private static Paging offsetPaging(int offset, int limit, int total) {
    return new Paging().withOffset(offset).withLimit(limit).withTotal(total);
  }

  public List<RelationshipTypeUsage> getRelationTypeUsageCounts() {
    return daoCollection
        .relationshipDAO()
        .countByRelationType(entityType, entityType, Relationship.RELATED_TO.ordinal());
  }

  @Override
  public void setFields(GlossaryTerm entity, Fields fields, RelationIncludes relationIncludes) {
    entity.withParent(getParent(entity)).withGlossary(getGlossary(entity));
    entity.setRelatedTerms(
        fields.contains("relatedTerms") ? getRelatedTerms(entity) : entity.getRelatedTerms());
    entity.withUsageCount(
        fields.contains("usageCount") ? getUsageCount(entity) : entity.getUsageCount());
    entity.withChildrenCount(
        fields.contains("childrenCount") ? getChildrenCount(entity) : entity.getChildrenCount());
    fetchAndSetEffectiveProperties(List.of(entity), fields);
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<GlossaryTerm> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }
    // Resolve parent/glossary references in batch to avoid per-entity relationship lookups.
    populateParentAndGlossaryReferencesInBulk(entities);

    fetchAndSetFields(entities, fields);
    setInheritedFields(entities, fields);
    entities.forEach(entity -> clearFieldsInternal(entity, fields));
  }

  private void populateParentAndGlossaryReferencesInBulk(List<GlossaryTerm> entities) {
    Map<UUID, GlossaryTerm> termById =
        entities.stream()
            .filter(term -> term.getId() != null)
            .collect(Collectors.toMap(GlossaryTerm::getId, term -> term, (a, b) -> a));
    if (termById.isEmpty()) {
      return;
    }

    List<String> termIds = termById.keySet().stream().map(UUID::toString).toList();
    List<CollectionDAO.EntityRelationshipObject> containsRecords =
        daoCollection
            .relationshipDAO()
            .findFromBatch(termIds, Relationship.CONTAINS.ordinal(), Include.ALL);
    List<CollectionDAO.EntityRelationshipObject> hasGlossaryRecords =
        daoCollection
            .relationshipDAO()
            .findFromBatch(termIds, Relationship.HAS.ordinal(), GLOSSARY, Include.ALL);

    Set<UUID> parentIds = new HashSet<>();
    Set<UUID> glossaryIds = new HashSet<>();
    for (CollectionDAO.EntityRelationshipObject record : containsRecords) {
      if (GLOSSARY_TERM.equals(record.getFromEntity())) {
        parentIds.add(UUID.fromString(record.getFromId()));
      } else if (GLOSSARY.equals(record.getFromEntity())) {
        glossaryIds.add(UUID.fromString(record.getFromId()));
      }
    }
    for (CollectionDAO.EntityRelationshipObject record : hasGlossaryRecords) {
      glossaryIds.add(UUID.fromString(record.getFromId()));
    }

    Map<String, EntityReference> parentRefById =
        Entity.getEntityReferencesByIds(GLOSSARY_TERM, new ArrayList<>(parentIds), Include.ALL)
            .stream()
            .collect(Collectors.toMap(ref -> ref.getId().toString(), ref -> ref));
    Map<String, EntityReference> glossaryRefById =
        Entity.getEntityReferencesByIds(GLOSSARY, new ArrayList<>(glossaryIds), Include.ALL)
            .stream()
            .collect(Collectors.toMap(ref -> ref.getId().toString(), ref -> ref));

    Map<UUID, EntityReference> parentByTermId = new HashMap<>();
    Map<UUID, EntityReference> glossaryFromContainsByTermId = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : containsRecords) {
      UUID termId = UUID.fromString(record.getToId());
      if (GLOSSARY_TERM.equals(record.getFromEntity())) {
        EntityReference parentRef = parentRefById.get(record.getFromId());
        if (parentRef != null) {
          parentByTermId.put(termId, parentRef);
        }
      } else if (GLOSSARY.equals(record.getFromEntity())) {
        EntityReference glossaryRef = glossaryRefById.get(record.getFromId());
        if (glossaryRef != null) {
          glossaryFromContainsByTermId.put(termId, glossaryRef);
        }
      }
    }

    Map<UUID, EntityReference> glossaryFromHasByTermId = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : hasGlossaryRecords) {
      UUID termId = UUID.fromString(record.getToId());
      EntityReference glossaryRef = glossaryRefById.get(record.getFromId());
      if (glossaryRef != null) {
        glossaryFromHasByTermId.put(termId, glossaryRef);
      }
    }

    for (GlossaryTerm term : entities) {
      if (term.getId() == null) {
        continue;
      }

      if (term.getParent() == null) {
        EntityReference parentRef = parentByTermId.get(term.getId());
        if (parentRef != null) {
          term.setParent(parentRef);
        }
      }

      if (term.getGlossary() == null) {
        boolean hasParent = term.getParent() != null;
        EntityReference glossaryRef =
            hasParent
                ? glossaryFromHasByTermId.getOrDefault(
                    term.getId(), glossaryFromContainsByTermId.get(term.getId()))
                : glossaryFromContainsByTermId.getOrDefault(
                    term.getId(), glossaryFromHasByTermId.get(term.getId()));
        if (glossaryRef != null) {
          term.setGlossary(glossaryRef);
        }
      }
    }
  }

  @Override
  public void clearFields(GlossaryTerm entity, Fields fields) {
    entity.setRelatedTerms(fields.contains("relatedTerms") ? entity.getRelatedTerms() : null);
    entity.withUsageCount(fields.contains("usageCount") ? entity.getUsageCount() : null);
    entity.withChildrenCount(fields.contains("childrenCount") ? entity.getChildrenCount() : null);
    entity.setPropertyDefinitions(
        fields.contains("propertyDefinitions") ? entity.getPropertyDefinitions() : null);
    entity.setPropertyValues(fields.contains("propertyValues") ? entity.getPropertyValues() : null);
    entity.setEffectiveProperties(
        fields.contains("effectiveProperties") ? entity.getEffectiveProperties() : null);
  }

  @Override
  public void setInheritedFields(GlossaryTerm glossaryTerm, Fields fields) {
    super.setInheritedFields(glossaryTerm, fields);
  }

  @Override
  public void setInheritedFields(List<GlossaryTerm> glossaryTerms, Fields fields) {
    super.setInheritedFields(glossaryTerms, fields);
  }

  @Override
  protected String getInheritableFields() {
    return "owners,domains,reviewers";
  }

  @Override
  public List<PropagationDescriptor> getSearchPropagationDescriptors() {
    List<PropagationDescriptor> descriptors =
        new ArrayList<>(super.getSearchPropagationDescriptors());
    descriptors.add(
        new PropagationDescriptor(
            FIELD_REVIEWERS, PropagationDescriptor.PropagationType.ENTITY_REFERENCE_LIST, null));
    // Term labels on assets carry a copy of the term's style; propagateToRelatedEntities refreshes
    // it.
    descriptors.add(
        new PropagationDescriptor(
            Entity.FIELD_STYLE, PropagationDescriptor.PropagationType.EXTERNAL_HANDLER, null));
    if (SettingsCache.isGlossaryTagPropagationEnabled()) {
      descriptors.add(
          new PropagationDescriptor(
              FIELD_TAGS, PropagationDescriptor.PropagationType.TAG_LABEL_LIST, null));
    }
    return descriptors;
  }

  @Override
  protected boolean requiresParentForInheritance(GlossaryTerm glossaryTerm, Fields fields) {
    boolean needsOwners = fields.contains(FIELD_OWNERS) && nullOrEmpty(glossaryTerm.getOwners());
    boolean needsDomains = fields.contains(FIELD_DOMAINS) && nullOrEmpty(glossaryTerm.getDomains());
    boolean needsReviewers = fields.contains(FIELD_REVIEWERS);
    return needsOwners || needsDomains || needsReviewers;
  }

  @Override
  protected void applyInheritance(
      GlossaryTerm glossaryTerm, Fields fields, EntityInterface<?> parent) {
    inheritOwners(glossaryTerm, fields, parent);
    inheritDomains(glossaryTerm, fields, parent);
    inheritReviewers(glossaryTerm, fields, parent);
  }

  private Integer getUsageCount(GlossaryTerm term) {
    return daoCollection
        .tagUsageDAO()
        .getTagCount(TagSource.GLOSSARY.ordinal(), term.getFullyQualifiedName());
  }

  private Integer getChildrenCount(GlossaryTerm term) {
    // Count all nested terms using FQN prefix matching for efficiency
    return daoCollection.glossaryTermDAO().countNestedTerms(term.getFullyQualifiedName());
  }

  private List<TermRelation> getRelatedTerms(GlossaryTerm entity) {
    List<TermRelation> relations = new ArrayList<>();
    List<EntityRelationshipRecord> fromRecords =
        findFromRecords(entity.getId(), GLOSSARY_TERM, Relationship.RELATED_TO, GLOSSARY_TERM);
    List<EntityRelationshipRecord> toRecords =
        findToRecords(entity.getId(), GLOSSARY_TERM, Relationship.RELATED_TO, GLOSSARY_TERM);

    // entity is TO side: json reflects the FROM entity's relation type, apply inverse to get
    // entity's perspective
    for (EntityRelationshipRecord record : fromRecords) {
      TermRelation rel = buildTermRelation(record);
      applyInverse(rel);
      relations.add(rel);
    }
    // entity is FROM side: json reflects entity's relation type directly, use as-is
    for (EntityRelationshipRecord record : toRecords) {
      relations.add(buildTermRelation(record));
    }
    relations.sort(TERM_RELATION_ORDER);
    return relations;
  }

  private TermRelation buildTermRelation(EntityRelationshipRecord record) {
    EntityReference termRef = Entity.getEntityReferenceById(GLOSSARY_TERM, record.getId(), ALL);
    TermRelationMetadata metadata = termRelationMetadataCodec.decode(record.getJson());
    RelationshipType relationshipType =
        relationshipTypeResolver.require(metadata.getRelationType());
    return new TermRelation()
        .withId(metadata.getId())
        .withTerm(termRef)
        .withRelationType(metadata.getRelationType())
        .withRelationshipType(relationshipType.getEntityReference())
        .withProvenance(metadata.getProvenance())
        .withStatus(metadata.getStatus())
        .withCreatedBy(metadata.getCreatedBy())
        .withCreatedAt(metadata.getCreatedAt());
  }

  private void applyInverse(TermRelation relation) {
    relationshipTypeResolver
        .inverseOf(relationshipTypeResolver.require(relation.getRelationType()))
        .ifPresent(
            inverse -> {
              relation.setRelationType(inverse.getName());
              relation.setRelationshipType(inverse.getEntityReference());
            });
  }

  private void populateTermRelations(
      UUID sourceTermId, List<TermRelation> termRelations, String updatedBy, boolean update) {
    final List<StoredRelation> stored =
        update && termRelations.stream().anyMatch(GlossaryTermRepository::omitsMetadata)
            ? storedRelations(sourceTermId)
            : List.of();
    for (TermRelation termRelation : termRelations) {
      populateTermRelation(sourceTermId, termRelation, updatedBy, stored);
    }
  }

  private static boolean omitsMetadata(TermRelation relation) {
    return relation.getId() != null
        && (relation.getStatus() == null || relation.getProvenance() == null);
  }

  // An update that omits status or provenance on an existing relation keeps the stored
  // values; defaulting them here would reset an approved relation before the restore
  // in updateRelatedTerms ever sees it. Only an update carrying the stored relation
  // id towards the same term under a compatible type qualifies.
  private void keepStoredMetadata(
      TermRelation relation, EntityReference term, List<StoredRelation> stored) {
    if (!omitsMetadata(relation)) {
      return;
    }
    stored.stream()
        .filter(row -> row.otherTermId().equals(term.getId()))
        .filter(row -> relation.getId().equals(row.metadata().getId()))
        .filter(row -> presentsAs(row.metadata(), relation))
        .findFirst()
        .ifPresent(
            row -> {
              if (relation.getStatus() == null) {
                relation.setStatus(row.metadata().getStatus());
              }
              if (relation.getProvenance() == null) {
                relation.setProvenance(row.metadata().getProvenance());
              }
            });
  }

  private void populateTermRelation(
      UUID sourceTermId, TermRelation termRelation, String updatedBy, List<StoredRelation> stored) {
    EntityReference term = Entity.getEntityReference(termRelation.getTerm(), Include.NON_DELETED);
    keepStoredMetadata(termRelation, term, stored);
    String relationTypeName = relationTypeOrDefault(termRelation);
    RelationshipType relationshipType = relationshipTypeResolver.require(relationTypeName);
    TermRelationMetadata metadata =
        termRelationMetadataCodec.create(
            metadata(termRelation, relationTypeName),
            relationshipType,
            new TermRelationMetadataCodec.AuthoredRelation(
                relationTypeName, sourceTermId, updatedBy, System.currentTimeMillis()));
    applyMetadata(termRelation, term, relationshipType, metadata);
  }

  private static TermRelationMetadata metadata(TermRelation termRelation, String relationTypeName) {
    return new TermRelationMetadata()
        .withId(termRelation.getId())
        .withRelationType(relationTypeName)
        .withProvenance(termRelation.getProvenance())
        .withStatus(termRelation.getStatus())
        .withCreatedBy(termRelation.getCreatedBy())
        .withCreatedAt(termRelation.getCreatedAt());
  }

  private static void applyMetadata(
      TermRelation termRelation,
      EntityReference term,
      RelationshipType relationshipType,
      TermRelationMetadata metadata) {
    termRelation.setId(metadata.getId());
    termRelation.setTerm(term);
    termRelation.setRelationType(metadata.getRelationType());
    termRelation.setRelationshipType(relationshipType.getEntityReference());
    termRelation.setProvenance(metadata.getProvenance());
    termRelation.setStatus(metadata.getStatus());
    termRelation.setCreatedBy(metadata.getCreatedBy());
    termRelation.setCreatedAt(metadata.getCreatedAt());
  }

  @Override
  public void prepare(GlossaryTerm entity, boolean update) {
    // Validate parent term
    GlossaryTerm parentTerm =
        entity.getParent() != null
            ? Entity.getEntity(
                entity.getParent().withType(GLOSSARY_TERM), "owners,reviewers", Include.NON_DELETED)
            : null;
    if (parentTerm != null) {
      entity.setParent(parentTerm.getEntityReference());
    }
    // Validate glossary
    Glossary glossary = Entity.getEntity(entity.getGlossary(), "reviewers", Include.NON_DELETED);
    entity.setGlossary(glossary.getEntityReference());
    requireParentInGlossary(entity, parentTerm, glossary, update);
    validateHierarchy(entity);
    propertyGuard.checkOnPrepare(entity, update);
    // Validate related terms
    populateTermRelations(
        relationSourceId(entity, parentTerm, glossary, update),
        listOrEmpty(entity.getRelatedTerms()),
        entity.getUpdatedBy(),
        update);

    if (!update) {
      checkDuplicateTerms(entity);
      keepAutomationToBots(entity);
    }

    // A PUT update is found by its fully qualified name, which is otherwise built after prepare.
    setFullyQualifiedName(entity);
    IntakeFormValidator.validate(entity, Entity.GLOSSARY_TERM, update);
  }

  /**
   * A term's fully qualified name is built from its parent, so the parent must be in the term's
   * glossary. Checked when a term is created or a write sets its parent or glossary; a term already
   * stored under a parent from another glossary stays editable.
   */
  private void requireParentInGlossary(
      GlossaryTerm term, GlossaryTerm parentTerm, Glossary glossary, boolean update) {
    boolean otherGlossary =
        parentTerm != null && !parentTerm.getGlossary().getId().equals(term.getGlossary().getId());
    if (otherGlossary && (!update || placementChanges(term, parentTerm, glossary))) {
      throw new IllegalArgumentException(
          "Parent term %s is in glossary %s, not in the term's glossary %s"
              .formatted(
                  parentTerm.getFullyQualifiedName(),
                  parentTerm.getGlossary().getFullyQualifiedName(),
                  term.getGlossary().getFullyQualifiedName()));
    }
  }

  // A PUT is prepared with a fresh id, so an update that omits relation metadata
  // resolves the stored term first; looking under the fresh id finds no stored
  // relations, and the omitted values would reset to the prepare-time defaults.
  private static UUID relationSourceId(
      GlossaryTerm entity, GlossaryTerm parentTerm, Glossary glossary, boolean update) {
    final boolean resolveStored =
        update
            && listOrEmpty(entity.getRelatedTerms()).stream()
                .anyMatch(GlossaryTermRepository::omitsMetadata);
    final GlossaryTerm stored = resolveStored ? storedTerm(entity, parentTerm, glossary) : null;
    return stored == null ? entity.getId() : stored.getId();
  }

  // Whether the write gives the stored term a different parent or glossary; a term with no stored
  // row is being created.
  private static boolean placementChanges(
      GlossaryTerm term, GlossaryTerm parentTerm, Glossary glossary) {
    GlossaryTerm stored = storedTerm(term, parentTerm, glossary);
    return stored == null
        || !Objects.equals(refId(stored.getParent()), refId(term.getParent()))
        || !Objects.equals(refId(stored.getGlossary()), refId(term.getGlossary()));
  }

  // The name a stored term is filed under starts at its parent, or at its glossary for a
  // parentless term. A parent without a name gives no base rather than the glossary root,
  // which would look up a different, root-level term with the same name.
  static String storedTermBaseFqn(GlossaryTerm term, GlossaryTerm parentTerm, Glossary glossary) {
    String baseFqn = parentTerm == null ? null : parentTerm.getFullyQualifiedName();
    if (parentTerm == null && baseFqn == null) {
      baseFqn = glossary == null ? null : glossary.getFullyQualifiedName();
    }
    if (parentTerm == null && baseFqn == null && term.getGlossary() != null) {
      baseFqn = term.getGlossary().getFullyQualifiedName();
    }
    return baseFqn;
  }

  // A PUT is prepared with a fresh id, so the stored term is also looked up by the name the write
  // files it under.
  private static GlossaryTerm storedTerm(
      GlossaryTerm term, GlossaryTerm parentTerm, Glossary glossary) {
    GlossaryTerm stored =
        term.getId() == null
            ? null
            : Entity.getEntityOrNull(GLOSSARY_TERM, term.getId(), "parent", Include.ALL);
    if (stored == null) {
      final String baseFqn = storedTermBaseFqn(term, parentTerm, glossary);
      GlossaryTerm named =
          baseFqn == null
              ? null
              : Entity.findEntityByNameOrNull(
                  GLOSSARY_TERM, FullyQualifiedName.add(baseFqn, term.getName()), Include.ALL);
      stored =
          named == null
              ? null
              : Entity.getEntityOrNull(GLOSSARY_TERM, named.getId(), "parent", Include.ALL);
    }
    return stored;
  }

  private static UUID refId(EntityReference ref) {
    return ref == null ? null : ref.getId();
  }

  /**
   * An automation's term is a proposal that the approval workflow always sends to people, so only an
   * automation, which writes as a bot, may say it provides a term; a person's request for it gets a
   * person's term.
   */
  private static void keepAutomationToBots(GlossaryTerm entity) {
    if (isProvidedByAutomation(entity) && !isWrittenByBot(entity.getUpdatedBy())) {
      entity.setProvider(ProviderType.USER);
    }
  }

  private static boolean isWrittenByBot(String userName) {
    User writer =
        userName == null
            ? null
            : Entity.findByNameOrNull(Entity.USER, userName, Include.NON_DELETED);
    return writer != null && Boolean.TRUE.equals(writer.getIsBot());
  }

  /** For an importer that has not looked the term up: finds the stored one by its name. */
  public void validateForDryRun(
      GlossaryTerm entity, Map<String, GlossaryTerm> dryRunCreatedEntities) {
    if (entity.getParent() != null) {
      final GlossaryTerm stored = findByNameInGlossary(entity);
      validateForDryRun(
          entity, stored == null ? null : stored.getFullyQualifiedName(), dryRunCreatedEntities);
    }
  }

  /**
   * Performs validation during CSV import (both dry-run and actual import).
   * Checks for circular self-references and move-to-child scenarios to prevent import issues.
   * This validation runs before entity creation/update to catch logical errors early.
   */
  public void validateForDryRun(
      GlossaryTerm entity, String storedFqn, Map<String, GlossaryTerm> dryRunCreatedEntities) {
    if (entity.getParent() == null) {
      return;
    }

    // Check if term name matches parent name (catches CSV import circular reference)
    // Example: parent name = "term1", term name = "term1" indicates self-reference
    if (entity.getName() != null
        && entity.getParent().getName() != null
        && entity.getName().equals(entity.getParent().getName())) {
      throw new IllegalArgumentException(
          String.format(
              "Invalid hierarchy: Term '%s' cannot be its own parent",
              entity.getParent().getFullyQualifiedName()));
    }

    // Check for move-to-child scenario: does an existing term with the same name
    // exist that would be moved under its own descendant?
    String newParentFqn = entity.getParent().getFullyQualifiedName();

    // First, check in-memory dryRunCreatedEntities for terms created earlier in this batch
    // This avoids redundant DB calls for large batch imports
    GlossaryTerm existingTerm = findTermByNameInBatch(entity, dryRunCreatedEntities);
    String existingFqn = existingTerm == null ? storedFqn : existingTerm.getFullyQualifiedName();
    // If the new parent's FQN starts with the existing term's FQN,
    // then we're trying to move the term under its own descendant
    if (existingFqn != null && FullyQualifiedName.isParent(newParentFqn, existingFqn)) {
      throw new IllegalArgumentException(invalidGlossaryTermMove(existingFqn, newParentFqn));
    }
  }

  /** Find a term with the same name in the current batch (dryRunCreatedEntities). */
  private GlossaryTerm findTermByNameInBatch(
      GlossaryTerm entity, Map<String, GlossaryTerm> dryRunCreatedEntities) {
    if (dryRunCreatedEntities == null || dryRunCreatedEntities.isEmpty()) {
      return null;
    }
    String glossaryFqn = entity.getGlossary().getFullyQualifiedName();
    String termName = entity.getName().toLowerCase();

    // Search through batch for a term with the same name in the same glossary
    for (GlossaryTerm batchTerm : dryRunCreatedEntities.values()) {
      if (batchTerm.getGlossary() != null
          && batchTerm.getGlossary().getFullyQualifiedName() != null
          && batchTerm.getGlossary().getFullyQualifiedName().equals(glossaryFqn)
          && batchTerm.getName() != null
          && batchTerm.getName().toLowerCase().equals(termName)) {
        return batchTerm;
      }
    }
    return null;
  }

  /**
   * A term whose parent term or glossary has reviewers starts in Draft until they approve it, and so
   * does a term an automation provides, such as one an AI agent derived from a memory, until a
   * person accepts it. Otherwise there is nothing to approve and it starts Approved, unless a
   * lifecycle playbook owns its stage and onboards it from Draft. Applied to every new term whatever
   * stage its request asked for, so creating a term cannot skip the review.
   */
  @Override
  protected EntityStatus initialEntityStatus(GlossaryTerm entity) {
    final boolean awaitsReview =
        isProvidedByAutomation(entity)
            || !nullOrEmpty(inheritedReviewers(entity))
            || playbookOwnsStage(entity);
    return awaitsReview ? EntityStatus.DRAFT : EntityStatus.APPROVED;
  }

  /**
   * A term an automation proposed is published only by a person's decision: a bot, or a workflow
   * writing for one, never approves it, however the approval workflow is configured.
   */
  @Override
  protected void checkStageDecision(
      GlossaryTerm current, GlossaryTerm change, String from, String to) {
    if (isApprovalOfAutomationProposal(current, from, to)
        && isWrittenByBot(change.getUpdatedBy())) {
      throw new AuthorizationException(
          String.format(
              "A person must approve glossary term '%s', which an automation proposed",
              current.getFullyQualifiedName()));
    }
  }

  private static boolean isApprovalOfAutomationProposal(
      GlossaryTerm current, String from, String to) {
    return isProvidedByAutomation(current)
        && !EntityStatus.APPROVED.value().equals(from)
        && EntityStatus.APPROVED.value().equals(to);
  }

  private static boolean isProvidedByAutomation(GlossaryTerm term) {
    return ProviderType.AUTOMATION.equals(term.getProvider());
  }

  private List<EntityReference> inheritedReviewers(GlossaryTerm term) {
    List<EntityReference> reviewers = null;
    if (term.getParent() != null) {
      GlossaryTerm parentTerm =
          Entity.getEntity(
              term.getParent().withType(GLOSSARY_TERM), "reviewers", Include.NON_DELETED);
      reviewers = parentTerm.getReviewers();
    }
    if (reviewers == null && term.getGlossary() != null) {
      Glossary glossary = Entity.getEntity(term.getGlossary(), "reviewers", Include.NON_DELETED);
      reviewers = glossary.getReviewers();
    }
    return reviewers;
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("glossary", "parent", "reviewers", "relatedTerms");
  }

  /** Runs the property rules on every patch, so an invalid edit fails at once, not at approval. */
  @Override
  protected void validatePatch(GlossaryTerm original, GlossaryTerm updated, JsonPatch patch) {
    propertyGuard.checkEdit(original, JsonUtils.deepCopy(updated, GlossaryTerm.class));
  }

  @Override
  protected void validateBeforeRestore(GlossaryTerm original, GlossaryTerm updated) {
    GlossaryTerm stored = JsonUtils.deepCopy(original, GlossaryTerm.class);
    GlossaryTerm put = JsonUtils.deepCopy(updated, GlossaryTerm.class);
    boolean byBot = isBotUser(updated.getUpdatedBy());
    put.setPropertyDefinitions(
        new ArrayList<>(
            GlossaryTermPropertyPermissions.afterPut(
                stored.getPropertyDefinitions(), put.getPropertyDefinitions(), byBot)));
    put.setPropertyValues(
        GlossaryTermPropertyPermissions.valuesAfterPut(
            stored.getPropertyValues(), put.getPropertyValues(), byBot));
    propertyGuard.checkEdit(stored, put);
  }

  private static boolean isBotUser(String userName) {
    User user = Entity.getEntityByName(Entity.USER, userName, "", Include.NON_DELETED);
    return Boolean.TRUE.equals(user.getIsBot());
  }

  /**
   * A term's reads leave out the reference values its caller may not view, in its values and in
   * the changes its change descriptions record, so the patch of such a caller runs on the term
   * without them (ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values).
   */
  @Override
  protected JsonPatch patchAsShownTo(
      final GlossaryTerm original, final JsonPatch patch, final ChangeActor actor) {
    final JsonPatch inContainers = GlossaryPropertyContainers.forTerm(original, patch);
    JsonPatch shown = inContainers;
    if (!GlossaryTermPropertyHistory.namedIds(original).isEmpty() && mayBeShownLess(actor)) {
      final Set<UUID> hidden = referencesHiddenFrom(actor, original.getId());
      shown =
          GlossaryTermPropertyViews.patchOfShown(
              original,
              inContainers,
              hidden,
              hidden.isEmpty() ? Set.of() : getSingleValuedPropertyNames(original.getId()));
    }
    return shown;
  }

  // A read shows an admin every value, so the patch of one runs on the term as stored.
  private static boolean mayBeShownLess(final ChangeActor actor) {
    return answersForWrite(actor) && !ViewPermissionFilter.isAdmin(actor);
  }

  private Set<UUID> referencesHiddenFrom(final ChangeActor actor, final UUID termId) {
    final List<EntityReference> held = getHeldReferences(termId);
    return held.isEmpty()
        ? Set.of()
        : new ViewPermissionFilter(Entity.getAuthorizer()).hiddenIds(actor, held);
  }

  /**
   * The property operations of the change the patch makes, on top of the operations the request
   * was authorized for by the locations it names.
   */
  @Override
  protected void authorizePatch(
      final GlossaryTerm original, final JsonPatch patch, final ChangeActor actor) {
    if (answersForWrite(actor)) {
      GlossaryRepository.authorizePropertyChange(
          actor,
          GLOSSARY_TERM,
          original.getId(),
          GlossaryPropertyPatchOperations.of(original, patch));
    }
  }

  @Override
  protected void authorizeWrite(
      final GlossaryTerm original,
      final GlossaryTerm updated,
      final ChangeActor actor,
      final Edit edit) {
    if (original == null) {
      GlossaryRepository.authorizeNewDefinitions(
          actor, GLOSSARY_TERM, updated, updated.getPropertyDefinitions());
    }
  }

  /** The stored row has no computed field and no empty property container. */
  @Override
  protected ObjectNode storageJsonNode(GlossaryTerm entity) {
    ObjectNode node = super.storageJsonNode(entity);
    node.remove("effectiveProperties");
    removeIfEmpty(node, "propertyDefinitions");
    removeIfEmpty(node, "propertyValues");
    return node;
  }

  private static void removeIfEmpty(ObjectNode node, String field) {
    if (node.has(field) && node.get(field).isEmpty()) {
      node.remove(field);
    }
  }

  @Override
  protected GlossaryTerm prepareForVersionHistory(GlossaryTerm entity) {
    boolean carriesEmptyOrComputed =
        entity.getEffectiveProperties() != null
            || (entity.getPropertyDefinitions() != null
                && entity.getPropertyDefinitions().isEmpty())
            || (entity.getPropertyValues() != null && entity.getPropertyValues().isEmpty());
    if (!carriesEmptyOrComputed) {
      return entity;
    }
    GlossaryTerm copy = JsonUtils.deepCopy(entity, GlossaryTerm.class);
    copy.setEffectiveProperties(null);
    copy.setPropertyDefinitions(
        nullOrEmpty(copy.getPropertyDefinitions()) ? null : copy.getPropertyDefinitions());
    copy.setPropertyValues(nullOrEmpty(copy.getPropertyValues()) ? null : copy.getPropertyValues());
    return copy;
  }

  /**
   * Whether neither the glossary nor any of its terms declares or holds a property. A row of an
   * import into such a glossary that names no property needs none of the property work.
   */
  public boolean glossaryHoldsNoProperties(final EntityReference glossary) {
    final Glossary stored =
        Entity.getEntity(GLOSSARY, glossary.getId(), "propertyDefinitions", Include.ALL);
    return nullOrEmpty(stored.getPropertyDefinitions())
        && propertyGuard.holdsNoTermProperties(stored.getFullyQualifiedName());
  }

  /**
   * A CSV row carries no definitions, so an existing term keeps what it stores. Its values are the
   * stored ones with the properties the {@code properties} cell names set on top.
   */
  public void applyPropertiesForImport(
      final GlossaryTerm row,
      final Map<String, List<String>> cell,
      final ReferenceLookup lookup,
      final ChangeActor actor) {
    final GlossaryTerm stored = storedTermForImport(row);
    final boolean moved = stored != null && !Objects.equals(parentFqn(stored), parentFqn(row));
    if (stored != null) {
      keepStoredPropertiesAndCheckMove(row, stored, moved);
    }
    if (!nullOrEmpty(cell)) {
      final Set<UUID> hidden = stored == null ? Set.of() : importerHiddenIds(actor, stored);
      final Set<String> singleValued =
          hidden.isEmpty() ? Set.of() : getSingleValuedPropertyNames(stored.getId());
      propertyGuard.applyImportedValues(
          row, stored, new Imported(cell, lookup, hidden, singleValued));
    }
    // Required values are checked on the rows that set properties: a new term, a move, or a cell
    // that changes the stored values. Re-importing an unedited export checks nothing.
    final boolean valuesChanged =
        stored == null
            || GlossaryTermPropertyPermissions.changesValues(
                stored.getPropertyValues(), row.getPropertyValues());
    if (moved || valuesChanged) {
      propertyGuard.requireValuesForImport(row);
    }
  }

  private void keepStoredPropertiesAndCheckMove(
      final GlossaryTerm row, final GlossaryTerm stored, final boolean moved) {
    row.setPropertyDefinitions(stored.getPropertyDefinitions());
    row.setPropertyValues(copyOfValues(stored.getPropertyValues()));
    if (moved) {
      propertyGuard.checkMove(
          stored, stored.getFullyQualifiedName(), row.getParent(), row.getGlossary());
    }
  }

  private Set<UUID> importerHiddenIds(final ChangeActor actor, final GlossaryTerm stored) {
    return mayBeShownLess(actor) ? referencesHiddenFrom(actor, stored.getId()) : Set.of();
  }

  private static Map<String, List<String>> copyOfValues(final Map<String, List<String>> values) {
    final Map<String, List<String>> copy = values == null ? null : new LinkedHashMap<>();
    if (values != null) {
      values.forEach((name, ids) -> copy.put(name, new ArrayList<>(ids)));
    }
    return copy;
  }

  /** The {@code properties} cell of each term to export, by term id; see the exporter's view. */
  public Map<UUID, String> propertyCellsForExport(
      final List<GlossaryTerm> terms, final String user) {
    final List<GlossaryTerm> withValues =
        terms.stream().filter(term -> !nullOrEmpty(term.getPropertyValues())).toList();
    return nullOrEmpty(withValues)
        ? Map.of()
        : new GlossaryTermPropertyExport(
                propertyGuard.references(), new ViewPermissionFilter(Entity.getAuthorizer()))
            .cells(withValues, propertyGuard.referencePropertyNames(withValues), user);
  }

  private GlossaryTerm storedTermForImport(GlossaryTerm row) {
    List<GlossaryTerm> byFqn =
        daoCollection
            .glossaryTermDAO()
            .findEntityByNames(List.of(row.getFullyQualifiedName()), Include.ALL);
    if (!byFqn.isEmpty()) {
      return byFqn.getFirst();
    }
    String json =
        daoCollection
            .glossaryTermDAO()
            .getGlossaryTermByNameAndGlossaryIgnoreCase(
                row.getGlossary().getFullyQualifiedName(), row.getName());
    return nullOrEmpty(json) ? null : JsonUtils.readValue(json, GlossaryTerm.class);
  }

  private static String parentFqn(GlossaryTerm term) {
    return term.getParent() != null
        ? term.getParent().getFullyQualifiedName()
        : FullyQualifiedName.getParentFQN(term.getFullyQualifiedName());
  }

  /** The entities the term's reference values point at, for a caller that filters them by view. */
  public Map<UUID, List<EntityReference>> getHeldReferences(Collection<UUID> termIds) {
    return propertyGuard.references().heldReferences(termIds);
  }

  public List<EntityReference> getHeldReferences(UUID termId) {
    return getHeldReferences(List.of(termId)).getOrDefault(termId, List.of());
  }

  /** The names of the properties the term may hold one value of, those it declares or inherits. */
  public Set<String> getSingleValuedPropertyNames(UUID termId) {
    return getEffectiveDefinitions(List.of(termId)).getOrDefault(termId, List.of()).stream()
        .filter(property -> !Boolean.TRUE.equals(property.getMultiValued()))
        .map(GlossaryTermProperty::getName)
        .collect(Collectors.toSet());
  }

  /** The properties each term has now, those it declares and those it inherits, by term id. */
  public Map<UUID, List<GlossaryTermProperty>> getEffectiveDefinitions(Collection<UUID> termIds) {
    final Map<UUID, List<GlossaryTermProperty>> byTerm = new HashMap<>();
    get(
            null,
            List.copyOf(termIds),
            getFields(PROPERTY_FIELDS + ",effectiveProperties"),
            Include.ALL)
        .forEach(
            term ->
                byTerm.put(
                    term.getId(),
                    listOrEmpty(term.getEffectiveProperties()).stream()
                        .map(EffectiveGlossaryTermProperty::getProperty)
                        .toList()));
    return byTerm;
  }

  public GlossaryTermPropertyImpact getPropertyImpact(UUID termId, String propertyName) {
    GlossaryTerm term = Entity.getEntity(GLOSSARY_TERM, termId, PROPERTY_FIELDS, Include.ALL);
    return propertyImpacts.impactOnTerm(term, propertyName);
  }

  @Override
  public Set<String> getRelationsReplacedByPut() {
    return withField(super.getRelationsReplacedByPut(), Entity.FIELD_RELATED_TERMS);
  }

  // The updater restores mutuallyExclusive when a PUT leaves it out.
  @Override
  public Set<String> getFieldsKeptByPut() {
    Set<String> kept = new HashSet<>(super.getFieldsKeptByPut());
    kept.add("mutuallyExclusive");
    kept.addAll(List.of("propertyDefinitions", "propertyValues"));
    return Set.copyOf(kept);
  }

  @Override
  public Set<String> getRelationsReplacedByImport() {
    return withField(super.getRelationsReplacedByImport(), Entity.FIELD_RELATED_TERMS);
  }

  private static Set<String> withField(Set<String> fields, String field) {
    Set<String> result = new HashSet<>(fields);
    result.add(field);
    return Set.copyOf(result);
  }

  @Override
  public void storeEntity(GlossaryTerm entity, boolean update) {
    if (!update) {
      // prepare() checked the new term before the transaction; the properties above it can have
      // changed since, so it is checked again under the lock that keeps them still.
      GlossaryPropertyScopeLock.ofNewTerm(entity).take(daoCollection.glossaryDAO());
      propertyGuard.checkOnPrepare(entity, false);
    }
    store(entity, update);
  }

  /** Removes the entries of {@code names} from every term below {@code fqn}, as its own write. */
  void removePropertyEntriesBelow(final String fqn, final List<String> names, final Writer writer) {
    propertyPurge.removeBelow(fqn, names, writer);
  }

  @Override
  public void storeEntities(List<GlossaryTerm> entities) {
    storeMany(entities);
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<GlossaryTerm> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(GlossaryTerm::getId).toList();
    deleteToMany(ids, Entity.GLOSSARY_TERM, Relationship.CONTAINS, Entity.GLOSSARY);
    deleteToMany(ids, Entity.GLOSSARY_TERM, Relationship.HAS, Entity.GLOSSARY);
    deleteToMany(ids, Entity.GLOSSARY_TERM, Relationship.CONTAINS, Entity.GLOSSARY_TERM);
    deleteFromMany(ids, Entity.GLOSSARY_TERM, Relationship.RELATED_TO, Entity.GLOSSARY_TERM);
    deleteToMany(ids, Entity.GLOSSARY_TERM, Relationship.RELATED_TO, Entity.GLOSSARY_TERM);
  }

  @Override
  public void storeRelationships(GlossaryTerm entity) {
    addGlossaryRelationship(entity);
    addParentRelationship(entity);
    propertyGuard.writeReferencesOnCreate(entity);
    validateRelationCardinality(entity.getId(), listOrEmpty(entity.getRelatedTerms()));
    storeTermRelations(entity);
  }

  void storeTermRelations(GlossaryTerm entity) {
    for (TermRelation termRelation : listOrEmpty(entity.getRelatedTerms())) {
      storeTermRelation(entity.getId(), termRelation, entity.getUpdatedBy());
    }
  }

  private void storeTermRelation(UUID sourceTermId, TermRelation relation, String updatedBy) {
    UUID targetTermId = relation.getTerm().getId();
    String authoredType = relationTypeOrDefault(relation);
    String storedType = computeCanonicalRelationType(sourceTermId, targetTermId, authoredType);
    RelationshipType relationshipType = relationshipTypeResolver.require(storedType);
    TermRelationMetadata metadata =
        storedMetadata(relation, relationshipType, authoredType, sourceTermId, updatedBy);
    OntologyRelationshipRow row =
        relationshipRow(sourceTermId, targetTermId, relationshipType, metadata);
    daoCollection.relationshipDAO().insertOntologyRelationship(row);
    RdfUpdater.addGlossaryTermRelation(sourceTermId, targetTermId, authoredType);
    invalidateTermRelationCache(sourceTermId, targetTermId);
  }

  /**
   * Stores a relation an update adds back. A metadata-only edit (status or provenance, same
   * presented type towards the same term) restores the stored row exactly: the presented label
   * cannot rebuild it, because a one-way inverse makes that label lossy and the relation id may
   * be absent or regenerated. Anything else is authored from the editing term as before.
   */
  private void restoreTermRelation(
      GlossaryTerm term,
      TermRelation relation,
      Map<TermRelation, TermRelationMetadata> restored,
      String updatedBy,
      Supplier<Map<String, RelationshipType>> relationshipTypes) {
    final TermRelationMetadata metadata = restored.get(relation);
    if (metadata == null) {
      storeTermRelation(term.getId(), relation, updatedBy);
    } else {
      restoreExistingRelation(term, relation, metadata, updatedBy, relationshipTypes);
    }
  }

  private void restoreExistingRelation(
      GlossaryTerm term,
      TermRelation relation,
      TermRelationMetadata metadata,
      String updatedBy,
      Supplier<Map<String, RelationshipType>> relationshipTypes) {
    final TermRelationMetadata restoredMetadata = withStoredIdentity(metadata, relation, updatedBy);
    restoreStoredRelation(
        term.getId(), relation.getTerm().getId(), restoredMetadata, relationshipTypes);
    applyRestoredIdentity(relation, restoredMetadata);
  }

  // The stored row keeps its original id and audit fields, so the relation handed back to the
  // caller must carry them too; an id-less edit otherwise returns the id prepare() generated,
  // which was never stored and 404s on the next update or delete. A legacy row without them
  // adopts the prepared values so storage and response agree.
  private static TermRelationMetadata withStoredIdentity(
      TermRelationMetadata metadata, TermRelation relation, String updatedBy) {
    // An approval by id copies these fields from the stored row without prepare(), so
    // a legacy row without them must fall back like codec create does, not throw.
    return metadata
        .withId(
            Objects.requireNonNullElseGet(
                metadata.getId(),
                () -> Objects.requireNonNullElseGet(relation.getId(), UUID::randomUUID)))
        .withCreatedBy(fallbackCreatedBy(metadata, relation, updatedBy))
        .withCreatedAt(fallbackCreatedAt(metadata, relation));
  }

  private static String fallbackCreatedBy(
      TermRelationMetadata metadata, TermRelation relation, String updatedBy) {
    return Objects.requireNonNullElseGet(
        metadata.getCreatedBy(),
        () ->
            Objects.requireNonNullElseGet(
                relation.getCreatedBy(),
                () -> Objects.requireNonNullElse(updatedBy, Entity.ADMIN_USER_NAME)));
  }

  private static Long fallbackCreatedAt(TermRelationMetadata metadata, TermRelation relation) {
    return Objects.requireNonNullElseGet(
        metadata.getCreatedAt(),
        () -> Objects.requireNonNullElseGet(relation.getCreatedAt(), System::currentTimeMillis));
  }

  private static void applyRestoredIdentity(
      TermRelation relation, TermRelationMetadata restoredMetadata) {
    relation.setId(restoredMetadata.getId());
    relation.setCreatedBy(restoredMetadata.getCreatedBy());
    relation.setCreatedAt(restoredMetadata.getCreatedAt());
    relation.setProvenance(restoredMetadata.getProvenance());
    relation.setStatus(restoredMetadata.getStatus());
  }

  private void restoreStoredRelation(
      UUID termId,
      UUID otherTermId,
      TermRelationMetadata metadata,
      Supplier<Map<String, RelationshipType>> relationshipTypes) {
    insertRestoredRelation(termId, otherTermId, metadata);
    addRestoredRelationToRdf(termId, otherTermId, metadata, relationshipTypes);
    invalidateTermRelationCache(termId, otherTermId);
  }

  private void insertRestoredRelation(
      UUID termId, UUID otherTermId, TermRelationMetadata metadata) {
    final RelationshipType relationshipType =
        relationshipTypeResolver.require(metadata.getRelationType());
    daoCollection
        .relationshipDAO()
        .insertOntologyRelationship(
            relationshipRow(termId, otherTermId, relationshipType, metadata));
  }

  // Relationship types are read only for a legacy row and only when RDF is on, once per update.
  private static void addRestoredRelationToRdf(
      UUID termId,
      UUID otherTermId,
      TermRelationMetadata metadata,
      Supplier<Map<String, RelationshipType>> relationshipTypes) {
    if (RdfUpdater.isEnabled()) {
      final GlossaryTermRelationGraphEdge edge =
          restoredRdfEdge(
              termId,
              otherTermId,
              metadata,
              hasAuthoredSource(termId, otherTermId, metadata)
                  ? Map.of()
                  : relationshipTypes.get());
      RdfUpdater.addGlossaryTermRelation(edge.getFrom(), edge.getTo(), edge.getRelationType());
    }
  }

  /**
   * The RDF triple a restored row is written back as. A row without its authored type follows the
   * direction its ontology edge reads in, so an edit cannot reverse it (e.g. a type without an
   * inverse authored from the higher term id).
   */
  static GlossaryTermRelationGraphEdge restoredRdfEdge(
      UUID termId,
      UUID otherTermId,
      TermRelationMetadata metadata,
      Map<String, RelationshipType> relationshipTypes) {
    return hasAuthoredSource(termId, otherTermId, metadata)
        ? authoredRdfEdge(termId, otherTermId, metadata)
        : legacyRdfEdge(storedRelationRow(termId, otherTermId), metadata, relationshipTypes);
  }

  private static GlossaryTermRelationGraphEdge legacyRdfEdge(
      OntologyRelationRow stored,
      TermRelationMetadata metadata,
      Map<String, RelationshipType> relationshipTypes) {
    return toOntologySemanticEdge(
            stored,
            metadata,
            relationshipTypes.get(metadata.getRelationType()),
            hasInversePartner(metadata, relationshipTypes))
        .orElseGet(() -> canonicalRdfEdge(stored, metadata));
  }

  private static boolean hasAuthoredSource(
      UUID termId, UUID otherTermId, TermRelationMetadata metadata) {
    final UUID authoredSource = metadata.getSourceTermId();
    return authoredSource != null
        && (authoredSource.equals(termId) || authoredSource.equals(otherTermId))
        && metadata.getAuthoredRelationType() != null;
  }

  private static GlossaryTermRelationGraphEdge authoredRdfEdge(
      UUID termId, UUID otherTermId, TermRelationMetadata metadata) {
    final UUID authoredSource = metadata.getSourceTermId();
    return new GlossaryTermRelationGraphEdge()
        .withFrom(authoredSource)
        .withTo(authoredSource.equals(termId) ? otherTermId : termId)
        .withRelationType(metadata.getAuthoredRelationType());
  }

  private static GlossaryTermRelationGraphEdge canonicalRdfEdge(
      OntologyRelationRow stored, TermRelationMetadata metadata) {
    return new GlossaryTermRelationGraphEdge()
        .withFrom(UUID.fromString(stored.fromId()))
        .withTo(UUID.fromString(stored.toId()))
        .withRelationType(metadata.getRelationType());
  }

  private static OntologyRelationRow storedRelationRow(UUID termId, UUID otherTermId) {
    final boolean termFirst = termId.compareTo(otherTermId) < 0;
    return new OntologyRelationRow(
        (termFirst ? termId : otherTermId).toString(),
        (termFirst ? otherTermId : termId).toString(),
        Relationship.RELATED_TO.ordinal(),
        null);
  }

  /**
   * Stored metadata for each added relation that only edits an existing one. Matching is by the
   * other term and the presented type, never by relation id alone, so an id-less or regenerated
   * id still restores; a type change matches nothing and is authored afresh. An added relation
   * with no deleted counterpart also restores when its id names a stored row towards the same
   * term under a compatible type: an unrelated edit merged into an earlier same-session edit
   * presents the relation as added only, and re-authoring it from the editing term would
   * reverse it. An id that is also deleted marks a type change (e.g. broader to narrower), so it
   * never restores by id.
   */
  private RestoredRelations restoredMetadata(
      UUID termId, List<TermRelation> deleted, List<TermRelation> added) {
    final Map<TermRelation, TermRelationMetadata> restored = new IdentityHashMap<>();
    final Set<TermRelation> withDeleted = Collections.newSetFromMap(new IdentityHashMap<>());
    if (!added.isEmpty()
        && (!deleted.isEmpty() || added.stream().anyMatch(relation -> relation.getId() != null))) {
      final List<TermRelation> unmatched = new ArrayList<>(deleted);
      final Set<UUID> deletedIds =
          deleted.stream()
              .map(TermRelation::getId)
              .filter(Objects::nonNull)
              .collect(Collectors.toSet());
      final List<StoredRelation> stored = storedRelations(termId);
      for (TermRelation relation : added) {
        matchRestored(relation, unmatched, stored, deletedIds)
            .ifPresent(
                match -> {
                  restored.put(relation, match.metadata());
                  if (match.withDeleted()) {
                    withDeleted.add(relation);
                  }
                });
      }
    }
    return new RestoredRelations(restored, withDeleted);
  }

  private record RestoredRelations(
      Map<TermRelation, TermRelationMetadata> metadata, Set<TermRelation> withDeleted) {}

  private record RestoredMatch(TermRelationMetadata metadata, boolean withDeleted) {}

  private Optional<RestoredMatch> matchRestored(
      TermRelation added,
      List<TermRelation> unmatched,
      List<StoredRelation> stored,
      Set<UUID> deletedIds) {
    final Optional<TermRelation> deleted = deletedMatch(added, unmatched);
    deleted.ifPresent(unmatched::remove);
    Optional<StoredRelation> row = deleted.flatMap(match -> storedMatch(match, added, stored));
    final boolean withDeleted = row.isPresent();
    if (row.isEmpty() && !deletedIds.contains(added.getId())) {
      row = storedByIdMatch(added, stored);
    }
    row.ifPresent(stored::remove);
    return row.map(
        match -> new RestoredMatch(withEditedMetadata(match.metadata(), added), withDeleted));
  }

  private Optional<StoredRelation> storedByIdMatch(
      TermRelation added, List<StoredRelation> stored) {
    if (added.getId() == null) {
      return Optional.empty();
    }
    return stored.stream()
        .filter(row -> row.otherTermId().equals(added.getTerm().getId()))
        .filter(row -> added.getId().equals(row.metadata().getId()))
        .filter(row -> presentsAs(row.metadata(), added))
        .findFirst();
  }

  private Optional<TermRelation> deletedMatch(TermRelation added, List<TermRelation> unmatched) {
    final List<TermRelation> candidates =
        unmatched.stream()
            .filter(deleted -> deleted.getTerm().getId().equals(added.getTerm().getId()))
            .filter(deleted -> relationTypeOrDefault(deleted).equals(relationTypeOrDefault(added)))
            .toList();
    return candidates.stream()
        .filter(deleted -> added.getId() != null && added.getId().equals(deleted.getId()))
        .findFirst()
        .or(() -> candidates.stream().findFirst());
  }

  private Optional<StoredRelation> storedMatch(
      TermRelation deleted, TermRelation added, List<StoredRelation> stored) {
    final List<StoredRelation> candidates =
        stored.stream().filter(row -> row.otherTermId().equals(added.getTerm().getId())).toList();
    final Optional<StoredRelation> byId =
        candidates.stream()
            .filter(
                row -> deleted.getId() != null && deleted.getId().equals(row.metadata().getId()))
            .findFirst()
            .or(
                () ->
                    candidates.stream()
                        .filter(
                            row ->
                                added.getId() != null
                                    && added.getId().equals(row.metadata().getId())
                                    && presentsAs(row.metadata(), added))
                        .findFirst());
    final List<StoredRelation> compatible =
        candidates.stream().filter(row -> presentsAs(row.metadata(), added)).toList();
    return byId.or(
        () -> compatible.size() == 1 ? Optional.of(compatible.get(0)) : Optional.empty());
  }

  /** Whether a stored row could present to the editing term under the added relation's type. */
  private boolean presentsAs(TermRelationMetadata metadata, TermRelation added) {
    final String presented = relationTypeOrDefault(added);
    final String storedType = metadata.getRelationType();
    return presented.equals(storedType)
        || presented.equals(safeInverseName(storedType))
        || storedType.equals(safeInverseName(presented));
  }

  private static TermRelationMetadata withEditedMetadata(
      TermRelationMetadata stored, TermRelation added) {
    return JsonUtils.deepCopy(stored, TermRelationMetadata.class)
        .withProvenance(Objects.requireNonNullElse(added.getProvenance(), stored.getProvenance()))
        .withStatus(Objects.requireNonNullElse(added.getStatus(), stored.getStatus()));
  }

  private record StoredRelation(UUID otherTermId, TermRelationMetadata metadata) {}

  private List<StoredRelation> storedRelations(UUID termId) {
    final List<EntityRelationshipRecord> records =
        new ArrayList<>(
            findFromRecords(termId, GLOSSARY_TERM, Relationship.RELATED_TO, GLOSSARY_TERM));
    records.addAll(findToRecords(termId, GLOSSARY_TERM, Relationship.RELATED_TO, GLOSSARY_TERM));
    return records.stream()
        .map(
            record ->
                new StoredRelation(
                    record.getId(), termRelationMetadataCodec.decode(record.getJson())))
        .collect(Collectors.toCollection(ArrayList::new));
  }

  private TermRelationMetadata storedMetadata(
      TermRelation relation,
      RelationshipType relationshipType,
      String authoredType,
      UUID sourceTermId,
      String updatedBy) {
    TermRelationMetadata requested = metadata(relation, relationshipType.getName());
    return termRelationMetadataCodec.create(
        requested,
        relationshipType,
        new TermRelationMetadataCodec.AuthoredRelation(
            authoredType, sourceTermId, updatedBy, System.currentTimeMillis()));
  }

  private static OntologyRelationshipRow relationshipRow(
      UUID sourceTermId,
      UUID targetTermId,
      RelationshipType relationshipType,
      TermRelationMetadata metadata) {
    UUID storedFrom = sourceTermId.compareTo(targetTermId) < 0 ? sourceTermId : targetTermId;
    UUID storedTo = sourceTermId.compareTo(targetTermId) < 0 ? targetTermId : sourceTermId;
    return new OntologyRelationshipRow(
        storedFrom,
        storedTo,
        GLOSSARY_TERM,
        GLOSSARY_TERM,
        Relationship.RELATED_TO.ordinal(),
        relationshipType.getName(),
        metadata.getId(),
        relationshipType.getId(),
        JsonUtils.pojoToJson(metadata));
  }

  private static void invalidateTermRelationCache(UUID sourceTermId, UUID targetTermId) {
    invalidateCacheForEntity(GLOSSARY_TERM, sourceTermId, null);
    invalidateCacheForEntity(GLOSSARY_TERM, targetTermId, null);
  }

  @Transaction
  public GlossaryTerm addTermRelation(UUID id, TermRelation termRelation) {
    return addTermRelation(null, null, id, termRelation).getEntity();
  }

  @Transaction
  public RestUtil.PutResponse<GlossaryTerm> addTermRelation(
      UriInfo uriInfo, String updatedBy, UUID id, TermRelation termRelation) {
    GlossaryTerm original = relationUpdateOriginal(id);
    TermRelationMutator.requireAuthoredProvenance(termRelation.getProvenance());
    EntityReference termRef =
        Entity.getEntityReference(termRelation.getTerm(), Include.NON_DELETED);
    String relationType = relationTypeOrDefault(termRelation);
    validateRelationType(relationType);

    boolean exists =
        listOrEmpty(original.getRelatedTerms()).stream()
            .anyMatch(
                rel ->
                    rel.getTerm() != null
                        && rel.getTerm().getId() != null
                        && rel.getTerm().getId().equals(termRef.getId())
                        && isEquivalentRelationType(relationType, relationTypeOrDefault(rel)));
    if (!exists) {
      List<TermRelation> updatedRelations =
          new ArrayList<>(listOrEmpty(original.getRelatedTerms()));
      TermRelationMetadata metadata =
          termRelationMetadataCodec.create(
              relationType, termRelation.getProvenance(), termRelation.getStatus());
      updatedRelations.add(
          new TermRelation()
              .withId(termRelation.getId())
              .withTerm(termRef)
              .withRelationType(metadata.getRelationType())
              .withProvenance(metadata.getProvenance())
              .withStatus(metadata.getStatus()));
      return updateRelations(uriInfo, updatedBy, original, updatedRelations);
    }
    return updateRelations(
        uriInfo, updatedBy, original, new ArrayList<>(listOrEmpty(original.getRelatedTerms())));
  }

  @Transaction
  public RestUtil.PutResponse<GlossaryTerm> removeTermRelation(
      UriInfo uriInfo, String updatedBy, UUID id, UUID toTermId, String relationType) {
    GlossaryTerm original = relationUpdateOriginal(id);
    List<TermRelation> matches =
        listOrEmpty(original.getRelatedTerms()).stream()
            .filter(relation -> matchesRelation(relation, toTermId, relationType))
            .toList();
    // A change-set DELETE_RELATIONSHIP names a single typed edge; a silent no-op when nothing
    // matches would let a reviewer approve a deletion that never happened. Surface the missing
    // relation instead, matching the wording updateTermRelation already uses. Callers that rely
    // on the direct REST route's "remove all types if not specified" contract still succeed when a
    // matching relation exists; only the previously-silent no-match case now fails.
    if (matches.isEmpty()) {
      throw new EntityNotFoundException(
          relationType == null
              ? String.format(
                  "No relation found between glossary terms '%s' and '%s'", id, toTermId)
              : String.format(
                  "No relation found between glossary terms '%s' and '%s' of type '%s'",
                  id, toTermId, relationType));
    }
    matches.forEach(TermRelationMutator::requireMutable);
    List<TermRelation> updatedRelations = new ArrayList<>(listOrEmpty(original.getRelatedTerms()));
    updatedRelations.removeAll(matches);
    return updateRelations(uriInfo, updatedBy, original, updatedRelations);
  }

  private boolean matchesRelation(TermRelation relation, UUID targetTermId, String relationType) {
    boolean hasTarget =
        relation.getTerm() != null && targetTermId.equals(relation.getTerm().getId());
    boolean hasType =
        relationType == null
            || isEquivalentRelationType(relationType, relationTypeOrDefault(relation));
    return hasTarget && hasType;
  }

  /**
   * Change the type and/or metadata of an existing typed relation to {@code toTermId}. The edge is
   * removed at its current canonical type and re-added at the new canonical type (auto-inverse and
   * RDF sync are handled by the same paths as create/delete), so provenance/status changes and
   * type changes flow through one code path.
   */
  @Transaction
  public RestUtil.PutResponse<GlossaryTerm> updateTermRelation(
      UriInfo uriInfo, String updatedBy, UUID id, UUID toTermId, TermRelation termRelation) {
    GlossaryTerm original = relationUpdateOriginal(id);
    TermRelationMutator.requireAuthoredProvenance(termRelation.getProvenance());
    String newType = relationTypeOrDefault(termRelation);
    validateRelationType(newType);
    TermRelation existing =
        listOrEmpty(original.getRelatedTerms()).stream()
            .filter(rel -> rel.getTerm() != null && toTermId.equals(rel.getTerm().getId()))
            .findFirst()
            .orElseThrow(
                () ->
                    new EntityNotFoundException(
                        String.format(
                            "No relation found between glossary terms '%s' and '%s'",
                            id, toTermId)));
    TermRelationMutator.requireMutable(existing);
    List<TermRelation> updatedRelations = new ArrayList<>(listOrEmpty(original.getRelatedTerms()));
    int existingIndex = updatedRelations.indexOf(existing);
    updatedRelations.set(
        existingIndex,
        new TermRelation()
            .withId(termRelation.getId() != null ? termRelation.getId() : existing.getId())
            .withTerm(existing.getTerm())
            .withRelationType(newType)
            .withProvenance(
                termRelation.getProvenance() != null
                    ? termRelation.getProvenance()
                    : existing.getProvenance())
            .withStatus(
                termRelation.getStatus() != null ? termRelation.getStatus() : existing.getStatus())
            .withCreatedBy(existing.getCreatedBy())
            .withCreatedAt(existing.getCreatedAt()));
    return updateRelations(uriInfo, updatedBy, original, updatedRelations);
  }

  @Transaction
  public RestUtil.PutResponse<GlossaryTerm> removeTermRelationById(
      final UriInfo uriInfo, final String updatedBy, final UUID termId, final UUID relationshipId) {
    final GlossaryTerm original = relationUpdateOriginal(termId);
    final TermRelation existing = TermRelationMutator.requireById(original, relationshipId);
    TermRelationMutator.requireMutable(existing);
    final List<TermRelation> updated = new ArrayList<>(listOrEmpty(original.getRelatedTerms()));
    updated.remove(existing);
    return updateRelations(uriInfo, updatedBy, original, updated);
  }

  @Transaction
  public RestUtil.PutResponse<GlossaryTerm> updateTermRelationById(
      final UriInfo uriInfo,
      final String updatedBy,
      final UUID termId,
      final UUID relationshipId,
      final UpdateTermRelation request) {
    final GlossaryTerm original = relationUpdateOriginal(termId);
    final TermRelation existing = TermRelationMutator.requireById(original, relationshipId);
    TermRelationMutator.requireUpdate(request);
    TermRelationMutator.requireMutable(existing);
    final TermRelation replacement = applyRelationUpdate(existing, request);
    final List<TermRelation> updated = new ArrayList<>(listOrEmpty(original.getRelatedTerms()));
    updated.set(updated.indexOf(existing), replacement);
    return updateRelations(uriInfo, updatedBy, original, updated);
  }

  private TermRelation applyRelationUpdate(
      final TermRelation existing, final UpdateTermRelation request) {
    final String relationType = TermRelationMutator.updatedType(existing, request);
    validateRelationType(relationType);
    return TermRelationMutator.update(existing, request, relationType);
  }

  private GlossaryTerm relationUpdateOriginal(UUID id) {
    GlossaryTerm original = get(null, id, getFields("relatedTerms"), Include.NON_DELETED, false);
    setFieldsInternal(original, getPutFields());
    return original;
  }

  private RestUtil.PutResponse<GlossaryTerm> updateRelations(
      UriInfo uriInfo,
      String updatedBy,
      GlossaryTerm original,
      List<TermRelation> updatedRelations) {
    GlossaryTerm updated = JsonUtils.deepCopy(original, GlossaryTerm.class);
    updated.setRelatedTerms(updatedRelations.isEmpty() ? null : updatedRelations);
    String user =
        nullOrEmpty(updatedBy)
            ? (nullOrEmpty(original.getUpdatedBy())
                ? Entity.ADMIN_USER_NAME
                : original.getUpdatedBy())
            : updatedBy;
    return update(uriInfo, original, updated, user);
  }

  private String relationTypeOrDefault(TermRelation relation) {
    return Objects.requireNonNullElse(
        relation.getRelationType(), TermRelationMetadataCodec.DEFAULT_RELATION_TYPE);
  }

  public static final List<String> DEFAULT_RELATION_TYPES =
      List.of(
          TermRelationMetadataCodec.DEFAULT_RELATION_TYPE,
          "synonym",
          "broader",
          "narrower",
          "antonym",
          "partOf",
          "hasPart",
          "calculatedFrom",
          "usedToCalculate",
          "seeAlso");

  public void validateRelationType(String relationType) {
    if (nullOrEmpty(relationType)) {
      throw new BadRequestException("Relationship type is required");
    }
    relationshipTypeResolver.require(relationType);
  }

  private String getInverseRelationType(String relationType) {
    return relationshipTypeResolver.inverseName(relationType);
  }

  private boolean isEquivalentRelationType(String typeA, String typeB) {
    if (typeA.equals(typeB)) {
      return true;
    }
    return typeB.equals(safeInverseName(typeA)) || typeA.equals(safeInverseName(typeB));
  }

  private String safeInverseName(String relationType) {
    try {
      return getInverseRelationType(relationType);
    } catch (BadRequestException ignored) {
      return null;
    }
  }

  private String computeCanonicalRelationType(UUID fromId, UUID toId, String relationType) {
    String inverse = relationshipTypeResolver.requireInverseName(relationType);
    return fromId.compareTo(toId) > 0 && inverse != null ? inverse : relationType;
  }

  private int getRelationCount(UUID termId, String relationType, Map<String, Integer> cache) {
    String key = "any:" + termId + ":" + relationType;
    Integer cached = cache.get(key);
    if (cached != null) {
      return cached;
    }

    int count = 0;
    Set<String> seen = new HashSet<>();
    String inverseType = getInverseRelationType(relationType);

    // toRecords: termId is the source (fromId) — stored relation type matches directly
    List<EntityRelationshipRecord> toRecords =
        daoCollection
            .relationshipDAO()
            .findTo(termId, GLOSSARY_TERM, Relationship.RELATED_TO.ordinal());
    for (EntityRelationshipRecord record : toRecords) {
      String relType = termRelationMetadataCodec.decode(record.getJson()).getRelationType();
      if (relationType.equalsIgnoreCase(relType)) {
        String relKey = termId + "->" + record.getId();
        if (seen.add(relKey)) {
          count++;
        }
      }
    }

    // fromRecords: termId is the target (toId) — stored type is from the other term's
    // perspective, so match against the inverse
    List<EntityRelationshipRecord> fromRecords =
        daoCollection
            .relationshipDAO()
            .findFrom(termId, GLOSSARY_TERM, Relationship.RELATED_TO.ordinal(), GLOSSARY_TERM);
    for (EntityRelationshipRecord record : fromRecords) {
      String relType = termRelationMetadataCodec.decode(record.getJson()).getRelationType();
      String matchType = inverseType != null ? inverseType : relationType;
      if (matchType.equalsIgnoreCase(relType)) {
        String relKey = record.getId() + "->" + termId;
        if (seen.add(relKey)) {
          count++;
        }
      }
    }

    cache.put(key, count);
    return count;
  }

  private static void seedRestoredBaseline(
      UUID fromId, RestoredRelations restored, Map<String, Integer> outgoingAdds) {
    for (TermRelation relation : restored.withDeleted()) {
      final TermRelationMetadata metadata = restored.metadata().get(relation);
      if (fromId.equals(metadata.getSourceTermId())) {
        final String authoredType =
            Objects.requireNonNullElse(
                metadata.getAuthoredRelationType(), metadata.getRelationType());
        outgoingAdds.merge(fromId + ":" + authoredType, 1, Integer::sum);
      }
    }
  }

  private void validateRelationCardinality(UUID fromId, List<TermRelation> additions) {
    validateRelationCardinality(fromId, additions, new RestoredRelations(Map.of(), Set.of()));
  }

  // A restored relation is an edit of a stored row, not a new addition: approving an
  // incoming relation from its target must not count as a second outgoing relation.
  // Restored rows whose deleted counterpart was removed above are seeded as baseline
  // so a restore plus a genuinely new relation still respects the maximum; added-only
  // restored rows are still stored, so the existing count already includes them.
  private void validateRelationCardinality(
      UUID fromId, List<TermRelation> additions, RestoredRelations restored) {
    if (additions == null || additions.isEmpty()) {
      return;
    }

    Map<String, Integer> relationCountCache = new HashMap<>();
    Map<String, Integer> outgoingAdds = new HashMap<>();
    Map<String, Integer> incomingAdds = new HashMap<>();
    seedRestoredBaseline(fromId, restored, outgoingAdds);

    for (TermRelation relation : additions) {
      if (restored.metadata().containsKey(relation)) {
        continue;
      }
      if (relation == null || relation.getTerm() == null || relation.getTerm().getId() == null) {
        continue;
      }

      String relationType = relationTypeOrDefault(relation);
      RelationshipCardinality cardinality =
          relationshipTypeResolver.require(relationType).getCardinality();
      Integer sourceMax = cardinality == null ? null : cardinality.getSourceMax();
      Integer targetMax = cardinality == null ? null : cardinality.getTargetMax();

      UUID toId = relation.getTerm().getId();

      if (sourceMax != null) {
        String outKey = fromId + ":" + relationType;
        int addedOut = outgoingAdds.merge(outKey, 1, Integer::sum);
        int existingOut = getRelationCount(fromId, relationType, relationCountCache);
        if (existingOut + addedOut > sourceMax) {
          throw new BadRequestException(
              String.format(
                  "Relation type '%s' exceeds source cardinality (max=%d) for term %s",
                  relationType, sourceMax, fromId));
        }
      }

      if (targetMax != null) {
        String inKey = toId + ":" + relationType;
        int addedIn = incomingAdds.merge(inKey, 1, Integer::sum);
        int existingIn = getRelationCount(toId, relationType, relationCountCache);
        if (existingIn + addedIn > targetMax) {
          throw new BadRequestException(
              String.format(
                  "Relation type '%s' exceeds target cardinality (max=%d) for term %s",
                  relationType, targetMax, toId));
        }
      }
    }
  }

  public record RelationPageRequest(
      List<GlossaryTerm> seeds, GraphLimits limits, int offset, CallerScope access) {
    public RelationPageRequest {
      seeds = List.copyOf(seeds);
      if (seeds.size() >= limits.nodeLimit()) {
        throw new IllegalArgumentException("nodeLimit must leave room for at least one neighbor");
      }
    }

    // An incident edge adds at most one neighbor.
    int capacity() {
      return Math.min(limits.edgeLimit(), limits.nodeLimit() - seeds.size());
    }

    OntologyGraphTruncationReason reason(boolean more) {
      OntologyGraphTruncationReason reason = OntologyGraphTruncationReason.NONE;
      if (more) {
        reason =
            capacity() == limits.edgeLimit()
                ? OntologyGraphTruncationReason.EDGE_LIMIT
                : OntologyGraphTruncationReason.NODE_LIMIT;
      }
      return reason;
    }
  }

  public GlossaryTermRelationGraph relationPage(
      SecurityContext context, ViewPermissionFilter permissions, RelationPageRequest request) {
    List<OntologyRelationRow> rows = readableIncidentRelations(context, permissions, request);
    boolean more = rows.size() > request.capacity();
    List<OntologyRelationRow> page = more ? rows.subList(0, request.capacity()) : rows;
    return relationGraph(request, page)
        .withTruncated(more)
        .withTruncationReason(request.reason(more))
        .withNextEdgeOffset(more ? Math.addExact(request.offset(), request.capacity()) : null);
  }

  private GlossaryTermRelationGraph relationGraph(
      RelationPageRequest request, List<OntologyRelationRow> page) {
    List<GlossaryTerm> terms = new ArrayList<>(request.seeds());
    List<UUID> neighbors = connectedOntologyTermIds(request.seeds(), page, request.capacity());
    if (!neighbors.isEmpty()) {
      terms.addAll(relationNeighbors(neighbors));
    }
    Set<UUID> visible = terms.stream().map(GlossaryTerm::getId).collect(Collectors.toSet());
    return new GlossaryTermRelationGraph()
        .withNodes(terms.stream().map(GlossaryTermRepository::relationPageNode).toList())
        .withEdges(page.isEmpty() ? List.of() : ontologyEdges(page, visible))
        .withNodeLimit(request.limits().nodeLimit())
        .withEdgeLimit(request.limits().edgeLimit());
  }

  private List<GlossaryTerm> relationNeighbors(List<UUID> ids) {
    List<GlossaryTerm> terms =
        getReferences(ids, Include.NON_DELETED).stream()
            .map(
                ref ->
                    new GlossaryTerm()
                        .withId(ref.getId())
                        .withName(ref.getName())
                        .withDisplayName(ref.getDisplayName())
                        .withFullyQualifiedName(ref.getFullyQualifiedName()))
            .toList();
    populateParentAndGlossaryReferencesInBulk(terms);
    return terms;
  }

  private record IncidentQuery(List<String> ids, String source, String target) {
    static IncidentQuery forPage(RelationPageRequest request) {
      CallerScope scope = request.access();
      return new IncidentQuery(
          request.seeds().stream().map(term -> term.getId().toString()).toList(),
          scope.filtersRows() ? scope.sqlCondition("sourceTerm") : "TRUE",
          scope.filtersRows() ? scope.sqlCondition("targetTerm") : "TRUE");
    }

    List<OntologyRelationRow> read(OntologyDAO dao, int limit, int offset) {
      return dao.listIncidentRelations(
          source, target, ids, ontologyParameters(null, limit, offset));
    }
  }

  private List<OntologyRelationRow> readableIncidentRelations(
      SecurityContext context, ViewPermissionFilter permissions, RelationPageRequest request) {
    List<OntologyRelationRow> result = List.of();
    if (!request.seeds().isEmpty()) {
      IncidentQuery query = IncidentQuery.forPage(request);
      result =
          request.access().exact()
              ? query.read(daoCollection.ontologyDAO(), request.capacity() + 1, request.offset())
              : scanReadableRelations(context, permissions, query, request);
    }
    return result;
  }

  // An inexact SQL predicate narrows candidates but cannot decide who may read them.
  private List<OntologyRelationRow> scanReadableRelations(
      SecurityContext context,
      ViewPermissionFilter permissions,
      IncidentQuery query,
      RelationPageRequest request) {
    Set<UUID> seeds = request.seeds().stream().map(GlossaryTerm::getId).collect(Collectors.toSet());
    List<OntologyRelationRow> result = new ArrayList<>();
    int scanned = 0;
    int remaining = request.offset();
    int limit = request.capacity() + 1;
    List<OntologyRelationRow> batch;
    do {
      batch = query.read(daoCollection.ontologyDAO(), RELATION_ACCESS_BATCH_SIZE, scanned);
      scanned = Math.addExact(scanned, batch.size());
      List<OntologyRelationRow> readable = readableBatch(context, permissions, seeds, batch);
      int skip = Math.min(remaining, readable.size());
      remaining -= skip;
      result.addAll(readable.stream().skip(skip).limit(limit - result.size()).toList());
    } while (result.size() < limit && batch.size() == RELATION_ACCESS_BATCH_SIZE);
    return result;
  }

  private static List<OntologyRelationRow> readableBatch(
      SecurityContext context,
      ViewPermissionFilter permissions,
      Set<UUID> seeds,
      List<OntologyRelationRow> rows) {
    List<EntityReference> neighbors =
        rows.stream()
            .flatMap(row -> Stream.of(row.fromId(), row.toId()))
            .map(UUID::fromString)
            .filter(id -> !seeds.contains(id))
            .distinct()
            .map(id -> new EntityReference().withId(id).withType(GLOSSARY_TERM))
            .toList();
    Set<UUID> visible = new HashSet<>(seeds);
    visible.addAll(permissions.viewableIds(context, MetadataOperation.VIEW_ALL, neighbors));
    return rows.stream().filter(row -> isVisibleOntologyRelation(row, visible)).toList();
  }

  private static GlossaryTermRelationGraphNode relationPageNode(GlossaryTerm term) {
    GlossaryTermRelationGraphNode node = toOntologyGraphNode(term);
    EntityReference glossary = term.getGlossary();
    if (glossary != null) {
      node.withGlossaryId(glossary.getId())
          .withGlossaryName(
              nullOrEmpty(glossary.getDisplayName())
                  ? glossary.getName()
                  : glossary.getDisplayName());
    }
    return node;
  }

  public GlossaryTermRelationGraph getTermRelationGraph(
      UUID id, int depth, List<String> relationTypes) {
    return getTermRelationGraph(id, depth, relationTypes, GraphLimits.defaults());
  }

  public GlossaryTermRelationGraph getTermRelationGraph(
      UUID id, int depth, List<String> relationTypes, GraphLimits limits) {
    GlossaryTerm rootTerm = get(null, id, getFields("relatedTerms"), Include.NON_DELETED, false);
    Map<UUID, GlossaryTerm> prefetchedTerms = new HashMap<>();
    prefetchedTerms.put(rootTerm.getId(), rootTerm);
    if (depth > 1) {
      prefetchGraphTerms(rootTerm, depth, prefetchedTerms, limits.nodeLimit());
    }

    RelationGraphAccumulator graph = new RelationGraphAccumulator(rootTerm, limits);
    buildGraph(rootTerm, depth, relationTypes, graph, prefetchedTerms);

    return graph.toGraph();
  }

  private void prefetchGraphTerms(
      GlossaryTerm term, int depth, Map<UUID, GlossaryTerm> prefetchedTerms, int nodeLimit) {
    List<GlossaryTerm> currentLevel = depth > 1 ? List.of(term) : List.of();
    Fields fields = getFields("relatedTerms");
    for (int remainingDepth = depth;
        remainingDepth > 1 && !currentLevel.isEmpty() && prefetchedTerms.size() < nodeLimit;
        remainingDepth--) {
      List<UUID> ids = graphLevelIds(currentLevel, prefetchedTerms.keySet(), nodeLimit);
      currentLevel = ids.isEmpty() ? List.of() : get(null, ids, fields, Include.NON_DELETED);
      currentLevel.forEach(fetched -> prefetchedTerms.put(fetched.getId(), fetched));
    }
  }

  private static List<UUID> graphLevelIds(
      List<GlossaryTerm> currentLevel, Set<UUID> prefetchedIds, int nodeLimit) {
    int capacity = nodeLimit - prefetchedIds.size();
    List<UUID> ids = new ArrayList<>(capacity);
    for (GlossaryTerm term : currentLevel) {
      addGraphLevelIds(term, prefetchedIds, ids, capacity);
    }
    return List.copyOf(ids);
  }

  private static void addGraphLevelIds(
      GlossaryTerm term, Set<UUID> prefetchedIds, List<UUID> ids, int capacity) {
    for (TermRelation relation : listOrEmpty(term.getRelatedTerms())) {
      UUID relatedId = relatedTermId(relation);
      if (relatedId != null
          && ids.size() < capacity
          && !prefetchedIds.contains(relatedId)
          && !ids.contains(relatedId)) {
        ids.add(relatedId);
      }
    }
  }

  private static UUID relatedTermId(TermRelation relation) {
    return relation == null || relation.getTerm() == null ? null : relation.getTerm().getId();
  }

  private void buildGraph(
      GlossaryTerm term,
      int depth,
      List<String> relationTypes,
      RelationGraphAccumulator graph,
      Map<UUID, GlossaryTerm> prefetchedTerms) {
    if (depth <= 0 || nullOrEmpty(term.getRelatedTerms())) {
      return;
    }
    for (TermRelation relation : term.getRelatedTerms()) {
      if (relation.getTerm() == null || relation.getTerm().getId() == null) {
        continue;
      }
      String relationType = relationTypeOrDefault(relation);
      if (!nullOrEmpty(relationTypes) && !relationTypes.contains(relationType)) {
        continue;
      }
      UUID relatedTermId = relation.getTerm().getId();
      boolean discovered = graph.connect(term.getId(), relation.getTerm(), relation);
      if (graph.isTruncated()) {
        break;
      }
      if (discovered && depth > 1) {
        Optional.ofNullable(prefetchedTerms.get(relatedTermId))
            .ifPresent(
                relatedTerm ->
                    buildGraph(relatedTerm, depth - 1, relationTypes, graph, prefetchedTerms));
      }
    }
  }

  private static final class RelationGraphAccumulator {
    private final Set<UUID> visited = new HashSet<>();
    private final Set<UUID> edgesSeen = new HashSet<>();
    private final List<GlossaryTermRelationGraphNode> nodes = new ArrayList<>();
    private final List<GlossaryTermRelationGraphEdge> edges = new ArrayList<>();
    private final GraphLimits limits;
    private OntologyGraphTruncationReason truncationReason = OntologyGraphTruncationReason.NONE;

    private RelationGraphAccumulator(GlossaryTerm rootTerm, GraphLimits limits) {
      this.limits = limits;
      visited.add(rootTerm.getId());
      nodes.add(toGraphNode(rootTerm.getEntityReference()));
    }

    private boolean connect(UUID from, EntityReference term, TermRelation relation) {
      boolean discovered = false;
      boolean isKnownNode = visited.contains(term.getId());
      if (!isKnownNode && nodes.size() >= limits.nodeLimit()) {
        truncate(OntologyGraphTruncationReason.NODE_LIMIT);
      } else if (isNewEdge(relation) && edges.size() >= limits.edgeLimit()) {
        truncate(OntologyGraphTruncationReason.EDGE_LIMIT);
      } else if (!isTruncated()) {
        discovered = visited.add(term.getId());
        if (discovered) {
          nodes.add(toGraphNode(term));
        }
        addEdge(from, term.getId(), relation);
      }
      return discovered;
    }

    private boolean isNewEdge(TermRelation relation) {
      return relation.getId() == null || !edgesSeen.contains(relation.getId());
    }

    private void addEdge(UUID from, UUID to, TermRelation relation) {
      boolean isNewEdge = isNewEdge(relation);
      if (isNewEdge) {
        if (relation.getId() != null) {
          edgesSeen.add(relation.getId());
        }
        edges.add(
            new GlossaryTermRelationGraphEdge()
                .withId(relation.getId())
                .withFrom(from)
                .withTo(to)
                .withRelationType(relation.getRelationType())
                .withRelationshipType(relation.getRelationshipType())
                .withProvenance(relation.getProvenance())
                .withStatus(relation.getStatus())
                .withCreatedBy(relation.getCreatedBy())
                .withCreatedAt(relation.getCreatedAt()));
      }
    }

    private void truncate(OntologyGraphTruncationReason reason) {
      if (!isTruncated()) {
        truncationReason = reason;
      }
    }

    private boolean isTruncated() {
      return truncationReason != OntologyGraphTruncationReason.NONE;
    }

    private GlossaryTermRelationGraph toGraph() {
      return new GlossaryTermRelationGraph()
          .withNodes(List.copyOf(nodes))
          .withEdges(List.copyOf(edges))
          .withTruncated(isTruncated())
          .withTruncationReason(truncationReason)
          .withNodeLimit(limits.nodeLimit())
          .withEdgeLimit(limits.edgeLimit());
    }

    private static GlossaryTermRelationGraphNode toGraphNode(EntityReference term) {
      return new GlossaryTermRelationGraphNode()
          .withId(term.getId())
          .withName(term.getName())
          .withFullyQualifiedName(term.getFullyQualifiedName())
          .withDisplayName(term.getDisplayName());
    }
  }

  public record GraphLimits(int nodeLimit, int edgeLimit) {
    private static final int DEFAULT_NODE_LIMIT = 500;
    private static final int DEFAULT_EDGE_LIMIT = 1000;

    public GraphLimits {
      if (nodeLimit < 1 || edgeLimit < 1) {
        throw new IllegalArgumentException("Ontology graph slice limits must be positive");
      }
    }

    public static GraphLimits defaults() {
      return new GraphLimits(DEFAULT_NODE_LIMIT, DEFAULT_EDGE_LIMIT);
    }
  }

  @Override
  public void restorePatchAttributes(GlossaryTerm original, GlossaryTerm updated) {
    // Patch can't update Children
    super.restorePatchAttributes(original, updated);
    updated.withChildren(original.getChildren());
  }

  @Override
  public void entityRelationshipReindex(GlossaryTerm original, GlossaryTerm updated) {
    super.entityRelationshipReindex(original, updated);

    // Update search indexes of assets and entity itself on name , fullyQualifiedName and
    // displayName change
    if (!Objects.equals(original.getFullyQualifiedName(), updated.getFullyQualifiedName())
        || !Objects.equals(original.getDisplayName(), updated.getDisplayName())) {
      updateAssetIndexes(
          updated.getId(), original.getFullyQualifiedName(), updated.getFullyQualifiedName());
    }
  }

  @Override
  protected Set<String> getNestedFqnEntityTypes() {
    return Set.of(GLOSSARY_TERM);
  }

  @Override
  public void setFullyQualifiedName(GlossaryTerm entity) {
    // Validate parent
    if (entity.getParent() == null) { // Glossary term at the root of the glossary
      entity.setFullyQualifiedName(
          FullyQualifiedName.build(entity.getGlossary().getFullyQualifiedName(), entity.getName()));
    } else { // Glossary term that is a child of another glossary term
      EntityReference parent = entity.getParent();
      entity.setFullyQualifiedName(
          FullyQualifiedName.add(parent.getFullyQualifiedName(), entity.getName()));
    }
  }

  public BulkOperationResult bulkAddAndValidateGlossaryToAssets(
      UUID glossaryTermId, AddGlossaryToAssetsRequest request, PatchRequester requester) {
    GlossaryTerm term = this.get(null, glossaryTermId, getFields("id,tags"));
    EntityRepository<?> glossaryRepository = Entity.getEntityRepository(Entity.GLOSSARY);
    EntityInterface<?> glossary =
        glossaryRepository.getByName(
            null, term.getGlossary().getFullyQualifiedName(), glossaryRepository.getFields("tags"));
    // Check if the tags are mutually exclusive for the glossary
    checkMutuallyExclusive(glossary.getTags());
    if (!nullOrEmpty(request.getAssets()) && !nullOrEmpty(glossary.getTags())) {
      checkMutuallyExclusiveForUserAppliedTags(mergeOwnTags(term.getTags(), glossary.getTags()));
    }

    BulkOperationResult result =
        AssetTagLabelService.addGlossaryTermToAssets(
            assetsRequest(term, request, requester), glossary.getTags());
    applyGlossaryTagsToTerm(term, glossary, request, result);
    return result;
  }

  // Not part of the Assets tab change itself: rewrites the term's own tags from its glossary's.
  private void applyGlossaryTagsToTerm(
      GlossaryTerm term,
      EntityInterface<?> glossary,
      AddGlossaryToAssetsRequest request,
      BulkOperationResult result) {
    if (!Boolean.TRUE.equals(request.getDryRun())
        && !nullOrEmpty(request.getAssets())
        && nullOrEmpty(result.getFailedRequest())
        && !nullOrEmpty(glossary.getTags())) {
      List<TagLabel> merged = mergeOwnTags(term.getTags(), glossary.getTags());
      deleteTagsPreservingCertification(term.getFullyQualifiedName());
      applyTags(merged, term.getFullyQualifiedName());
      invalidateCacheAfterTagMutation(term.getEntityReference());

      searchRepository.updateEntity(term.getEntityReference());
      RdfUpdater.updateEntity(term);
    }
  }

  // Term labels take precedence over glossary labels and DERIVED labels are excluded so a derived
  // label on the glossary cannot shadow the term's own applied label before applyTags skips it.
  static List<TagLabel> mergeOwnTags(List<TagLabel> termTags, List<TagLabel> glossaryTags) {
    List<TagLabel> merged = new ArrayList<>(ownUniqueTags(termTags));
    EntityUtil.mergeTags(merged, ownUniqueTags(glossaryTags));
    return merged;
  }

  private static List<TagLabel> ownUniqueTags(List<TagLabel> tags) {
    return getUniqueTags(
        listOrEmpty(tags).stream().filter(tag -> !isSystemGenerated(tag)).toList());
  }

  private static AssetTagLabelService.Request assetsRequest(
      GlossaryTerm term, AddGlossaryToAssetsRequest request, PatchRequester requester) {
    TagLabel label = EntityUtil.toTagLabel(term);
    boolean dryRun = Boolean.TRUE.equals(request.getDryRun());
    return new AssetTagLabelService.Request(label, request.getAssets(), dryRun, requester);
  }

  public BulkOperationResult validateGlossaryTagsAddition(
      UUID glossaryTermId, ValidateGlossaryTagsRequest request) {
    GlossaryTerm term = this.get(null, glossaryTermId, getFields("id,tags"));

    List<TagLabel> glossaryTagsToValidate = request.getGlossaryTags();

    // Check if the tags are mutually exclusive for the glossary
    checkMutuallyExclusive(request.getGlossaryTags());

    BulkOperationResult result = new BulkOperationResult().withDryRun(true);
    List<BulkResponse> failures = new ArrayList<>();
    List<BulkResponse> success = new ArrayList<>();

    if (CommonUtil.nullOrEmpty(glossaryTagsToValidate)) {
      // Nothing to Validate
      return result
          .withStatus(ApiStatus.SUCCESS)
          .withSuccessRequest(List.of(new BulkResponse().withMessage("Nothing to Validate.")));
    }

    Set<String> targetFQNHashesFromDb =
        new HashSet<>(
            daoCollection.tagUsageDAO().getTargetFQNHashForTag(term.getFullyQualifiedName()));
    Map<String, EntityReference> targetFQNFromES =
        getGlossaryUsageFromES(term.getFullyQualifiedName(), targetFQNHashesFromDb);

    for (String fqnHash : targetFQNHashesFromDb) {
      // Update Result Processed
      result.setNumberOfRowsProcessed(result.getNumberOfRowsProcessed() + 1);

      Map<String, List<TagLabel>> allAssetTags =
          daoCollection.tagUsageDAO().getTagsByPrefix(fqnHash, "%", false);

      EntityReference refDetails = targetFQNFromES.get(fqnHash);

      try {
        // Assets FQN is not available / we can use fqnHash for now
        checkMutuallyExclusiveForParentAndSubField(
            term.getFullyQualifiedName(), fqnHash, allAssetTags, glossaryTagsToValidate, true);
        if (refDetails != null) {
          success.add(new BulkResponse().withRequest(refDetails));
        } else {
          success.add(
              new BulkResponse()
                  .withRequest(
                      new EntityReference()
                          .withFullyQualifiedName(fqnHash)
                          .withType(NO_SEARCH_DOCUMENT_TYPE))
                  .withMessage(ES_MISSING_DATA));
        }
        result.setNumberOfRowsPassed(result.getNumberOfRowsPassed() + 1);
      } catch (IllegalArgumentException ex) {
        if (refDetails != null) {
          failures.add(new BulkResponse().withRequest(refDetails).withMessage(ex.getMessage()));
        } else {
          failures.add(
              new BulkResponse()
                  .withRequest(
                      new EntityReference()
                          .withFullyQualifiedName(fqnHash)
                          .withType(NO_SEARCH_DOCUMENT_TYPE))
                  .withMessage(String.format("%s %s", ex.getMessage(), ES_MISSING_DATA)));
        }
        result.setNumberOfRowsFailed(result.getNumberOfRowsFailed() + 1);
      }
    }

    // Add Failed And Suceess Request
    result.withFailedRequest(failures).withSuccessRequest(success);

    // Set Final Status
    result.withStatus(
        deriveBulkOperationStatus(
            result.getNumberOfRowsPassed(), result.getNumberOfRowsProcessed()));

    return result;
  }

  /**
   * Keeps the result rows about assets the caller may view; the counts and status still cover every
   * asset, so the caller learns the outcome without the details of assets they cannot open.
   */
  public BulkOperationResult viewableRowsOnly(
      SecurityContext securityContext,
      ViewPermissionFilter viewFilter,
      BulkOperationResult result) {
    return DefaultAuthorizer.getSubjectContext(securityContext).isAdmin()
        ? result
        : withRowsKept(result, viewableAmong(securityContext, viewFilter, rowsOf(result)));
  }

  private static List<BulkResponse> rowsOf(BulkOperationResult result) {
    List<BulkResponse> rows = new ArrayList<>(listOrEmpty(result.getSuccessRequest()));
    rows.addAll(listOrEmpty(result.getFailedRequest()));
    return rows;
  }

  /** Which of {@code rows} the caller may view, their assets checked in one batch. */
  private static Predicate<BulkResponse> viewableAmong(
      SecurityContext securityContext, ViewPermissionFilter viewFilter, List<BulkResponse> rows) {
    Map<String, EntityReference> tables = tablesOfColumns(rows);
    List<EntityReference> targets =
        rows.stream().map(row -> viewTarget(row, tables)).filter(Objects::nonNull).toList();
    Set<UUID> viewable = viewFilter.viewableIds(securityContext, targets);
    return row ->
        namesNoAsset(row)
            || Optional.ofNullable(viewTarget(row, tables))
                .map(target -> viewable.contains(target.getId()))
                .orElse(false);
  }

  private static BulkOperationResult withRowsKept(
      BulkOperationResult result, Predicate<BulkResponse> isViewable) {
    return result
        .withSuccessRequest(rowsKept(result.getSuccessRequest(), isViewable))
        .withFailedRequest(rowsKept(result.getFailedRequest(), isViewable));
  }

  private static List<BulkResponse> rowsKept(
      List<BulkResponse> rows, Predicate<BulkResponse> isViewable) {
    return listOrEmpty(rows).stream()
        .filter(isViewable)
        .map(GlossaryTermRepository::withoutAssetDetails)
        .toList();
  }

  /** A row for an asset search has no document for keeps only the generic message. */
  private static BulkResponse withoutAssetDetails(BulkResponse row) {
    return isNoSearchDocument(row)
        ? new BulkResponse()
            .withRequest(row.getRequest())
            .withStatus(row.getStatus())
            .withHasSideEffects(row.getHasSideEffects())
            .withMessage(ES_MISSING_DATA)
        : row;
  }

  /** The entity whose view permission decides a row: the asset, or a column's table. */
  private static EntityReference viewTarget(BulkResponse row, Map<String, EntityReference> tables) {
    EntityReference asset = assetOf(row);
    if (asset == null || !Entity.TABLE_COLUMN.equals(asset.getType())) {
      return asset;
    }
    return tables.get(tableFqnOf(asset.getFullyQualifiedName()));
  }

  /** The tables of the column rows, loaded in one batch and keyed by table FQN. */
  private static Map<String, EntityReference> tablesOfColumns(List<BulkResponse> rows) {
    List<String> tableFqns = tableFqnsOfColumns(rows);
    return tableFqns.isEmpty() ? Map.of() : tablesByFqn(tableFqns);
  }

  private static List<String> tableFqnsOfColumns(List<BulkResponse> rows) {
    return rows.stream()
        .map(GlossaryTermRepository::assetOf)
        .filter(asset -> asset != null && Entity.TABLE_COLUMN.equals(asset.getType()))
        .map(asset -> tableFqnOf(asset.getFullyQualifiedName()))
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  private static Map<String, EntityReference> tablesByFqn(List<String> tableFqns) {
    return Entity.getEntityRepository(Entity.TABLE).findByNames(tableFqns, Include.ALL).stream()
        .collect(
            Collectors.toMap(
                EntityInterface::getFullyQualifiedName,
                EntityInterface::getEntityReference,
                (first, second) -> first));
  }

  private static String tableFqnOf(String columnFqn) {
    try {
      return columnFqn == null ? null : FullyQualifiedName.getTableFQN(columnFqn);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /**
   * A row that names no asset stays (e.g. "Nothing to Validate.", or an asset search has no
   * document for, which carries only an FQN hash).
   */
  private static boolean namesNoAsset(BulkResponse row) {
    return row.getRequest() == null || isNoSearchDocument(row);
  }

  private static boolean isNoSearchDocument(BulkResponse row) {
    return row.getRequest() instanceof EntityReference ref
        && ref.getId() == null
        && NO_SEARCH_DOCUMENT_TYPE.equals(ref.getType());
  }

  private static EntityReference assetOf(BulkResponse row) {
    return row.getRequest() instanceof EntityReference ref && ref.getId() != null ? ref : null;
  }

  /** The assets tagged with the term, soft deleted ones included, keyed by FQN hash. */
  protected Map<String, EntityReference> getGlossaryUsageFromES(
      String glossaryFqn, Set<String> fqnHashes) {
    Map<String, EntityReference> assetsByHash = new HashMap<>();
    TaggedAssetLookup lookup =
        new TaggedAssetLookup(
            searchRepository.getSearchGateway(),
            searchRepository.getIndexOrAliasName(GLOBAL_SEARCH_ALIAS),
            searchRepository
                .getIndexMapping(Entity.TEST_CASE)
                .getIndexName(searchRepository.getClusterAlias()),
            AccessScope.system(SystemReason.GLOSSARY_ASSET_SYNC));
    for (boolean deleted : new boolean[] {false, true}) {
      try {
        lookup.addAssets(glossaryFqn, fqnHashes, deleted, assetsByHash);
      } catch (Exception ex) {
        LOG.error("Error while getting glossary usage from ES for validation", ex);
      }
    }
    return assetsByHash;
  }

  public BulkOperationResult bulkRemoveGlossaryToAssets(
      UUID glossaryTermId, AddGlossaryToAssetsRequest request, PatchRequester requester) {
    GlossaryTerm term = this.get(null, glossaryTermId, getFields("id"));
    BulkOperationResult result =
        AssetTagLabelService.removeFromAssets(assetsRequest(term, request, requester));
    if (!Boolean.TRUE.equals(request.getDryRun())) {
      dropPendingOnRemovedAssets(term, result, requester);
    }
    return result;
  }

  /**
   * Drops the term's pending labels on the assets it was removed from, held ones included: a
   * pending label is not shown, so taking it back is not a change a reviewer sees. A pending-only
   * removal patches nothing, so the asset is not authorized by the patch; the caller must be allowed
   * to edit the asset's glossary terms, and an asset they may not edit is reported as failed.
   */
  private void dropPendingOnRemovedAssets(
      GlossaryTerm term, BulkOperationResult result, PatchRequester requester) {
    List<BulkResponse> passed = new ArrayList<>();
    List<BulkResponse> denied = new ArrayList<>();
    for (BulkResponse response : listOrEmpty(result.getSuccessRequest())) {
      if (response.getRequest() instanceof EntityReference asset && isAddressed(asset)) {
        try {
          requester
              .authorizer()
              .authorize(
                  requester.securityContext(),
                  new OperationContext(owningType(asset), MetadataOperation.EDIT_GLOSSARY_TERMS),
                  new ResourceContext<>(owningType(asset), owningId(asset), null));
          // Each chunk is an idempotent, self-committing DELETE, so a deadlock victim can rerun.
          DeadlockRetry.run(() -> GlossaryTermPendingLabels.dropPendingOn(term, asset));
          passed.add(response);
        } catch (AuthorizationException e) {
          denied.add(
              response
                  .withStatus(Response.Status.FORBIDDEN.getStatusCode())
                  .withMessage(e.getMessage()));
        }
      } else {
        passed.add(response);
      }
    }
    if (!denied.isEmpty()) {
      List<BulkResponse> failed = new ArrayList<>(listOrEmpty(result.getFailedRequest()));
      failed.addAll(denied);
      result
          .withSuccessRequest(passed)
          .withFailedRequest(failed)
          .withNumberOfRowsPassed(passed.size())
          .withNumberOfRowsFailed(failed.size())
          .withStatus(passed.isEmpty() ? ApiStatus.FAILURE : ApiStatus.PARTIAL_SUCCESS);
    }
  }

  // A column is addressed by its FQN, any other asset by its id.
  private static boolean isAddressed(EntityReference asset) {
    return Entity.TABLE_COLUMN.equals(asset.getType())
        ? asset.getFullyQualifiedName() != null
        : asset.getId() != null;
  }

  // A column is authorized as its table.
  private static String owningType(EntityReference asset) {
    return Entity.TABLE_COLUMN.equals(asset.getType()) ? Entity.TABLE : asset.getType();
  }

  private static UUID owningId(EntityReference asset) {
    return Entity.TABLE_COLUMN.equals(asset.getType())
        ? Entity.getEntityReferenceByName(
                Entity.TABLE,
                ChildFieldResolver.parentFqnOf(asset.getFullyQualifiedName(), Entity.TABLE),
                Include.NON_DELETED)
            .getId()
        : asset.getId();
  }

  protected EntityReference getGlossary(GlossaryTerm term) {
    if (term.getGlossary() != null) {
      return term.getGlossary();
    }

    Relationship preferred = term.getParent() != null ? Relationship.HAS : Relationship.CONTAINS;
    EntityReference glossaryRef = getFromEntityRef(term.getId(), preferred, GLOSSARY, false);
    if (glossaryRef != null) {
      return glossaryRef;
    }

    // Parent resolution can be unavailable for some list/read paths (for example, when the parent
    // term was removed). In that case, fallback to the alternate glossary relationship type.
    Relationship fallback =
        preferred == Relationship.HAS ? Relationship.CONTAINS : Relationship.HAS;
    glossaryRef = getFromEntityRef(term.getId(), fallback, GLOSSARY, false);
    if (glossaryRef != null) {
      return glossaryRef;
    }

    return getFromEntityRef(term.getId(), preferred, GLOSSARY, true);
  }

  public EntityReference getGlossary(String id) {
    return Entity.getEntityReferenceById(GLOSSARY, UUID.fromString(id), ALL);
  }

  @Override
  public EntityRepository<GlossaryTerm>.EntityUpdater getUpdater(
      GlossaryTerm original, GlossaryTerm updated, Operation operation, ChangeSource changeSource) {
    return new GlossaryTermUpdater(original, updated, operation);
  }

  @Override
  protected void postCreate(GlossaryTerm entity) {
    super.postCreate(entity);
  }

  /**
   * Labels applied while the term waited for approval are shown once it is approved and dropped
   * once it is rejected. This runs after the term is stored, on every update path, bulk included,
   * so neither happens for a status change that was never saved.
   */
  @Override
  protected void postUpdate(GlossaryTerm original, GlossaryTerm updated) {
    super.postUpdate(original, updated);
    EntityStatus to = updated.getEntityStatus();
    if (to != null && (to != original.getEntityStatus() || changesStatus(updated))) {
      if (to == EntityStatus.APPROVED) {
        PostCommitActionQueue.runOrDefer(() -> GlossaryTermPendingLabels.showWhenApproved(updated));
      } else if (to == EntityStatus.REJECTED) {
        GlossaryTermPendingLabels.dropRejected(updated);
      }
    }
  }

  // Edits by one user within a session are consolidated into one version, and `original` is then
  // the version before the session: a term deprecated and approved again in that session looks
  // unchanged against it. The request's own change still records the status it moved from.
  private static boolean changesStatus(GlossaryTerm updated) {
    ChangeDescription requestChange = updated.getIncrementalChangeDescription();
    return requestChange != null
        && Stream.concat(
                listOrEmpty(requestChange.getFieldsUpdated()).stream(),
                listOrEmpty(requestChange.getFieldsAdded()).stream())
            .anyMatch(field -> FIELD_ENTITY_STATUS.equals(field.getName()));
  }

  @Override
  protected void postDelete(GlossaryTerm entity, boolean hardDelete) {
    super.postDelete(entity, hardDelete);
    removeDeletedLabelFromAssets(TagSource.GLOSSARY, entity.getFullyQualifiedName());

    PolicyConditionUpdater.updateAllPolicyConditions(
        condition ->
            PolicyConditionUpdater.removeFromCondition(
                condition, entity.getFullyQualifiedName(), PolicyConditionUpdater.TAG_FUNCTIONS));
  }

  @Override
  protected EntityReference getParentReference(GlossaryTerm entity) {
    return entity.getParent() != null ? entity.getParent() : entity.getGlossary();
  }

  /**
   * A term's childrenCount counts every nested term by FQN prefix, so each ancestor term counts this
   * one. The first FQN part is the glossary, which counts nothing.
   */
  @Override
  protected List<EntityReference> getCountingParents(GlossaryTerm entity) {
    String[] parts = FullyQualifiedName.split(entity.getFullyQualifiedName());
    List<EntityReference> ancestors = new ArrayList<>();
    for (int depth = 2; depth < parts.length; depth++) {
      ancestors.add(
          new EntityReference()
              .withType(GLOSSARY_TERM)
              .withFullyQualifiedName(
                  FullyQualifiedName.build(Arrays.copyOfRange(parts, 0, depth))));
    }
    return ancestors;
  }

  @Override
  public EntityInterface<?> getParentEntity(GlossaryTerm entity, String fields) {
    return entity.getParent() != null
        ? Entity.getEntity(entity.getParent(), fields, Include.ALL)
        : Entity.getEntity(entity.getGlossary(), fields, Include.ALL);
  }

  public List<EntityInterface<?>> getParentEntities(List<GlossaryTerm> entities, String fields) {
    List<EntityInterface<?>> result = new ArrayList<>();
    if (CollectionUtils.isEmpty(entities)) {
      return result;
    }
    List<EntityReference> parents =
        entities.stream().map(GlossaryTerm::getParent).filter(Objects::nonNull).distinct().toList();
    result.addAll(Entity.getEntities(parents, fields, Include.ALL));
    List<EntityReference> glossaries =
        entities.stream()
            .map(GlossaryTerm::getGlossary)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
    result.addAll(Entity.getEntities(glossaries, getInheritableFields(GLOSSARY), Include.ALL));
    return result;
  }

  private void addGlossaryRelationship(GlossaryTerm term) {
    Relationship relationship = term.getParent() != null ? Relationship.HAS : Relationship.CONTAINS;
    addRelationship(
        term.getGlossary().getId(), term.getId(), GLOSSARY, GLOSSARY_TERM, relationship);
  }

  private void addParentRelationship(GlossaryTerm term) {
    if (term.getParent() != null) {
      addRelationship(
          term.getParent().getId(),
          term.getId(),
          GLOSSARY_TERM,
          GLOSSARY_TERM,
          Relationship.CONTAINS);
    }
  }

  private void validateHierarchy(GlossaryTerm term) {
    if (term.getParent() == null) {
      return;
    }

    if (term.getId() != null
        && term.getParent().getId() != null
        && term.getId().equals(term.getParent().getId())) {
      throw new IllegalArgumentException(
          String.format(
              "Invalid hierarchy: Term '%s' cannot be its own parent",
              term.getFullyQualifiedName()));
    }

    // Check by FQN to catch cases where UUIDs might differ (e.g., CSV import with new UUID)
    if (term.getFullyQualifiedName() != null
        && term.getParent().getFullyQualifiedName() != null
        && term.getFullyQualifiedName().equals(term.getParent().getFullyQualifiedName())) {
      throw new IllegalArgumentException(
          String.format(
              "Invalid hierarchy: Term '%s' cannot be its own parent",
              term.getFullyQualifiedName()));
    }

    // Check if term name matches parent name (catches CSV import circular reference)
    // Example: parent name = "term1", term name = "term1" indicates self-reference
    if (term.getName() != null
        && term.getParent().getName() != null
        && term.getName().equals(term.getParent().getName())) {
      throw new IllegalArgumentException(
          String.format(
              "Invalid hierarchy: Term '%s' cannot be its own parent",
              term.getParent().getFullyQualifiedName()));
    }

    // Check for circular references by traversing the entire parent chain in the database
    // We track visited terms to detect cycles
    if (term.getId() != null && term.getParent().getId() != null) {
      Set<UUID> visitedTerms = new HashSet<>();
      visitedTerms.add(term.getId());
      UUID currentParentId = term.getParent().getId();

      while (currentParentId != null) {
        if (visitedTerms.contains(currentParentId)) {
          // Fqn is changed, so we need the old fqn for proper error message
          GlossaryTerm originalTerm =
              Entity.getEntity(GLOSSARY_TERM, term.getId(), "fullyQualifiedName", Include.ALL);
          throw new IllegalArgumentException(
              String.format(
                  "Circular reference detected: Cannot set parent relationship as it would create a cycle. "
                      + "Term '%s' (or one of its descendants) already exists in the parent chain.",
                  originalTerm.getFullyQualifiedName()));
        }

        visitedTerms.add(currentParentId);

        List<EntityRelationshipRecord> parentRelationships =
            daoCollection
                .relationshipDAO()
                .findFrom(
                    currentParentId, GLOSSARY_TERM, Relationship.CONTAINS.ordinal(), GLOSSARY_TERM);

        if (parentRelationships.isEmpty()) {
          break;
        }
        currentParentId = parentRelationships.getFirst().getId();
      }
    }
  }

  private void updateAssetIndexes(UUID id, String oldFqn, String newFqn) {
    searchRepository.deferIfFlushScopeActive(
        () ->
            searchRepository
                .getSearchClient()
                .updateGlossaryTermByFqnPrefix(GLOBAL_SEARCH_ALIAS, oldFqn, newFqn, TAGS_FQN),
        "updateGlossaryTermByFqnPrefix",
        null,
        newFqn,
        Entity.GLOSSARY_TERM);
    searchRepository.refreshChunkAccessAfterRename(Entity.GLOSSARY_TERM, id, oldFqn, newFqn);
  }

  private void updateEntityLinks(String oldFqn, String newFqn, GlossaryTerm updated) {
    daoCollection.fieldRelationshipDAO().renameByToFQN(oldFqn, newFqn);

    ConversationRepository conversations = Entity.getConversationRepository();
    conversations.updateEntityReference(updated.getEntityReference(), oldFqn);

    List<EntityReference> childTerms =
        findTo(updated.getId(), GLOSSARY_TERM, Relationship.CONTAINS, GLOSSARY_TERM);

    for (EntityReference child : childTerms) {
      String childNewFqn = child.getFullyQualifiedName();
      oldFqnForRenamedDescendant(oldFqn, newFqn, childNewFqn)
          .ifPresent(childOldFqn -> conversations.updateEntityReference(child, childOldFqn));
    }
  }

  static Optional<String> oldFqnForRenamedDescendant(
      String oldFqn, String newFqn, String descendantNewFqn) {
    if (nullOrEmpty(descendantNewFqn) || !descendantNewFqn.startsWith(newFqn)) {
      return Optional.empty();
    }
    return Optional.of(oldFqn + descendantNewFqn.substring(newFqn.length()));
  }

  private List<GlossaryTerm> getNestedTerms(GlossaryTerm glossaryTerm) {
    // Get all the hierarchically nested child terms of the glossary term
    List<String> jsons =
        daoCollection.glossaryTermDAO().getNestedTerms(glossaryTerm.getFullyQualifiedName());
    return JsonUtils.readObjects(jsons, GlossaryTerm.class);
  }

  private void fetchAndSetRelatedTerms(List<GlossaryTerm> entities, Fields fields) {
    if (fields.contains("relatedTerms") && !entities.isEmpty()) {
      final Map<UUID, List<TermRelation>> relatedTermsMap = relatedTermsByTermId(entities);
      if (!relatedTermsMap.isEmpty()) {
        entities.forEach(
            term ->
                term.setRelatedTerms(
                    relatedTermsMap.getOrDefault(term.getId(), Collections.emptyList())));
      }
    }
  }

  /**
   * One stored RELATED_TO row. Its stored type reads from source to target; the target sees the
   * inverse.
   */
  record RelatedTermEdge(
      UUID sourceId,
      UUID targetId,
      TermRelationMetadata metadata,
      RelationshipType storedType,
      RelationshipType inverseType) {}

  /**
   * Resolves each relation type once per call. The resolver reads the database on every lookup,
   * and a page of terms carries thousands of relations but only a handful of types. Bounded by
   * the number of registered relationship types and dropped when the call returns.
   */
  private final class RelationTypesInCall {
    private final Map<String, RelationshipType> typesByName = new HashMap<>();
    private final Map<String, String> inverseOrSelfByName = new HashMap<>();

    RelationshipType type(String name) {
      return typesByName.computeIfAbsent(name, relationshipTypeResolver::require);
    }

    String inverseOrSelf(String name) {
      return inverseOrSelfByName.computeIfAbsent(
          name,
          key ->
              relationshipTypeResolver
                  .inverseOf(type(key))
                  .map(RelationshipType::getName)
                  .orElse(key));
    }
  }

  private Map<UUID, List<TermRelation>> relatedTermsByTermId(List<GlossaryTerm> entities) {
    final Set<String> termIds =
        entities.stream().map(GlossaryTerm::getId).map(UUID::toString).collect(Collectors.toSet());
    final RelationTypesInCall relationTypes = new RelationTypesInCall();
    final List<RelatedTermEdge> edges = uniqueRelatedTermEdges(termIds, relationTypes);
    final Map<UUID, EntityReference> termRefs = relatedTermReferences(edges);
    final Map<UUID, List<TermRelation>> relatedTermsMap = new HashMap<>();
    for (RelatedTermEdge edge : edges) {
      addRelation(relatedTermsMap, edge, edge.sourceId(), termRefs.get(edge.targetId()));
      addRelation(relatedTermsMap, edge, edge.targetId(), termRefs.get(edge.sourceId()));
    }
    relatedTermsMap.values().forEach(relations -> relations.sort(TERM_RELATION_ORDER));
    return relatedTermsMap;
  }

  static void addRelation(
      Map<UUID, List<TermRelation>> relatedTermsMap,
      RelatedTermEdge edge,
      UUID ownerId,
      EntityReference otherTerm) {
    if (otherTerm != null) {
      final RelationshipType relationType =
          ownerId.equals(edge.sourceId()) ? edge.storedType() : edge.inverseType();
      relatedTermsMap
          .computeIfAbsent(ownerId, k -> new ArrayList<>())
          .add(buildTermRelation(edge.metadata(), otherTerm, relationType));
    }
  }

  // A row can be found from both ends when both terms are on the page; the pair key keeps one.
  private List<RelatedTermEdge> uniqueRelatedTermEdges(
      Set<String> termIds, RelationTypesInCall relationTypes) {
    final Set<String> processedPairs = new HashSet<>();
    final List<RelatedTermEdge> edges = new ArrayList<>();
    for (CollectionDAO.EntityRelationshipObject row :
        Stream.concat(
                findFromRecordsBatch(termIds, GLOSSARY_TERM, Relationship.RELATED_TO, GLOSSARY_TERM)
                    .stream(),
                findToRecordsBatch(termIds, GLOSSARY_TERM, Relationship.RELATED_TO, GLOSSARY_TERM)
                    .stream())
            .toList()) {
      final TermRelationMetadata metadata = termRelationMetadataCodec.decode(row.getJson());
      final String relationType = metadata.getRelationType();
      final RelatedTermEdge edge =
          relatedTermEdge(
              row,
              metadata,
              relationTypes.type(relationType),
              relationTypes.type(relationTypes.inverseOrSelf(relationType)));
      addIfUnseen(edges, processedPairs, edge, relationType);
    }
    return edges;
  }

  static RelatedTermEdge relatedTermEdge(
      CollectionDAO.EntityRelationshipObject row,
      TermRelationMetadata metadata,
      RelationshipType storedType,
      RelationshipType inverseType) {
    return new RelatedTermEdge(
        UUID.fromString(row.getFromId()),
        UUID.fromString(row.getToId()),
        metadata,
        storedType,
        inverseType);
  }

  static void addIfUnseen(
      List<RelatedTermEdge> edges,
      Set<String> processedPairs,
      RelatedTermEdge edge,
      String storedRelationType) {
    final UUID sourceId = edge.sourceId();
    final UUID targetId = edge.targetId();
    final String pairKey =
        sourceId.compareTo(targetId) < 0
            ? sourceId + ":" + targetId + ":" + storedRelationType
            : targetId + ":" + sourceId + ":" + storedRelationType;
    if (processedPairs.add(pairKey)) {
      edges.add(edge);
    }
  }

  // One IN-query for every term a page of relations touches, instead of a lookup per relation.
  private static Map<UUID, EntityReference> relatedTermReferences(List<RelatedTermEdge> edges) {
    final List<UUID> ids =
        edges.stream()
            .flatMap(edge -> Stream.of(edge.sourceId(), edge.targetId()))
            .distinct()
            .toList();
    final Map<UUID, EntityReference> references =
        ids.isEmpty()
            ? Map.of()
            : Entity.getEntityReferencesByIds(GLOSSARY_TERM, ids, ALL).stream()
                .collect(Collectors.toMap(EntityReference::getId, ref -> ref, (a, b) -> a));
    warnAboutUnloadableTerms(ids, references);
    return references;
  }

  // A relation whose other term cannot be loaded is left out rather than failing the whole page.
  private static void warnAboutUnloadableTerms(
      List<UUID> ids, Map<UUID, EntityReference> references) {
    final List<UUID> missing = ids.stream().filter(id -> !references.containsKey(id)).toList();
    if (!missing.isEmpty()) {
      LOG.warn(
          "Leaving out relations to glossary terms {}: they have RELATED_TO rows but could not be loaded",
          missing);
    }
  }

  private static TermRelation buildTermRelation(
      TermRelationMetadata metadata, EntityReference term, RelationshipType relationshipType) {
    return new TermRelation()
        .withId(metadata.getId())
        .withTerm(term)
        .withRelationType(relationshipType.getName())
        .withRelationshipType(relationshipType.getEntityReference())
        .withProvenance(metadata.getProvenance())
        .withStatus(metadata.getStatus())
        .withCreatedBy(metadata.getCreatedBy())
        .withCreatedAt(metadata.getCreatedAt());
  }

  private void fetchAndSetParentOrGlossary(List<GlossaryTerm> terms, Fields fields) {
    if (terms == null || terms.isEmpty()) {
      return;
    }

    List<String> entityIds =
        terms.stream().map(GlossaryTerm::getId).map(UUID::toString).distinct().toList();

    List<CollectionDAO.EntityRelationshipObject> parentRecords =
        daoCollection
            .relationshipDAO()
            .findFromBatch(entityIds, Relationship.CONTAINS.ordinal(), entityType, entityType);

    Map<UUID, EntityReference> parentMap = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject rec : parentRecords) {
      parentMap.put(
          UUID.fromString(rec.getToId()),
          Entity.getEntityReferenceById(
              rec.getFromEntity(), UUID.fromString(rec.getFromId()), ALL));
    }

    // Set parent references on GlossaryTerms
    for (GlossaryTerm term : terms) {
      EntityReference parentRef = parentMap.get(term.getId());
      if (parentRef != null) {
        term.setParent(parentRef);
      }
    }

    List<String> hasRelationIds =
        terms.stream()
            .filter(term -> term.getParent() != null)
            .map(GlossaryTerm::getId)
            .map(UUID::toString)
            .toList();

    List<String> containsRelationIds =
        terms.stream()
            .filter(term -> term.getParent() == null)
            .map(GlossaryTerm::getId)
            .map(UUID::toString)
            .toList();

    List<CollectionDAO.EntityRelationshipObject> hasRecords = Collections.emptyList();
    if (!hasRelationIds.isEmpty()) {
      hasRecords =
          daoCollection
              .relationshipDAO()
              .findFromBatch(hasRelationIds, Relationship.HAS.ordinal(), GLOSSARY);
    }

    List<CollectionDAO.EntityRelationshipObject> containsRecords = Collections.emptyList();
    if (!containsRelationIds.isEmpty()) {
      containsRecords =
          daoCollection
              .relationshipDAO()
              .findFromBatch(containsRelationIds, Relationship.CONTAINS.ordinal(), GLOSSARY);
    }

    List<CollectionDAO.EntityRelationshipObject> allRecords = new ArrayList<>();
    allRecords.addAll(hasRecords);
    allRecords.addAll(containsRecords);

    // Map to entity ID -> glossary reference
    Map<UUID, EntityReference> glossaryMap = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject rec : allRecords) {
      glossaryMap.put(
          UUID.fromString(rec.getToId()),
          Entity.getEntityReferenceById(
              rec.getFromEntity(), UUID.fromString(rec.getFromId()), ALL));
    }

    for (GlossaryTerm term : terms) {
      EntityReference glossaryRef = glossaryMap.get(term.getId());
      if (glossaryRef != null) {
        term.setGlossary(glossaryRef);
      }
    }
  }

  private void fetchAndSetUsageCount(List<GlossaryTerm> entities, Fields fields) {
    if (!fields.contains("usageCount") || entities.isEmpty()) {
      return;
    }
    // TODO: modify to use a single db query
    for (GlossaryTerm entity : entities) {
      entity.withUsageCount(getUsageCount(entity));
    }
  }

  private static void normalizeEmptyProperties(GlossaryTerm term) {
    GlossaryTermPropertyRules.removeEmptyValues(term.getPropertyValues());
    if (nullOrEmpty(term.getPropertyDefinitions())) {
      term.setPropertyDefinitions(null);
    }
    if (nullOrEmpty(term.getPropertyValues())) {
      term.setPropertyValues(null);
    }
  }

  /**
   * A copy of a term a write answers with, carrying {@code effectiveProperties} as a read of that
   * field does. The updater clears the field and a client that stores the response would otherwise
   * lose the inherited properties until it reads again.
   */
  public GlossaryTerm withEffectiveProperties(GlossaryTerm written) {
    GlossaryTerm answer = written;
    if (written.getFullyQualifiedName() != null && !Boolean.TRUE.equals(written.getDeleted())) {
      answer = JsonUtils.deepCopy(written, GlossaryTerm.class);
      propertyGuard.setEffectiveProperties(List.of(answer));
    }
    return answer;
  }

  /**
   * Whether the change stored on {@code term} only takes away values of properties the term no
   * longer has, as the removal after a definition change writes it.
   */
  public boolean onlyLostUndeclaredValues(GlossaryTerm term, ChangeDescription change) {
    GlossaryTerm scoped = JsonUtils.deepCopy(term, GlossaryTerm.class);
    propertyGuard.setEffectiveProperties(List.of(scoped));
    Set<String> declared =
        listOrEmpty(scoped.getEffectiveProperties()).stream()
            .map(effective -> effective.getProperty().getName())
            .collect(Collectors.toSet());
    return GlossaryTermPropertyRemoval.removesOnlyUndeclared(change, declared);
  }

  private void fetchAndSetEffectiveProperties(List<GlossaryTerm> entities, Fields fields) {
    if (fields.contains("effectiveProperties") && !entities.isEmpty()) {
      propertyGuard.setEffectiveProperties(entities);
    }
  }

  private void fetchAndSetChildrenCount(List<GlossaryTerm> entities, Fields fields) {
    if (!fields.contains("childrenCount") || entities.isEmpty()) {
      return;
    }

    // Count all nested terms using FQN prefix matching for efficiency
    for (GlossaryTerm entity : entities) {
      int count = daoCollection.glossaryTermDAO().countNestedTerms(entity.getFullyQualifiedName());
      entity.setChildrenCount(count);
    }
  }

  private void checkDuplicateTerms(GlossaryTerm entity) {
    int count =
        daoCollection
            .glossaryTermDAO()
            .getGlossaryTermCountIgnoreCase(
                entity.getGlossary().getFullyQualifiedName(), entity.getName());
    if (count > 0) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.duplicateGlossaryTerm(
              entity.getName(), entity.getGlossary().getFullyQualifiedName()));
    }
  }

  private void checkDuplicateTermsForUpdate(GlossaryTerm original, GlossaryTerm updated) {
    if (!original.getName().equals(updated.getName())) {
      int count =
          daoCollection
              .glossaryTermDAO()
              .getGlossaryTermCountIgnoreCaseExcludingId(
                  updated.getGlossary().getFullyQualifiedName(),
                  updated.getName(),
                  original.getId().toString());
      if (count > 0) {
        throw new IllegalArgumentException(
            CatalogExceptionMessage.duplicateGlossaryTerm(
                updated.getName(), updated.getGlossary().getFullyQualifiedName()));
      }
    }
  }

  /** Handles entity updated from PUT and POST operation. */
  public class GlossaryTermUpdater extends EntityUpdater {
    private boolean renameProcessed = false;
    private boolean storedEditChecked = false;

    public GlossaryTermUpdater(GlossaryTerm original, GlossaryTerm updated, Operation operation) {
      super(original, updated, operation);
    }

    @Override
    protected boolean consolidateChanges(
        GlossaryTerm original, GlossaryTerm updated, Operation operation) {
      if (!Objects.equals(original.getRelatedTerms(), updated.getRelatedTerms())) {
        return false;
      }
      return super.consolidateChanges(original, updated, operation);
    }

    @Override
    protected void resetForRetryAttempt() {
      renameProcessed = false;
      storedEditChecked = false;
    }

    @Override
    protected Runnable locksBeforeFlush() {
      final List<GlossaryTermProperty> definitionsWritten =
          operation.isPut()
              ? GlossaryTermPropertyPermissions.afterPut(
                  original.getPropertyDefinitions(),
                  updated.getPropertyDefinitions(),
                  updatedByBot())
              : updated.getPropertyDefinitions();
      final GlossaryPropertyScopeLock lock =
          GlossaryPropertyScopeLock.ofTermWrite(original, updated, definitionsWritten);
      return () -> lock.take(daoCollection.glossaryDAO());
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      validateParent();
      compareAndUpdate("synonyms", this::run);
      compareAndUpdate(
          "references",
          () -> {
            updateReferences(original, updated);
          });
      compareAndUpdate(
          "conceptMappings",
          () -> {
            updateConceptMappings(original, updated);
          });
      compareAndUpdate("relatedTerms", () -> updateRelatedTerms(original, updated));
      updateTermProperties(GlossaryTermPropertyPass.of(consolidatingChanges, storedEditChecked));
      compareAndUpdateAny(() -> updateNameAndParent(updated), "name", "parent", "glossary");
      // Mutually exclusive cannot be updated
      updated.setMutuallyExclusive(original.getMutuallyExclusive());
      restrictAutomationProviderChange();
    }

    /**
     * Only a bot may make a term an automation's or stop it being one: either way it decides who
     * approves the term. A PATCH asking for it is refused; a PUT, whose provider defaults to user
     * when omitted, keeps the stored provider instead, as for system entities.
     */
    private void restrictAutomationProviderChange() {
      boolean changesAutomation =
          !Objects.equals(original.getProvider(), updated.getProvider())
              && (isProvidedByAutomation(original) || isProvidedByAutomation(updated));
      if (changesAutomation && !isWrittenByBot(updated.getUpdatedBy())) {
        if (operation.isPatch()) {
          throw new IllegalArgumentException(
              String.format(
                  "Only a bot can change whether an automation provides glossary term '%s'",
                  original.getFullyQualifiedName()));
        }
        updated.setProvider(original.getProvider());
      }
    }

    /**
     * Move a glossary term to a new parent or glossary. Only parent or glossary can be changed.
     *
     * <p>The FQN cascade rewrite and the entity-row store run inside a single JDBI transaction
     * (mirroring the standard update flush) so a mid-move failure — e.g. a tag rename that hits a DB
     * constraint — rolls back completely instead of leaving the term half-moved (FQN rewritten but
     * relationships/tag usages not). ES + cache writes are deferred and {@code postUpdate} runs
     * post-commit.
     */
    public void moveAndStore() {
      validateParent();
      final Runnable firstLocks = locksBeforeFlush();
      flushInOneTransaction(
          () -> {
            firstLocks.run();
            // The rules ran when the move was queued; a property declared since can break them.
            propertyGuard.checkMove(
                original,
                original.getFullyQualifiedName(),
                updated.getParent(),
                updated.getGlossary());
            changeDescription = new ChangeDescription().withPreviousVersion(original.getVersion());
            updateParent(original, updated); // Only update parent/glossary and FQN/relationships
            storeUpdate();
          });
      postUpdate(original, updated);
    }

    private boolean validateIfTagsAreEqual(
        List<TagLabel> originalTags, List<TagLabel> updatedTags) {
      Set<String> originalTagsFqn =
          listOrEmpty(originalTags).stream()
              .map(TagLabel::getTagFQN)
              .collect(Collectors.toCollection(TreeSet::new));
      Set<String> updatedTagsFqn =
          listOrEmpty(updatedTags).stream()
              .map(TagLabel::getTagFQN)
              .collect(Collectors.toCollection(TreeSet::new));

      // Validate if both are exactly equal
      return originalTagsFqn.equals(updatedTagsFqn);
    }

    @Override
    protected List<TagLabel> updateTags(
        String fqn, String fieldName, List<TagLabel> origTags, List<TagLabel> updatedTags) {
      final List<TagLabel> requestedTags = updatedTags;
      // Remove current entity tags in the database. It will be added back later from the merged tag
      // list.
      origTags = listOrEmpty(origTags);
      // updatedTags cannot be immutable list, as we are adding the origTags to updatedTags even if
      // its empty.
      updatedTags = Optional.ofNullable(updatedTags).orElse(new ArrayList<>());
      if (!(origTags.isEmpty() && updatedTags.isEmpty())
          && !validateIfTagsAreEqual(origTags, updatedTags)) {
        List<String> targetFQNHashes = daoCollection.tagUsageDAO().getTargetFQNHashForTag(fqn);
        for (String fqnHash : targetFQNHashes) {
          Map<String, List<TagLabel>> allAssetTags =
              daoCollection.tagUsageDAO().getTagsByPrefix(fqnHash, "%", false);

          checkMutuallyExclusiveForParentAndSubField("", fqnHash, allAssetTags, updatedTags, true);
        }

        // Remove current entity tags in the database. It will be added back later from the merged
        // tag
        // list.
        daoCollection.tagUsageDAO().deleteTagsByTarget(fqn);

        if (operation.isPut()) {
          // PUT operation merges tags in the request with what already exists
          EntityUtil.mergeTags(updatedTags, origTags);
          checkMutuallyExclusive(updatedTags);
        }

        List<TagLabel> addedTags = new ArrayList<>();
        List<TagLabel> deletedTags = new ArrayList<>();
        recordListChange(fieldName, origTags, updatedTags, addedTags, deletedTags, tagLabelMatch);
        updatedTags.sort(compareTagLabel);
        applyTags(updatedTags, fqn);
      }
      return updatedTags.isEmpty() ? requestedTags : updatedTags;
    }

    private void updateSynonyms(GlossaryTerm origTerm, GlossaryTerm updatedTerm) {
      List<String> origSynonyms = listOrEmpty(origTerm.getSynonyms());
      List<String> updatedSynonyms = listOrEmpty(updatedTerm.getSynonyms());

      List<String> added = new ArrayList<>();
      List<String> deleted = new ArrayList<>();
      recordListChange("synonyms", origSynonyms, updatedSynonyms, added, deleted, stringMatch);
    }

    private void updateTermProperties(GlossaryTermPropertyPass pass) {
      if (pass.checks()) {
        checkAndStoreProperties();
      }
      if (pass.records()) {
        recordPropertyDefinitionChanges();
        recordPropertyValueChanges();
      }
      if (pass.purges()) {
        removePropertyEntriesBelow(
            original.getFullyQualifiedName(),
            GlossaryTermPropertyGuard.namesLosingEntriesBelow(original, updated),
            new Writer(updated.getUpdatedBy(), updated.getUpdatedAt()));
        storedEditChecked = true;
      }
    }

    private void checkAndStoreProperties() {
      applyPutProtocolToProperties();
      PropertyWrite write = propertyGuard.checkEdit(original, updated);
      updated.setEffectiveProperties(null);
      propertyGuard.writeReferences(updated, write);
      normalizeEmptyProperties(updated);
    }

    // The protocol of extension and style: a PUT that omits a field keeps the stored one, a PUT
    // that sends one replaces it, and a bot PUT only adds to what is stored.
    private void applyPutProtocolToProperties() {
      if (!operation.isPut()) {
        return;
      }
      updated.setPropertyDefinitions(
          new ArrayList<>(
              GlossaryTermPropertyPermissions.afterPut(
                  original.getPropertyDefinitions(),
                  updated.getPropertyDefinitions(),
                  updatedByBot())));
      updated.setPropertyValues(
          GlossaryTermPropertyPermissions.valuesAfterPut(
              original.getPropertyValues(), updated.getPropertyValues(), updatedByBot()));
    }

    private void recordPropertyDefinitionChanges() {
      recordListChange(
          "propertyDefinitions",
          listOrEmpty(original.getPropertyDefinitions()),
          listOrEmpty(updated.getPropertyDefinitions()),
          new ArrayList<>(),
          new ArrayList<>(),
          Objects::equals);
    }

    // A definition that is deleted takes the value its term holds with it, so the values are
    // compared in a write that names only the definitions.
    @Override
    protected boolean shouldCompare(final String fieldName) {
      return super.shouldCompare(fieldName)
          || (fieldName != null
              && fieldName.startsWith(PROPERTY_VALUE_CHANGE_PREFIX)
              && super.shouldCompare(GlossaryPropertyPatchOperations.DEFINITIONS_FIELD));
    }

    private void recordPropertyValueChanges() {
      Map<String, List<String>> before = valuesOrEmpty(original);
      Map<String, List<String>> after = valuesOrEmpty(updated);
      Set<String> keys = new TreeSet<>(before.keySet());
      keys.addAll(after.keySet());
      for (String key : keys) {
        recordChange(PROPERTY_VALUE_CHANGE_PREFIX + key, before.get(key), after.get(key), true);
      }
    }

    private Map<String, List<String>> valuesOrEmpty(GlossaryTerm term) {
      return term.getPropertyValues() == null ? Map.of() : term.getPropertyValues();
    }

    private void updateReferences(GlossaryTerm origTerm, GlossaryTerm updatedTerm) {
      List<TermReference> origReferences = listOrEmpty(origTerm.getReferences());
      List<TermReference> updatedReferences = listOrEmpty(updatedTerm.getReferences());

      List<TermReference> added = new ArrayList<>();
      List<TermReference> deleted = new ArrayList<>();
      recordListChange(
          "references", origReferences, updatedReferences, added, deleted, termReferenceMatch);
    }

    private void updateConceptMappings(GlossaryTerm origTerm, GlossaryTerm updatedTerm) {
      List<ConceptMapping> originalMappings = listOrEmpty(origTerm.getConceptMappings());
      List<ConceptMapping> updatedMappings = listOrEmpty(updatedTerm.getConceptMappings());
      List<ConceptMapping> added = new ArrayList<>();
      List<ConceptMapping> deleted = new ArrayList<>();

      recordListChange(
          "conceptMappings",
          originalMappings,
          updatedMappings,
          added,
          deleted,
          (left, right) ->
              Objects.equals(left.getConceptIri(), right.getConceptIri())
                  && Objects.equals(left.getMappingType(), right.getMappingType())
                  && Objects.equals(left.getSchemeIri(), right.getSchemeIri())
                  && Objects.equals(left.getSource(), right.getSource()));
    }

    private void updateRelatedTerms(GlossaryTerm origTerm, GlossaryTerm updatedTerm) {
      List<TermRelation> origRelated = listOrEmpty(origTerm.getRelatedTerms());
      List<TermRelation> updatedRelated = listOrEmpty(updatedTerm.getRelatedTerms());

      List<TermRelation> added = new ArrayList<>();
      List<TermRelation> deleted = new ArrayList<>();

      recordListChange(
          "relatedTerms",
          origRelated,
          updatedRelated,
          added,
          deleted,
          (tr1, tr2) ->
              tr1.getTerm().getId().equals(tr2.getTerm().getId())
                  && relationTypeOrDefault(tr1).equals(relationTypeOrDefault(tr2))
                  && Objects.equals(tr1.getProvenance(), tr2.getProvenance())
                  && Objects.equals(tr1.getStatus(), tr2.getStatus()));

      final RestoredRelations restored = restoredMetadata(origTerm.getId(), deleted, added);
      for (TermRelation termRelation : deleted) {
        String delRelationType = relationTypeOrDefault(termRelation);
        deleteBidirectionalRelatedTo(
            origTerm.getId(), termRelation.getTerm().getId(), delRelationType);
        RdfUpdater.removeGlossaryTermRelation(
            origTerm.getId(), termRelation.getTerm().getId(), delRelationType);
      }

      validateRelationCardinality(origTerm.getId(), added, restored);

      final Supplier<Map<String, RelationshipType>> relationshipTypes =
          Suppliers.memoize(() -> relationshipTypesByName());
      for (TermRelation termRelation : added) {
        restoreTermRelation(
            origTerm,
            termRelation,
            restored.metadata(),
            updatedTerm.getUpdatedBy(),
            relationshipTypes);
      }

      updatedTerm.setRelatedTerms(updatedRelated.isEmpty() ? null : updatedRelated);
    }

    /**
     * Handle name and parent changes together using getOriginalFqn() for correct FQN tracking.
     * This ensures that during change consolidation, we use the correct original FQN.
     */
    public void updateNameAndParent(GlossaryTerm updated) {
      UUID oldParentId = getId(original.getParent());
      UUID newParentId = getId(updated.getParent());
      final boolean parentChanged = !Objects.equals(oldParentId, newParentId);

      UUID oldGlossaryId = getId(original.getGlossary());
      UUID newGlossaryId = getId(updated.getGlossary());
      final boolean glossaryChanged = !Objects.equals(oldGlossaryId, newGlossaryId);

      String oldFqn = getOriginalFqn();
      setFullyQualifiedName(updated);
      String newFqn = updated.getFullyQualifiedName();

      if (oldFqn.equals(newFqn)) {
        return;
      }

      if (renameProcessed) {
        return;
      }
      renameProcessed = true;

      if (ProviderType.SYSTEM.equals(original.getProvider())) {
        throw new IllegalArgumentException(
            CatalogExceptionMessage.systemEntityRenameNotAllowed(original.getName(), entityType));
      }

      String[] oldParts = FullyQualifiedName.split(oldFqn);
      String oldTermName = oldParts.length > 0 ? oldParts[oldParts.length - 1] : oldFqn;
      boolean nameChanged = !oldTermName.equals(updated.getName());

      if (nameChanged) {
        checkDuplicateTermsForUpdate(original, updated);
      }

      LOG.info("Glossary term FQN changed from {} to {}", oldFqn, newFqn);
      // Drop cache entries for every child term under this renamed term BEFORE the DB rewrite.
      // Capture the descendants so the post-write pass can re-evict any entry a racing reader
      // re-populated with the pre-rename row between this call and glossaryTermDAO.updateFqn.
      // The pass below runs after updateFqn but inside this transaction — see
      // EntityRepository.invalidateCacheForRenameCascade for the residual pre-commit window.
      List<EntityDAO.EntityIdFqnPair> renamedTerms =
          EntityRepository.invalidateCacheForRenameCascade(Entity.GLOSSARY_TERM, oldFqn);
      // Drop cached entity JSON / bundle for every entity tagged with this term (or any
      // descendant). Done BEFORE the DB rename so the search lookup still matches by old FQN.
      EntityRepository.invalidateCacheForTaggedEntitiesAndDescendants(Entity.GLOSSARY_TERM, oldFqn);
      daoCollection.glossaryTermDAO().updateFqn(oldFqn, newFqn);
      daoCollection.tagUsageDAO().rename(TagSource.GLOSSARY.ordinal(), oldFqn, newFqn);

      daoCollection.tagUsageDAO().deleteTagsByTarget(oldFqn);
      List<TagLabel> updatedTags = updated.getTags();
      updatedTags.sort(compareTagLabel);
      applyTags(updatedTags, newFqn);
      daoCollection
          .tagUsageDAO()
          .renameByTargetFQNHash(TagSource.CLASSIFICATION.ordinal(), oldFqn, newFqn);

      updateEntityLinks(oldFqn, newFqn, updated);

      PolicyConditionUpdater.updateAllPolicyConditions(
          condition ->
              PolicyConditionUpdater.renamePrefixInCondition(
                  condition, oldFqn, newFqn, PolicyConditionUpdater.TAG_FUNCTIONS));

      if (nameChanged) {
        recordChange("name", oldTermName, updated.getName());
      }

      if (glossaryChanged) {
        updateGlossaryRelationship(original, updated);
        updateChildrenGlossaryRelationships(original, updated);
        recordChange(
            "glossary", original.getGlossary(), updated.getGlossary(), true, entityReferenceMatch);
      }

      if (parentChanged) {
        updateGlossaryRelationship(original, updated);
        updateParentRelationship(original, updated);
        recordChange(
            "parent", original.getParent(), updated.getParent(), true, entityReferenceMatch);
      }

      if (parentChanged || glossaryChanged || nameChanged) {
        invalidateTerm(updated.getId());
        updateAssetIndexes(updated.getId(), oldFqn, newFqn);
      }

      EntityRepository.finishInvalidateCacheForRenameCascade(Entity.GLOSSARY_TERM, renamedTerms);
      reindexRenamedDescendants(Entity.GLOSSARY_TERM, renamedTerms, newFqn);
    }

    /**
     * Update parent/glossary relationships. Used by moveAndStore() for move operations.
     */
    private void updateParent(GlossaryTerm original, GlossaryTerm updated) {
      // Can't change parent and glossary both at the same time
      UUID oldParentId = getId(original.getParent());
      UUID newParentId = getId(updated.getParent());
      final boolean parentChanged = !Objects.equals(oldParentId, newParentId);

      UUID oldGlossaryId = getId(original.getGlossary());
      UUID newGlossaryId = getId(updated.getGlossary());
      final boolean glossaryChanged = !Objects.equals(oldGlossaryId, newGlossaryId);

      if (!parentChanged && !glossaryChanged) {
        return;
      }

      // Use getOriginalFqn() for correct FQN tracking during change consolidation
      String oldFqn = getOriginalFqn();
      setFullyQualifiedName(updated);
      String newFqn = updated.getFullyQualifiedName();

      // Drop cache entries for every child term under this moved term BEFORE the DB rewrite.
      // Capture the descendants so the post-write pass can re-evict any entry a racing reader
      // re-populated with the pre-rename row between this call and glossaryTermDAO.updateFqn.
      // The pass below runs after updateFqn but inside this transaction — see
      // EntityRepository.invalidateCacheForRenameCascade for the residual pre-commit window.
      List<EntityDAO.EntityIdFqnPair> renamedTerms =
          EntityRepository.invalidateCacheForRenameCascade(Entity.GLOSSARY_TERM, oldFqn);
      // Drop cached entity JSON / bundle for every entity tagged with this term (or any
      // descendant). Done BEFORE the DB rename so the search lookup still matches by old FQN.
      EntityRepository.invalidateCacheForTaggedEntitiesAndDescendants(Entity.GLOSSARY_TERM, oldFqn);
      daoCollection.glossaryTermDAO().updateFqn(oldFqn, newFqn);
      daoCollection.tagUsageDAO().rename(TagSource.GLOSSARY.ordinal(), oldFqn, newFqn);

      // update tags
      daoCollection.tagUsageDAO().deleteTagsByTarget(oldFqn);
      List<TagLabel> updatedTags = updated.getTags();
      updatedTags.sort(compareTagLabel);
      applyTags(updatedTags, newFqn);

      daoCollection
          .tagUsageDAO()
          .renameByTargetFQNHash(TagSource.CLASSIFICATION.ordinal(), oldFqn, newFqn);

      updateEntityLinks(oldFqn, newFqn, updated);

      if (glossaryChanged) {
        updateGlossaryRelationship(original, updated);
        updateChildrenGlossaryRelationships(original, updated);
        recordChange(
            "glossary", original.getGlossary(), updated.getGlossary(), true, entityReferenceMatch);
        invalidateTerm(updated.getId());
      }
      if (parentChanged) {
        updateGlossaryRelationship(original, updated);
        updateParentRelationship(original, updated);
        recordChange(
            "parent", original.getParent(), updated.getParent(), true, entityReferenceMatch);
        invalidateTerm(updated.getId());
      }
      updateAssetIndexes(updated.getId(), oldFqn, newFqn);

      EntityRepository.finishInvalidateCacheForRenameCascade(Entity.GLOSSARY_TERM, renamedTerms);
      reindexRenamedDescendants(Entity.GLOSSARY_TERM, renamedTerms, newFqn);
    }

    private void validateParent() {
      String fqn = original.getFullyQualifiedName();
      String newParentFqn =
          updated.getParent() == null ? null : updated.getParent().getFullyQualifiedName();
      // A glossary term can't be moved under its child
      if (newParentFqn != null && FullyQualifiedName.isParent(newParentFqn, fqn)) {
        throw new IllegalArgumentException(invalidGlossaryTermMove(fqn, newParentFqn));
      }
    }

    private void updateGlossaryRelationship(GlossaryTerm orig, GlossaryTerm updated) {
      deleteGlossaryRelationship(orig);
      addGlossaryRelationship(updated);
    }

    private void deleteGlossaryRelationship(GlossaryTerm term) {
      Relationship relationship =
          term.getParent() == null ? Relationship.CONTAINS : Relationship.HAS;
      deleteRelationship(
          term.getGlossary().getId(), GLOSSARY, term.getId(), GLOSSARY_TERM, relationship);
    }

    private void updateParentRelationship(GlossaryTerm orig, GlossaryTerm updated) {
      deleteParentRelationship(orig);
      addParentRelationship(updated);
    }

    private void deleteParentRelationship(GlossaryTerm term) {
      if (term.getParent() != null) {
        deleteRelationship(
            term.getParent().getId(),
            GLOSSARY_TERM,
            term.getId(),
            GLOSSARY_TERM,
            Relationship.CONTAINS);
      }
    }

    private void updateChildrenGlossaryRelationships(GlossaryTerm original, GlossaryTerm updated) {
      List<GlossaryTerm> nestedTerms = getNestedTerms(updated);
      if (nestedTerms.isEmpty()) {
        return;
      }

      List<String> childIds =
          nestedTerms.stream().map(GlossaryTerm::getId).map(UUID::toString).toList();

      daoCollection
          .relationshipDAO()
          .bulkUpdateFromId(
              original.getGlossary().getId(),
              updated.getGlossary().getId(),
              childIds,
              GLOSSARY,
              GLOSSARY_TERM,
              Relationship.HAS.ordinal());

      LOG.info(
          "Updated glossary relationships for {} nested terms from {} to {}",
          childIds.size(),
          original.getGlossary().getFullyQualifiedName(),
          updated.getGlossary().getFullyQualifiedName());
    }

    private void invalidateTerm(UUID termId) {
      // The name of the glossary term changed or parent change. Invalidate that tag and all the
      // children from the cache
      invalidateTerm(termId, new HashSet<>());
    }

    private void invalidateTerm(UUID termId, Set<UUID> visited) {
      if (visited.contains(termId)) {
        return;
      }
      visited.add(termId);
      List<EntityRelationshipRecord> tagRecords =
          findToRecords(termId, GLOSSARY_TERM, Relationship.CONTAINS, GLOSSARY_TERM);
      EntityRepository.CACHE_WITH_ID.invalidate(new ImmutablePair<>(GLOSSARY_TERM, termId));
      for (EntityRelationshipRecord tagRecord : tagRecords) {
        invalidateTerm(tagRecord.getId(), visited);
      }
    }

    private void run() {
      updateSynonyms(original, updated);
    }
  }

  private void deleteBidirectionalRelatedTo(UUID termA, UUID termB, String relationType) {
    UUID from = termA;
    UUID to = termB;
    String canonicalType = relationType;
    if (from.compareTo(to) > 0) {
      from = termB;
      to = termA;
      String inverse = getInverseRelationType(relationType);
      if (inverse != null) {
        canonicalType = inverse;
      }
    }
    daoCollection
        .relationshipDAO()
        .deleteWithRelationType(
            from,
            GLOSSARY_TERM,
            to,
            GLOSSARY_TERM,
            Relationship.RELATED_TO.ordinal(),
            canonicalType);
  }

  private void deleteAllBidirectionalRelatedTo(UUID termA, UUID termB) {
    UUID from = termA;
    UUID to = termB;
    if (from.compareTo(to) > 0) {
      from = termB;
      to = termA;
    }
    daoCollection
        .relationshipDAO()
        .delete(from, GLOSSARY_TERM, to, GLOSSARY_TERM, Relationship.RELATED_TO.ordinal());
  }

  /** One page of a glossary-term listing or text search, with the filters it applies. */
  public record TermSearch(
      String query,
      int limit,
      int offset,
      String fields,
      Include include,
      String entityStatus,
      String provider,
      String excludeProvider) {}

  public ResultList<GlossaryTerm> searchGlossaryTermsById(UUID glossaryId, TermSearch search) {
    Glossary glossary =
        Entity.getEntity(GLOSSARY, glossaryId, "id,name,fullyQualifiedName", search.include());
    return searchGlossaryTermsInternal(glossary.getFullyQualifiedName(), search);
  }

  public ResultList<GlossaryTerm> searchGlossaryTermsByFQN(String glossaryFqn, TermSearch search) {
    return searchGlossaryTermsInternal(glossaryFqn, search);
  }

  public ResultList<GlossaryTerm> searchGlossaryTermsByParentId(UUID parentId, TermSearch search) {
    GlossaryTerm parentTerm =
        Entity.getEntity(
            GLOSSARY_TERM, parentId, "id,name,fullyQualifiedName,glossary", search.include());
    return searchGlossaryTermsInternal(parentTerm.getFullyQualifiedName(), search);
  }

  public ResultList<GlossaryTerm> searchGlossaryTermsByParentFQN(
      String parentFqn, TermSearch search) {
    return searchGlossaryTermsInternal(parentFqn, search);
  }

  private String prepareSearchTerm(String query) {
    // For LIKE queries, add wildcards
    return "%" + query.trim() + "%";
  }

  private ResultList<GlossaryTerm> searchGlossaryTermsInternal(
      String parentFqn, TermSearch search) {
    return search.query() == null || search.query().trim().isEmpty()
        ? listGlossaryTerms(parentFqn, search)
        : findGlossaryTerms(parentFqn, search);
  }

  // Without a search query, list with offset-based pagination and an exact total.
  private ResultList<GlossaryTerm> listGlossaryTerms(String parentFqn, TermSearch search) {
    ListFilter filter = new ListFilter(search.include());
    addQueryParamIfPresent(filter, "parent", parentFqn);
    addQueryParamIfPresent(filter, "entityStatus", search.entityStatus());
    addQueryParamIfPresent(filter, "provider", search.provider());
    addQueryParamIfPresent(filter, "excludeProvider", search.excludeProvider());
    return listAfterWithOffset(
        null, getFields(search.fields()), filter, search.limit(), search.offset());
  }

  private static void addQueryParamIfPresent(ListFilter filter, String name, String value) {
    if (!nullOrEmpty(value)) {
      filter.addQueryParam(name, value);
    }
  }

  private ResultList<GlossaryTerm> findGlossaryTerms(String parentFqn, TermSearch search) {
    CollectionDAO.GlossaryTermDAO dao = daoCollection.glossaryTermDAO();
    String parentHash = parentFqn != null ? FullyQualifiedName.buildHash(parentFqn) + ".%" : "%";
    String searchTerm = prepareSearchTerm(search.query().trim());
    String filterConditions = statusCondition(search.entityStatus()) + providerConditions(search);
    int limit = search.limit();
    int offset = search.offset();

    // Fetch limit+1 records to check if there's a next page
    List<String> jsons =
        dao.searchGlossaryTerms(parentHash, searchTerm, filterConditions, limit + 1, offset);

    // Check if we have more than limit results
    boolean hasMore = jsons.size() > limit;
    if (hasMore) {
      // Remove the extra record
      jsons = jsons.subList(0, limit);
    }

    List<GlossaryTerm> terms = new ArrayList<>();
    for (String json : jsons) {
      GlossaryTerm term = JsonUtils.readValue(json, GlossaryTerm.class);
      terms.add(term);
    }

    // Use bulk method for efficient field fetching
    setFieldsInBulk(getFields(search.fields()), terms);

    // Set up pagination info
    String before = offset > 0 ? String.valueOf(Math.max(0, offset - limit)) : null;
    String after = hasMore ? String.valueOf(offset + limit) : null;

    // For the total count, we only know it's at least offset + terms.size() + (hasMore ? 1 : 0)
    // This is sufficient for pagination without the expensive COUNT query
    int knownTotal = offset + terms.size() + (hasMore ? 1 : 0);

    return new ResultList<>(terms, before, after, knownTotal);
  }

  // Statuses are validated against the enum to prevent SQL injection.
  private static String statusCondition(String entityStatus) {
    String condition = "";
    if (entityStatus != null && !entityStatus.isBlank()) {
      Set<String> validStatuses =
          Arrays.stream(EntityStatus.values()).map(EntityStatus::value).collect(Collectors.toSet());
      String validatedStatuses =
          Arrays.stream(entityStatus.split(","))
              .map(String::trim)
              .filter(Predicate.not(String::isEmpty))
              .filter(validStatuses::contains)
              .map(s -> "'" + s + "'")
              .collect(Collectors.joining(","));
      if (!validatedStatuses.isEmpty()) {
        condition = "AND entityStatus IN (" + validatedStatuses + ")";
      }
    }
    return condition;
  }

  // Inlined values come from ProviderType, never from the request, so they cannot inject SQL. A
  // term without a provider counts as none, like the listing's provider filters.
  private static String providerConditions(TermSearch search) {
    String provider =
        Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
            ? "COALESCE(JSON_UNQUOTE(JSON_EXTRACT(json, '$.provider')), '')"
            : "COALESCE(json->>'provider', '')";
    StringBuilder conditions = new StringBuilder();
    if (!nullOrEmpty(search.provider())) {
      conditions.append(" AND ").append(provider).append(" = ").append(quoted(search.provider()));
    }
    if (!nullOrEmpty(search.excludeProvider())) {
      conditions
          .append(" AND ")
          .append(provider)
          .append(" <> ")
          .append(quoted(search.excludeProvider()));
    }
    return conditions.toString();
  }

  private static String quoted(String provider) {
    return "'" + ProviderType.fromValue(provider).value() + "'";
  }

  /**
   * Validate a move operation before executing it. This should be called synchronously
   * before submitting the actual move to async executor.
   */
  public void validateMoveOperation(UUID termId, MoveGlossaryTermRequest moveRequest) {
    if (moveRequest != null && moveRequest.getParent() != null) {
      MoveTarget target = resolveMoveTarget(termId, moveRequest.getParent());
      propertyGuard.checkMove(
          target.stored(), target.fqn(), target.newParent(), target.newGlossary());
    }
  }

  /** What the move would break, without moving: empty problems mean the move is allowed. */
  public GlossaryTermMoveCheck checkMoveProblems(UUID termId, MoveGlossaryTermRequest moveRequest) {
    MoveTarget target = resolveMoveTarget(termId, moveRequest.getParent());
    return propertyGuard.checkMoveProblems(
        target.stored(), target.fqn(), target.newParent(), target.newGlossary());
  }

  private record MoveTarget(
      GlossaryTerm stored, String fqn, EntityReference newParent, EntityReference newGlossary) {}

  private MoveTarget resolveMoveTarget(UUID termId, EntityReference parent) {
    GlossaryTerm term =
        Entity.getEntity(
            GLOSSARY_TERM, termId, "id,name,fullyQualifiedName,parent,glossary", Include.ALL);

    // Create a temporary term object with the new parent to validate the hierarchy
    GlossaryTerm tempTerm = JsonUtils.deepCopy(term, GlossaryTerm.class);

    EntityReference newParent = null;
    EntityReference newGlossary = parent;
    if (parent.getType().equals(GLOSSARY)) {
      // Moving to root of glossary - no circular reference possible
      tempTerm.setParent(null);
    } else if (parent.getType().equals(GLOSSARY_TERM)) {
      // Moving under another glossary term - validate no circular reference
      GlossaryTerm parentTerm =
          Entity.getEntity(
              GLOSSARY_TERM, parent.getId(), "id,name,fullyQualifiedName,glossary", Include.ALL);
      tempTerm.setParent(parentTerm.getEntityReference());
      newParent = parentTerm.getEntityReference();
      newGlossary = parentTerm.getGlossary();

      // This will throw IllegalArgumentException if circular reference detected
      validateHierarchy(tempTerm);
    } else {
      throw new IllegalArgumentException("Invalid parent type: " + parent.getType());
    }
    GlossaryTerm stored = Entity.getEntity(GLOSSARY_TERM, termId, PROPERTY_FIELDS, Include.ALL);
    return new MoveTarget(stored, term.getFullyQualifiedName(), newParent, newGlossary);
  }

  /**
   * Move a glossary term to a new parent or glossary. Only parent or glossary can be changed.
   */
  public GlossaryTerm moveGlossaryTerm(UUID id, MoveGlossaryTermRequest moveRequest, String user) {
    if (moveRequest == null || moveRequest.getParent() == null) {
      return null; // Nothing to move
    }
    GlossaryTerm original =
        Entity.getEntity(
            GLOSSARY_TERM,
            id,
            "id,name,fullyQualifiedName,parent,glossary,tags,reviewers,entityStatus,"
                + PROPERTY_FIELDS,
            Include.ALL);
    GlossaryTerm updated = JsonUtils.deepCopy(original, GlossaryTerm.class);
    placeUnder(updated, moveRequest.getParent());
    EntityUtil.recordWriter(updated, user);
    updated.setUpdatedAt(System.currentTimeMillis());
    GlossaryTermUpdater updater = new GlossaryTermUpdater(original, updated, Operation.PUT);
    updater.moveAndStore();
    if (updated.getChangeDescription() != null
        && !isNullOrEmptyChangeDescription(updated.getChangeDescription())) {
      try {
        ChangeEvent changeEvent =
            new ChangeEvent()
                .withId(UUID.randomUUID())
                .withEventType(EventType.ENTITY_UPDATED)
                .withEntityType(entityType)
                .withEntityId(updated.getId())
                .withEntityFullyQualifiedName(updated.getFullyQualifiedName())
                .withUserName(updated.getUpdatedBy())
                .withImpersonatedBy(updated.getImpersonatedBy())
                .withPreviousVersion(original.getVersion())
                .withCurrentVersion(updated.getVersion())
                .withTimestamp(System.currentTimeMillis())
                .withEntity(updated);
        Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));
      } catch (Exception e) {
        LOG.error("Failed to insert change event for async move operation", e);
      }
    }
    return updated;
  }

  /**
   * A move as the PATCH it amounts to: the {@code parent} and {@code glossary} the term takes, the
   * same edit dragging the term in the terms table sends. Authorizing and admitting the move as
   * that PATCH keeps the two ways of moving a term under the same policies and approval workflows.
   */
  public MovePlan planMove(UUID id, MoveGlossaryTermRequest moveRequest) {
    GlossaryTerm original = get(null, id, getPatchFields(), ALL, false);
    GlossaryTerm moved = JsonUtils.deepCopy(original, GlossaryTerm.class);
    placeUnder(moved, moveRequest.getParent());
    return new MovePlan(original, movePatch(original, moved));
  }

  // Whole-field operations on parent and glossary, the shape dragging a term sends, so the
  // operations a policy checks are those of the fields that move.
  private static JsonPatch movePatch(GlossaryTerm original, GlossaryTerm moved) {
    JsonArrayBuilder ops = Json.createArrayBuilder().add(addOp("/glossary", moved.getGlossary()));
    if (moved.getParent() != null) {
      ops.add(addOp("/parent", moved.getParent()));
    } else if (original.getParent() != null) {
      ops.add(Json.createObjectBuilder().add("op", "remove").add("path", "/parent"));
    }
    return Json.createPatch(ops.build());
  }

  private static JsonObjectBuilder addOp(String path, EntityReference value) {
    return Json.createObjectBuilder()
        .add("op", "add")
        .add("path", path)
        .add("value", JsonUtils.getJsonStructure(value));
  }

  /**
   * Submits the planned move as a change request when an approval workflow holds it, judged and
   * staged exactly as the equivalent PATCH. Returns the change request's id; empty when nothing
   * holds the move, which is then applied by {@link #moveGlossaryTerm}.
   */
  public Optional<UUID> submitHeldMove(MovePlan plan, ChangeActor actor) {
    Optional<UUID> changeRequestId = Optional.empty();
    if (ApprovalGate.mayHold(GLOSSARY_TERM, actor.userName())
        && previewPatch(plan.original(), plan.patch(), actor).isPresent()) {
      changeRequestId =
          Optional.ofNullable(patch(plan.original(), plan.patch(), actor).pendingChangeRequestId());
    }
    return changeRequestId;
  }

  /** A move of {@code original} expressed as the JSON patch that makes it. */
  public record MovePlan(GlossaryTerm original, JsonPatch patch) {}

  // Sets the parent and glossary a term takes when it moves under {@code parent}: the root of a
  // glossary, or a term of the same or another glossary.
  private static void placeUnder(GlossaryTerm term, EntityReference parent) {
    if (parent.getType().equalsIgnoreCase(GLOSSARY)) {
      Glossary glossary =
          Entity.getEntity(GLOSSARY, parent.getId(), "id,name,fullyQualifiedName", Include.ALL);
      term.setParent(null);
      term.setGlossary(glossary.getEntityReference());
    } else if (parent.getType().equalsIgnoreCase(GLOSSARY_TERM)) {
      GlossaryTerm parentTerm =
          Entity.getEntity(
              GLOSSARY_TERM, parent.getId(), "id,name,fullyQualifiedName,glossary", Include.ALL);
      Glossary glossary =
          Entity.getEntity(
              GLOSSARY,
              parentTerm.getGlossary().getId(),
              "id,name,fullyQualifiedName",
              Include.ALL);
      term.setParent(parentTerm.getEntityReference());
      term.setGlossary(glossary.getEntityReference());
    } else {
      throw new IllegalArgumentException("Invalid parent type: %s".formatted(parent.getType()));
    }
  }

  @Override
  public RestUtil.PutResponse<GlossaryTerm> createOrUpdateForImport(
      UriInfo uriInfo, GlossaryTerm updated, String updatedBy) {
    try (var populateGuard = skipPopulateOnUpsert()) {
      GlossaryTerm original = findByNameOrNull(updated.getFullyQualifiedName(), Include.ALL);

      // Glossary term's parent can change which alters its FQN. If the FQN lookup fails, try
      // locating the term by (glossary, name) combination.
      if (original == null) {
        try {
          String existingTermString =
              Entity.getCollectionDAO()
                  .glossaryTermDAO()
                  .getGlossaryTermByNameAndGlossaryIgnoreCase(
                      updated.getGlossary().getFullyQualifiedName(), updated.getName());
          if (existingTermString != null && !existingTermString.isEmpty()) {
            original = JsonUtils.readValue(existingTermString, GlossaryTerm.class);
          }
        } catch (Exception ignored) {
        }
      }

      if (original == null) {
        return new RestUtil.PutResponse<>(
            Response.Status.CREATED, withHref(uriInfo, createNewEntity(updated)), ENTITY_CREATED);
      }

      return updateForImport(uriInfo, original, updated, updatedBy);
    }
  }

  /**
   * The term a CSV row edits: the stored term, so that fields without a column keep their value, or
   * {@code row} itself when it creates one. A moved term still has its stored name, and is not in
   * {@code dataProducts} when its row names the new path.
   */
  GlossaryTerm startImportRow(
      final GlossaryTerm row, final Map<UUID, List<EntityReference>> dataProducts) {
    final GlossaryTerm stored = findMatchForImport(row);
    if (stored != null) {
      // The stored row holds no references, and importing a deleted term restores it.
      final List<EntityReference> readAhead = dataProducts.get(stored.getId());
      stored
          .withGlossary(row.getGlossary())
          .withDataProducts(
              readAhead == null ? getDataProducts(stored.getId(), GLOSSARY_TERM) : readAhead)
          .withDeleted(false);
    }
    return stored == null ? row : stored;
  }

  Map<UUID, List<EntityReference>> getDataProductsByTerm(final List<String> fqns) {
    final List<GlossaryTerm> terms = dao.findEntityByNames(fqns, Include.ALL);
    final Map<UUID, List<EntityReference>> dataProducts =
        batchFetchToIdsOneToMany(
            terms, Relationship.HAS, Entity.DATA_PRODUCT, Include.NON_DELETED, Include.NON_DELETED);
    terms.forEach(term -> dataProducts.putIfAbsent(term.getId(), new ArrayList<>()));
    return dataProducts;
  }

  /**
   * A row that moves or renames its term is written through the updater, which also renames its
   * descendants and every tag that points at them; the bulk write of the other rows does not.
   */
  @Override
  @Transaction
  public List<GlossaryTerm> updateManyEntitiesForImport(
      final List<GlossaryTerm> originals,
      final List<GlossaryTerm> updates,
      final String updatedBy,
      final String impersonatedBy) {
    final Map<Boolean, List<Integer>> rowsByRename =
        IntStream.range(0, updates.size())
            .boxed()
            .collect(
                Collectors.partitioningBy(row -> renames(originals.get(row), updates.get(row))));
    final List<Integer> renames = rowsByRename.get(true);
    final List<GlossaryTerm> written;
    if (renames.isEmpty()) {
      written = super.updateManyEntitiesForImport(originals, updates, updatedBy, impersonatedBy);
    } else {
      final List<GlossaryTerm> renamed = renames.stream().map(updates::get).toList();
      final List<Integer> others =
          rowsByRename.get(false).stream()
              .filter(row -> !isRenamedLater(row, renames, updates))
              .toList();
      final Set<String> oldFqns =
          renames.stream()
              .map(row -> originals.get(row).getFullyQualifiedName())
              .collect(Collectors.toSet());
      updateEachForImport(renamed, updatedBy, impersonatedBy);
      written = new ArrayList<>(renamed);
      final List<GlossaryTerm> stored =
          others.stream()
              .map(row -> readAfterRenames(originals.get(row), updates.get(row), oldFqns))
              .toList();
      written.addAll(
          updateManyEntitiesForImport(
              stored, others.stream().map(updates::get).toList(), updatedBy, impersonatedBy));
      // The bulk write clears its terms' relations in both directions, also those only a renamed
      // term's row names.
      renamed.forEach(this::storeTermRelations);
    }
    return written;
  }

  // The last row of a term wins, so a row before the one that renames the term is not written.
  private static boolean isRenamedLater(
      final int row, final List<Integer> renames, final List<GlossaryTerm> updates) {
    return renames.stream()
        .anyMatch(
            rename -> rename > row && updates.get(rename).getId().equals(updates.get(row).getId()));
  }

  private static boolean renames(final GlossaryTerm original, final GlossaryTerm update) {
    return !original.getFullyQualifiedName().equals(update.getFullyQualifiedName());
  }

  // Only a term at or under an old name was changed by the renames, so only that one is read again.
  private GlossaryTerm readAfterRenames(
      final GlossaryTerm original, final GlossaryTerm update, final Set<String> oldFqns) {
    GlossaryTerm stored = original;
    if (isAtOrUnder(original.getFullyQualifiedName(), oldFqns)) {
      prepareInternal(update, true);
      stored = find(update.getId(), Include.ALL, false);
    }
    return stored;
  }

  private static boolean isAtOrUnder(final String fqn, final Set<String> ancestors) {
    String current = fqn;
    while (current != null && !ancestors.contains(current)) {
      current = FullyQualifiedName.getParentFQN(current);
    }
    return current != null;
  }

  boolean isStored(final UUID id) {
    return dao.exists(dao.getTableName(), id);
  }

  /** Writes stored terms one by one, whether or not their rows move them. */
  void updateEachForImport(
      final List<GlossaryTerm> updates, final String updatedBy, final String impersonatedBy) {
    checkModificationsAllowed(updates);
    // The check reads the stored terms by id, so the updates stand for them.
    authorizeImportedDomains(updates, updates, ChangeActor.recorded(updatedBy, impersonatedBy));
    updates.forEach(update -> updateOneForImport(update, updatedBy, impersonatedBy));
  }

  /** Written as a PATCH, because a PUT keeps the stored value of a cell the file leaves empty. */
  private void updateOneForImport(
      final GlossaryTerm update, final String updatedBy, final String impersonatedBy) {
    // An earlier row may have renamed this row's term or parent, so both are read again.
    final GlossaryTerm original = findForImport(update.getId(), updatedBy);
    final String storedFqn = original.getFullyQualifiedName();
    prepareInternal(update, true);
    update
        .withTags(new ArrayList<>(listOrEmpty(update.getTags())))
        .withVotes(original.getVotes())
        .withUpdatedBy(updatedBy)
        .withUpdatedAt(System.currentTimeMillis())
        .withImpersonatedBy(impersonatedBy);
    final EntityUpdater updater = getUpdater(original, update, Operation.PATCH, null);
    updater.updateForImport();
    update.setChangeDescription(updater.getIncrementalChangeDescription());
    if (!storedFqn.equals(update.getFullyQualifiedName())) {
      // The rows of one file share a request, whose cache still holds the old names of descendants.
      RequestEntityCache.clear();
    }
  }

  private GlossaryTerm findForImport(final UUID id, final String updatedBy) {
    GlossaryTerm stored = find(id, Include.ALL, false);
    if (Boolean.TRUE.equals(stored.getDeleted())) {
      restoreEntity(updatedBy, id);
      stored = find(id, Include.ALL, false);
    }
    setFieldsInBulk(putFields, List.of(stored));
    return stored;
  }

  @Override
  public GlossaryTerm findMatchForImport(GlossaryTerm entity) {
    GlossaryTerm original = super.findMatchForImport(entity);
    if (original != null) {
      return original;
    }

    // A glossary term may have been moved to a different parent causing its FQN to change. So check
    // with name field
    return findByNameInGlossary(entity);
  }

  private GlossaryTerm findByNameInGlossary(final GlossaryTerm term) {
    final String json =
        daoCollection
            .glossaryTermDAO()
            .getGlossaryTermByNameAndGlossaryIgnoreCase(
                term.getGlossary().getFullyQualifiedName(), term.getName());
    return nullOrEmpty(json) ? null : JsonUtils.readValue(json, GlossaryTerm.class);
  }

  @Override
  public String exportToCsv(String name, String user, boolean recursive) throws IOException {
    return exportToCsv(name, user, recursive, null);
  }

  @Override
  public String exportToCsv(
      String name, String user, boolean recursive, CsvExportProgressCallback callback)
      throws IOException {
    Fields fields =
        getFields(
            "owners,reviewers,tags,relatedTerms,synonyms,references,extension,parent,domains,propertyValues");
    GlossaryTerm glossaryTerm = getByName(null, name, fields);
    GlossaryRepository glossaryRepository =
        (GlossaryRepository) Entity.getEntityRepository(GLOSSARY);
    Glossary glossary =
        glossaryRepository.get(null, glossaryTerm.getGlossary().getId(), Fields.EMPTY_FIELDS);

    List<GlossaryTerm> terms = listAllForCSV(fields, glossaryTerm.getFullyQualifiedName(), user);

    terms.sort(Comparator.comparing(EntityInterface<?>::getFullyQualifiedName));
    return new GlossaryRepository.GlossaryCsv(glossary, user)
        .withPropertyCells(propertyCellsForExport(terms, user))
        .exportCsv(terms, callback);
  }

  @Override
  public CsvImportResult importFromCsv(
      String name, String csv, boolean dryRun, String user, boolean recursive) throws IOException {
    return importFromCsv(name, csv, dryRun, user, recursive, (CsvImportProgressCallback) null);
  }

  @Override
  public CsvImportResult importFromCsv(
      String name,
      String csv,
      boolean dryRun,
      String user,
      boolean recursive,
      CsvImportProgressCallback callback)
      throws IOException {
    GlossaryTerm glossaryTerm = getByName(null, name, Fields.EMPTY_FIELDS);
    GlossaryRepository glossaryRepository =
        (GlossaryRepository) Entity.getEntityRepository(GLOSSARY);

    Glossary glossary =
        glossaryRepository.getByName(
            null, glossaryTerm.getGlossary().getName(), Fields.EMPTY_FIELDS);
    GlossaryRepository.GlossaryCsv glossaryCsv = new GlossaryRepository.GlossaryCsv(glossary, user);
    return glossaryCsv.importCsv(csv, dryRun, callback);
  }
}
