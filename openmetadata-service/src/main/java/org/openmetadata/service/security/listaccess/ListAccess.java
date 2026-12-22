package org.openmetadata.service.security.listaccess;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.AIAssetApprovalWorkflow;
import org.openmetadata.service.security.listaccess.PolicyPushdown.Bound;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyevaluator.RowDecisionGate;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Compiles the caller's policies into the rows of one listed type they may read, deciding each row
 * as {@code DefaultAuthorizer.authorize} decides it
 * (ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies).
 */
public final class ListAccess {
  private static final FusekiPolicyAstRenderer FUSEKI_RENDERER = new FusekiPolicyAstRenderer();
  private static final FusekiPolicyAstRenderer FUSEKI_OWNER_IN_TEAM_RENDERER =
      FusekiPolicyAstRenderer.withOwnerInTeam();

  private ListAccess() {}

  /**
   * The listed types {@code RowStorages} declares. On every other type, owner, domain and reviewer
   * conditions are checked row by row after the query.
   */
  public static Set<String> coveredTypes() {
    return RowStorages.coveredTypes();
  }

  public static boolean isRegistryListing(String type) {
    return AIAssetApprovalWorkflow.ASSET_TYPES.contains(type)
        || Entity.LLM_SERVICE.equals(type)
        || Entity.MCP_SERVICE.equals(type);
  }

  public static CallerScope forCaller(
      SubjectContext subject, String listedType, List<MetadataOperation> operations) {
    CallerScope scope;
    if (subject.isAdmin()) {
      scope = CallerScope.allRows();
    } else if (!PolicyEnforcement.isEnforced(PolicyEnforcement.Surface.LIST_APIS)) {
      // ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface
      boolean checkRows = RowDecisionGate.mayDiffer(subject, listedType, operations);
      scope =
          checkRows && isRegistryListing(listedType)
              ? compiledScope(subject, listedType, operations).withoutSql()
              : checkRows ? CallerScope.eachRowChecked() : CallerScope.allRows();
    } else if (Entity.AUDIT_REPORT.equals(listedType)) {
      // AuditReportAccess restricts saved audit packs to their requester outside policy rules, so
      // keep non-admin listings on per-row authorization until that restriction is compiled.
      scope = CallerScope.eachRowChecked();
    } else {
      scope = compiledScope(subject, listedType, operations);
    }
    return scope;
  }

  private static CallerScope compiledScope(
      SubjectContext subject, String listedType, List<MetadataOperation> operations) {
    String key = "sql:" + listedType + ":" + operationsKey(operations);
    return PolicyPushdownCache.getForSql(
        key,
        subject,
        () -> {
          RowStorage storage = RowStorages.of(listedType);
          return CallerScope.compiled(
              storage, compile(subject, listedType, operations, storage), operations);
        });
  }

  /**
   * Compiles the caller's policies across every resource type for cross-resource pushdown engines
   * (search, Data Insights, knowledge graph).
   */
  public static RowFilter forAllResources(
      SubjectContext subject, List<MetadataOperation> operations) {
    return forAllResources(subject, operations, false);
  }

  /**
   * {@code withMemberDigests} also loads the member digest of team sets too large to list, which
   * only a version 2 Fuseki reads.
   */
  private static RowFilter forAllResources(
      SubjectContext subject, List<MetadataOperation> operations, boolean withMemberDigests) {
    RowFilter filter;
    if (subject.isAdmin()) {
      filter = RowFilter.ALL_ROWS;
    } else {
      TeamPolicySnapshot teams = TeamPolicySnapshot.current();
      TeamTree tree = withMemberDigests ? teams.withMemberDigests() : teams;
      filter =
          new RowFilterCompiler(new SubjectCaller(subject), tree, teams.denies())
              .compileForAllResources(operations);
    }
    return filter;
  }

  /**
   * Compiles and caches the canonical Fuseki JSON Policy AST ({@link Bound#LOWER_BOUND}) for the
   * caller. {@code ownerInTeam} is true for a Fuseki that advertises protocol version 2, which
   * takes large teams by id ({@code OWNER_IN_TEAM}).
   */
  public static PushdownPlan<String> forFuseki(
      SubjectContext subject, List<MetadataOperation> operations, boolean ownerInTeam) {
    PushdownPlan<String> plan;
    if (subject.isAdmin()) {
      plan = new PushdownPlan<>("{\"op\":\"TRUE\"}", true);
    } else {
      plan =
          PolicyPushdownCache.get(
              fusekiCacheScope(operations, ownerInTeam),
              subject,
              () -> renderFuseki(forAllResources(subject, operations, ownerInTeam), ownerInTeam));
    }
    return plan;
  }

  /** Plans for the two protocol versions never share a cache entry. */
  static String fusekiCacheScope(List<MetadataOperation> operations, boolean ownerInTeam) {
    return (ownerInTeam ? "fuseki:v2:" : "fuseki:") + operationsKey(operations);
  }

  static PushdownPlan<String> renderFuseki(RowFilter filter, boolean ownerInTeam) {
    FusekiPolicyAstRenderer renderer =
        ownerInTeam ? FUSEKI_OWNER_IN_TEAM_RENDERER : FUSEKI_RENDERER;
    return switch (filter) {
      case RowFilter.AllRows ignored -> new PushdownPlan<>("{\"op\":\"TRUE\"}", true);
      case RowFilter.NoRows ignored -> new PushdownPlan<>("{\"op\":\"FALSE\"}", true);
      case RowFilter.Where where -> renderer.render(where.predicate(), Bound.LOWER_BOUND);
    };
  }

  private static String operationsKey(List<MetadataOperation> operations) {
    return operations.stream()
        .map(MetadataOperation::value)
        .sorted()
        .collect(Collectors.joining(","));
  }

  /** The team hierarchy snapshot for the current policy generation. */
  public static TeamTree currentTeamTree() {
    return TeamPolicySnapshot.current();
  }

  /** The owning-team deny rules for the current policy generation. */
  public static List<TeamDenies> currentTeamDenies() {
    return TeamPolicySnapshot.current().denies();
  }

  private static RowFilter compile(
      SubjectContext subject,
      String listedType,
      List<MetadataOperation> operations,
      RowStorage storage) {
    TeamPolicySnapshot teams = TeamPolicySnapshot.current();
    return new RowFilterCompiler(new SubjectCaller(subject), teams, teams.denies())
        .compile(new ListTarget(listedType, operations, storage));
  }
}
