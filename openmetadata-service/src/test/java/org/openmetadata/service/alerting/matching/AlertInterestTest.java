package org.openmetadata.service.alerting.matching;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.EventFilterRule;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.schema.entity.events.PrefixCondition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.Interest.Authors;

class AlertInterestTest {
  private static final Set<String> TABLES_AND_DISCUSSIONS =
      Set.of(Entity.TABLE, Entity.CONVERSATION, Entity.THREAD);

  @Test
  void anAlertWithoutRulesReadsEverything() {
    assertEquals(Interest.allTypes(), AlertInterest.of((FilteringRules) null));
  }

  @Test
  void theAllSourceReadsEveryType() {
    assertEquals(new Interest.All(Authors.ANYONE), AlertInterest.of(rules(List.of("all"))));
  }

  @Test
  void aNotificationSourceAlsoReadsDiscussionsAboutIt() {
    assertEquals(
        new Interest.Types(TABLES_AND_DISCUSSIONS, Authors.ANYONE),
        AlertInterest.of(rules(List.of(Entity.TABLE))));
  }

  @Test
  void anAlertWithTriggersReadsNoDiscussion() {
    FilteringRules observability =
        rules(List.of(Entity.TABLE)).withActions(List.of(rule("matchAnyFieldChange({'columns'})")));
    assertEquals(
        new Interest.Types(Set.of(Entity.TABLE), Authors.ANYONE), AlertInterest.of(observability));
  }

  @Test
  void anAlertWithNoSourceReadsNothing() {
    assertEquals(new Interest.Nothing(), AlertInterest.of(rules(List.of())));
  }

  // Only conditions that are false for every bot leave the bots' changes unread; a condition the
  // reader cannot read counts as maybe true, so it reads them.
  @ParameterizedTest(name = "{0}")
  @MethodSource("conditionsAndTheirAuthors")
  void theConditionsDecideWhoseChangesAreRead(
      String conditions, List<EventFilterRule> rules, Authors authors) {
    assertEquals(
        new Interest.Types(TABLES_AND_DISCUSSIONS, authors),
        AlertInterest.of(rules(List.of(Entity.TABLE)).withRules(rules)));
  }

  static Stream<Arguments> conditionsAndTheirAuthors() {
    EventFilterRule noBots = rule("isBot()").withEffect(Effect.EXCLUDE);
    EventFilterRule orCreated =
        rule("matchAnyEventType({'entityCreated'})").withPrefixCondition(PrefixCondition.OR);
    return Stream.of(
        Arguments.of("bots excluded", List.of(noBots), Authors.PEOPLE_ONLY),
        Arguments.of("only bots", List.of(rule("isBot()")), Authors.ANYONE),
        Arguments.of("bots excluded, or created", List.of(noBots, orCreated), Authors.ANYONE),
        Arguments.of(
            "a condition about something else",
            List.of(rule("matchAnySource({'table'})")),
            Authors.ANYONE),
        Arguments.of("no condition", List.of(), Authors.ANYONE));
  }

  @Test
  void theActivityFeedReadsOnlyPeoplesChangesOfEveryType() throws IOException {
    EventSubscription feed = seededAlert("ActivityFeedEvents.json");
    assertEquals(new Interest.All(Authors.PEOPLE_ONLY), AlertInterest.of(feed.getFilteringRules()));
  }

  @Test
  void aRuleItCannotReadMakesItReadEverythingByAnyone() {
    FilteringRules unreadable =
        rules(List.of(Entity.TABLE)).withRules(List.of(rule("isBot() && (((")));
    assertEquals(new Interest.All(Authors.ANYONE), AlertInterest.of(unreadable));
  }

  private static FilteringRules rules(List<String> sources) {
    return new FilteringRules().withResources(sources).withRules(List.of()).withActions(List.of());
  }

  private static EventFilterRule rule(String condition) {
    return new EventFilterRule()
        .withName("rule")
        .withEffect(Effect.INCLUDE)
        .withPrefixCondition(PrefixCondition.AND)
        .withCondition(condition);
  }

  private static EventSubscription seededAlert(String file) throws IOException {
    try (InputStream in =
        AlertInterestTest.class.getResourceAsStream("/json/data/eventsubscription/" + file)) {
      return JsonUtils.readValue(new String(in.readAllBytes()), EventSubscription.class);
    }
  }
}
