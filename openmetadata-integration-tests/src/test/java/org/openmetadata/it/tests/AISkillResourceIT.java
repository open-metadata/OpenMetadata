package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.collect.Streams;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.ai.CreateAIApplication;
import org.openmetadata.schema.api.ai.CreateAISkill;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.ai.AISkillFile;
import org.openmetadata.schema.entity.ai.ApplicationType;
import org.openmetadata.schema.entity.ai.GovernanceMetadata;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.request.ListRequest;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.ai.AISkillService;
import org.openmetadata.service.Entity;

@Execution(ExecutionMode.CONCURRENT)
public class AISkillResourceIT extends BaseEntityIT<AISkill, CreateAISkill> {

  private static final String INSTRUCTIONS = "# Review\n\nRead the referenced documentation.";
  private static final String USED_BY_AGENTS = "usedByAgents";
  private static final String DATA_SOURCES = "dataSources";
  private static final String RELATIONSHIP_FIELDS = USED_BY_AGENTS + "," + DATA_SOURCES;

  public AISkillResourceIT() {
    supportsCreationAudit = true;
    supportsCustomExtension = true;
    supportsListHistoryByTimestamp = true;
  }

  @Override
  protected boolean supportsDeleteByName() {
    return true;
  }

  @Override
  protected void deleteEntityByName(String fqn) {
    service().deleteByName(fqn);
  }

  @Override
  protected EntityStatus expectedInitialEntityStatus() {
    return EntityStatus.DRAFT;
  }

  @Override
  protected CreateAISkill createMinimalRequest(TestNamespace ns) {
    return createRequest(ns.prefix("skill"), ns);
  }

  @Override
  protected CreateAISkill createRequest(String name, TestNamespace ns) {
    return new CreateAISkill()
        .withName(name)
        .withDescription("Review documentation")
        .withInstructions(INSTRUCTIONS);
  }

  @Test
  void updatesDefinitionWithoutChangingIdentity(TestNamespace ns) {
    final CreateAISkill request = createMinimalRequest(ns).withAllowedTools(Set.of("search"));
    final AISkill created = ns.trackRoot(Entity.AI_SKILL, createEntity(request));
    final AISkill updated =
        patchEntity(
            created.getId().toString(),
            created
                .withInstructions("# Review\n\nRead the new guide.")
                .withTrigger("When reviewing"));
    final AISkill fetched = getEntityByName(updated.getFullyQualifiedName());
    assertEquals(created.getId(), fetched.getId());
    assertEquals(updated.getInstructions(), fetched.getInstructions());
    assertEquals("When reviewing", fetched.getTrigger());
    assertEquals(Set.of("search"), fetched.getAllowedTools());
    assertEquals(INSTRUCTIONS, getVersion(created.getId(), 0.1).getInstructions());
  }

  @Test
  void creationResolvesDataProductMembership(TestNamespace ns) {
    final String domain = testDomain().getFullyQualifiedName();
    final DataProduct product = createDataProduct(ns);
    final AISkill skill =
        ns.trackRoot(
            Entity.AI_SKILL,
            createEntity(
                createMinimalRequest(ns)
                    .withDomains(List.of(domain))
                    .withDataProducts(List.of(product.getFullyQualifiedName()))));
    final AISkill fetched =
        service().getByName(skill.getFullyQualifiedName(), Entity.FIELD_DATA_PRODUCTS);
    assertEquals(
        List.of(product.getId()),
        fetched.getDataProducts().stream().map(ref -> ref.getId()).toList());
  }

  @Test
  void resolvesAndVersionsDeclaredConsumersAndSources(TestNamespace ns) {
    final var client = SdkClients.adminClient();
    final var application =
        ns.trackRoot(
            Entity.AI_APPLICATION,
            client
                .aiApplications()
                .create(
                    new CreateAIApplication()
                        .withName(ns.prefix("reader"))
                        .withApplicationType(ApplicationType.Agent)
                        .withModelConfigurations(List.of())));
    final var schema = DatabaseSchemaTestFactory.createSimple(ns);
    final var table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    final EntityReference consumer =
        new EntityReference().withId(application.getId()).withType(Entity.AI_APPLICATION);
    final EntityReference source =
        new EntityReference().withId(table.getId()).withType(Entity.TABLE);
    final AISkill skill =
        ns.trackRoot(
            Entity.AI_SKILL,
            createEntity(
                createMinimalRequest(ns)
                    .withUsedByAgents(List.of(consumer))
                    .withDataSources(List.of(source))));
    final String id = skill.getId().toString();
    final AISkill fetched = service().get(id, "usedByAgents,dataSources");
    assertEquals(
        application.getFullyQualifiedName(),
        fetched.getUsedByAgents().getFirst().getFullyQualifiedName());
    assertEquals(
        table.getFullyQualifiedName(), fetched.getDataSources().getFirst().getFullyQualifiedName());
    patchEntity(id, fetched.withUsedByAgents(List.of()).withDataSources(List.of()));
    final AISkill latest = service().get(id, "usedByAgents,dataSources");
    assertEquals(List.of(), latest.getUsedByAgents());
    assertEquals(List.of(), latest.getDataSources());
    assertEquals(
        table.getId(),
        getVersion(skill.getId(), skill.getVersion()).getDataSources().getFirst().getId());
    final CreateAISkill invalid =
        createRequest(ns.prefix("invalid"), ns).withUsedByAgents(List.of(source));
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(invalid)).getStatusCode());
  }

  @Test
  void roundTripsCatalogReferences(TestNamespace ns) {
    final var agent = createAgent(ns, GovernanceMetadata.RegistrationStatus.REGISTERED);
    final var product = createDataProduct(ns);
    final var request =
        createMinimalRequest(ns)
            .withUsedByAgents(
                List.of(
                    new EntityReference().withType(Entity.AI_APPLICATION).withId(agent.getId())))
            .withDataSources(
                List.of(
                    new EntityReference().withType(Entity.DATA_PRODUCT).withId(product.getId())));
    final var skill = ns.trackRoot(Entity.AI_SKILL, createEntity(request));
    final String fields = "usedByAgents,dataSources";
    final var fetched = service().getByName(skill.getFullyQualifiedName(), fields);
    assertEquals(
        agent.getFullyQualifiedName(),
        fetched.getUsedByAgents().getFirst().getFullyQualifiedName());
    assertEquals(
        product.getFullyQualifiedName(),
        fetched.getDataSources().getFirst().getFullyQualifiedName());

    final Iterable<AISkill> skills =
        new ListRequest<AISkill>(service()::list).include(fields).limit(100).fetchAll();
    final AISkill listed =
        Streams.stream(skills)
            .filter(candidate -> skill.getId().equals(candidate.getId()))
            .findFirst()
            .orElseThrow();
    assertEquals(agent.getId(), listed.getUsedByAgents().getFirst().getId());
    assertEquals(product.getId(), listed.getDataSources().getFirst().getId());

    service()
        .update(
            skill.getId(),
            fetched
                .withUsedByAgents(List.of())
                .withDataSources(List.of(shared().GLOSSARY1_TERM1.getEntityReference())));
    final var changed = service().get(skill.getId().toString(), fields);
    assertEquals(List.of(), changed.getUsedByAgents());
    assertEquals(
        List.of(shared().GLOSSARY1_TERM1.getId()),
        changed.getDataSources().stream().map(EntityReference::getId).toList());
    assertEquals(
        product.getId(), getVersion(skill.getId(), 0.1).getDataSources().getFirst().getId());
  }

  @Test
  void rejectsUnregisteredLoaders(TestNamespace ns) {
    final var shadow = createAgent(ns, GovernanceMetadata.RegistrationStatus.UNREGISTERED);
    final var request =
        createMinimalRequest(ns).withUsedByAgents(List.of(shadow.getEntityReference()));
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode());
  }

  @Test
  void rawPutClearsOnlyExplicitRelationship(TestNamespace ns) {
    final var agent = createAgent(ns, GovernanceMetadata.RegistrationStatus.REGISTERED);
    final var product = createDataProduct(ns);
    for (String clearedField : List.of(USED_BY_AGENTS, DATA_SOURCES)) {
      final AISkill skill =
          ns.trackRoot(
              Entity.AI_SKILL,
              createEntity(
                  createRequest(ns.prefix(clearedField), ns)
                      .withUsedByAgents(List.of(agent.getEntityReference()))
                      .withDataSources(List.of(product.getEntityReference()))));
      final ObjectNode body = skillPutBody(skill);
      body.putArray(clearedField);
      putSkill(body);

      final var fetched = service().get(skill.getId().toString(), RELATIONSHIP_FIELDS);
      assertEquals(
          clearedField.equals(USED_BY_AGENTS) ? List.of() : List.of(agent.getId()),
          fetched.getUsedByAgents().stream().map(EntityReference::getId).toList());
      assertEquals(
          clearedField.equals(DATA_SOURCES) ? List.of() : List.of(product.getId()),
          fetched.getDataSources().stream().map(EntityReference::getId).toList());
    }
  }

  @Test
  void rawPutRetainsAnExistingUnregisteredLoader(TestNamespace ns) {
    final var loader = createAgent(ns, GovernanceMetadata.RegistrationStatus.REGISTERED);
    final AISkill skill =
        ns.trackRoot(
            Entity.AI_SKILL,
            createEntity(
                createMinimalRequest(ns).withUsedByAgents(List.of(loader.getEntityReference()))));
    final var updatedLoader =
        SdkClients.adminClient()
            .aiApplications()
            .update(
                loader.getId(),
                loader.withGovernanceMetadata(
                    new GovernanceMetadata()
                        .withRegistrationStatus(
                            GovernanceMetadata.RegistrationStatus.UNREGISTERED)));
    assertEquals(
        GovernanceMetadata.RegistrationStatus.UNREGISTERED,
        updatedLoader.getGovernanceMetadata().getRegistrationStatus());

    final var id = skill.getId().toString();
    final ObjectNode body = skillPutBody(skill).put("instructions", "# Updated instructions");
    body.set(
        USED_BY_AGENTS, JsonUtils.valueToTree(service().get(id, USED_BY_AGENTS).getUsedByAgents()));
    putSkill(body);
    final AISkill retained = service().get(id, USED_BY_AGENTS);
    assertEquals("# Updated instructions", retained.getInstructions());
    assertEquals(loader.getId(), retained.getUsedByAgents().getFirst().getId());

    final ObjectNode removeLoaders = skillPutBody(skill);
    removeLoaders.putArray(USED_BY_AGENTS);
    putSkill(removeLoaders);
    assertEquals(
        400, assertThrows(OpenMetadataException.class, () -> putSkill(body)).getStatusCode());
    assertEquals(List.of(), service().get(id, USED_BY_AGENTS).getUsedByAgents());
  }

  @Test
  void pointAndListHonorIncludeForDeletedTargets(TestNamespace ns) {
    final var agent = createAgent(ns, GovernanceMetadata.RegistrationStatus.REGISTERED);
    final var schema = DatabaseSchemaTestFactory.createSimple(ns);
    final var table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    final AISkill skill =
        ns.trackRoot(
            Entity.AI_SKILL,
            createEntity(
                createMinimalRequest(ns)
                    .withUsedByAgents(List.of(agent.getEntityReference()))
                    .withDataSources(List.of(table.getEntityReference()))));
    final var client = SdkClients.adminClient();
    client.aiApplications().delete(agent.getId().toString());
    client.tables().delete(table.getId().toString());
    assertEquals(
        true, client.aiApplications().get(agent.getId().toString(), null, "deleted").getDeleted());
    assertEquals(true, client.tables().get(table.getId().toString(), null, "deleted").getDeleted());

    for (String include : List.of("non-deleted", "all")) {
      final var point = service().get(skill.getId().toString(), RELATIONSHIP_FIELDS, include);
      final var page =
          new ListRequest<AISkill>(service()::list)
              .include(RELATIONSHIP_FIELDS)
              .filter("include", include)
              .limit(100)
              .fetchAll();
      final var listed =
          Streams.stream(page)
              .filter(candidate -> skill.getId().equals(candidate.getId()))
              .findFirst()
              .orElseThrow();
      for (AISkill result : List.of(point, listed)) {
        if (include.equals("all")) {
          final var consumer = result.getUsedByAgents().getFirst();
          assertEquals(agent.getId(), consumer.getId());
          assertEquals(true, consumer.getDeleted());
          final var source = result.getDataSources().getFirst();
          assertEquals(table.getId(), source.getId());
          assertEquals(true, source.getDeleted());
        } else {
          assertEquals(List.of(), result.getUsedByAgents());
          assertEquals(List.of(), result.getDataSources());
        }
      }
    }
  }

  private static ObjectNode skillPutBody(AISkill skill) {
    return JsonUtils.getObjectNode().put("name", skill.getName()).put("instructions", INSTRUCTIONS);
  }

  private static void putSkill(ObjectNode body) {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/aiSkills", body, AISkill.class);
  }

  @Test
  void rejectsInvalidCatalogReferences(TestNamespace ns) {
    final CreateAISkill request = createMinimalRequest(ns);
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> createEntity(request.withUsedByAgents(List.of(testUser1Ref()))))
            .getStatusCode());
    request.setUsedByAgents(null);
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> createEntity(request.withDataSources(List.of(testUser1Ref()))))
            .getStatusCode());
    final EntityReference missing =
        new EntityReference().withType(Entity.TABLE).withId(UUID.randomUUID());
    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> createEntity(request.withDataSources(List.of(missing))))
            .getStatusCode());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "../outside.md",
        "/absolute.md",
        "a/../x.md",
        "a//b.md",
        "a\\b.md",
        "SKILL.md",
        "C:/a.md"
      })
  void rejectsInvalidAttachmentPath(String path, TestNamespace ns) {
    final AISkillFile file = new AISkillFile().withPath(path).withKind("Reference");
    final CreateAISkill request = createMinimalRequest(ns).withFiles(List.of(file));
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode());
  }

  @Test
  void rejectsConflictingAttachments(TestNamespace ns) {
    final AISkillFile file = new AISkillFile().withPath("reference/guide.md").withKind("Reference");
    final CreateAISkill request = createMinimalRequest(ns).withFiles(List.of(file, file));
    assertEquals(
        400,
        assertThrows(OpenMetadataException.class, () -> createEntity(request)).getStatusCode());
  }

  private DataProduct createDataProduct(TestNamespace ns) {
    final var request =
        new CreateDataProduct()
            .withName(ns.prefix("skillProduct"))
            .withDescription("Referenced data")
            .withDomains(List.of(testDomain().getFullyQualifiedName()));
    return ns.trackRoot(
        Entity.DATA_PRODUCT, SdkClients.adminClient().dataProducts().create(request));
  }

  private static AIApplication createAgent(
      TestNamespace ns, GovernanceMetadata.RegistrationStatus registration) {
    final var request =
        new CreateAIApplication()
            .withName(ns.prefix("loader"))
            .withApplicationType(ApplicationType.Agent)
            .withGovernanceMetadata(new GovernanceMetadata().withRegistrationStatus(registration));
    return ns.trackRoot(
        Entity.AI_APPLICATION, SdkClients.adminClient().aiApplications().create(request));
  }

  @Override
  protected AISkill createEntity(CreateAISkill request) {
    return service().create(request);
  }

  @Override
  protected AISkill getEntity(String id) {
    return service().get(id);
  }

  @Override
  protected AISkill getEntityByName(String fqn) {
    return service().getByName(fqn);
  }

  @Override
  protected AISkill patchEntity(String id, AISkill entity) {
    return service().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    service().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    service().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    service().delete(id, Map.of("hardDelete", "true"));
  }

  @Override
  protected String getEntityType() {
    return Entity.AI_SKILL;
  }

  @Override
  protected void validateCreatedEntity(AISkill entity, CreateAISkill request) {
    assertEquals(request.getName(), entity.getName());
    assertEquals(request.getInstructions(), entity.getInstructions());
  }

  @Override
  protected ListResponse<AISkill> listEntities(ListParams params) {
    return service().list(params);
  }

  @Override
  protected AISkill getEntityWithFields(String id, String fields) {
    return service().get(id, fields);
  }

  @Override
  protected AISkill getEntityByNameWithFields(String fqn, String fields) {
    return service().getByName(fqn, fields);
  }

  @Override
  protected AISkill getEntityIncludeDeleted(String id) {
    return service().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return service().getVersionList(id);
  }

  @Override
  protected AISkill getVersion(UUID id, Double version) {
    return service().getVersion(id.toString(), version);
  }

  @Override
  protected AISkillService getEntityService() {
    return service();
  }

  private static AISkillService service() {
    return SdkClients.adminClient().aiSkills();
  }
}
