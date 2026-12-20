package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.SearchDocs.awaitDoc;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.MoveGlossaryTermRequest;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.DescriptionUpdatePayload;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Glossary term ITs: Parent and child terms: nesting, children counts, FQNs, moves between
 * parents and glossaries, and what a term inherits from its glossary.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class GlossaryTermHierarchyIT extends GlossaryTermITSupport {
  // ===================================================================
  // GLOSSARY TERM-SPECIFIC TESTS
  // ===================================================================

  @Test
  void test_parentTermChildrenCountFollowsItsChildrenInSearch(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);
    GlossaryTerm parent = createEntity(countedTerm(ns, "counted_parent", glossary, null));
    GlossaryTerm other = createEntity(countedTerm(ns, "counted_other", glossary, null));
    GlossaryTerm child = createEntity(countedTerm(ns, "counted_child", glossary, parent));
    awaitChildrenCount(parent, 1);

    GlossaryTerm moving = client.glossaryTerms().get(child.getId().toString(), "parent");
    moving.setParent(other.getEntityReference());
    client.glossaryTerms().update(child.getId().toString(), moving);
    awaitChildrenCount(parent, 0);
    awaitChildrenCount(other, 1);

    // A CSV import matches the term by glossary and name, so a new parent column moves it back.
    String movedBack =
        client
            .glossaries()
            .exportCsv(glossary.getName())
            .lines()
            .map(
                line ->
                    line.contains(child.getName())
                        ? line.replace(
                            other.getFullyQualifiedName(), parent.getFullyQualifiedName())
                        : line)
            .collect(Collectors.joining("\n", "", "\n"));
    CsvImportResult imported =
        JsonUtils.readValue(
            client.glossaries().importCsv(glossary.getName(), movedBack, false),
            CsvImportResult.class);
    assertEquals(0, imported.getNumberOfRowsFailed(), imported.getImportResultsCsv());
    awaitChildrenCount(other, 0);
    awaitChildrenCount(parent, 1);

    // The count includes soft-deleted terms, as REST reports it, so only a hard delete lowers it.
    client.glossaryTerms().delete(child.getId().toString(), Map.of("hardDelete", "true"));
    awaitChildrenCount(parent, 0);
  }

  private static CreateGlossaryTerm countedTerm(
      TestNamespace ns, String name, Glossary glossary, GlossaryTerm parent) {
    return new CreateGlossaryTerm()
        .withName(ns.prefix(name))
        .withGlossary(glossary.getFullyQualifiedName())
        .withParent(parent == null ? null : parent.getFullyQualifiedName())
        .withDescription("Counted term");
  }

  private static void awaitChildrenCount(GlossaryTerm term, int count) {
    awaitDoc(
        "glossary_term_search_index",
        term.getId(),
        doc -> doc.has("childrenCount") && doc.path("childrenCount").asInt() == count);
  }

  @Test
  void test_duplicateTermInGlossaryWithDottedName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // 1. Create a new glossary with a dot in its name
    String glossaryName = ns.prefix("dotted.glossary");
    CreateGlossary createGlossary =
        new CreateGlossary().withName(glossaryName).withDescription("Glossary with a dotted name");
    Glossary glossary = client.glossaries().create(createGlossary);
    assertEquals(glossaryName, glossary.getName());

    // 2. Create the first term
    String termName = "testTerm";
    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(termName)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First term in dotted glossary");

    GlossaryTerm term1 = createEntity(request1);
    assertNotNull(term1);
    assertEquals(termName, term1.getName());

    // 3. Attempt to create a duplicate term (case-insensitive) in the same glossary
    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(termName.toUpperCase()) // Using uppercase to test case-insensitivity
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Duplicate term in dotted glossary");

    // 4. Assert that the creation fails
    assertThrows(
        Exception.class,
        () -> createEntity(request2),
        "Creating a duplicate term in a glossary with a dotted name should fail");

    // 5. Attempt to create a duplicate term (case-insensitive - lowercase) in the same glossary
    CreateGlossaryTerm request3 =
        new CreateGlossaryTerm()
            .withName(termName.toLowerCase()) // Using lowercase to test case-insensitivity
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Duplicate term in dotted glossary");

    // 6. Assert that the creation fails
    assertThrows(
        Exception.class,
        () -> createEntity(request3),
        "Creating a duplicate term in a glossary with a dotted name should fail");
  }

  @Test
  void test_buildGlossaryTermNestedHierarchy(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create parent term
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("nested_parent"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent term");
    GlossaryTerm parent = createEntity(parentRequest);

    // Create child term
    CreateGlossaryTerm childRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("nested_child"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(parent.getFullyQualifiedName())
            .withDescription("Child term");
    GlossaryTerm child = createEntity(childRequest);

    // Create grandchild term
    CreateGlossaryTerm grandchildRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("nested_grandchild"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(child.getFullyQualifiedName())
            .withDescription("Grandchild term");
    GlossaryTerm grandchild = createEntity(grandchildRequest);

    assertNotNull(grandchild);
    assertEquals(child.getId(), grandchild.getParent().getId());
    assertTrue(grandchild.getFullyQualifiedName().contains(child.getName()));
    assertTrue(grandchild.getFullyQualifiedName().contains(parent.getName()));
  }

  @Test
  void test_createDuplicateGlossaryTerm_inDifferentGlossary(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create two glossaries
    CreateGlossary createGlossary1 =
        new CreateGlossary()
            .withName(ns.prefix("glossary_dup_1"))
            .withDescription("First glossary for duplicate test");
    Glossary glossary1 = client.glossaries().create(createGlossary1);

    CreateGlossary createGlossary2 =
        new CreateGlossary()
            .withName(ns.prefix("glossary_dup_2"))
            .withDescription("Second glossary for duplicate test");
    Glossary glossary2 = client.glossaries().create(createGlossary2);

    // Create term with same name in both glossaries - should succeed
    String termName = ns.prefix("duplicate_term");

    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(termName)
            .withGlossary(glossary1.getFullyQualifiedName())
            .withDescription("Term in first glossary");
    GlossaryTerm term1 = createEntity(request1);

    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(termName)
            .withGlossary(glossary2.getFullyQualifiedName())
            .withDescription("Term in second glossary");
    GlossaryTerm term2 = createEntity(request2);

    assertNotNull(term1);
    assertNotNull(term2);
    assertNotEquals(term1.getId(), term2.getId());
    assertEquals(term1.getName(), term2.getName());
    assertNotEquals(term1.getFullyQualifiedName(), term2.getFullyQualifiedName());
  }

  @Test
  void test_getImmediateChildrenGlossaryTermsWithParentFQN(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create parent term
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_children"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent term");
    GlossaryTerm parent = createEntity(parentRequest);

    // Create children
    for (int i = 0; i < 3; i++) {
      CreateGlossaryTerm childRequest =
          new CreateGlossaryTerm()
              .withName(ns.prefix("child_" + i))
              .withGlossary(glossary.getFullyQualifiedName())
              .withParent(parent.getFullyQualifiedName())
              .withDescription("Child term " + i);
      createEntity(childRequest);
    }

    // Fetch parent with children field to verify children were created
    GlossaryTerm fetchedParent = client.glossaryTerms().get(parent.getId().toString(), "children");
    assertNotNull(fetchedParent);
    assertNotNull(fetchedParent.getChildren());
    assertEquals(3, fetchedParent.getChildren().size());
  }

  @Test
  void test_glossaryTermFQNFormat(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("fqn_format_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for FQN format test");

    GlossaryTerm term = createEntity(request);
    assertNotNull(term.getFullyQualifiedName());
    assertTrue(term.getFullyQualifiedName().startsWith(glossary.getName()));
    assertTrue(term.getFullyQualifiedName().contains(term.getName()));
  }

  @Test
  void test_inheritDomain(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a domain first
    CreateDomain createDomain =
        new CreateDomain()
            .withName(ns.prefix("domain"))
            .withDescription("Test domain for inheritance")
            .withDomainType(CreateDomain.DomainType.AGGREGATE);

    Domain domain = client.domains().create(createDomain);
    assertNotNull(domain);

    // Create glossary with domain
    CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(ns.prefix("glossary_domain"))
            .withDescription("Glossary with domain")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    Glossary glossary = client.glossaries().create(createGlossary);
    assertNotNull(glossary.getDomains());

    // Create term without explicit domain
    CreateGlossaryTerm createTerm =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_inherit_domain"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term should inherit domain");

    GlossaryTerm term = createEntity(createTerm);
    assertNotNull(term);

    GlossaryTerm fetchedTerm = client.glossaryTerms().get(term.getId().toString(), "domains");
    assertEquals(
        List.of(domain.getId()),
        fetchedTerm.getDomains().stream().map(EntityReference::getId).toList(),
        "domains");
    assertEquals(Boolean.TRUE, fetchedTerm.getDomains().getFirst().getInherited(), "inherited");
  }

  @Test
  void test_moveTermToSameGlossary(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    // Use a dedicated glossary with shorter name to avoid FQN length issues
    String glossaryName = ns.prefix("mvGls");
    CreateGlossary createGlossary =
        new CreateGlossary().withName(glossaryName).withDescription("Glossary for move test");
    Glossary glossary = client.glossaries().create(createGlossary);

    // Use short names to avoid FQN length issues when nesting
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName("parent")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent for move test");
    GlossaryTerm parent = createEntity(parentRequest);

    // Create term to move with short name
    CreateGlossaryTerm termRequest =
        new CreateGlossaryTerm()
            .withName("child")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term to be moved");
    GlossaryTerm term = createEntity(termRequest);

    String originalFqn = term.getFullyQualifiedName();

    // Move term under parent
    term.setParent(parent.getEntityReference());
    GlossaryTerm movedTerm = patchEntity(term.getId().toString(), term);

    // Verify parent is set
    assertNotNull(movedTerm.getParent());
    assertEquals(parent.getId(), movedTerm.getParent().getId());

    // FQN should have changed to include parent
    assertNotEquals(originalFqn, movedTerm.getFullyQualifiedName());
    assertTrue(movedTerm.getFullyQualifiedName().contains(parent.getName()));
  }

  /** A term moved to another glossary takes its children with it, still under it. */
  @Test
  void test_moveTermWithChildrenToAnotherGlossaryRoot(TestNamespace ns) throws Exception {
    Glossary source = createGlossary(ns, "mvKidsSrc");
    Glossary target = createGlossary(ns, "mvKidsDst");
    GlossaryTerm term = createChildTerm(source, null, "movedParent");
    GlossaryTerm child = createChildTerm(source, term, "movedChild");

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/glossaryTerms/%s/moveAsync".formatted(term.getId()),
            new MoveGlossaryTermRequest()
                .withParent(new EntityReference().withId(target.getId()).withType("glossary")),
            RequestOptions.builder().build());

    String childFqn = target.getFullyQualifiedName() + ".movedParent.movedChild";
    Awaitility.await("the child moves with its parent")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(250))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () ->
                assertEquals(
                    childFqn,
                    SdkClients.adminClient()
                        .glossaryTerms()
                        .get(child.getId().toString(), "")
                        .getFullyQualifiedName()));
    GlossaryTerm moved =
        SdkClients.adminClient().glossaryTerms().get(child.getId().toString(), "parent");
    assertEquals(target.getId(), moved.getGlossary().getId());
    assertEquals(term.getId(), moved.getParent().getId());
  }

  /** The UI's change-parent dialog moves a term to the root of another glossary. */
  @Test
  void test_moveTermToAnotherGlossaryRoot(TestNamespace ns) throws Exception {
    Glossary source = createGlossary(ns, "mvSrcGls");
    Glossary target = createGlossary(ns, "mvDstGls");
    GlossaryTerm term = createChildTerm(source, null, "moved");

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/glossaryTerms/%s/moveAsync".formatted(term.getId()),
            new MoveGlossaryTermRequest()
                .withParent(new EntityReference().withId(target.getId()).withType("glossary")),
            RequestOptions.builder().build());

    String movedFqn = target.getFullyQualifiedName() + "." + term.getName();
    Awaitility.await("term moves to the other glossary")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofMillis(250))
        .pollDelay(Duration.ZERO)
        .untilAsserted(
            () ->
                assertEquals(
                    movedFqn,
                    SdkClients.adminClient()
                        .glossaryTerms()
                        .get(term.getId().toString(), "")
                        .getFullyQualifiedName()));
    GlossaryTerm moved = SdkClients.adminClient().glossaryTerms().getByName(movedFqn);
    assertEquals(target.getId(), moved.getGlossary().getId());
    assertNull(moved.getParent());
  }

  @Test
  void test_moveTermNeedsTheAccessChangingItsParentNeeds(TestNamespace ns) {
    Glossary glossary = createGlossary(ns, "mvAuthGls");
    GlossaryTerm parent = createChildTerm(glossary, null, "parent");
    GlossaryTerm term = createChildTerm(glossary, null, "child");

    // USER3 holds only the default role and owns nothing here: it may tag assets with glossary
    // terms but not restructure a glossary.
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.user3Client()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PUT,
                        "/v1/glossaryTerms/%s/moveAsync".formatted(term.getId()),
                        new MoveGlossaryTermRequest().withParent(parent.getEntityReference()),
                        RequestOptions.builder().build()));

    assertEquals(403, error.getStatusCode());
    assertEquals(
        term.getFullyQualifiedName(),
        SdkClients.adminClient()
            .glossaryTerms()
            .get(term.getId().toString(), "")
            .getFullyQualifiedName());
  }

  @Test
  void test_moveTermNeedsAParentWithIdAndType(TestNamespace ns) {
    Glossary glossary = createGlossary(ns, "mvParentGls");
    GlossaryTerm parent = createChildTerm(glossary, null, "parent");
    GlossaryTerm term = createChildTerm(glossary, null, "child");
    String path = "/v1/glossaryTerms/%s/moveAsync".formatted(term.getId());

    for (MoveGlossaryTermRequest move :
        List.of(
            new MoveGlossaryTermRequest(),
            new MoveGlossaryTermRequest()
                .withParent(new EntityReference().withType(Entity.GLOSSARY_TERM)),
            new MoveGlossaryTermRequest()
                .withParent(new EntityReference().withId(parent.getId())))) {
      OpenMetadataException error =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  SdkClients.adminClient()
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.PUT, path, move, RequestOptions.builder().build()));
      assertEquals(400, error.getStatusCode(), JsonUtils.pojoToJson(move));
    }
    assertEquals(
        term.getFullyQualifiedName(),
        SdkClients.adminClient()
            .glossaryTerms()
            .get(term.getId().toString(), "")
            .getFullyQualifiedName());
  }

  @Test
  void test_parentMustBeInTheTermsGlossary(TestNamespace ns) {
    Glossary source = createGlossary(ns, "parentGlsA");
    Glossary target = createGlossary(ns, "parentGlsB");
    GlossaryTerm term = createChildTerm(source, null, "moving");
    GlossaryTerm parent = createChildTerm(target, null, "parent");
    String parentOp =
        "{\"op\":\"add\",\"path\":\"/parent\",\"value\":{\"id\":\"%s\",\"type\":\"glossaryTerm\"}}"
            .formatted(parent.getId());
    String glossaryOp =
        "{\"op\":\"replace\",\"path\":\"/glossary\",\"value\":{\"id\":\"%s\",\"type\":\"glossary\"}}"
            .formatted(target.getId());

    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class, () -> patchTerm(term, "[%s]".formatted(parentOp)));
    assertEquals(400, error.getStatusCode());
    GlossaryTerm unchanged =
        SdkClients.adminClient().glossaryTerms().get(term.getId().toString(), "");
    assertEquals(term.getFullyQualifiedName(), unchanged.getFullyQualifiedName());
    assertEquals(source.getId(), unchanged.getGlossary().getId());

    // A PUT that creates a term under a parent from another glossary is refused the same way.
    OpenMetadataException putError =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PUT,
                        "/v1/glossaryTerms",
                        new CreateGlossaryTerm()
                            .withName("created")
                            .withGlossary(source.getFullyQualifiedName())
                            .withParent(parent.getFullyQualifiedName())
                            .withDescription("Created under another glossary's term"),
                        RequestOptions.builder().build()));
    assertEquals(400, putError.getStatusCode());

    // Moving it with its glossary is the same move made consistently, and is published.
    GlossaryTerm moved = patchTerm(term, "[%s,%s]".formatted(parentOp, glossaryOp));
    assertEquals(
        "%s.%s".formatted(parent.getFullyQualifiedName(), term.getName()),
        moved.getFullyQualifiedName());
    assertEquals(target.getId(), moved.getGlossary().getId());
  }

  private static GlossaryTerm patchTerm(GlossaryTerm term, String operations) {
    return SdkClients.adminClient()
        .glossaryTerms()
        .patch(term.getId().toString(), JsonUtils.readTree(operations));
  }

  // task_entity.aboutFqnHash stores one 32-char hash per FQN level, so eight levels (263 chars)
  // need more than the varchar(256) the column was created with.
  @Test
  void test_createTaskAboutEighthLevelTerm(TestNamespace ns) {
    Glossary glossary = createGlossary(ns, "deepTaskGls");
    GlossaryTerm term = null;
    for (int level = 2; level <= 8; level++) {
      term = createChildTerm(glossary, term, "l" + level);
    }

    Task task = SdkClients.adminClient().tasks().create(descriptionUpdateTask(ns, term));

    assertEquals(List.of(task.getId()), taskIdsAbout(term.getFullyQualifiedName()));
  }

  @Test
  void test_moveTermWithTaskToEighthLevel_repointsTask(TestNamespace ns) {
    Glossary glossary = createGlossary(ns, "deepMoveGls");
    GlossaryTerm levelSix = null;
    for (int level = 2; level <= 6; level++) {
      levelSix = createChildTerm(glossary, levelSix, "l" + level);
    }
    GlossaryTerm newParent = createChildTerm(glossary, levelSix, "l7a");
    GlossaryTerm term = createChildTerm(glossary, levelSix, "l7b");
    Task task = SdkClients.adminClient().tasks().create(descriptionUpdateTask(ns, term));
    String oldFqn = term.getFullyQualifiedName();

    term.setParent(newParent.getEntityReference());
    GlossaryTerm movedTerm = patchEntity(term.getId().toString(), term);

    assertEquals(newParent.getId(), movedTerm.getParent().getId());
    assertEquals(List.of(task.getId()), taskIdsAbout(movedTerm.getFullyQualifiedName()));
    assertTrue(taskIdsAbout(oldFqn).isEmpty());
  }

  private GlossaryTerm createChildTerm(Glossary glossary, GlossaryTerm parent, String name) {
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(name)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Deep glossary term");
    if (parent != null) {
      request.withParent(parent.getFullyQualifiedName());
    }
    return createEntity(request);
  }

  private CreateTask descriptionUpdateTask(TestNamespace ns, GlossaryTerm term) {
    return new CreateTask()
        .withName(ns.prefix("deep-term-description"))
        .withCategory(TaskCategory.MetadataUpdate)
        .withType(TaskEntityType.DescriptionUpdate)
        .withAbout("<#E::glossaryTerm::%s>".formatted(term.getFullyQualifiedName()))
        .withPayload(
            new DescriptionUpdatePayload()
                .withFieldPath("description")
                .withCurrentDescription(term.getDescription())
                .withNewDescription("Updated deep term description"));
  }

  private List<UUID> taskIdsAbout(String entityFqn) {
    return SdkClients.adminClient()
        .tasks()
        .listWithFilters(Map.of("aboutEntity", entityFqn, "limit", "100"))
        .getData()
        .stream()
        .map(Task::getId)
        .toList();
  }

  @Test
  void test_circularReferencePreventionInHierarchy(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create parent
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_circular"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent");
    GlossaryTerm parent = createEntity(parentRequest);

    // Create child under parent
    CreateGlossaryTerm childRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("child_circular"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(parent.getFullyQualifiedName())
            .withDescription("Child");
    GlossaryTerm child = createEntity(childRequest);

    // Try to make parent a child of child - should fail
    parent.setParent(child.getEntityReference());
    assertThrows(
        Exception.class,
        () -> patchEntity(parent.getId().toString(), parent),
        "Creating circular reference should fail");
  }

  @Test
  void test_inheritGlossaryReviewerAndOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary glossaryRequest = new CreateGlossary();
    glossaryRequest.setName(ns.prefix("glossary_inherit"));
    glossaryRequest.setDescription("Glossary with reviewers and owner");
    glossaryRequest.setOwners(List.of(testUser2().getEntityReference()));
    glossaryRequest.setReviewers(List.of(testUser1().getEntityReference()));
    Glossary glossary = client.glossaries().create(glossaryRequest);

    CreateGlossaryTerm termRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_inherit"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term to inherit reviewers and owner");
    GlossaryTerm term = createEntity(termRequest);

    GlossaryTerm fetched = client.glossaryTerms().get(term.getId().toString(), "reviewers,owners");
    assertEquals(
        List.of(testUser1().getId()),
        fetched.getReviewers().stream().map(EntityReference::getId).toList(),
        "reviewers");
    assertEquals(
        List.of(testUser2().getId()),
        fetched.getOwners().stream().map(EntityReference::getId).toList(),
        "owners");
    assertEquals(Boolean.TRUE, fetched.getOwners().getFirst().getInherited(), "owner inherited");
  }

  @Test
  void test_selfReferenceValidation(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("self_ref"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Self reference test");
    GlossaryTerm term = createEntity(request);

    term.setParent(term.getEntityReference());
    assertThrows(
        Exception.class,
        () -> patchEntity(term.getId().toString(), term),
        "Self-reference should fail");
  }

  @Test
  void test_glossaryTermParentUpdate(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String shortId = ns.shortPrefix();

    CreateGlossary glossaryRequest =
        new CreateGlossary()
            .withName("glp_" + shortId)
            .withDescription("Test glossary for parent update test");
    Glossary glossary = client.glossaries().create(glossaryRequest);

    CreateGlossaryTerm parent1Request =
        new CreateGlossaryTerm()
            .withName("p1_" + shortId)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First parent");
    GlossaryTerm parent1 = createEntity(parent1Request);

    CreateGlossaryTerm parent2Request =
        new CreateGlossaryTerm()
            .withName("p2_" + shortId)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Second parent");
    GlossaryTerm parent2 = createEntity(parent2Request);

    CreateGlossaryTerm childRequest =
        new CreateGlossaryTerm()
            .withName("ch_" + shortId)
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(parent1.getFullyQualifiedName())
            .withDescription("Child");
    GlossaryTerm child = createEntity(childRequest);

    assertEquals(parent1.getId(), child.getParent().getId());

    child.setParent(parent2.getEntityReference());
    GlossaryTerm updated = patchEntity(child.getId().toString(), child);
    assertEquals(parent2.getId(), updated.getParent().getId());
  }

  private Glossary createGlossary(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .glossaries()
        .create(new CreateGlossary().withName(ns.prefix(name)).withDescription("Deep glossary"));
  }
}
