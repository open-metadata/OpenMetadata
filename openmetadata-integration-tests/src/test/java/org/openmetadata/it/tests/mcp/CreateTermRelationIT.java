package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.util.ChangeEventLog;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.RelationProvenance;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.service.Entity;

/** Real MCP dispatch and persistence with caller permissions, independent of RDF. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class CreateTermRelationIT extends McpTestBase {
  private static final String TOOL = "create_term_relation";
  private static final String SENSITIVE = "PII.Sensitive";
  private GlossaryTerm source;
  private GlossaryTerm target;

  @BeforeEach
  void setup(final TestNamespace namespace) {
    final Glossary glossary = glossary(namespace, "public", List.of());
    source = term(glossary, "Source", List.of());
    target = term(glossary, "Target", List.of());
  }

  @Test
  void permittedNonAdministratorCreatesAnAiSuggestedTypedRelation(final TestNamespace namespace)
      throws Exception {
    final String editor = editorToken(namespace);
    final long since = System.currentTimeMillis() - 1000;
    final JsonNode result = call(relation(), editor);
    assertThat(result.path("_operation").asText()).isEqualTo("updated");
    assertThat(result.has("relatedTerms")).isFalse();
    assertSuggestedRelation(namespace);
    final List<JsonNode> updates =
        ChangeEventLog.awaitUpdates(
            Entity.GLOSSARY_TERM, source.getId(), Entity.FIELD_RELATED_TERMS, since, 1);
    assertThat(updates).hasSize(1);
    final JsonNode repeated = call(relation(), editor);
    assertThat(repeated.path("_operation").asText()).isEqualTo("unchanged");
    assertThat(relations(source)).hasSize(1);
    assertThat(ChangeEventLog.updatesFor(Entity.GLOSSARY_TERM, source.getId(), since))
        .containsExactlyElementsOf(updates);
  }

  private void assertSuggestedRelation(final TestNamespace namespace) {
    final TermRelation edge = onlyRelation(source);
    assertThat(edge.getTerm().getId()).isEqualTo(target.getId());
    assertThat(edge.getProvenance()).isEqualTo(RelationProvenance.AI_SUGGESTED);
    assertThat(edge.getStatus()).isEqualTo(EntityStatus.UNPROCESSED);
    assertThat(edge.getCreatedBy()).isEqualTo(namespace.shortPrefix("editor"));
  }

  @Test
  void viewAloneCannotEditTheSource(final TestNamespace namespace) throws Exception {
    final String viewer = userWithOperations(namespace, "viewer", MetadataOperation.VIEW_ALL);
    assertError(relation(), viewer, 403);
    assertThat(relations(source)).isNullOrEmpty();
  }

  @Test
  void narrowerIsVisibleAsBroaderOnTheOtherTerm(final TestNamespace namespace) throws Exception {
    final Map<String, Object> values = new HashMap<>(relation());
    values.put("relationType", "narrower");
    call(values, editorToken(namespace));
    final TermRelation reverse = onlyRelation(target);
    assertThat(reverse.getTerm().getId()).isEqualTo(source.getId());
    assertThat(reverse.getRelationType()).isEqualTo("broader");
  }

  @Test
  void deniedSourceAndTargetCannotPersistAnEdge(final TestNamespace namespace) throws Exception {
    final String editor = editorToken(namespace);
    final Glossary restricted = glossary(namespace, "private", sensitiveTags());
    final GlossaryTerm hidden = term(restricted, "Private", sensitiveTags());
    assertError(relation(source, hidden), editor, 403);
    assertError(relation(hidden, target), editor, 403);
    assertThat(relations(hidden)).isNullOrEmpty();
    assertThat(relations(source)).isNullOrEmpty();
  }

  @Test
  void rejectsUnknownRelationTypeAndCallerControlledMetadata(final TestNamespace namespace)
      throws Exception {
    final String editor = editorToken(namespace);
    final Map<String, Object> values = new HashMap<>(relation());
    values.put(
        "relationType", "unknownRelation" + namespace.shortPrefix().replaceAll("[^a-zA-Z0-9]", ""));
    assertError(values, editor, 400);
    for (final String field : List.of("provenance", "status")) {
      final Map<String, Object> forged = new HashMap<>(relation());
      forged.put(field, field.equals("status") ? "Approved" : "Manual");
      assertError(forged, editor, 400);
    }
    assertThat(relations(source)).isNullOrEmpty();
  }

  @Test
  void theOppositeOfAStoredRelationIsRefusedNotReportedAsUnchanged(final TestNamespace namespace)
      throws Exception {
    final String editor = editorToken(namespace);
    final Map<String, Object> values = new HashMap<>(relation());
    values.put("relationType", "broader");
    call(values, editor);
    values.put("relationType", "narrower");
    assertError(values, editor, 400);
    assertThat(onlyRelation(source).getRelationType()).isEqualTo("broader");
  }

  @Test
  void aTermCannotBeRelatedToItself(final TestNamespace namespace) throws Exception {
    assertError(relation(source, source), editorToken(namespace), 400);
    assertThat(relations(source)).isNullOrEmpty();
  }

  private static String editorToken(final TestNamespace namespace) {
    return userWithOperations(
        namespace, "editor", MetadataOperation.VIEW_ALL, MetadataOperation.EDIT_ALL);
  }

  private static String userWithOperations(
      final TestNamespace namespace, final String label, final MetadataOperation... operations) {
    final String name = namespace.shortPrefix(label);
    final Policy policy = createPolicy(namespace, name, operations);
    final Role role = createRole(namespace, name, policy);
    final CreateUser user =
        new CreateUser()
            .withName(name)
            .withEmail(name + "@test.openmetadata.org")
            .withRoles(List.of(role.getId()));
    namespace.trackRoot(Entity.USER, SdkClients.adminClient().users().create(user));
    return "Bearer " + tokenFor(name);
  }

  private static Policy createPolicy(
      final TestNamespace namespace, final String name, final MetadataOperation[] operations) {
    final Rule allow =
        new Rule()
            .withName("AllowTermOperations")
            .withEffect(Rule.Effect.ALLOW)
            .withResources(List.of(Entity.GLOSSARY_TERM))
            .withOperations(List.of(operations));
    final CreatePolicy policy =
        new CreatePolicy()
            .withName(name)
            .withDescription("MCP glossary term permissions")
            .withRules(List.of(allow, denySensitive()));
    return namespace.trackRoot(Entity.POLICY, SdkClients.adminClient().policies().create(policy));
  }

  private static Rule denySensitive() {
    return new Rule()
        .withName("DenyRestrictedOntology")
        .withEffect(Rule.Effect.DENY)
        .withResources(List.of(Entity.GLOSSARY, Entity.GLOSSARY_TERM))
        .withOperations(List.of(MetadataOperation.ALL))
        .withCondition("matchAnyTag('" + SENSITIVE + "')");
  }

  private static Role createRole(
      final TestNamespace namespace, final String name, final Policy policy) {
    final CreateRole role =
        new CreateRole().withName(name).withPolicies(List.of(policy.getFullyQualifiedName()));
    return namespace.trackRoot(Entity.ROLE, SdkClients.adminClient().roles().create(role));
  }

  private static Glossary glossary(
      final TestNamespace namespace, final String label, final List<TagLabel> tags) {
    // Exclude these fixtures from the automatic glossary approval workflow.
    final CreateGlossary request =
        new CreateGlossary()
            .withName(
                GlossaryTestFactory.STATUS_TEST_GLOSSARY_PREFIX
                    + "__"
                    + namespace.shortPrefix(label))
            .withDescription("MCP integration glossary")
            .withTags(tags);
    return namespace.trackRoot(
        Entity.GLOSSARY, SdkClients.adminClient().glossaries().create(request));
  }

  private static GlossaryTerm term(
      final Glossary glossary, final String name, final List<TagLabel> tags) {
    return SdkClients.adminClient()
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withDescription("MCP integration term")
                .withGlossary(glossary.getFullyQualifiedName())
                .withTags(tags));
  }

  private static List<TagLabel> sensitiveTags() {
    return List.of(
        new TagLabel()
            .withTagFQN(SENSITIVE)
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED));
  }

  private static List<TermRelation> relations(final GlossaryTerm term) {
    return SdkClients.adminClient()
        .glossaryTerms()
        .get(term.getId().toString(), "relatedTerms")
        .getRelatedTerms();
  }

  private static TermRelation onlyRelation(final GlossaryTerm term) {
    final List<TermRelation> edges = relations(term);
    assertThat(edges).hasSize(1);
    return edges.getFirst();
  }

  private Map<String, Object> relation() {
    return relation(source, target);
  }

  private static Map<String, Object> relation(final GlossaryTerm from, final GlossaryTerm to) {
    return Map.of(
        "sourceTermFqn",
        from.getFullyQualifiedName(),
        "targetTermFqn",
        to.getFullyQualifiedName(),
        "relationType",
        "relatedTo");
  }

  private JsonNode call(final Map<String, Object> values, final String caller) throws Exception {
    final JsonNode response =
        executeMcpRequest(McpTestUtils.createToolCallRequest(TOOL, values), caller);
    assertThat(response.path("result").path("isError").asBoolean())
        .as(response.toString())
        .isFalse();
    assertThat(response.has("error")).as(response.toString()).isFalse();
    return response.path("result").path("structuredContent");
  }

  private void assertError(final Map<String, Object> values, final String caller, final int status)
      throws Exception {
    final JsonNode response =
        executeMcpRequest(McpTestUtils.createToolCallRequest(TOOL, values), caller);
    assertThat(response.path("result").path("isError").asBoolean())
        .as(response.toString())
        .isTrue();
    assertThat(response.path("result").path("structuredContent").path("statusCode").asInt())
        .isEqualTo(status);
  }
}
