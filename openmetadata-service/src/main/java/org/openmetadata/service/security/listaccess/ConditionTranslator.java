package org.openmetadata.service.security.listaccess;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.security.SecurityUtil.sameIdentifier;
import static org.openmetadata.service.security.listaccess.RowPredicate.ApproxReason.TEAM_SET_TOO_LARGE;
import static org.openmetadata.service.security.listaccess.RowPredicate.ApproxReason.UNTRANSLATED_CONDITION;
import static org.openmetadata.service.security.listaccess.RowPredicate.FALSE;
import static org.openmetadata.service.security.listaccess.RowPredicate.TRUE;
import static org.openmetadata.service.security.listaccess.RowPredicate.unknown;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.listaccess.RowPredicate.IsAdminUser;
import org.openmetadata.service.security.listaccess.RowPredicate.IsBotUser;
import org.openmetadata.service.security.listaccess.RowPredicate.NoDomain;
import org.openmetadata.service.security.listaccess.RowPredicate.NoOwner;
import org.openmetadata.service.security.listaccess.RowPredicate.TaggedAll;
import org.openmetadata.service.security.listaccess.RowPredicate.TaggedAny;
import org.openmetadata.service.security.listaccess.TeamTree.TeamMembers;
import org.openmetadata.service.security.listaccess.TeamTree.TeamSubtree;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.ast.BooleanLiteral;
import org.springframework.expression.spel.ast.Elvis;
import org.springframework.expression.spel.ast.InlineList;
import org.springframework.expression.spel.ast.MethodReference;
import org.springframework.expression.spel.ast.NullLiteral;
import org.springframework.expression.spel.ast.OpAnd;
import org.springframework.expression.spel.ast.OpEQ;
import org.springframework.expression.spel.ast.OpNE;
import org.springframework.expression.spel.ast.OpOr;
import org.springframework.expression.spel.ast.OperatorNot;
import org.springframework.expression.spel.ast.PropertyOrFieldReference;
import org.springframework.expression.spel.ast.StringLiteral;
import org.springframework.expression.spel.ast.Ternary;
import org.springframework.expression.spel.standard.SpelExpression;

/**
 * Turns the condition of one rule into a row predicate for one caller and one listed type. Facts
 * about the caller fold to constants and facts about the row become leaves, each with the meaning
 * its {@code RuleEvaluator} function gives it. A condition or function without a translation
 * becomes an approximation, so the SQL stays a superset and the per-row check decides.
 */
@Slf4j
final class ConditionTranslator {
  private final Caller caller;
  private final TeamTree teams;
  private final String listedType;

  ConditionTranslator(Caller caller, TeamTree teams, String listedType) {
    this.caller = caller;
    this.teams = teams;
    this.listedType = listedType;
  }

  RowPredicate translate(CompiledRule rule, PolicyRules policy) {
    RowPredicate translated = TRUE;
    if (!nullOrEmpty(rule.getCondition())) {
      translated =
          syntaxTree(rule).map(tree -> node(tree, policy)).orElse(unknown(UNTRANSLATED_CONDITION));
    }
    return translated;
  }

  private static Optional<SpelNode> syntaxTree(CompiledRule rule) {
    Optional<SpelNode> tree = Optional.empty();
    try {
      Expression expression = rule.getExpression();
      if (expression == null && !nullOrEmpty(rule.getCondition())) {
        expression = CompiledRule.parseExpression(rule.getCondition());
      }
      if (expression instanceof SpelExpression spel) {
        tree = Optional.of(spel.getAST());
      }
    } catch (IllegalArgumentException e) {
      LOG.warn("Condition of rule {} does not parse, so each row is checked", rule.getName(), e);
    }
    return tree;
  }

  private RowPredicate node(SpelNode node, PolicyRules policy) {
    return switch (node) {
      case OpAnd and -> RowPredicate.and(children(and, policy));
      case OpOr or -> RowPredicate.or(children(or, policy));
      case OperatorNot not -> RowPredicate.not(node(not.getChild(0), policy));
      case OpEQ eq -> equalsPredicate(node(eq.getChild(0), policy), node(eq.getChild(1), policy));
      case OpNE ne -> RowPredicate.not(
          equalsPredicate(node(ne.getChild(0), policy), node(ne.getChild(1), policy)));
      case Ternary ternary -> ternaryPredicate(ternary, policy);
      case Elvis elvis -> elvisPredicate(elvis, policy);
      case BooleanLiteral literal -> constant(
          Boolean.TRUE.equals(literal.getLiteralValue().getValue()));
      case MethodReference call -> call(call, policy);
      case PropertyOrFieldReference bare -> bareCall(bare, policy);
      default -> unknown(UNTRANSLATED_CONDITION);
    };
  }

  private static RowPredicate equalsPredicate(RowPredicate left, RowPredicate right) {
    return RowPredicate.or(
        RowPredicate.and(left, right),
        RowPredicate.and(RowPredicate.not(left), RowPredicate.not(right)));
  }

  private RowPredicate ternaryPredicate(Ternary ternary, PolicyRules policy) {
    RowPredicate condition = node(ternary.getChild(0), policy);
    RowPredicate whenTrue = node(ternary.getChild(1), policy);
    RowPredicate whenFalse = node(ternary.getChild(2), policy);
    return RowPredicate.or(
        RowPredicate.and(condition, whenTrue),
        RowPredicate.and(RowPredicate.not(condition), whenFalse));
  }

  /** SpEL Elvis ({@code a ?: b}) falls back only on null; primitive boolean functions never return null. */
  private RowPredicate elvisPredicate(Elvis elvis, PolicyRules policy) {
    SpelNode left = elvis.getChild(0);
    return left instanceof NullLiteral ? node(elvis.getChild(1), policy) : node(left, policy);
  }

  private RowPredicate bareCall(PropertyOrFieldReference bare, PolicyRules policy) {
    return ConditionFunction.named(bare.getName())
        .filter(ConditionFunction::isBareAllowed)
        .map(function -> function(function, List.of(), policy))
        .orElse(unknown(UNTRANSLATED_CONDITION));
  }

  private List<RowPredicate> children(SpelNode node, PolicyRules policy) {
    List<RowPredicate> children = new ArrayList<>();
    for (int i = 0; i < node.getChildCount(); i++) {
      children.add(node(node.getChild(i), policy));
    }
    return children;
  }

  private RowPredicate call(MethodReference call, PolicyRules policy) {
    Optional<List<String>> arguments = stringArguments(call);
    return ConditionFunction.named(call.getName())
        .flatMap(function -> arguments.map(values -> function(function, values, policy)))
        .orElse(unknown(UNTRANSLATED_CONDITION));
  }

  private static Optional<List<String>> stringArguments(MethodReference call) {
    List<String> arguments = new ArrayList<>();
    boolean valid = true;
    for (int i = 0; i < call.getChildCount() && valid; i++) {
      valid = collectStringArg(call.getChild(i), arguments);
    }
    return valid ? Optional.of(arguments) : Optional.empty();
  }

  private static boolean collectStringArg(SpelNode arg, List<String> arguments) {
    boolean valid = false;
    if (arg instanceof StringLiteral literal) {
      arguments.add(String.valueOf(literal.getLiteralValue().getValue()));
      valid = true;
    } else if (arg instanceof InlineList list) {
      valid = collectInlineListStrings(list, arguments);
    }
    return valid;
  }

  private static boolean collectInlineListStrings(InlineList list, List<String> arguments) {
    boolean valid = true;
    for (int i = 0; i < list.getChildCount() && valid; i++) {
      if (list.getChild(i) instanceof StringLiteral literal) {
        arguments.add(String.valueOf(literal.getLiteralValue().getValue()));
      } else {
        valid = false;
      }
    }
    return valid;
  }

  private RowPredicate function(
      ConditionFunction function, List<String> arguments, PolicyRules policy) {
    return switch (function) {
      case NO_OWNER -> new NoOwner();
        // A row owner can differ from its service owner, and a connector type is not an entity
        // type.
      case IS_SERVICE_OWNER, MATCH_ANY_SERVICE_ENTITY_TYPE -> unknown(UNTRANSLATED_CONDITION);
      case IS_OWNER -> RowPredicate.ownedBy(caller.selfAndDirectTeams());
      case IS_REVIEWER -> RowPredicate.reviewedBy(caller.selfAndDirectTeams());
      case HAS_DOMAIN -> hasDomain();
      case NO_DOMAIN -> new NoDomain();
      case MATCH_ANY_DOMAIN -> RowPredicate.exactDomains(Set.copyOf(arguments));
      case MATCH_ANY_TAG -> arguments.isEmpty() ? FALSE : new TaggedAny(Set.copyOf(arguments));
      case MATCH_ALL_TAGS -> arguments.isEmpty()
          ? unknown(UNTRANSLATED_CONDITION)
          : new TaggedAll(Set.copyOf(arguments));
      case MATCH_ANY_CERTIFICATION -> RowPredicate.certifiedAny(Set.copyOf(arguments));
        // A read changes no labels.
      case MATCH_ANY_CLASSIFICATION -> FALSE;
      case MATCH_ANY_SERVICE_TAG -> RowPredicate.serviceTaggedAny(Set.copyOf(arguments));
      case MATCH_ANY_SERVICE_TYPE -> RowPredicate.serviceTypeAny(Set.copyOf(arguments));
      case MATCH_ANY_SERVICE_ENVIRONMENT -> RowPredicate.serviceEnvironmentAny(
          Set.copyOf(arguments));
      case MATCH_ANY_SERVICE_NAME -> RowPredicate.serviceNameAny(Set.copyOf(arguments));
      case MATCH_TEAM -> matchTeam(policy);
      case IN_ANY_TEAM -> constant(arguments.stream().anyMatch(caller::isUnderTeam));
      case HAS_ANY_ROLE -> constant(arguments.stream().anyMatch(caller::hasAnyRole));
      case IS_ADMIN_USER -> userLeaf(new IsAdminUser());
      case IS_BOT_USER -> userLeaf(new IsBotUser());
      case IS_TASK_FILER, IS_TASK_ASSIGNEE, IS_TASK_REVIEWER -> readsRowOnlyOf(Entity.TASK);
      case IS_IMPERSONATED -> constant(caller.impersonatedBy() != null);
      case IMPERSONATED_BY -> constant(
          arguments.stream().anyMatch(bot -> sameIdentifier(caller.impersonatedBy(), bot)));
    };
  }

  /**
   * A row with no domain is open to everyone, and a row with domains needs one of the caller's
   * domains or a sub-domain of one (SubjectContext.hasDomains).
   */
  private RowPredicate hasDomain() {
    Set<String> domainFqns = caller.domainFqns();
    Set<UUID> domainIds = caller.domainIds();
    return domainFqns.isEmpty() && domainIds.isEmpty()
        ? new NoDomain()
        : RowPredicate.or(new NoDomain(), RowPredicate.inDomains(domainFqns, domainIds));
  }

  /** True only for a policy that reached the caller through a team the caller sits under. */
  private RowPredicate matchTeam(PolicyRules policy) {
    boolean applies = policy.attachedToTeam() && caller.isUnderTeam(policy.attachedToName());
    return applies ? ownersUnder(teams.subtreeOf(policy.attachedToName())) : FALSE;
  }

  private RowPredicate ownersUnder(TeamSubtree subtree) {
    RowPredicate result;
    if (!subtree.complete()) {
      result = unknown(TEAM_SET_TOO_LARGE);
    } else if (listedType == null) {
      TeamMembers members = teams.membersOf(subtree.teams());
      result = RowPredicate.ownerUnderTeams(subtree.teams(), members);
    } else {
      result = RowPredicate.ownerUnderTeams(subtree.teams());
    }
    return result;
  }

  private RowPredicate userLeaf(RowPredicate userPredicate) {
    return listedType == null || Entity.USER.equals(listedType) ? userPredicate : FALSE;
  }

  /** A function that reads a row of {@code type} and answers false for every other type. */
  private RowPredicate readsRowOnlyOf(String type) {
    RowPredicate predicate;
    if (listedType == null) {
      predicate =
          RowPredicate.and(RowPredicate.inResources(Set.of(type)), unknown(UNTRANSLATED_CONDITION));
    } else {
      predicate = type.equals(listedType) ? unknown(UNTRANSLATED_CONDITION) : FALSE;
    }
    return predicate;
  }

  private static RowPredicate constant(boolean value) {
    return value ? TRUE : FALSE;
  }

  /** The {@code RuleEvaluator} functions this translator gives a meaning to. */
  enum ConditionFunction {
    NO_OWNER("noOwner", true),
    IS_OWNER("isOwner", true),
    IS_SERVICE_OWNER("isServiceOwner", true),
    MATCH_ANY_SERVICE_ENTITY_TYPE("matchAnyServiceEntityType", false),
    IS_REVIEWER("isReviewer", true),
    HAS_DOMAIN("hasDomain", true),
    NO_DOMAIN("noDomain", true),
    MATCH_ANY_DOMAIN("matchAnyDomain", false),
    MATCH_ANY_TAG("matchAnyTag", false),
    MATCH_ALL_TAGS("matchAllTags", false),
    MATCH_ANY_CERTIFICATION("matchAnyCertification", false),
    MATCH_ANY_CLASSIFICATION("matchAnyClassification", false),
    MATCH_ANY_SERVICE_TAG("matchAnyServiceTag", false),
    MATCH_ANY_SERVICE_TYPE("matchAnyServiceType", false),
    MATCH_ANY_SERVICE_ENVIRONMENT("matchAnyServiceEnvironment", false),
    MATCH_ANY_SERVICE_NAME("matchAnyServiceName", false),
    MATCH_TEAM("matchTeam", true),
    IN_ANY_TEAM("inAnyTeam", false),
    HAS_ANY_ROLE("hasAnyRole", false),
    IS_ADMIN_USER("isAdminUser", true),
    IS_BOT_USER("isBotUser", true),
    IS_TASK_FILER("isTaskFiler", true),
    IS_TASK_ASSIGNEE("isTaskAssignee", true),
    IS_TASK_REVIEWER("isTaskReviewer", true),
    IS_IMPERSONATED("isImpersonated", true),
    IMPERSONATED_BY("impersonatedBy", false);

    private final String functionName;
    private final boolean bareAllowed;

    ConditionFunction(String functionName, boolean bareAllowed) {
      this.functionName = functionName;
      this.bareAllowed = bareAllowed;
    }

    String functionName() {
      return functionName;
    }

    boolean isBareAllowed() {
      return bareAllowed;
    }

    static Optional<ConditionFunction> named(String name) {
      return Arrays.stream(values())
          .filter(function -> function.functionName.equals(name))
          .findFirst();
    }
  }
}
