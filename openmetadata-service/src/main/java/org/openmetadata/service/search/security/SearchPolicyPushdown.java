package org.openmetadata.service.search.security;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.queries.QueryBuilderFactory;
import org.openmetadata.service.security.listaccess.PolicyPushdown;
import org.openmetadata.service.security.listaccess.PushdownPlan;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.listaccess.RowPredicate.And;
import org.openmetadata.service.security.listaccess.RowPredicate.AnyTeamOwner;
import org.openmetadata.service.security.listaccess.RowPredicate.Approx;
import org.openmetadata.service.security.listaccess.RowPredicate.AuditReportVisibleTo;
import org.openmetadata.service.security.listaccess.RowPredicate.CertifiedAny;
import org.openmetadata.service.security.listaccess.RowPredicate.Cond;
import org.openmetadata.service.security.listaccess.RowPredicate.Const;
import org.openmetadata.service.security.listaccess.RowPredicate.ContextMemoryVisibleTo;
import org.openmetadata.service.security.listaccess.RowPredicate.ExactDomains;
import org.openmetadata.service.security.listaccess.RowPredicate.InDomains;
import org.openmetadata.service.security.listaccess.RowPredicate.InResources;
import org.openmetadata.service.security.listaccess.RowPredicate.IsAdminUser;
import org.openmetadata.service.security.listaccess.RowPredicate.IsBotUser;
import org.openmetadata.service.security.listaccess.RowPredicate.NoDomain;
import org.openmetadata.service.security.listaccess.RowPredicate.NoOwner;
import org.openmetadata.service.security.listaccess.RowPredicate.Not;
import org.openmetadata.service.security.listaccess.RowPredicate.Or;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnedBy;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnerTeamWithin;
import org.openmetadata.service.security.listaccess.RowPredicate.OwnerUnderTeams;
import org.openmetadata.service.security.listaccess.RowPredicate.ReviewedBy;
import org.openmetadata.service.security.listaccess.RowPredicate.ServiceEnvironmentAny;
import org.openmetadata.service.security.listaccess.RowPredicate.ServiceNameAny;
import org.openmetadata.service.security.listaccess.RowPredicate.ServiceTaggedAny;
import org.openmetadata.service.security.listaccess.RowPredicate.ServiceTypeAny;
import org.openmetadata.service.security.listaccess.RowPredicate.TaggedAll;
import org.openmetadata.service.security.listaccess.RowPredicate.TaggedAny;
import org.openmetadata.service.security.policyevaluator.ServiceAttributeResolver;

/**
 * Renders a compiled {@link RowPredicate} into an Elasticsearch or OpenSearch query via {@link
 * QueryBuilderFactory}. Polarity-aware bounds ensure {@link Bound#LOWER_BOUND} fails closed on any
 * approximated predicate, so search never leaks a document the authorizer denies.
 */
@Slf4j
public final class SearchPolicyPushdown implements PolicyPushdown<OMQueryBuilder> {
  /** Target index schema the compiled search query runs against. */
  public enum Target {
    /** Per-entity indices under the {@code all} alias (match resources by {@code _index}, ids by {@code id.keyword}). */
    ENTITY_INDEX,
    /**
     * Vector / chunk aliases ({@code dataAssetEmbeddings}, {@code ontologyTerms}) carrying both
     * chunk documents ({@code parentId}, {@code entityType}) and legacy entity documents.
     */
    VECTOR_INDEX,
    /**
     * The Data Insights snapshot copy ({@code di-data-assets-*}): data-asset documents only, matched
     * to a resource by {@code entityType.keyword}, with the Tier tag read from {@code tags}
     * (ADR:2026-12-10-data-insights-snapshot-charts-apply-the-callers-search-policy).
     */
    DI_SNAPSHOT
  }

  private static final String POLICY_TAGS_FIELD = "policyTags";
  private static final String TIER_PREFIX = "Tier";
  private static final String TIER_TAG_FIELD = "tier.tagFQN";
  private static final String TAG_FQN_FIELD = "tags.tagFQN";
  private static final String OWNERS_PATH = "owners";
  private static final String OWNERS_ID_FIELD = "owners.id";
  private static final String OWNERS_TYPE_FIELD = "owners.type";
  private static final String REVIEWERS_ID_FIELD = "reviewers.id";
  private static final String DOMAINS_ID_FIELD = "domains.id";
  private static final String DOMAINS_FQN_FIELD = "domains.fullyQualifiedName";
  private static final String ENTITY_TYPE_FIELD = "entityType";
  private static final String ENTITY_TYPE_KEYWORD_FIELD = "entityType.keyword";
  private static final String FQN_FIELD = "fullyQualifiedName";
  private static final String ID_KEYWORD_FIELD = "id.keyword";
  private static final String PARENT_ID_FIELD = "parentId";
  private static final String SERVICE_ID_FIELD = "service.id";
  private static final String SERVICE_TYPE_FIELD = "serviceType";
  private static final String CERTIFICATION_FIELD = "certification.tagLabel.tagFQN";
  private static final String INDEX_FIELD = "_index";
  private static final String IS_ADMIN_FIELD = "isAdmin";
  private static final String IS_BOT_FIELD = "isBot";

  private final QueryBuilderFactory queryBuilderFactory;
  private final Target target;
  private final IndexFieldPresence fieldPresence;

  public SearchPolicyPushdown(QueryBuilderFactory queryBuilderFactory) {
    this(queryBuilderFactory, Target.ENTITY_INDEX, IndexFieldPresence.MAPPED);
  }

  public SearchPolicyPushdown(QueryBuilderFactory queryBuilderFactory, Target target) {
    this(queryBuilderFactory, target, IndexFieldPresence.MAPPED);
  }

  /**
   * Renders against {@code target} whose top-level {@code owners} / {@code domains} fields are
   * described by {@code fieldPresence}. When the target index lacks the field a leaf negates, the
   * leaf renders {@code match_none} (and marks the plan inexact) so the negation fails closed
   * instead of matching every document.
   */
  public SearchPolicyPushdown(
      QueryBuilderFactory queryBuilderFactory, Target target, IndexFieldPresence fieldPresence) {
    this.queryBuilderFactory = queryBuilderFactory;
    this.target = target;
    this.fieldPresence = fieldPresence == null ? IndexFieldPresence.MAPPED : fieldPresence;
  }

  @Override
  public PushdownPlan<OMQueryBuilder> render(RowPredicate predicate, Bound bound) {
    Exactness exactness = new Exactness();
    OMQueryBuilder query = renderNode(predicate, false, bound, exactness);
    return new PushdownPlan<>(query, exactness.exact);
  }

  private OMQueryBuilder renderNode(
      RowPredicate predicate, boolean negated, Bound bound, Exactness exactness) {
    return switch (predicate) {
      case Const constant -> constant.value()
          ? queryBuilderFactory.matchAllQuery()
          : queryBuilderFactory.matchNoneQuery();
      case And and -> renderAnd(and.all(), negated, bound, exactness);
      case Or or -> renderOr(or.any(), negated, bound, exactness);
      case Not not -> renderNot(not.negated(), negated, bound, exactness);
      case Approx approx -> {
        exactness.exact = false;
        yield renderNode(selectBound(approx, negated, bound), negated, bound, exactness);
      }
      case Cond leaf -> renderLeaf(leaf, negated, bound, exactness);
    };
  }

  private OMQueryBuilder renderAnd(
      List<RowPredicate> children, boolean negated, Bound bound, Exactness exactness) {
    List<OMQueryBuilder> clauses = new ArrayList<>();
    boolean matchNone = false;
    for (RowPredicate child : children) {
      OMQueryBuilder rendered = renderNode(child, negated, bound, exactness);
      if (rendered.isMatchNone()) {
        matchNone = true;
      } else if (!rendered.isMatchAll()) {
        clauses.add(rendered);
      }
    }
    return combineConjunction(clauses, matchNone);
  }

  private OMQueryBuilder combineConjunction(List<OMQueryBuilder> clauses, boolean matchNone) {
    OMQueryBuilder combined;
    if (matchNone) {
      combined = queryBuilderFactory.matchNoneQuery();
    } else if (clauses.isEmpty()) {
      combined = queryBuilderFactory.matchAllQuery();
    } else if (clauses.size() == 1) {
      combined = clauses.getFirst();
    } else {
      combined = queryBuilderFactory.boolQuery().must(clauses);
    }
    return combined;
  }

  private OMQueryBuilder renderOr(
      List<RowPredicate> children, boolean negated, Bound bound, Exactness exactness) {
    List<OMQueryBuilder> clauses = new ArrayList<>();
    boolean matchAll = false;
    for (RowPredicate child : children) {
      OMQueryBuilder rendered = renderNode(child, negated, bound, exactness);
      if (rendered.isMatchAll()) {
        matchAll = true;
      } else if (!rendered.isMatchNone()) {
        clauses.add(rendered);
      }
    }
    return combineDisjunction(clauses, matchAll);
  }

  private OMQueryBuilder combineDisjunction(List<OMQueryBuilder> clauses, boolean matchAll) {
    OMQueryBuilder combined;
    if (matchAll) {
      combined = queryBuilderFactory.matchAllQuery();
    } else if (clauses.isEmpty()) {
      combined = queryBuilderFactory.matchNoneQuery();
    } else if (clauses.size() == 1) {
      combined = clauses.getFirst();
    } else {
      combined = queryBuilderFactory.boolQuery().should(clauses);
    }
    return combined;
  }

  private OMQueryBuilder renderNot(
      RowPredicate inner, boolean negated, Bound bound, Exactness exactness) {
    // Render the inner on its own exactness so a negation can tell a leaf that could not be judged
    // (an owner/domain leaf on an index that does not map the field, marked unmapped) from a
    // definite false (e.g. Const.FALSE, or an Approx lower bound, which is inexact but evaluated).
    Exactness innerExactness = new Exactness();
    OMQueryBuilder rendered = renderNode(inner, !negated, bound, innerExactness);
    if (!innerExactness.exact) {
      exactness.exact = false;
    }
    if (innerExactness.unmapped) {
      // The inner subtree reached an owner/domain leaf the target index does not map: its negation
      // cannot be answered either, so fail closed (match_none) instead of reopening the leak the
      // authorizer denies. Propagate unmapped so an enclosing negation fails closed too.
      exactness.unmapped = true;
    }
    OMQueryBuilder result;
    if (innerExactness.unmapped) {
      result = queryBuilderFactory.matchNoneQuery();
    } else if (rendered.isMatchAll()) {
      result = queryBuilderFactory.matchNoneQuery();
    } else if (rendered.isMatchNone()) {
      // A definite false negates to match-all; this keeps UPPER_BOUND from dropping allowed rows
      // under a bound-induced Approx (e.g. a truncated owning-team deny).
      result = queryBuilderFactory.matchAllQuery();
    } else {
      result = queryBuilderFactory.boolQuery().mustNot(List.of(rendered));
    }
    return result;
  }

  private OMQueryBuilder renderLeaf(Cond leaf, boolean negated, Bound bound, Exactness exactness) {
    OMQueryBuilder unmapped = fieldUnavailableMatchNone(leaf, exactness);
    return unmapped != null
        ? unmapped
        : switch (leaf) {
          case OwnedBy owned -> ownersIncludingUserSelf(owned.owners());
          case OwnerTeamWithin teamOwned -> ownersIn(teamOwned.teams());
          case AnyTeamOwner ignored -> queryBuilderFactory.nestedQuery(
              OWNERS_PATH, queryBuilderFactory.termQuery(OWNERS_TYPE_FIELD, Entity.TEAM));
          case OwnerUnderTeams underTeams -> renderOwnerUnderTeams(
              underTeams, negated, bound, exactness);
          case NoOwner ignored -> renderNoOwner();
          case InDomains inDomains -> renderInDomains(inDomains);
          case ExactDomains exactDomains -> renderExactDomains(exactDomains.domainFqns());
          case NoDomain ignored -> renderNoDomain();
          case TaggedAny taggedAny -> renderTaggedAny(taggedAny.tagFqns());
          case TaggedAll taggedAll -> renderTaggedAll(taggedAll.tagFqns());
          case ReviewedBy reviewedBy -> termOrTerms(
              REVIEWERS_ID_FIELD, sortedUuids(reviewedBy.reviewers()));
          case CertifiedAny certified -> termOrTerms(
              CERTIFICATION_FIELD, sortedStrings(certified.certificationFqns()));
          case ServiceTaggedAny serviceTags -> renderServiceIds(
              serviceTags.tagFqns(), ServiceAttributeResolver::serviceIdsForTags);
          case ServiceNameAny serviceNames -> renderServiceIds(
              serviceNames.serviceNames(), ServiceAttributeResolver::serviceIdsForNames);
          case ServiceEnvironmentAny serviceEnvs -> renderServiceIds(
              serviceEnvs.environments(), ServiceAttributeResolver::serviceIdsForEnvironments);
          case ServiceTypeAny serviceTypes -> renderServiceTypes(serviceTypes.serviceTypes());
          case InResources inResources -> renderInResources(inResources.resources());
          case IsAdminUser ignored -> renderUserFlag(IS_ADMIN_FIELD);
          case IsBotUser ignored -> renderUserFlag(IS_BOT_FIELD);
          case AuditReportVisibleTo report -> renderAuditReportVisibility(report);
          case ContextMemoryVisibleTo memory -> renderContextMemoryVisibility(memory);
        };
  }

  /**
   * When the target index does not map the top-level {@code owners} or {@code domains} field a leaf
   * reads, the leaf cannot be answered and renders {@code match_none} (the plan becomes inexact and
   * is marked unmapped). Both the negation leaves ({@code NoOwner}/{@code NoDomain}) and the
   * positive leaves they share a disjunction with ({@code OwnedBy}/{@code InDomains}) are covered,
   * so {@code or(NoDomain, InDomains)} collapses to {@code match_none} and {@code Not(OwnedBy)}
   * fails closed rather than negating an empty match into match-all.
   */
  private OMQueryBuilder fieldUnavailableMatchNone(Cond leaf, Exactness exactness) {
    boolean unmapped = fieldPresence.isUnmappedLeaf(leaf);
    if (unmapped) {
      exactness.exact = false;
      exactness.unmapped = true;
    }
    return unmapped ? queryBuilderFactory.matchNoneQuery() : null;
  }

  private OMQueryBuilder renderAuditReportVisibility(AuditReportVisibleTo report) {
    OMQueryBuilder query;
    if (report.admin()) {
      query = queryBuilderFactory.matchAllQuery();
    } else {
      OMQueryBuilder auditReport =
          queryBuilderFactory.termQuery(ENTITY_TYPE_FIELD, Entity.AUDIT_REPORT);
      OMQueryBuilder otherEntities = queryBuilderFactory.boolQuery().mustNot(List.of(auditReport));
      if (report.requesterId() == null) {
        query = otherEntities;
      } else {
        OMQueryBuilder ownReport =
            queryBuilderFactory
                .boolQuery()
                .must(
                    List.of(
                        auditReport,
                        queryBuilderFactory.termQuery(
                            "requestedBy.id.keyword", report.requesterId().toString())));
        query = queryBuilderFactory.boolQuery().should(List.of(otherEntities, ownReport));
      }
    }
    return query;
  }

  private OMQueryBuilder renderContextMemoryVisibility(ContextMemoryVisibleTo memory) {
    ContextMemorySearchVisibility visibility =
        new ContextMemorySearchVisibility(queryBuilderFactory);
    return memory.listingAnchors() != null
        ? visibility.buildListingVisibilityFilter(
            memory.subject(), memory.statuses(), memory.listingAnchors())
        : visibility.buildVisibilityFilter(
            memory.subject(), memory.statuses(), memory.pinnedAnchors());
  }

  /**
   * When every live member user of the team subtree was enumerated on the AST, matching {@code
   * owners.id} (and {@code User} self-ownership via {@code id.keyword}) against {@code teams ∪
   * members} is exact. Otherwise fall back to polarity-aware bounds so {@link Bound#LOWER_BOUND}
   * fails closed.
   */
  private OMQueryBuilder renderOwnerUnderTeams(
      OwnerUnderTeams underTeams, boolean negated, Bound bound, Exactness exactness) {
    OMQueryBuilder query;
    Set<UUID> expandedOwners = combineOwners(underTeams.teams(), underTeams.members());
    if (underTeams.membersComplete()) {
      query = ownersIncludingUserSelf(expandedOwners);
    } else {
      exactness.exact = false;
      boolean pickUpper = (bound == Bound.UPPER_BOUND) != negated;
      query = pickUpper ? hasAnyOwner() : ownersIncludingUserSelf(expandedOwners);
    }
    return query;
  }

  private OMQueryBuilder renderNoOwner() {
    // Every User document is implicitly self-owned (ResourceContext.getOwners) and
    // user_search_index
    // has no mapped owners field, so exclude entityType=user alongside documents with owners.id.
    return queryBuilderFactory.boolQuery().mustNot(ownerPresence());
  }

  private OMQueryBuilder hasAnyOwner() {
    return combineDisjunction(ownerPresence(), false);
  }

  private List<OMQueryBuilder> ownerPresence() {
    return withEntityBranch(
        queryBuilderFactory.nestedQuery(
            OWNERS_PATH, queryBuilderFactory.existsQuery(OWNERS_ID_FIELD)),
        queryBuilderFactory.termQuery(ENTITY_TYPE_FIELD, Entity.USER));
  }

  private OMQueryBuilder ownersIncludingUserSelf(Set<UUID> ids) {
    List<String> sorted = sortedUuids(ids);
    OMQueryBuilder nestedOwners =
        queryBuilderFactory.nestedQuery(OWNERS_PATH, termOrTerms(OWNERS_ID_FIELD, sorted));
    OMQueryBuilder query;
    if (holdsUserAndDomainDocuments()) {
      OMQueryBuilder userSelfOwner =
          queryBuilderFactory
              .boolQuery()
              .must(
                  List.of(
                      queryBuilderFactory.termQuery(ENTITY_TYPE_FIELD, Entity.USER),
                      entityIdMatches(sorted)));
      query = queryBuilderFactory.boolQuery().should(List.of(nestedOwners, userSelfOwner));
    } else {
      query = nestedOwners;
    }
    return query;
  }

  /**
   * The snapshot copy holds data assets only: no user, domain or service documents, so the branches
   * that match those entities themselves are left out of its rendering.
   */
  private boolean holdsUserAndDomainDocuments() {
    return target != Target.DI_SNAPSHOT;
  }

  private List<OMQueryBuilder> withEntityBranch(
      OMQueryBuilder attributeMatch, OMQueryBuilder entityMatch) {
    return holdsUserAndDomainDocuments()
        ? List.of(attributeMatch, entityMatch)
        : List.of(attributeMatch);
  }

  private OMQueryBuilder renderUserFlag(String booleanField) {
    return holdsUserAndDomainDocuments()
        ? queryBuilderFactory
            .boolQuery()
            .must(
                List.of(
                    queryBuilderFactory.termQuery(ENTITY_TYPE_FIELD, Entity.USER),
                    queryBuilderFactory.termQuery(booleanField, true)))
        : queryBuilderFactory.matchNoneQuery();
  }

  private static Set<UUID> combineOwners(Set<UUID> teams, Set<UUID> members) {
    Set<UUID> combined = new HashSet<>(teams);
    combined.addAll(members);
    return combined;
  }

  private OMQueryBuilder ownersIn(Set<UUID> ids) {
    List<String> sorted = sortedUuids(ids);
    return queryBuilderFactory.nestedQuery(OWNERS_PATH, termOrTerms(OWNERS_ID_FIELD, sorted));
  }

  private OMQueryBuilder renderInDomains(InDomains inDomains) {
    List<OMQueryBuilder> clauses = new ArrayList<>();
    List<String> ids = sortedUuids(inDomains.domainIds());
    if (!ids.isEmpty()) {
      clauses.addAll(withEntityBranch(termOrTerms(DOMAINS_ID_FIELD, ids), entityIdMatches(ids)));
    }
    List<String> fqns = sortedStrings(inDomains.domainFqns());
    if (!fqns.isEmpty()) {
      addDomainHierarchyClauses(fqns, clauses);
    }
    return combineDisjunction(clauses, false);
  }

  private void addDomainHierarchyClauses(List<String> fqns, List<OMQueryBuilder> clauses) {
    clauses.add(termOrTerms(DOMAINS_FQN_FIELD, fqns));
    List<OMQueryBuilder> domainEntityMatches = new ArrayList<>();
    domainEntityMatches.add(termOrTerms(FQN_FIELD, fqns));
    for (String fqn : fqns) {
      String prefix = fqn + ".";
      clauses.add(queryBuilderFactory.prefixQuery(DOMAINS_FQN_FIELD, prefix));
      // The domain index normalizes fullyQualifiedName to lowercase; a prefix query is not
      // normalized, so a mixed-case sub-domain prefix would match nothing.
      domainEntityMatches.add(
          queryBuilderFactory.prefixQuery(FQN_FIELD, prefix.toLowerCase(Locale.ROOT)));
      // Chunk documents on the vector aliases keep fullyQualifiedName as written (no normalizer).
      // The lowercased clause above stays because the same aliases also hold the normalized domain
      // documents, which only that form matches.
      if (target == Target.VECTOR_INDEX && !prefix.equals(prefix.toLowerCase(Locale.ROOT))) {
        domainEntityMatches.add(queryBuilderFactory.prefixQuery(FQN_FIELD, prefix));
      }
    }
    if (holdsUserAndDomainDocuments()) {
      clauses.add(
          queryBuilderFactory
              .boolQuery()
              .must(
                  List.of(
                      queryBuilderFactory.termQuery(ENTITY_TYPE_FIELD, Entity.DOMAIN),
                      combineDisjunction(domainEntityMatches, false))));
    }
  }

  private OMQueryBuilder renderExactDomains(Set<String> domainFqns) {
    List<String> fqns = sortedStrings(domainFqns);
    List<OMQueryBuilder> clauses = new ArrayList<>();
    for (String fqn : fqns) {
      clauses.add(queryBuilderFactory.termQuery(DOMAINS_FQN_FIELD, fqn));
    }
    if (holdsUserAndDomainDocuments()) {
      clauses.add(
          queryBuilderFactory
              .boolQuery()
              .must(
                  List.of(
                      queryBuilderFactory.termQuery(ENTITY_TYPE_FIELD, Entity.DOMAIN),
                      queryBuilderFactory.termsQuery(FQN_FIELD, fqns))));
    }
    return queryBuilderFactory.boolQuery().should(clauses);
  }

  private OMQueryBuilder renderNoDomain() {
    return queryBuilderFactory
        .boolQuery()
        .mustNot(
            withEntityBranch(
                queryBuilderFactory.existsQuery(DOMAINS_ID_FIELD),
                queryBuilderFactory.termQuery(ENTITY_TYPE_FIELD, Entity.DOMAIN)));
  }

  private OMQueryBuilder renderTaggedAny(Set<String> tagFqns) {
    List<OMQueryBuilder> clauses = new ArrayList<>();
    for (String tag : sortedStrings(tagFqns)) {
      clauses.addAll(carriesTag(tag));
    }
    return combineDisjunction(clauses, false);
  }

  private OMQueryBuilder renderTaggedAll(Set<String> tagFqns) {
    List<OMQueryBuilder> clauses = new ArrayList<>();
    for (String tag : sortedStrings(tagFqns)) {
      clauses.add(queryBuilderFactory.boolQuery().should(carriesTag(tag)));
    }
    return combineConjunction(clauses, false);
  }

  /**
   * The snapshot copy keeps the Tier tag in {@code tags} and has no {@code policyTags}; a type whose
   * policy tags differ from its own tags never reaches this leaf there (DataInsightSnapshotPolicy).
   */
  private List<OMQueryBuilder> carriesTag(String tag) {
    List<OMQueryBuilder> clauses;
    if (target == Target.DI_SNAPSHOT) {
      clauses = List.of(queryBuilderFactory.termQuery(TAG_FQN_FIELD, tag));
    } else {
      String field = tag.startsWith(TIER_PREFIX) ? TIER_TAG_FIELD : TAG_FQN_FIELD;
      clauses =
          List.of(
              queryBuilderFactory.termQuery(field, tag),
              queryBuilderFactory.termQuery(POLICY_TAGS_FIELD, tag));
    }
    return clauses;
  }

  private OMQueryBuilder renderServiceIds(
      Set<String> values, Function<List<String>, Set<String>> resolver) {
    Set<String> serviceIds = resolver.apply(sortedStrings(values));
    OMQueryBuilder query;
    if (serviceIds.isEmpty()) {
      query = queryBuilderFactory.matchNoneQuery();
    } else {
      List<String> ids = sortedStrings(serviceIds);
      query =
          combineDisjunction(
              withEntityBranch(
                  queryBuilderFactory.termsQuery(SERVICE_ID_FIELD, ids), entityIdMatches(ids)),
              false);
    }
    return query;
  }

  private OMQueryBuilder renderServiceTypes(Set<String> serviceTypes) {
    List<String> types = sortedStrings(serviceTypes);
    List<OMQueryBuilder> clauses = new ArrayList<>();
    clauses.add(queryBuilderFactory.termsQuery(SERVICE_TYPE_FIELD, types));
    Set<String> serviceIds = ServiceAttributeResolver.serviceIdsForTypes(types);
    if (!serviceIds.isEmpty()) {
      List<String> ids = sortedStrings(serviceIds);
      clauses.addAll(
          withEntityBranch(
              queryBuilderFactory.termsQuery(SERVICE_ID_FIELD, ids), entityIdMatches(ids)));
    }
    return combineDisjunction(clauses, false);
  }

  private OMQueryBuilder renderInResources(Set<String> resources) {
    OMQueryBuilder query;
    if (target == Target.VECTOR_INDEX) {
      List<String> types = sortedStrings(resources);
      query =
          types.isEmpty()
              ? queryBuilderFactory.matchNoneQuery()
              : termOrTerms(ENTITY_TYPE_FIELD, types);
    } else if (target == Target.DI_SNAPSHOT) {
      // entityType is mapped dynamically on the copy, so an exact match needs its keyword twin.
      query = queryBuilderFactory.termsQuery(ENTITY_TYPE_KEYWORD_FIELD, sortedStrings(resources));
    } else {
      SearchRepository searchRepository = Entity.getSearchRepository();
      List<String> indices = new ArrayList<>();
      for (String resource : sortedStrings(resources)) {
        addResourceIndices(searchRepository, resource, indices);
      }
      query =
          indices.isEmpty()
              ? queryBuilderFactory.matchNoneQuery()
              : queryBuilderFactory.termsQuery(INDEX_FIELD, indices);
    }
    return query;
  }

  private OMQueryBuilder entityIdMatches(List<String> ids) {
    OMQueryBuilder query;
    if (target == Target.VECTOR_INDEX) {
      query =
          queryBuilderFactory
              .boolQuery()
              .should(
                  List.of(termOrTerms(ID_KEYWORD_FIELD, ids), termOrTerms(PARENT_ID_FIELD, ids)));
    } else {
      query = queryBuilderFactory.termsQuery(ID_KEYWORD_FIELD, ids);
    }
    return query;
  }

  private static void addResourceIndices(
      SearchRepository searchRepository, String resource, List<String> indices) {
    if (searchRepository == null) {
      LOG.warn(
          "SearchRepository is not initialized while building RBAC index filter for resource [{}]",
          resource);
      indices.add(resource.toLowerCase(Locale.ROOT));
    } else {
      indices.add(searchRepository.getIndexOrAliasName(resource));
      for (String childAlias : searchRepository.getChildIndexAliases(resource)) {
        indices.add(searchRepository.getIndexOrAliasName(childAlias));
      }
    }
  }

  private OMQueryBuilder termOrTerms(String field, List<String> values) {
    return values.size() == 1
        ? queryBuilderFactory.termQuery(field, values.getFirst())
        : queryBuilderFactory.termsQuery(field, values);
  }

  private static RowPredicate selectBound(Approx approx, boolean negated, Bound bound) {
    boolean pickUpper = (bound == Bound.UPPER_BOUND) != negated;
    return pickUpper ? approx.upper() : approx.lower();
  }

  private static List<String> sortedStrings(Collection<String> values) {
    return values.stream().sorted().toList();
  }

  private static List<String> sortedUuids(Collection<UUID> ids) {
    return ids.stream().map(UUID::toString).sorted().toList();
  }

  private static final class Exactness {
    boolean exact = true;
    boolean unmapped = false;
  }
}
