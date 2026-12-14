package org.openmetadata.service.governance.workflows.trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.elements.triggers.EventBasedEntityTrigger;

/**
 * The trigger index on the seeded workflows and on small definitions made here: which events reach
 * which workflows before their filters, with no read.
 */
class TriggerIndexTest {
  private static final String INGESTION_BOT = "ingestion-bot";
  private static final String LISTED_BOT = "my-sync-bot";
  private static final String DESCRIBED_AS_DRAFT = "{\"==\":[{\"var\":\"description\"},\"Draft\"]}";

  private final TriggerIndex seeded =
      new TriggerIndexBuilder(names -> Set.of())
          .build("epoch-1", SeededWorkflows.all(), Set.of(INGESTION_BOT));

  @ParameterizedTest(name = "{0} is the candidate for {2} of {1}")
  @CsvSource({
    "AIAssetApprovalWorkflow, aiApplication, entityCreated",
    "AIAssetApprovalWorkflow, aiApplication, entityUpdated",
    "AIAssetApprovalWorkflow, llmModel, entityCreated",
    "AIAssetApprovalWorkflow, llmModel, entityUpdated",
    "AIAssetApprovalWorkflow, mcpServer, entityCreated",
    "AIAssetApprovalWorkflow, mcpServer, entityUpdated",
    "GlossaryTermApprovalWorkflow, glossaryTerm, entityCreated",
    "GlossaryTermApprovalWorkflow, glossaryTerm, entityUpdated",
    "MetricApprovalWorkflow, metric, entityCreated",
    "MetricApprovalWorkflow, metric, entityUpdated",
    "RecognizerFeedbackReviewWorkflow, recognizerFeedback, entityCreated",
    "RecognizerFeedbackReviewWorkflow, recognizerFeedback, entityUpdated"
  })
  void eachSeededEventBasedWorkflowIsTheCandidateForItsTypesAndEvents(
      String workflow, String type, String eventType) {
    assertEquals(
        List.of(workflow), names(seeded.candidates(person(type, eventType, "description"))));
  }

  @Test
  void theSeededWorkflowsStartOnTheirTypesOnly() {
    assertEquals(
        Set.of(
            "aiApplication",
            "llmModel",
            "mcpServer",
            "glossaryTerm",
            "metric",
            "recognizerFeedback"),
        seeded.entityTypes());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("eventsWithNoCandidate")
  void anEventNoWorkflowStartsOnHasNoCandidate(String event, TriggerEvent trigger) {
    assertEquals(List.of(), names(seeded.candidates(trigger)), event);
  }

  static Stream<Arguments> eventsWithNoCandidate() {
    return Stream.of(
        Arguments.of(
            "an update of a type no workflow listens to",
            person(Entity.TABLE, "entityUpdated", "description")),
        Arguments.of("a delete", person(Entity.METRIC, "entityDeleted")),
        Arguments.of("a soft delete", person(Entity.METRIC, "entitySoftDeleted")),
        Arguments.of(
            "an update of a field no workflow triggers on",
            person(Entity.METRIC, "entityUpdated", "followers")),
        Arguments.of("a change by workflow automation", by(Entity.METRIC, "governance-bot", null)),
        Arguments.of(
            "a change workflow automation made as a person",
            by(Entity.METRIC, "alice", "governance-bot")),
        Arguments.of("a change by an unlisted bot", by(Entity.METRIC, INGESTION_BOT, null)));
  }

  @Test
  void anUpdateOfATriggerFieldAmongOthersHasItsCandidate() {
    assertEquals(
        List.of("MetricApprovalWorkflow"),
        names(seeded.candidates(person(Entity.METRIC, "entityUpdated", "followers", "owners"))));
  }

  @Test
  void aBotCreatingAnAutomationProvidedEntityProposesItAsAPersonWould() {
    TriggerEvent proposal =
        new TriggerEvent(
            Entity.GLOSSARY_TERM, "entityCreated", INGESTION_BOT, null, List.of(), "automation");
    assertEquals(TriggerIndex.Author.AUTOMATION_PROPOSAL, seeded.authorOf(proposal));
    assertEquals(List.of("GlossaryTermApprovalWorkflow"), names(seeded.candidates(proposal)));
    assertEquals(Optional.empty(), seeded.changedByBot(proposal));
  }

  @Test
  void aListedBotReachesEveryWorkflowOnItsType() {
    assertEquals(
        Set.of("Listing", "Other"), Set.copyOf(names(listingIndex().candidates(byListedBot()))));
  }

  @Test
  void aListedBotsChangeCarriesItsName() {
    assertEquals(Optional.of(LISTED_BOT), listingIndex().changedByBot(byListedBot()));
  }

  @Test
  void suspendedWorkflowsAndWorkflowsThatHoldEditsAreNoCandidates() {
    assertEquals(
        List.of(),
        names(suspendedAndEnforcing().candidates(person(Entity.TABLE, "entityCreated"))));
  }

  @Test
  void suspendedWorkflowsAndWorkflowsThatHoldEditsAddNoTypeToRead() {
    assertEquals(Set.of(), suspendedAndEnforcing().entityTypes());
  }

  // The dispatcher signals the run it starts with the signal the BPMN trigger subscribes to.
  @Test
  void theSignalIsTheOneTheTriggerSubscribesTo() {
    assertEquals(
        EventBasedEntityTrigger.getEntitySignalId(Entity.METRIC, "Created"),
        TriggerIndex.signalOf(person(Entity.METRIC, "entityCreated")));
  }

  @Test
  void aCandidateCarriesItsSignalAndTriggerProcess() {
    assertEquals(
        List.of("metric-entityCreated MetricApprovalWorkflowTrigger"),
        seeded.candidates(person(Entity.METRIC, "entityCreated")).stream()
            .map(candidate -> candidate.signal() + " " + candidate.triggerProcessKey())
            .toList());
  }

  // What the dispatcher judges: the filters each seeded trigger declares, as records. The trigger
  // process's filter task judges the same records from its field extensions
  // (EventBasedEntityTriggerTest); a recognizer feedback passes, as the feedback names its tag.
  @ParameterizedTest(name = "{0} on {1}")
  @MethodSource("seededFilters")
  void eachSeededWorkflowJudgesTheFiltersItsTriggerDeclares(
      String workflow, String type, TriggerFilter expected) {
    assertEquals(
        expected,
        filterOf(seeded, person(type, "entityCreated"), workflow),
        "the filters of " + workflow + " on " + type);
  }

  static Stream<Arguments> seededFilters() {
    return Stream.of(
        Arguments.of(
            "AIAssetApprovalWorkflow",
            "aiApplication",
            new AllOf(
                List.of(
                    new BotTriggerFilter(Set.of()),
                    new FieldTriggerFilter("aiApplication", List.of(), List.of()),
                    new JsonLogicTriggerFilter(null)))),
        Arguments.of(
            "AIAssetApprovalWorkflow",
            "llmModel",
            new AllOf(
                List.of(
                    new BotTriggerFilter(Set.of()),
                    new FieldTriggerFilter("llmModel", List.of(), List.of()),
                    new JsonLogicTriggerFilter(null)))),
        Arguments.of(
            "AIAssetApprovalWorkflow",
            "mcpServer",
            new AllOf(
                List.of(
                    new BotTriggerFilter(Set.of()),
                    new FieldTriggerFilter("mcpServer", List.of(), List.of()),
                    new JsonLogicTriggerFilter(null)))),
        Arguments.of(
            "GlossaryTermApprovalWorkflow",
            "glossaryTerm",
            new AllOf(
                List.of(
                    new BotTriggerFilter(Set.of()),
                    new FieldTriggerFilter("glossaryTerm", List.of(), List.of("entityStatus")),
                    new PropertyRemovalTriggerFilter(),
                    new JsonLogicTriggerFilter(null)))),
        Arguments.of(
            "MetricApprovalWorkflow",
            "metric",
            new AllOf(
                List.of(
                    new BotTriggerFilter(Set.of()),
                    new FieldTriggerFilter("metric", List.of(), List.of("entityStatus")),
                    new JsonLogicTriggerFilter(null)))),
        Arguments.of(
            "RecognizerFeedbackReviewWorkflow", "recognizerFeedback", new AllOf(List.of())));
  }

  // Include, exclude, a JSON logic filter for the type and listed bots, as the trigger declares
  // them; a workflow that lists no bot passes no bot's change.
  @ParameterizedTest(name = "{0}")
  @MethodSource("declaredFilters")
  void aWorkflowJudgesTheFiltersItsTriggerDeclares(String workflow, TriggerFilter expected) {
    assertEquals(
        expected,
        filterOf(declaringIndex(), person(Entity.TABLE, "entityCreated"), workflow),
        "the filters of " + workflow);
  }

  static Stream<Arguments> declaredFilters() {
    return Stream.of(
        Arguments.of(
            "Listing",
            new AllOf(
                List.of(
                    new BotTriggerFilter(Set.of(LISTED_BOT)),
                    new FieldTriggerFilter(Entity.TABLE, List.of(), List.of()),
                    new JsonLogicTriggerFilter(null)))),
        Arguments.of(
            "Other",
            new AllOf(
                List.of(
                    new BotTriggerFilter(Set.of()),
                    new FieldTriggerFilter(Entity.TABLE, List.of(), List.of()),
                    new JsonLogicTriggerFilter(null)))),
        Arguments.of(
            "Declaring",
            new AllOf(
                List.of(
                    new BotTriggerFilter(Set.of()),
                    new FieldTriggerFilter(Entity.TABLE, List.of("description"), List.of("owners")),
                    new JsonLogicTriggerFilter(DESCRIBED_AS_DRAFT)))));
  }

  private static TriggerIndex suspendedAndEnforcing() {
    WorkflowDefinition suspended = eventBased("Suspended", Entity.TABLE, Set.of());
    suspended.setSuspended(true);
    WorkflowDefinition enforcing = eventBased("Enforcing", Entity.TABLE, Set.of(), "Enforce");
    return new TriggerIndexBuilder(names -> Set.of())
        .build("e", List.of(suspended, enforcing), Set.of());
  }

  private static TriggerIndex declaringIndex() {
    WorkflowDefinition listing = eventBased("Listing", Entity.TABLE, Set.of("syncBot"));
    WorkflowDefinition other = eventBased("Other", Entity.TABLE, Set.of());
    WorkflowDefinition declaring =
        JsonUtils.readValue(
            """
            {"id":"%s","name":"Declaring","fullyQualifiedName":"Declaring","nodes":[],"edges":[],
             "trigger":{"type":"eventBasedEntity","output":["relatedEntity"],
               "config":{"entityTypes":["table"],"events":["Created"],
                         "include":["description"],"exclude":["owners"],
                         "filter":{"table":%s,"default":"{\\"!\\":true}"}}}}
            """
                .formatted(UUID.randomUUID(), JsonUtils.pojoToJson(DESCRIBED_AS_DRAFT)),
            WorkflowDefinition.class);
    return new TriggerIndexBuilder(names -> names.isEmpty() ? Set.of() : Set.of(LISTED_BOT))
        .build("e", List.of(listing, other, declaring), Set.of(LISTED_BOT));
  }

  private static TriggerIndex listingIndex() {
    WorkflowDefinition listing = eventBased("Listing", Entity.TABLE, Set.of("syncBot"));
    WorkflowDefinition other = eventBased("Other", Entity.TABLE, Set.of());
    return new TriggerIndexBuilder(names -> names.isEmpty() ? Set.of() : Set.of(LISTED_BOT))
        .build("e", List.of(listing, other), Set.of(LISTED_BOT, INGESTION_BOT));
  }

  private static TriggerEvent byListedBot() {
    return by(Entity.TABLE, LISTED_BOT, null);
  }

  private static TriggerFilter filterOf(TriggerIndex index, TriggerEvent event, String workflow) {
    return index.candidates(event).stream()
        .filter(candidate -> candidate.workflowName().equals(workflow))
        .findFirst()
        .orElseThrow()
        .filter();
  }

  static WorkflowDefinition eventBased(String name, String entityType, Set<String> bots) {
    return eventBased(name, entityType, bots, "Default");
  }

  static WorkflowDefinition eventBased(
      String name, String entityType, Set<String> bots, String approvalMode) {
    String json =
        """
        {"id":"%s","name":"%s","fullyQualifiedName":"%s","nodes":[],"edges":[],
         "trigger":{"type":"eventBasedEntity","output":["relatedEntity"],
           "config":{"entityTypes":["%s"],"events":["Created","Updated"],"exclude":[],
                     "approvalMode":"%s","triggeringBots":%s}}}
        """
            .formatted(
                UUID.randomUUID(),
                name,
                name,
                entityType,
                approvalMode,
                JsonUtils.pojoToJson(bots));
    return JsonUtils.readValue(json, WorkflowDefinition.class);
  }

  private static List<String> names(List<TriggerCandidate> candidates) {
    return candidates.stream().map(TriggerCandidate::workflowName).toList();
  }

  static TriggerEvent person(String type, String eventType, String... fields) {
    return new TriggerEvent(type, eventType, "alice", null, List.of(fields), null);
  }

  private static TriggerEvent by(String type, String user, String impersonatedBy) {
    return new TriggerEvent(type, "entityCreated", user, impersonatedBy, List.of(), null);
  }
}
