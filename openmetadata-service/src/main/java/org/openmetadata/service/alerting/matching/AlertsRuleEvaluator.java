package org.openmetadata.service.alerting.matching;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.Function.ParameterType.ALL_INDEX_ELASTIC_SEARCH;
import static org.openmetadata.schema.type.Function.ParameterType.NOT_REQUIRED;
import static org.openmetadata.schema.type.Function.ParameterType.READ_FROM_PARAM_CONTEXT;
import static org.openmetadata.schema.type.Function.ParameterType.READ_FROM_PARAM_CONTEXT_PER_ENTITY;
import static org.openmetadata.schema.type.Function.ParameterType.SPECIFIC_INDEX_ELASTIC_SEARCH;
import static org.openmetadata.service.Entity.ANNOUNCEMENT;
import static org.openmetadata.service.Entity.CONVERSATION;
import static org.openmetadata.service.Entity.DATA_CONTRACT;
import static org.openmetadata.service.Entity.INGESTION_PIPELINE;
import static org.openmetadata.service.Entity.PIPELINE;
import static org.openmetadata.service.Entity.TASK;
import static org.openmetadata.service.Entity.TEAM;
import static org.openmetadata.service.Entity.TEST_CASE;
import static org.openmetadata.service.Entity.TEST_SUITE;
import static org.openmetadata.service.Entity.THREAD;
import static org.openmetadata.service.Entity.USER;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.Function;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.feed.Announcement;
import org.openmetadata.schema.entity.feed.Conversation;
import org.openmetadata.schema.entity.feed.ConversationReply;
import org.openmetadata.schema.entity.feed.Thread;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.ResultSummary;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.type.TestCaseResult;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.StatusType;
import org.openmetadata.schema.type.TaskComment;
import org.openmetadata.schema.utils.EntityInterfaceUtil;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.ChangeEvents;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * SpEL matchers for alert filtering rules. A matcher returns {@code false} when it cannot evaluate
 * and must never throw for a well-formed event: {@code AlertMatching.isChangeEventAllowed} treats an
 * escaping exception as "not allowed" and dead-letters that event, so a throw silently costs the
 * alert a delivery it should have made.
 */
@Slf4j
public class AlertsRuleEvaluator {
  private static final String FIELD_TEST_SUITES_AND_OWNERS =
      Entity.FIELD_TEST_SUITES + "," + Entity.FIELD_OWNERS;
  private static final String FIELD_TEST_SUITES_AND_DOMAINS =
      Entity.FIELD_TEST_SUITES + "," + Entity.FIELD_DOMAINS;

  /**
   * Resolves the change-event entity itself even once it is soft-deleted — a delete event must still
   * be able to match on its domains, owners and test suites — while pinning owners and domains to
   * live targets. Widening the subject include alone must not widen which alerts fire, and
   * {@link Include#NON_DELETED} is also the only include for which
   * {@code EntityRepository.getOwners}/{@code getDomains} consult and populate the relationship
   * cache, which this evaluator runs against on the change-event hot path.
   *
   * <p>Test suites are deliberately absent: {@code TestCaseRepository.getTestSuites} hardcodes
   * {@link Include#ALL} and never consults {@link RelationIncludes}, so a soft-deleted test suite
   * resolves either way and an entry here would be inert. Making that path include-aware is a
   * separate change.
   */
  private static final RelationIncludes DELETED_TOLERANT_SUBJECT =
      new RelationIncludes(
          Include.ALL,
          Map.of(
              Entity.FIELD_OWNERS, Include.NON_DELETED,
              Entity.FIELD_DOMAINS, Include.NON_DELETED));

  private final ChangeEvent changeEvent;
  private EntityReference feedSubject;
  private boolean feedSubjectResolved;
  private EntityInterface<?> eventEntity;
  private List<MessageParser.EntityLink> mentions;

  public AlertsRuleEvaluator(ChangeEvent event) {
    this.changeEvent = event;
  }

  @Function(
      name = "matchAnySource",
      input = "List of comma separated source",
      description =
          "Returns true if the change event entity being accessed has source as mentioned in condition",
      examples = {"matchAnySource({'bot', 'user'})"},
      paramInputType = READ_FROM_PARAM_CONTEXT)
  public boolean matchAnySource(List<String> originEntities) {
    if (changeEvent == null || changeEvent.getEntityType() == null) {
      return false;
    }

    if (isFeedEvent()) {
      return feedSubjectMatchesType(originEntities);
    }

    String changeEventEntity = changeEvent.getEntityType();
    for (String entityType : originEntities) {
      if (changeEventEntity.equals(entityType)) {
        return true;
      }
    }
    return false;
  }

  @Function(
      name = "matchAnyOwnerName",
      input = "List of comma separated ownerName",
      description =
          "Returns true if the change event entity being accessed has following owners from the List.",
      examples = {"matchAnyOwnerName({'Owner1', 'Owner2'})"},
      paramInputType = SPECIFIC_INDEX_ELASTIC_SEARCH)
  public boolean matchAnyOwnerName(List<String> ownerNameList) {
    boolean matched = false;
    if (changeEvent != null && changeEvent.getEntity() != null) {
      matched =
          isFeedEvent()
              ? feedSubjectMatchesOwner(ownerNameList)
              : matchesEntityOrTestSuiteOwner(eventEntity(), ownerNameList);
    }
    return matched;
  }

  private boolean matchesEntityOrTestSuiteOwner(
      EntityInterface<?> entity, List<String> ownerNameList) {
    List<EntityReference> ownerReferences = resolveOwners(entity);
    boolean matched = false;
    if (!nullOrEmpty(ownerReferences)) {
      matched = matchOwners(ownerReferences, ownerNameList);
    } else if (TEST_CASE.equals(changeEvent.getEntityType())) {
      // If we did not match on the owner name and are dealing with a test case,
      // check if the match happens on the test suite owner name
      matched =
          testSuiteOwnerMatcher(
              resolveTestSuites((TestCase) entity, FIELD_TEST_SUITES_AND_OWNERS), ownerNameList);
    } else if (TASK.equals(changeEvent.getEntityType())) {
      // A task has no owners of its own: its owners are those of the asset it is about.
      matched = feedSubjectMatchesOwner(ownerNameList);
    }
    return matched;
  }

  private List<EntityReference> resolveOwners(EntityInterface<?> entity) {
    List<EntityReference> ownerReferences = entity.getOwners();
    if (nullOrEmpty(ownerReferences)
        && supports(changeEvent.getEntityType(), EntityRepository::isSupportsOwners)) {
      EntityInterface<?> storedEntity = readStoredEntity(entity.getId(), Entity.FIELD_OWNERS);
      ownerReferences = storedEntity == null ? ownerReferences : storedEntity.getOwners();
    }
    return ownerReferences;
  }

  @Function(
      name = "matchAnyEntityFqn",
      input = "List of comma separated fully qualified entity names",
      description =
          "Returns true if the change event entity's fully qualified name equals, or is a descendant of, any of the listed FQNs.",
      examples = {
        "matchAnyEntityFqn({'service.database.schema.table1', 'service.database.schema.table2'})"
      },
      paramInputType = ALL_INDEX_ELASTIC_SEARCH)
  public boolean matchAnyEntityFqn(List<String> entityFqns) {
    if (changeEvent == null || changeEvent.getEntity() == null) {
      return false;
    }

    if (isFeedEvent()) {
      return feedSubjectMatchesFqn(entityFqns);
    }

    EntityInterface<?> entity = eventEntity();
    if (matchesFqnOrDescendant(entity.getFullyQualifiedName(), entityFqns)) {
      return true;
    }

    if (changeEvent.getEntityType().equals(TEST_CASE)) {
      // If we did not match on the entity FQN and are dealing with a test case,
      // check if the match happens on the test suite FQN
      TestCase testCase = ((TestCase) entity);
      Optional<List<TestSuite>> testSuites = Optional.ofNullable(testCase.getTestSuites());
      return testSuites.filter(suites -> testSuiteMatcher(suites, entityFqns)).isPresent();
    }

    return isAboutAnAsset() && feedSubjectMatchesFqn(entityFqns);
  }

  // Matches the entity FQN exactly or as a descendant (segment-anchored via isParent, no regex).
  private boolean matchesFqnOrDescendant(String entityFqn, List<String> entityFqns) {
    boolean matched = false;
    if (entityFqn != null) {
      for (String listedFqn : entityFqns) {
        if (entityFqn.equals(listedFqn) || FullyQualifiedName.isParent(entityFqn, listedFqn)) {
          matched = true;
          break;
        }
      }
    }
    return matched;
  }

  @Function(
      name = "matchAnyEntityId",
      input = "List of comma separated entity Ids",
      description =
          "Returns true if the change event entity being accessed has following entityId from the List.",
      examples = {"matchAnyEntityId({'uuid1', 'uuid2'})"},
      paramInputType = ALL_INDEX_ELASTIC_SEARCH)
  public boolean matchAnyEntityId(List<String> entityIds) {
    if (changeEvent == null || changeEvent.getEntity() == null) {
      return false;
    }

    if (isFeedEvent()) {
      return feedSubjectMatchesId(entityIds);
    }

    return matchesAnyId(eventEntity().getId(), entityIds);
  }

  @Function(
      name = "matchAnyEventType",
      input = "List of comma separated eventTypes",
      description =
          "Returns true if the change event entity being accessed has following entityId from the List.",
      examples = {
        "matchAnyEventType('entityCreated', 'entityUpdated', 'entityDeleted', 'entitySoftDeleted')"
      },
      paramInputType = READ_FROM_PARAM_CONTEXT)
  public boolean matchAnyEventType(List<String> eventTypesList) {
    if (changeEvent == null || changeEvent.getEventType() == null) {
      return false;
    }
    String eventType = changeEvent.getEventType().toString();
    for (String type : eventTypesList) {
      if (eventType.equals(type)) {
        return true;
      }
    }
    return false;
  }

  @Function(
      name = "matchTestResult",
      input = "List of comma separated eventTypes",
      description =
          "Returns true if the change event entity being accessed has following entityId from the List.",
      examples = {"matchTestResult({'Success', 'Failed', 'Aborted'})"},
      paramInputType = READ_FROM_PARAM_CONTEXT)
  public boolean matchTestResult(List<String> testResults) {
    if (changeEvent == null || changeEvent.getChangeDescription() == null) {
      return false;
    }
    if (!changeEvent.getEntityType().equals(TEST_CASE)
        && !changeEvent.getEntityType().equals(TEST_SUITE)) {
      // Trigger requires a test case result; non-test-case events (incl. THREAD) cannot fire it.
      return false;
    }

    // we need to handle both fields updated and fields added
    List<FieldChange> fieldChanges =
        new ArrayList<>(changeEvent.getChangeDescription().getFieldsUpdated());
    fieldChanges.addAll(changeEvent.getChangeDescription().getFieldsAdded());

    for (FieldChange fieldChange : fieldChanges) {
      if (fieldChange.getName().equals("testCaseResult") && fieldChange.getNewValue() != null) {
        TestCaseResult testCaseResult =
            JsonUtils.readOrConvertValue(fieldChange.getNewValue(), TestCaseResult.class);
        TestCaseStatus status = testCaseResult.getTestCaseStatus();
        for (String givenStatus : testResults) {
          if (givenStatus.equalsIgnoreCase(status.value())) {
            return true;
          }
        }
      }

      if (fieldChange.getName().equals("testCaseResultSummary")
          && fieldChange.getNewValue() != null) {
        List<ResultSummary> resultSummaries =
            JsonUtils.readOrConvertValues(fieldChange.getNewValue(), ResultSummary.class);

        for (ResultSummary resultSummary : resultSummaries) {
          if (!nullOrEmpty(resultSummary.getStatus())
              && testResults.contains(resultSummary.getStatus().value())) {
            return true;
          }
        }
      }
    }
    return false;
  }

  @Function(
      name = "filterByTableNameTestCaseBelongsTo",
      input = "List of comma separated fully qualified table names",
      description =
          "Returns true if the change event entity is a test case whose parent table FQN equals any of the listed FQNs.",
      examples = {
        "filterByTableNameTestCaseBelongsTo({'service.database.schema.table1', 'service.database.schema.table2'})"
      },
      paramInputType = READ_FROM_PARAM_CONTEXT)
  public boolean filterByTableNameTestCaseBelongsTo(List<String> tableFqns) {
    TestCase testCase = (TestCase) eventEntityOfType(TEST_CASE);
    // The link's entity, not entityFQN, which is <table>.<column> for a column-level test.
    return testCase != null
        && tableFqns.contains(
            MessageParser.EntityLink.parse(testCase.getEntityLink()).getEntityFQN());
  }

  @Function(
      name = "getTestCaseStatusIfInTestSuite",
      input = "List of comma separated Test Suite",
      description =
          "Returns true if the change event entity being accessed has following entityId from the List.",
      examples = {
        "getTestCaseStatusIfInTestSuite({'testSuite1','testSuite2'}, {'Success', 'Failed', 'Aborted'})"
      },
      paramInputType = READ_FROM_PARAM_CONTEXT)
  public boolean getTestCaseStatusIfInTestSuite(
      List<String> testResults, List<String> testSuiteList) {
    boolean matched = false;
    // Trigger requires a test case result; non-test-case events (incl. THREAD) cannot fire it.
    if (changeEvent != null
        && changeEvent.getChangeDescription() != null
        && TEST_CASE.equals(changeEvent.getEntityType())) {
      List<TestSuite> testSuites =
          resolveTestSuites((TestCase) eventEntity(), Entity.FIELD_TEST_SUITES);
      matched = matchesAnyTestSuiteFqn(testSuites, testSuiteList) && matchTestResult(testResults);
    }
    return matched;
  }

  private boolean matchesAnyTestSuiteFqn(List<TestSuite> testSuites, List<String> testSuiteFqns) {
    return testSuites.stream()
        .anyMatch(testSuite -> testSuiteFqns.contains(testSuite.getFullyQualifiedName()));
  }

  @Function(
      name = "matchUpdatedBy",
      input = "List of comma separated user names that updated the entity",
      description = "Returns true if the change event entity is updated by the mentioned users",
      examples = {"matchUpdatedBy({'user1', 'user2'})"},
      paramInputType = READ_FROM_PARAM_CONTEXT)
  public boolean matchUpdatedBy(List<String> updatedByUserList) {
    if (changeEvent == null || changeEvent.getUserName() == null) {
      return false;
    }
    String entityUpdatedBy = changeEvent.getUserName();
    Set<String> updaterNames =
        updatedByUserList.stream()
            .map(EntityInterfaceUtil::unquoteName)
            .collect(Collectors.toSet());
    return updaterNames.contains(entityUpdatedBy);
  }

  @Function(
      name = "isBot",
      input = "Check if the updating user is a bot",
      description = "Returns true if the change event entity is updated by a bot",
      examples = {"isBot()"},
      paramInputType = NOT_REQUIRED)
  public boolean isBot() {
    if (changeEvent == null || changeEvent.getUserName() == null) {
      return false;
    }
    String entityUpdatedBy = changeEvent.getUserName();
    try {
      User user = Entity.getEntityByName(Entity.USER, entityUpdatedBy, "id", Include.NON_DELETED);
      return Boolean.TRUE.equals(user.getIsBot());
    } catch (EntityNotFoundException e) {
      return false;
    }
  }

  @Function(
      name = "matchIngestionPipelineState",
      input = "List of comma separated ingestion pipeline states",
      description =
          "Returns true if the change event entity being accessed has following entityId from the List.",
      examples = {
        "matchIngestionPipelineState({'queued', 'success', 'failed', 'running', 'partialSuccess'})"
      },
      paramInputType = READ_FROM_PARAM_CONTEXT)
  public boolean matchIngestionPipelineState(List<String> pipelineState) {
    if (changeEvent == null || changeEvent.getChangeDescription() == null) {
      return false;
    }
    if (!changeEvent.getEntityType().equals(INGESTION_PIPELINE)) {
      // Trigger requires a pipeline status; non-pipeline events (incl. THREAD) cannot fire it.
      return false;
    }

    for (FieldChange fieldChange : changeEvent.getChangeDescription().getFieldsUpdated()) {
      if (fieldChange.getName().equals("pipelineStatus") && fieldChange.getNewValue() != null) {
        PipelineStatus pipelineStatus =
            JsonUtils.readOrConvertValue(fieldChange.getNewValue(), PipelineStatus.class);
        PipelineStatusType status = pipelineStatus.getPipelineState();
        for (String givenStatus : pipelineState) {
          if (givenStatus.equalsIgnoreCase(status.value())) {
            return true;
          }
        }
      }
    }
    return false;
  }

  @Function(
      name = "matchPipelineState",
      input = "List of comma separated pipeline states",
      description =
          "Returns true if the change event entity being accessed has following entityId from the List.",
      examples = {"matchPipelineState({'Successful', 'Failed', 'Pending', 'Skipped'})"},
      paramInputType = READ_FROM_PARAM_CONTEXT)
  public boolean matchPipelineState(List<String> pipelineState) {
    if (changeEvent == null || changeEvent.getChangeDescription() == null) {
      return false;
    }
    if (!changeEvent.getEntityType().equals(PIPELINE)) {
      // Trigger requires a pipeline status; non-pipeline events (incl. THREAD) cannot fire it.
      return false;
    }

    for (FieldChange fieldChange : changeEvent.getChangeDescription().getFieldsUpdated()) {
      if (fieldChange.getName().equals("pipelineStatus") && fieldChange.getNewValue() != null) {
        org.openmetadata.schema.entity.data.PipelineStatus pipelineStatus =
            JsonUtils.convertValue(
                fieldChange.getNewValue(),
                org.openmetadata.schema.entity.data.PipelineStatus.class);
        StatusType status = pipelineStatus.getExecutionStatus();
        for (String givenStatus : pipelineState) {
          if (givenStatus.equalsIgnoreCase(status.value())) {
            return true;
          }
        }
      }
    }
    return false;
  }

  @Function(
      name = "matchAnyFieldChange",
      input = "List of comma separated fields change",
      description = "Returns true if the change event entity is updated by the mentioned users",
      examples = {"matchAnyFieldChange({'fieldName1', 'fieldName'})"},
      paramInputType = READ_FROM_PARAM_CONTEXT_PER_ENTITY)
  public boolean matchAnyFieldChange(List<String> fieldChangeUpdate) {
    if (changeEvent == null || changeEvent.getChangeDescription() == null) {
      return false;
    }
    Set<String> fields = ChangeEvents.getUpdatedField(changeEvent);
    for (String name : fieldChangeUpdate) {
      if (fields.contains(name)) {
        return true;
      }
    }
    return false;
  }

  @Function(
      name = "matchDataProductMembershipChange",
      input = "None",
      description =
          "Matches an asset joining or leaving any data product, including lifecycle changes",
      examples = {"matchDataProductMembershipChange()"},
      paramInputType = NOT_REQUIRED)
  public boolean matchDataProductMembershipChange() {
    return DataProductMembershipChanges.matches(changeEvent, ids -> !ids.isEmpty());
  }

  @Function(
      name = "matchDataProductMembershipChangeFor",
      input = "Data product IDs",
      description =
          "Matches an asset joining or leaving one of the selected data products, including lifecycle changes",
      examples = {"matchDataProductMembershipChangeFor({'product-id'})"},
      paramInputType = SPECIFIC_INDEX_ELASTIC_SEARCH)
  public boolean matchDataProductMembershipChangeFor(List<String> productIds) {
    return DataProductMembershipChanges.matches(
        changeEvent, ids -> listOrEmpty(productIds).stream().anyMatch(ids::contains));
  }

  @Function(
      name = "matchDataProductAssetUpdate",
      input = "None",
      description = "Matches an update to a live asset belonging to any data product",
      examples = {"matchDataProductAssetUpdate()"},
      paramInputType = NOT_REQUIRED)
  public boolean matchDataProductAssetUpdate() {
    return DataProductMembershipChanges.matchesAssetUpdate(changeEvent, ids -> !ids.isEmpty());
  }

  @Function(
      name = "matchDataProductAssetUpdateFor",
      input = "Data product IDs",
      description = "Matches an update to a live asset in one of the selected data products",
      examples = {"matchDataProductAssetUpdateFor({'product-id'})"},
      paramInputType = SPECIFIC_INDEX_ELASTIC_SEARCH)
  public boolean matchDataProductAssetUpdateFor(List<String> productIds) {
    return DataProductMembershipChanges.matchesAssetUpdate(
        changeEvent, ids -> listOrEmpty(productIds).stream().anyMatch(ids::contains));
  }

  @Function(
      name = "matchAnyDomain",
      input = "List of comma separated Domains",
      description = "Returns true if the change event entity belongs to a domain from the list",
      examples = {"matchAnyDomain({'domain1', 'domain2'})"},
      paramInputType = SPECIFIC_INDEX_ELASTIC_SEARCH)
  public boolean matchAnyDomain(List<String> fieldChangeUpdate) {
    boolean matched = false;
    if (changeEvent != null) {
      matched =
          isFeedEvent()
              ? feedSubjectMatchesDomain(fieldChangeUpdate)
              : matchesEntityOrTestSuiteDomain(eventEntity(), fieldChangeUpdate);
    }
    return matched;
  }

  private boolean matchesEntityOrTestSuiteDomain(
      EntityInterface<?> entity, List<String> domainFqns) {
    List<EntityReference> domains = entity.getDomains();
    if (supports(changeEvent.getEntityType(), EntityRepository::isSupportsDomains)) {
      EntityInterface<?> storedEntity = readStoredEntity(entity.getId(), Entity.FIELD_DOMAINS);
      domains = storedEntity == null ? domains : storedEntity.getDomains();
    }
    boolean matched = matchesAnyDomainFqn(domains, domainFqns);
    if (!matched && TEST_CASE.equals(changeEvent.getEntityType())) {
      // If we did not match on the domain and are dealing with a test case,
      // check if the match happens on the test suite domain. The suites are re-read rather than
      // taken from the payload because testSuiteMatcher needs their domains, which the serialized
      // change event does not carry.
      matched =
          testSuiteMatcher(
              resolveTestSuites((TestCase) entity, FIELD_TEST_SUITES_AND_DOMAINS), domainFqns);
    }
    return matched;
  }

  private boolean matchesAnyDomainFqn(List<EntityReference> domains, List<String> domainFqns) {
    boolean matched = false;
    for (EntityReference domain : listOrEmpty(domains)) {
      if (domainFqns.contains(domain.getFullyQualifiedName())) {
        matched = true;
        break;
      }
    }
    return matched;
  }

  /**
   * Re-reads the change-event entity from the store to pick up fields the serialized payload does
   * not carry, yielding {@code null} once the entity has been hard-deleted. Alerts are evaluated
   * asynchronously, so a delete event routinely reaches the evaluator after its entity is gone; the
   * lookup must not abort the whole subscription then (issue #29674) and callers fall back to the
   * payload instead.
   */
  private <T extends EntityInterface<?>> T readStoredEntity(UUID entityId, String fields) {
    return Entity.getEntityOrNull(
        changeEvent.getEntityType(), entityId, fields, DELETED_TOLERANT_SUBJECT);
  }

  /**
   * Whether {@code entityType}'s repository declares the capability, so a matcher can skip the store
   * re-read for a field the entity's schema does not declare. Reading it anyway raises
   * {@code IllegalArgumentException} out of the matcher and discards the whole change-event batch
   * (issue #31331). An unregistered type reads as unsupported: a feed subject can name one.
   */
  private static boolean supports(String entityType, Predicate<EntityRepository<?>> capability) {
    boolean supported = false;
    if (entityType != null) {
      try {
        supported = capability.test(Entity.getEntityRepository(entityType));
      } catch (EntityNotFoundException e) {
        LOG.debug("No repository for {}, treating the field as unsupported", entityType);
      }
    }
    return supported;
  }

  private List<TestSuite> resolveTestSuites(TestCase testCase, String fields) {
    TestCase storedTestCase = readStoredEntity(testCase.getId(), fields);
    List<TestSuite> testSuites =
        storedTestCase == null ? testCase.getTestSuites() : storedTestCase.getTestSuites();
    return listOrEmpty(testSuites);
  }

  public static EntityInterface<?> getEntity(ChangeEvent event) {
    Class<? extends EntityInterface<?>> entityClass =
        Entity.getEntityClassFromType(event.getEntityType());
    if (entityClass != null) {
      EntityInterface<?> entity;
      if (event.getEntity() instanceof String str) {
        entity = JsonUtils.readValue(str, entityClass);
      } else {
        entity = JsonUtils.convertValue(event.getEntity(), entityClass);
      }
      return entity;
    }
    throw new IllegalArgumentException(
        String.format(
            "Change Event Data Asset is not an entity %s",
            JsonUtils.pojoToJson(event.getEntity())));
  }

  @Function(
      name = "matchConversationUser",
      input = "List of comma separated user names to matchConversationUser",
      description = "Returns true if the conversation mentions the user names in the list",
      examples = {"matchConversationUser({'user1', 'user2'})"},
      paramInputType = READ_FROM_PARAM_CONTEXT)
  public boolean matchConversationUser(List<String> usersOrTeamName) {
    if (changeEvent == null || changeEvent.getEntityType() == null) {
      return false;
    }

    boolean isTask = TASK.equals(changeEvent.getEntityType());
    if (!CONVERSATION.equals(changeEvent.getEntityType()) && !isTask) {
      return false;
    }

    if (usersOrTeamName.size() == 1 && usersOrTeamName.get(0).equals("all")) {
      return true;
    }

    return matchesMentionedUserOrTeam(mentions(isTask), usersOrTeamName);
  }

  // The links in the feed text, read once: every mention filter in one evaluation reads the same.
  private List<MessageParser.EntityLink> mentions(boolean isTask) {
    if (mentions == null) {
      mentions =
          isTask
              ? getTaskMentions(getTask(changeEvent))
              : getConversationMentions(getConversation(changeEvent));
    }
    return mentions;
  }

  private List<MessageParser.EntityLink> getConversationMentions(Conversation conversation) {
    String message = conversation.getMessage();
    if (!nullOrEmpty(conversation.getReplies())) {
      ConversationReply latestReply = conversation.getReplies().getLast();
      message = latestReply.getMessage();
    }
    return nullOrEmpty(message) ? List.of() : MessageParser.getEntityLinks(message);
  }

  // A mention notification must fire only for the comment that triggered this event. addComment
  // records the newly-added comment in the change delta, so we parse exactly that text — never
  // earlier comments (which would re-notify their mentionees on every reply). Non-comment task
  // updates (assignees/status) carry no comment delta, so nobody is newly mentioned.
  public static List<MessageParser.EntityLink> getTaskMentions(Task task) {
    String addedComment = addedCommentMessage(task.getChangeDescription());
    if (addedComment != null) {
      return MessageParser.getEntityLinks(addedComment);
    }
    if (task.getChangeDescription() != null) {
      return List.of();
    }
    // No change delta (legacy/unknown event): fall back to the latest comment, else the
    // description.
    List<TaskComment> comments = task.getComments();
    if (!nullOrEmpty(comments) && comments.get(comments.size() - 1).getMessage() != null) {
      return MessageParser.getEntityLinks(comments.get(comments.size() - 1).getMessage());
    }
    return task.getDescription() == null
        ? List.of()
        : MessageParser.getEntityLinks(task.getDescription());
  }

  private static String addedCommentMessage(ChangeDescription change) {
    if (change == null) {
      return null;
    }
    for (FieldChange field : listOrEmpty(change.getFieldsAdded())) {
      if (TaskRepository.FIELD_COMMENTS.equals(field.getName())
          && !nullOrEmpty(field.getNewValue())) {
        return field.getNewValue().toString();
      }
    }
    return null;
  }

  // A user's or team's name is its fully qualified name, so a link can only resolve to a listed
  // name when it is spelled as one. Only those links are looked up, each once, so the lookups are
  // bounded by the alert's list rather than by how many links the message holds.
  private boolean matchesMentionedUserOrTeam(
      List<MessageParser.EntityLink> mentions, List<String> usersOrTeamName) {
    Set<String> names =
        usersOrTeamName.stream().map(EntityInterfaceUtil::unquoteName).collect(Collectors.toSet());
    Set<String> spellings =
        names.stream().map(AlertsRuleEvaluator::spelling).collect(Collectors.toSet());
    Set<List<String>> lookedUp = new HashSet<>();
    for (MessageParser.EntityLink entityLink : mentions) {
      String fqn = entityLink.getEntityFQN();
      boolean couldMatch =
          spellings.contains(spelling(fqn))
              && lookedUp.add(List.of(String.valueOf(entityLink.getEntityType()), fqn));
      if (couldMatch && names.contains(mentionedName(entityLink.getEntityType(), fqn))) {
        return true;
      }
    }
    return false;
  }

  private static String spelling(String fqn) {
    return fqn == null ? "" : EntityInterfaceUtil.unquoteName(fqn).toLowerCase(Locale.ROOT);
  }

  private static String mentionedName(String entityType, String fqn) {
    String name = null;
    try {
      if (USER.equals(entityType)) {
        name = Entity.getCollectionDAO().userDAO().findEntityByName(fqn).getName();
      } else if (TEAM.equals(entityType)) {
        name = Entity.getCollectionDAO().teamDAO().findEntityByName(fqn).getName();
      }
    } catch (EntityNotFoundException e) {
      LOG.debug("Mentioned {} {} no longer exists, so it is not counted", entityType, fqn);
    }
    return name;
  }

  public static Conversation getConversation(ChangeEvent event) {
    try {
      Conversation conversation;
      if (event.getEntity() instanceof String str) {
        conversation = JsonUtils.readValue(str, Conversation.class);
      } else {
        conversation = JsonUtils.convertValue(event.getEntity(), Conversation.class);
      }
      return conversation;
    } catch (Exception ex) {
      throw new IllegalArgumentException(
          String.format(
              "Change Event Data Asset is not a Conversation %s",
              JsonUtils.pojoToJson(event.getEntity())));
    }
  }

  public static Thread getThread(ChangeEvent event) {
    try {
      Thread thread;
      if (event.getEntity() instanceof String str) {
        thread = JsonUtils.readValue(str, Thread.class);
      } else {
        thread = JsonUtils.convertValue(event.getEntity(), Thread.class);
      }
      return thread;
    } catch (Exception ex) {
      throw new IllegalArgumentException(
          String.format(
              "Change Event Data Asset is not a Thread %s",
              JsonUtils.pojoToJson(event.getEntity())));
    }
  }

  public static Task getTask(ChangeEvent event) {
    try {
      Task task;
      if (event.getEntity() instanceof String str) {
        task = JsonUtils.readValue(str, Task.class);
      } else {
        task = JsonUtils.convertValue(event.getEntity(), Task.class);
      }
      return task;
    } catch (Exception ex) {
      throw new IllegalArgumentException(
          String.format(
              "Change Event Data Asset is not a Task %s", JsonUtils.pojoToJson(event.getEntity())));
    }
  }

  private boolean testSuiteMatcher(List<TestSuite> testSuites, List<String> entityFqns) {
    for (TestSuite testSuite : testSuites) {
      if (entityFqns.contains(testSuite.getFullyQualifiedName())) {
        return true;
      }
      if (!nullOrEmpty(testSuite.getDomains())) {
        for (EntityReference domain : testSuite.getDomains()) {
          if (entityFqns.contains(domain.getFullyQualifiedName())) {
            return true;
          }
        }
      }
    }
    return false;
  }

  private boolean testSuiteOwnerMatcher(List<TestSuite> testSuites, List<String> ownerNameList) {
    boolean match;
    for (TestSuite testSuite : testSuites) {
      List<EntityReference> owners = testSuite.getOwners();
      match = matchOwners(owners, ownerNameList);
      if (match) return true;
    }
    return false;
  }

  // The event's entity, read once: every matcher in one evaluation asks for the same one, and it
  // can be as large as the asset that changed.
  private EntityInterface<?> eventEntity() {
    if (eventEntity == null) {
      eventEntity = getEntity(changeEvent);
    }
    return eventEntity;
  }

  // Scoping filters on a feed event are about its parent entity, not the feed entity itself. A task
  // and an announcement are entities of their own, so only what they lack is read from the parent.
  // Memoized: every matcher in one evaluation asks for the same subject.
  private EntityReference feedSubject() {
    if (!feedSubjectResolved) {
      feedSubjectResolved = true;
      if (changeEvent.getEntity() != null) {
        feedSubject =
            switch (changeEvent.getEntityType()) {
              case CONVERSATION -> getConversation(changeEvent).getEntityRef();
              case TASK -> ((Task) eventEntity()).getAbout();
              case ANNOUNCEMENT -> announcedAsset((Announcement) eventEntity());
              default -> getThread(changeEvent).getEntityRef();
            };
      }
    }
    return feedSubject;
  }

  // By name only: the link keeps the name a rename leaves behind, so it is matched, never read
  // (ADR:2026-11-03-reading-an-entity-announcement-needs-view-on-its-asset).
  private static EntityReference announcedAsset(Announcement announcement) {
    EntityReference asset = null;
    if (!nullOrEmpty(announcement.getEntityLink())) {
      MessageParser.EntityLink link = MessageParser.EntityLink.parse(announcement.getEntityLink());
      asset =
          new EntityReference()
              .withType(link.getEntityType())
              .withFullyQualifiedName(link.getEntityFQN());
    }
    return asset;
  }

  private boolean isFeedEvent() {
    return THREAD.equals(changeEvent.getEntityType())
        || CONVERSATION.equals(changeEvent.getEntityType());
  }

  private boolean isAboutAnAsset() {
    return TASK.equals(changeEvent.getEntityType())
        || ANNOUNCEMENT.equals(changeEvent.getEntityType());
  }

  // The event's entity of entityType: the entity itself, or for a comment, the entity it is on.
  private EntityInterface<?> eventEntityOfType(String entityType) {
    if (changeEvent == null || changeEvent.getEntity() == null) {
      return null;
    }
    return switch (changeEvent.getEntityType()) {
      case null -> null;
      case THREAD, CONVERSATION -> feedSubjectOfType(entityType);
      default -> entityType.equals(changeEvent.getEntityType()) ? eventEntity() : null;
    };
  }

  private EntityInterface<?> feedSubjectOfType(String entityType) {
    EntityReference subject = feedSubject();
    return subject != null && entityType.equals(subject.getType())
        ? Entity.getEntityOrNull(subject, "", Include.NON_DELETED)
        : null;
  }

  private boolean feedSubjectMatchesType(List<String> entityTypes) {
    EntityReference subject = feedSubject();
    return subject != null && entityTypes.contains(subject.getType());
  }

  private boolean feedSubjectMatchesFqn(List<String> entityFqns) {
    EntityReference subject = feedSubject();
    return subject != null && matchesFqnOrDescendant(subject.getFullyQualifiedName(), entityFqns);
  }

  private boolean feedSubjectMatchesId(List<String> entityIds) {
    EntityReference subject = feedSubject();
    return subject != null && matchesAnyId(subject.getId(), entityIds);
  }

  // A filter value that is not a UUID cannot match; throwing here would abort the whole batch.
  private static boolean matchesAnyId(UUID entityId, List<String> entityIds) {
    boolean matched = false;
    for (String id : entityIds) {
      if (entityId.equals(parseUuidOrNull(id))) {
        matched = true;
        break;
      }
    }
    return matched;
  }

  private static UUID parseUuidOrNull(String id) {
    UUID parsed = null;
    try {
      parsed = UUID.fromString(id);
    } catch (IllegalArgumentException e) {
      LOG.debug("Ignoring non-UUID entity id filter value '{}'", id);
    }
    return parsed;
  }

  private boolean feedSubjectMatchesOwner(List<String> ownerNameList) {
    EntityInterface<?> subject =
        readFeedSubject(Entity.FIELD_OWNERS, EntityRepository::isSupportsOwners);
    return subject != null
        && !nullOrEmpty(subject.getOwners())
        && matchOwners(subject.getOwners(), ownerNameList);
  }

  private boolean feedSubjectMatchesDomain(List<String> domainFqns) {
    EntityInterface<?> subject =
        readFeedSubject(Entity.FIELD_DOMAINS, EntityRepository::isSupportsDomains);
    return subject != null && matchesAnyDomainFqn(subject.getDomains(), domainFqns);
  }

  /** The feed's subject read with {@code field}, or null when its type cannot supply that field. */
  private EntityInterface<?> readFeedSubject(
      String field, Predicate<EntityRepository<?>> capability) {
    EntityReference subject = feedSubject();
    EntityInterface<?> entity = null;
    if (subject != null && supports(subject.getType(), capability)) {
      entity = Entity.getEntityOrNull(subject, field, Include.NON_DELETED);
    }
    return entity;
  }

  private boolean matchOwners(List<EntityReference> ownerReferences, List<String> ownerNameList) {
    Set<String> ownerNames =
        ownerNameList.stream().map(EntityInterfaceUtil::unquoteName).collect(Collectors.toSet());
    for (EntityReference owner : ownerReferences) {
      String ownerName = resolveOwnerName(owner);
      if (ownerName != null && ownerNames.contains(ownerName)) {
        return true;
      }
    }
    return false;
  }

  // Owner references can come from a change-event payload that outlived the owner it points at, so
  // an unresolvable owner must simply not match (issue #29674).
  private String resolveOwnerName(EntityReference owner) {
    String ownerName = null;
    if (USER.equals(owner.getType())) {
      User user = Entity.getEntityOrNull(Entity.USER, owner.getId(), "", Include.NON_DELETED);
      ownerName = user == null ? null : user.getName();
    } else if (TEAM.equals(owner.getType())) {
      Team team = Entity.getEntityOrNull(Entity.TEAM, owner.getId(), "", Include.NON_DELETED);
      ownerName = team == null ? null : team.getName();
    }
    return ownerName;
  }

  @Function(
      name = "matchDataContractStatus",
      input = "List of data contract statuses",
      description =
          "Returns true if the change event is for a data contract with status in the given list.",
      examples = {"matchDataContractStatus({'Failed', 'Aborted'})"},
      paramInputType = READ_FROM_PARAM_CONTEXT)
  public Boolean matchDataContractStatus(List<String> statuses) {
    if (changeEvent.getEntityType().equals(DATA_CONTRACT)) {
      try {
        DataContract dataContract =
            JsonUtils.readValue(changeEvent.getEntity().toString(), DataContract.class);
        if (dataContract.getLatestResult() != null) {
          String currentStatus = dataContract.getLatestResult().getStatus().value();
          return statuses.contains(currentStatus);
        }
      } catch (Exception e) {
        LOG.warn("Failed to parse DataContract from change event", e);
      }
    }
    return false;
  }

  @Function(
      name = "filterByEntityNameDataContractBelongsTo",
      input = "List of comma separated fully qualified entity names",
      description =
          "Returns true if the change event is for a data contract whose target entity FQN equals any of the listed FQNs.",
      examples = {"filterByEntityNameDataContractBelongsTo({'service.database.schema.table1'})"},
      paramInputType = READ_FROM_PARAM_CONTEXT)
  public Boolean filterByEntityNameDataContractBelongsTo(List<String> entityFqns) {
    DataContract dataContract = (DataContract) eventEntityOfType(DATA_CONTRACT);
    // The UI creates contracts with an id-only entity reference, so the FQN can be absent.
    String coveredFqn =
        dataContract == null || dataContract.getEntity() == null
            ? null
            : dataContract.getEntity().getFullyQualifiedName();
    return coveredFqn != null && entityFqns.contains(coveredFqn);
  }
}
