package org.openmetadata.service.alerting.matching;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.security.policyevaluator.CompiledRule.parseExpression;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.openmetadata.schema.entity.events.EventFilterRule;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.Interest.Authors;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.ast.BooleanLiteral;
import org.springframework.expression.spel.ast.MethodReference;
import org.springframework.expression.spel.ast.OpAnd;
import org.springframework.expression.spel.ast.OpOr;
import org.springframework.expression.spel.ast.OperatorNot;
import org.springframework.expression.spel.standard.SpelExpression;

/**
 * The change events an alert can match, worked out from its sources and its rules without reading
 * any event, so a reader can leave every other event unread. It admits exactly what {@link
 * AlertMatching#shouldTriggerAlert} admits by entity type, and leaves out bots' changes only when
 * the alert's conditions are false for every change a bot wrote.
 */
public final class AlertInterest {
  static final String ALL_SOURCES = "all";

  /** A conversation or thread about an entity reaches a notification alert on its type. */
  static final Set<String> DISCUSSION_TYPES = Set.of(Entity.CONVERSATION, Entity.THREAD);

  private static final String IS_BOT = "isBot";

  private AlertInterest() {}

  /**
   * The interest of these rules. A rule it cannot read, such as a hand-written condition that does
   * not parse, makes it answer every type and every author: a wider interest only costs reads, a
   * narrower one would lose events.
   */
  public static Interest of(FilteringRules rules) {
    Interest interest = Interest.allTypes();
    if (rules != null) {
      try {
        interest = ofTypes(listOrEmpty(rules.getResources()), rules, authorsOf(rules));
      } catch (RuntimeException unreadable) {
        interest = new Interest.All(Authors.ANYONE);
      }
    }
    return interest;
  }

  private static Interest ofTypes(List<String> sources, FilteringRules rules, Authors authors) {
    Interest interest;
    if (sources.size() == 1 && ALL_SOURCES.equals(sources.getFirst())) {
      interest = new Interest.All(authors);
    } else if (sources.isEmpty()) {
      interest = new Interest.Nothing();
    } else {
      interest = new Interest.Types(typesOf(sources, rules), authors);
    }
    return interest;
  }

  // An alert with triggers never takes a discussion; one without takes a discussion about any of
  // its sources, and a conversation source takes every conversation.
  private static Set<String> typesOf(List<String> sources, FilteringRules rules) {
    Set<String> types = new HashSet<>(sources);
    if (nullOrEmpty(rules.getActions())) {
      types.addAll(DISCUSSION_TYPES);
    }
    return types;
  }

  private static Authors authorsOf(FilteringRules rules) {
    boolean peopleOnly =
        falseForEveryBot(listOrEmpty(rules.getRules()))
            || falseForEveryBot(listOrEmpty(rules.getActions()));
    return peopleOnly ? Authors.PEOPLE_ONLY : Authors.ANYONE;
  }

  /**
   * Whether these conditions, joined as the matcher joins them, are false whenever {@code isBot()}
   * is true, whatever every other function answers. A condition it cannot read counts as one that
   * may be true, so a bot's change is never left unread by mistake.
   */
  private static boolean falseForEveryBot(List<EventFilterRule> conditions) {
    boolean excluded = false;
    if (!conditions.isEmpty()) {
      String complete = AlertMatching.buildCompleteCondition(conditions);
      SpelNode root = ((SpelExpression) parseExpression(complete)).getAST();
      excluded = whenABotWrote(root) == Truth.FALSE;
    }
    return excluded;
  }

  private static Truth whenABotWrote(SpelNode node) {
    return switch (node) {
      case OpAnd and -> whenABotWrote(and.getChild(0)).and(whenABotWrote(and.getChild(1)));
      case OpOr or -> whenABotWrote(or.getChild(0)).or(whenABotWrote(or.getChild(1)));
      case OperatorNot not -> whenABotWrote(not.getChild(0)).not();
      case MethodReference method -> isBotCall(method) ? Truth.TRUE : Truth.UNKNOWN;
      case BooleanLiteral literal -> Truth.of((Boolean) literal.getLiteralValue().getValue());
      default -> Truth.UNKNOWN;
    };
  }

  private static boolean isBotCall(MethodReference method) {
    return IS_BOT.equals(method.getName()) && method.getChildCount() == 0;
  }

  /** Three-valued logic: what a condition is when a bot wrote the change. */
  private enum Truth {
    TRUE,
    FALSE,
    UNKNOWN;

    static Truth of(boolean value) {
      return value ? TRUE : FALSE;
    }

    Truth and(Truth other) {
      Truth result = UNKNOWN;
      if (this == FALSE || other == FALSE) {
        result = FALSE;
      } else if (this == TRUE && other == TRUE) {
        result = TRUE;
      }
      return result;
    }

    Truth or(Truth other) {
      Truth result = UNKNOWN;
      if (this == TRUE || other == TRUE) {
        result = TRUE;
      } else if (this == FALSE && other == FALSE) {
        result = FALSE;
      }
      return result;
    }

    Truth not() {
      return switch (this) {
        case TRUE -> FALSE;
        case FALSE -> TRUE;
        case UNKNOWN -> UNKNOWN;
      };
    }
  }
}
