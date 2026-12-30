package org.openmetadata.service.search.security;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.queries.QueryBuilderFactory;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.listaccess.Caller;
import org.openmetadata.service.security.listaccess.ListAccess;
import org.openmetadata.service.security.listaccess.PolicyPushdown;
import org.openmetadata.service.security.listaccess.PolicyPushdownCache;
import org.openmetadata.service.security.listaccess.PolicyRules;
import org.openmetadata.service.security.listaccess.PushdownPlan;
import org.openmetadata.service.security.listaccess.RowFilter;
import org.openmetadata.service.security.listaccess.RowFilterCompiler;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.listaccess.TeamDenies;
import org.openmetadata.service.security.listaccess.TeamTree;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Compiles a caller's RBAC policies into a search query using the shared {@link RowFilterCompiler}
 * and {@link SearchPolicyPushdown} ({@link PolicyPushdown.Bound#LOWER_BOUND}, fail-closed).
 */
@Slf4j
public class RBACConditionEvaluator {
  private static final List<MetadataOperation> SEARCH_OPERATIONS =
      List.of(MetadataOperation.VIEW_BASIC);

  private static final TeamTree EMPTY_TEAM_TREE =
      new TeamTree() {
        @Override
        public TeamSubtree subtreeOf(String teamName) {
          return new TeamSubtree(Set.of(), true);
        }

        @Override
        public TeamSubtree subtreeOf(UUID teamId) {
          return new TeamSubtree(Set.of(teamId), true);
        }
      };

  private final QueryBuilderFactory queryBuilderFactory;
  private final SearchPolicyPushdown searchPushdown;
  private final boolean includeReviewerOverride;
  private final Supplier<TeamTree> teamTreeSupplier;
  private final Supplier<List<TeamDenies>> teamDeniesSupplier;

  public RBACConditionEvaluator(QueryBuilderFactory queryBuilderFactory) {
    this(
        queryBuilderFactory,
        SearchPolicyPushdown.Target.ENTITY_INDEX,
        false,
        RBACConditionEvaluator::resolveTeamTree,
        RBACConditionEvaluator::resolveTeamDenies);
  }

  /**
   * Creates an evaluator targeting the vector / chunk aliases ({@code dataAssetEmbeddings}, {@code
   * ontologyTerms}), matching resources via {@code entityType}, entity ids via {@code id.keyword}
   * or {@code parentId}, and including {@code DefaultAuthorizer}'s canonical reviewer override.
   */
  public static RBACConditionEvaluator forVectorIndex(QueryBuilderFactory queryBuilderFactory) {
    return new RBACConditionEvaluator(
        queryBuilderFactory,
        SearchPolicyPushdown.Target.VECTOR_INDEX,
        true,
        RBACConditionEvaluator::resolveTeamTree,
        RBACConditionEvaluator::resolveTeamDenies);
  }

  RBACConditionEvaluator(
      QueryBuilderFactory queryBuilderFactory,
      Supplier<TeamTree> teamTreeSupplier,
      Supplier<List<TeamDenies>> teamDeniesSupplier) {
    this(
        queryBuilderFactory,
        SearchPolicyPushdown.Target.ENTITY_INDEX,
        false,
        teamTreeSupplier,
        teamDeniesSupplier);
  }

  RBACConditionEvaluator(
      QueryBuilderFactory queryBuilderFactory,
      SearchPolicyPushdown.Target target,
      boolean includeReviewerOverride,
      Supplier<TeamTree> teamTreeSupplier,
      Supplier<List<TeamDenies>> teamDeniesSupplier) {
    this.queryBuilderFactory = queryBuilderFactory;
    this.searchPushdown = new SearchPolicyPushdown(queryBuilderFactory, target);
    this.includeReviewerOverride = includeReviewerOverride;
    this.teamTreeSupplier = teamTreeSupplier;
    this.teamDeniesSupplier = teamDeniesSupplier;
  }

  /** Compiled RBAC row predicate and whether its search pushdown is exact. */
  public record CompiledPredicate(RowPredicate predicate, boolean exact) {}

  public CompiledPredicate compileCachedPredicate(SubjectContext subjectContext) {
    String cacheScope = "rbac-predicate:" + System.identityHashCode(this);
    return PolicyPushdownCache.get(
        cacheScope,
        subjectContext,
        () -> {
          RowFilter filter = compileFilter(subjectContext);
          return switch (filter) {
            case RowFilter.AllRows ignored -> new CompiledPredicate(RowPredicate.TRUE, true);
            case RowFilter.NoRows ignored -> new CompiledPredicate(RowPredicate.FALSE, true);
            case RowFilter.Where where -> {
              PushdownPlan<OMQueryBuilder> rendered =
                  searchPushdown.render(where.predicate(), PolicyPushdown.Bound.LOWER_BOUND);
              yield new CompiledPredicate(where.predicate(), rendered.exact());
            }
          };
        });
  }

  /**
   * The caller's policy rewritten for the Data Insights snapshot copy, exact only when every
   * partition renders exactly on its own target. Cached per subject beside the live predicate.
   */
  public DataInsightSnapshotPolicy.Rewrite compileSnapshotRewrite(SubjectContext subjectContext) {
    String cacheScope = "rbac-snapshot:" + System.identityHashCode(this);
    return PolicyPushdownCache.get(
        cacheScope,
        subjectContext,
        () -> {
          CompiledPredicate compiled = compileCachedPredicate(subjectContext);
          DataInsightSnapshotPolicy.Rewrite rewrite =
              DataInsightSnapshotPolicy.rewrite(compiled.predicate());
          return rewrite.withExact(rewrite.exact() && rendersExactly(rewrite, compiled.exact()));
        });
  }

  private boolean rendersExactly(DataInsightSnapshotPolicy.Rewrite rewrite, boolean liveExact) {
    return rewrite.partitions().stream()
        .allMatch(
            partition ->
                partition.target() == SearchPolicyPushdown.Target.DI_SNAPSHOT
                    ? new SearchPolicyPushdown(queryBuilderFactory, partition.target())
                        .render(partition.rows(), PolicyPushdown.Bound.LOWER_BOUND)
                        .exact()
                    : liveExact);
  }

  public OMQueryBuilder evaluateConditions(SubjectContext subjectContext) {
    return evaluatePlan(subjectContext).query();
  }

  public PushdownPlan<OMQueryBuilder> evaluatePlan(SubjectContext subjectContext) {
    RowFilter filter = compileFilter(subjectContext);
    return switch (filter) {
      case RowFilter.AllRows ignored -> new PushdownPlan<>(
          queryBuilderFactory.matchAllQuery(), true);
      case RowFilter.NoRows ignored -> new PushdownPlan<>(
          queryBuilderFactory.matchNoneQuery(), true);
      case RowFilter.Where where -> searchPushdown.render(
          where.predicate(), PolicyPushdown.Bound.LOWER_BOUND);
    };
  }

  private RowFilter compileFilter(SubjectContext subjectContext) {
    Caller caller = new SearchSubjectCaller(subjectContext);
    TeamTree teamTree = teamTreeSupplier.get();
    List<TeamDenies> teamDenies = teamDeniesSupplier.get();
    RowFilterCompiler compiler = new RowFilterCompiler(caller, teamTree, teamDenies);
    return includeReviewerOverride
        ? compiler.compileForAllResourcesWithReviewerOverride(SEARCH_OPERATIONS)
        : compiler.compileForAllResources(SEARCH_OPERATIONS);
  }

  private static TeamTree resolveTeamTree() {
    TeamTree tree = EMPTY_TEAM_TREE;
    if (Entity.getCollectionDAO() != null && Entity.hasEntityRepository(Entity.POLICY)) {
      tree = ListAccess.currentTeamTree();
    }
    return tree;
  }

  private static List<TeamDenies> resolveTeamDenies() {
    List<TeamDenies> denies = List.of();
    if (Entity.getCollectionDAO() != null && Entity.hasEntityRepository(Entity.POLICY)) {
      denies = ListAccess.currentTeamDenies();
    }
    return denies;
  }

  /**
   * Adapts {@link SubjectContext} for cross-resource search compilation, reading policies through
   * {@link SubjectContext#getPolicies} so both live {@code SubjectCache}-backed subjects and
   * isolated unit-test subjects share one compilation path.
   */
  private static final class SearchSubjectCaller implements Caller {
    private final SubjectContext subject;
    private final User user;
    private final List<PolicyRules> cachedPolicies;

    SearchSubjectCaller(SubjectContext subject) {
      this.subject = subject;
      this.user = subject.user();
      this.cachedPolicies = loadPolicies(subject, user);
    }

    private static List<PolicyRules> loadPolicies(SubjectContext subject, User user) {
      List<PolicyRules> rules = new ArrayList<>();
      EntityReference userRef = user.getEntityReference();
      List<EntityReference> owners = userRef == null ? List.of() : List.of(userRef);
      Iterator<SubjectContext.PolicyContext> iterator = subject.getPolicies(owners);
      while (iterator != null && iterator.hasNext()) {
        SubjectContext.PolicyContext context = iterator.next();
        rules.add(
            new PolicyRules(
                context.getEntityType(), context.getEntityName(), listOrEmpty(context.getRules())));
      }
      return List.copyOf(rules);
    }

    @Override
    public UUID userId() {
      return user.getId();
    }

    @Override
    public boolean isAdmin() {
      return subject.isAdmin();
    }

    @Override
    public Set<UUID> selfAndDirectTeams() {
      Set<UUID> ids = new HashSet<>();
      if (user.getId() != null) {
        ids.add(user.getId());
      }
      for (EntityReference team : listOrEmpty(user.getTeams())) {
        if (team != null && team.getId() != null) {
          ids.add(team.getId());
        }
      }
      return Set.copyOf(ids);
    }

    @Override
    public Set<String> domainFqns() {
      return listOrEmpty(user.getDomains()).stream()
          .map(EntityReference::getFullyQualifiedName)
          .filter(fqn -> fqn != null && !fqn.isEmpty())
          .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public Set<UUID> domainIds() {
      return listOrEmpty(user.getDomains()).stream()
          .map(EntityReference::getId)
          .filter(id -> id != null)
          .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public boolean isUnderTeam(String teamName) {
      boolean direct =
          listOrEmpty(user.getTeams()).stream()
              .anyMatch(team -> team != null && teamName.equals(team.getName()));
      return direct
          || (Entity.getCollectionDAO() != null
              && SubjectCache.getTeamNamesInHierarchy(user.getName(), user.getTeams())
                  .contains(teamName));
    }

    @Override
    public boolean hasAnyRole(String roleName) {
      boolean direct =
          listOrEmpty(user.getRoles()).stream()
              .anyMatch(role -> role != null && roleName.equals(role.getName()));
      return direct
          || (Entity.getCollectionDAO() != null
              && SubjectCache.getInheritedRoleNames(user.getName(), user.getTeams())
                  .contains(roleName));
    }

    @Override
    public String impersonatedBy() {
      return ImpersonationContext.getImpersonatedBy();
    }

    @Override
    public Set<UUID> visitedTeams() {
      Set<UUID> visited = Set.of();
      if (Entity.getCollectionDAO() != null && user.getName() != null) {
        visited = Set.copyOf(SubjectCache.getVisitedTeams(user.getName()));
      }
      return visited;
    }

    @Override
    public List<PolicyRules> policies() {
      return cachedPolicies;
    }
  }
}
