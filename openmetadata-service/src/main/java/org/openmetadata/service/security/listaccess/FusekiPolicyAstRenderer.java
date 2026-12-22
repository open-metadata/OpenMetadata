package org.openmetadata.service.security.listaccess;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.Entity;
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

/**
 * Serializes a compiled {@link RowPredicate} into the canonical JSON Policy AST evaluated by
 * Fuseki's in-memory {@code AuthIndex} (inverted attribute bitsets + TDB2 NodeId filter).
 *
 * <p>Protocol version 2 ({@link #withOwnerInTeam()}) lists members exactly as version 1 while the
 * header fits {@link #HEADER_BUDGET_BYTES}, Fuseki's own limit. It refers to a team by its ids and
 * member digest ({@code OWNER_IN_TEAM}) only when its members cannot be listed: a team whose members
 * were kept only as a digest, or the largest listed teams, one at a time, of a header over the
 * budget. Fuseki narrows the leaf while its graph lags, so a plan with the leaf is not exact
 * (ADR:2026-12-14-graph-reads-refer-to-large-teams-by-id).
 */
@Slf4j
public final class FusekiPolicyAstRenderer implements PolicyPushdown<String> {
  /** {@code PolicyAstParser.MAX_HEADER_BYTES} in the Fuseki extension; it refuses a larger one. */
  static final int HEADER_BUDGET_BYTES = 128 * 1024;

  private static final ObjectMapper MAPPER =
      JsonMapper.builder().enable(JsonWriteFeature.ESCAPE_NON_ASCII).build();
  private static final String OP_FIELD = "op";
  private static final String CHILDREN_FIELD = "children";
  private static final String CHILD_FIELD = "child";
  private static final String FAMILY_FIELD = "family";
  private static final String VALUE_FIELD = "value";
  private static final String TEAMS_FIELD = "teams";
  private static final String MEMBERS_FIELD = "members";

  private final boolean ownerInTeam;

  /** Protocol version 1: every team's live members are listed. */
  public FusekiPolicyAstRenderer() {
    this(false);
  }

  private FusekiPolicyAstRenderer(boolean ownerInTeam) {
    this.ownerInTeam = ownerInTeam;
  }

  /** Protocol version 2, for a Fuseki that advertises {@code X-OpenMetadata-Policy-Ast: 2}. */
  public static FusekiPolicyAstRenderer withOwnerInTeam() {
    return new FusekiPolicyAstRenderer(true);
  }

  @Override
  public PushdownPlan<String> render(RowPredicate predicate, Bound bound) {
    Exactness exactness = new Exactness(bound, Set.of());
    PushdownPlan<String> plan = renderWith(predicate, exactness);
    return ownerInTeam && bytes(plan) > HEADER_BUDGET_BYTES
        ? fitToBudget(predicate, exactness, plan)
        : plan;
  }

  private PushdownPlan<String> renderWith(RowPredicate predicate, Exactness exactness) {
    ObjectNode root = node(predicate, false, exactness.bound, exactness);
    return new PushdownPlan<>(toJson(root), exactness.exact);
  }

  /** Refers to the largest listed teams by id, one at a time, until the header fits. */
  private PushdownPlan<String> fitToBudget(
      RowPredicate predicate, Exactness first, PushdownPlan<String> plan) {
    Iterator<OwnerUnderTeams> largestFirst =
        first.listedWithDigest.stream()
            .sorted(
                Comparator.comparingInt((OwnerUnderTeams teams) -> teams.members().size())
                    .reversed())
            .iterator();
    Set<OwnerUnderTeams> byId = new HashSet<>();
    PushdownPlan<String> fitted = plan;
    while (bytes(fitted) > HEADER_BUDGET_BYTES && largestFirst.hasNext()) {
      byId.add(largestFirst.next());
      fitted = renderWith(predicate, new Exactness(first.bound, byId));
    }
    if (bytes(fitted) > HEADER_BUDGET_BYTES) {
      LOG.warn(
          "Policy AST header is {} bytes after referring {} team set(s) by id; Fuseki refuses"
              + " headers over {} bytes",
          bytes(fitted),
          byId.size(),
          HEADER_BUDGET_BYTES);
    }
    return fitted;
  }

  private static int bytes(PushdownPlan<String> plan) {
    return plan.query().getBytes(StandardCharsets.UTF_8).length;
  }

  private ObjectNode node(
      RowPredicate predicate, boolean negated, Bound bound, Exactness exactness) {
    return switch (predicate) {
      case Const constant -> op(constant.value() ? "TRUE" : "FALSE");
      case And and -> composite("AND", and.all(), negated, bound, exactness);
      case Or or -> composite("OR", or.any(), negated, bound, exactness);
      case Not not -> notNode(node(not.negated(), !negated, bound, exactness));
      case Approx approx -> {
        exactness.exact = false;
        yield node(selectBound(approx, negated, bound), negated, bound, exactness);
      }
      case Cond leaf -> leaf(leaf, negated, bound, exactness);
    };
  }

  private ObjectNode composite(
      String operator,
      List<RowPredicate> parts,
      boolean negated,
      Bound bound,
      Exactness exactness) {
    ObjectNode composite = op(operator);
    ArrayNode children = composite.putArray(CHILDREN_FIELD);
    for (RowPredicate part : parts) {
      children.add(node(part, negated, bound, exactness));
    }
    return composite;
  }

  private ObjectNode leaf(Cond leaf, boolean negated, Bound bound, Exactness exactness) {
    return switch (leaf) {
      case OwnedBy owned -> anyAttr("owner", sortedUuids(owned.owners()));
      case OwnerTeamWithin teams -> anyAttr("owner", sortedUuids(teams.teams()));
      case AnyTeamOwner ignored -> attr("ownerType", Entity.TEAM);
      case OwnerUnderTeams teams -> renderOwnerUnderTeams(teams, negated, bound, exactness);
      case NoOwner ignored -> attr("noOwner", "true");
      case InDomains domains -> anyAttr("domainTree", sortedStrings(domains.domainFqns()));
      case ExactDomains domains -> anyAttr("domain", sortedStrings(domains.domainFqns()));
      case NoDomain ignored -> attr("noDomain", "true");
      case TaggedAny tags -> anyAttr("tag", sortedStrings(tags.tagFqns()));
      case TaggedAll tags -> allAttr("tag", sortedStrings(tags.tagFqns()));
      case ReviewedBy reviewers -> anyAttr("reviewer", sortedUuids(reviewers.reviewers()));
      case CertifiedAny certs -> anyAttr("cert", sortedStrings(certs.certificationFqns()));
      case ServiceTaggedAny tags -> anyAttr("svcTag", sortedStrings(tags.tagFqns()));
      case ServiceTypeAny types -> anyAttr("svcType", sortedLowerStrings(types.serviceTypes()));
      case ServiceEnvironmentAny envs -> anyAttr("svcEnv", sortedLowerStrings(envs.environments()));
      case ServiceNameAny names -> anyAttr("svcName", sortedStrings(names.serviceNames()));
      case InResources resources -> anyAttr("type", sortedStrings(resources.resources()));
      case IsAdminUser ignored -> userFlag("isAdmin");
      case IsBotUser ignored -> userFlag("isBot");
      case AuditReportVisibleTo ignored -> failClosedSearchOnlyLeaf(exactness);
      case ContextMemoryVisibleTo ignored -> failClosedSearchOnlyLeaf(exactness);
    };
  }

  private ObjectNode failClosedSearchOnlyLeaf(Exactness exactness) {
    exactness.exact = false;
    return op("FALSE");
  }

  private ObjectNode renderOwnerUnderTeams(
      OwnerUnderTeams underTeams, boolean negated, Bound bound, Exactness exactness) {
    ObjectNode result;
    if (refersById(underTeams, exactness)) {
      exactness.exact = false;
      result = ownerInTeamLeaf(underTeams);
    } else {
      if (lists(underTeams, exactness)) {
        exactness.listedWithDigest.add(underTeams);
      }
      result = renderMembers(underTeams, negated, bound, exactness);
    }
    return result;
  }

  /**
   * Fuseki evaluates the leaf as this lower bound, falling back to a narrower one when its graph
   * is behind, so an upper-bound render keeps the listed form.
   */
  private boolean refersById(OwnerUnderTeams underTeams, Exactness exactness) {
    return supportsLeaf(underTeams, exactness)
        && (!underTeams.membersComplete() || exactness.byId.contains(underTeams));
  }

  private boolean lists(OwnerUnderTeams underTeams, Exactness exactness) {
    return supportsLeaf(underTeams, exactness) && underTeams.membersComplete();
  }

  private boolean supportsLeaf(OwnerUnderTeams underTeams, Exactness exactness) {
    return ownerInTeam && exactness.bound == Bound.LOWER_BOUND && underTeams.memberDigest() != null;
  }

  private static ObjectNode ownerInTeamLeaf(OwnerUnderTeams underTeams) {
    ObjectNode leaf = op("OWNER_IN_TEAM");
    ArrayNode teams = leaf.putArray(TEAMS_FIELD);
    sortedUuids(underTeams.teams()).forEach(teams::add);
    leaf.put(MEMBERS_FIELD, underTeams.memberDigest());
    return leaf;
  }

  private ObjectNode renderMembers(
      OwnerUnderTeams underTeams, boolean negated, Bound bound, Exactness exactness) {
    ObjectNode result;
    Set<UUID> expanded = new HashSet<>(underTeams.teams());
    expanded.addAll(underTeams.members());
    if (underTeams.membersComplete()) {
      result = anyAttr("owner", sortedUuids(expanded));
    } else {
      exactness.exact = false;
      boolean pickUpper = (bound == Bound.UPPER_BOUND) != negated;
      result =
          pickUpper ? notNode(attr("noOwner", "true")) : anyAttr("owner", sortedUuids(expanded));
    }
    return result;
  }

  private ObjectNode userFlag(String family) {
    ObjectNode and = op("AND");
    ArrayNode children = and.putArray(CHILDREN_FIELD);
    children.add(attr("type", Entity.USER));
    children.add(attr(family, "true"));
    return and;
  }

  private ObjectNode anyAttr(String family, List<String> values) {
    ObjectNode result;
    if (values.isEmpty()) {
      result = op("FALSE");
    } else if (values.size() == 1) {
      result = attr(family, values.getFirst());
    } else {
      result = attrComposite("OR", family, values);
    }
    return result;
  }

  private ObjectNode allAttr(String family, List<String> values) {
    ObjectNode result;
    if (values.isEmpty()) {
      result = op("FALSE");
    } else if (values.size() == 1) {
      result = attr(family, values.getFirst());
    } else {
      result = attrComposite("AND", family, values);
    }
    return result;
  }

  private ObjectNode attrComposite(String operator, String family, List<String> values) {
    ObjectNode composite = op(operator);
    ArrayNode children = composite.putArray(CHILDREN_FIELD);
    for (String value : values) {
      children.add(attr(family, value));
    }
    return composite;
  }

  private static ObjectNode notNode(ObjectNode child) {
    ObjectNode not = op("NOT");
    not.set(CHILD_FIELD, child);
    return not;
  }

  private static ObjectNode attr(String family, String value) {
    ObjectNode attr = op("ATTR");
    attr.put(FAMILY_FIELD, family);
    attr.put(VALUE_FIELD, value);
    return attr;
  }

  private static ObjectNode op(String name) {
    ObjectNode node = MAPPER.createObjectNode();
    node.put(OP_FIELD, name);
    return node;
  }

  private static RowPredicate selectBound(Approx approx, boolean negated, Bound bound) {
    boolean pickUpper = (bound == Bound.UPPER_BOUND) != negated;
    return pickUpper ? approx.upper() : approx.lower();
  }

  private static List<String> sortedStrings(Collection<String> values) {
    return values.stream().sorted().toList();
  }

  private static List<String> sortedLowerStrings(Collection<String> values) {
    return values.stream().map(v -> v.toLowerCase(Locale.ROOT)).distinct().sorted().toList();
  }

  private static List<String> sortedUuids(Collection<UUID> ids) {
    return ids.stream().map(UUID::toString).sorted().toList();
  }

  private static String toJson(ObjectNode root) {
    try {
      return MAPPER.writeValueAsString(root);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Failed to serialize Fuseki Policy AST", e);
    }
  }

  /** One render: its bound, whether it is exact, and which listed teams it refers to by id. */
  private static final class Exactness {
    private final Bound bound;
    private final Set<OwnerUnderTeams> byId;
    private final List<OwnerUnderTeams> listedWithDigest = new ArrayList<>();
    boolean exact = true;

    private Exactness(Bound bound, Set<OwnerUnderTeams> byId) {
      this.bound = bound;
      this.byId = byId;
    }
  }
}
