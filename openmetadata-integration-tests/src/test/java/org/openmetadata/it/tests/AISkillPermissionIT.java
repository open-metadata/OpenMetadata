package org.openmetadata.it.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateAIApplication;
import org.openmetadata.schema.api.ai.CreateAISkill;
import org.openmetadata.schema.api.ai.CreatePromptTemplate;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.ai.AISkillFile;
import org.openmetadata.schema.entity.ai.ApplicationType;
import org.openmetadata.schema.entity.ai.PromptTemplate;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;

@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class AISkillPermissionIT extends McpTestBase {
  private static final String SKILLS = "aiSkills";
  private static final String REFERENCES = "?fields=usedByAgents,dataSources";

  @BeforeAll
  static void initialize() throws Exception {
    initAuth();
  }

  @Test
  void basicReadsDiscoverMetadataWithoutCurrentOrHistoricalContent(TestNamespace ns)
      throws Exception {
    final String basic =
        bot(
            ns,
            List.of(
                grant("discover", Entity.AI_SKILL, MetadataOperation.VIEW_BASIC),
                grant("detail", Entity.AI_SKILL, MetadataOperation.VIEW_ALL)
                    .withCondition("matchAnyTag('PII.Sensitive')")));
    final CreateAISkill request = definition(ns);
    final AISkill skill = ns.trackRoot(Entity.AI_SKILL, post(SKILLS, request, AISkill.class));
    final String path = SKILLS + "/" + skill.getId();
    final String oldBody = skill.getInstructions();
    final String oldFile = skill.getFiles().getFirst().getContent();
    final String newBody = oldBody + " revised";
    final String newFile = oldFile + " revised";
    final AISkill detailed =
        ns.trackRoot(
            Entity.AI_SKILL,
            post(
                SKILLS,
                definition(ns)
                    .withName(ns.shortPrefix("detailed"))
                    .withTags(List.of(new TagLabel().withTagFQN("PII.Sensitive")))
                    .withInstructions(ns.shortPrefix("permitted_body"))
                    .withFiles(List.of()),
                AISkill.class));
    assertThat(read(SKILLS + "?limit=1000", basic).toString())
        .contains(detailed.getInstructions())
        .doesNotContain(oldBody, oldFile);
    final long started = skill.getUpdatedAt() - 1;
    request.withInstructions(newBody).getFiles().getFirst().setContent(newFile);
    put(SKILLS, request, AISkill.class);
    assertThat(read(path, authToken).path("instructions").asText()).isEqualTo(newBody);
    assertThat(read(path, basic).path("instructions").asText()).isEqualTo("********");
    assertThat(read(path + "/versions/0.1", authToken).path("instructions").asText())
        .isEqualTo(oldBody);
    assertThat(read(path + "/versions", authToken).toString())
        .contains(oldBody, newBody, oldFile, newFile);
    assertThat(getResponse(path + "?fields=instructions,files", basic).statusCode()).isEqualTo(403);
    for (String target :
        List.of(
            path,
            SKILLS + "/name/" + skill.getName(),
            SKILLS + "?limit=1000",
            path + "/versions",
            path + "/versions/0.1",
            path + "/versions/0.2",
            SKILLS
                + "/history?startTs="
                + started
                + "&endTs="
                + System.currentTimeMillis()
                + "&limit=500")) {
      assertThat(read(target, basic).toString())
          .as(target)
          .contains(skill.getName())
          .doesNotContain(oldBody, newBody, oldFile, newFile);
    }
    final var vote = putResponse(path + "/vote", Map.of("updatedVoteType", "votedUp"), basic);
    assertThat(vote.statusCode()).as(vote.body()).isEqualTo(200);
    assertThat(vote.body())
        .contains(skill.getName())
        .doesNotContain(oldBody, newBody, oldFile, newFile);
  }

  @Test
  void skillAuditUsesCurrentPackagePermissionForRecordedChanges(TestNamespace ns) throws Exception {
    final String reader =
        bot(
            ns,
            List.of(
                grant("discover", Entity.AI_SKILL, MetadataOperation.VIEW_BASIC),
                grant("detail", Entity.AI_SKILL, MetadataOperation.VIEW_ALL)
                    .withCondition("matchAnyTag('PII.Sensitive')")));
    final CreateAISkill request = definition(ns);
    final AISkill skill = ns.trackRoot(Entity.AI_SKILL, post(SKILLS, request, AISkill.class));
    final String audit = "audit/logs?entityType=aiSkill&entityFQN=" + skill.getFullyQualifiedName();
    final String original = skill.getInstructions();
    final String revision = ns.shortPrefix("revised_body");
    final String file = skill.getFiles().getFirst().getContent();
    final String description = ns.shortPrefix("audit_description");
    put(SKILLS, request.withDescription(description).withInstructions(revision), AISkill.class);

    await()
        .atMost(Duration.ofSeconds(45))
        .untilAsserted(
            () ->
                assertThat(read(audit, authToken).path("data").toString())
                    .contains(description, original, revision, file));
    final JsonNode entries = read(audit, reader).path("data");
    assertThat(entries.toString()).contains(description).doesNotContain(original, revision, file);
    for (final JsonNode entry : entries) {
      final JsonNode event = entry.path("changeEvent");
      assertThat(OBJECT_MAPPER.readTree(entry.path("rawEventJson").asText())).isEqualTo(event);
      final JsonNode snapshot = OBJECT_MAPPER.readTree(event.path("entity").asText());
      assertThat(snapshot.path("name").asText()).isEqualTo(skill.getName());
      assertThat(snapshot.path("instructions").asText()).isEqualTo("********");
      assertThat(snapshot.has("files")).isFalse();
    }
    assertThat(entries.findValuesAsText("summary"))
        .anyMatch(summary -> summary.contains(description));
    final String serviceAudit = "audit/logs?entityType=aiSkill&serviceName=" + skill.getName();
    assertThat(read(serviceAudit, reader).path("data").toString())
        .contains(description)
        .doesNotContain(original, revision, file);
    assertThat(getResponse(skillAuditExport(skill), reader).statusCode()).isEqualTo(403);
    final String job = startSkillAuditExport(skill, authToken);
    assertThat(getResponse(job, reader).statusCode()).isEqualTo(403);
    assertThat(getResponse(job + "/result", reader).statusCode()).isEqualTo(403);

    patch(
        SKILLS + "/" + skill.getId(),
        """
        [{"op":"add","path":"/tags","value":[{"tagFQN":"PII.Sensitive"}]}]
        """);
    assertThat(read(audit, reader).path("data").toString())
        .contains(description, original, revision, file);
    assertThat(getResponse(skillAuditExport(skill), reader).statusCode()).isEqualTo(403);

    assertThat(deleteResponse(SKILLS + "/" + skill.getId() + "?hardDelete=true").statusCode())
        .isBetween(200, 299);
    final AISkill replacement =
        ns.trackRoot(
            Entity.AI_SKILL,
            post(
                SKILLS,
                definition(ns)
                    .withName(skill.getName())
                    .withInstructions(ns.shortPrefix("replacement"))
                    .withFiles(List.of())
                    .withTags(List.of(new TagLabel().withTagFQN("PII.Sensitive"))),
                AISkill.class));
    await()
        .atMost(Duration.ofSeconds(45))
        .untilAsserted(
            () ->
                assertThat(read(audit, reader).path("data").toString())
                    .contains(replacement.getInstructions())
                    .doesNotContain(original, revision, file));
  }

  @Test
  void delegatedAuditLogsGrantReadsRecordedSkillEvidenceInListAndExport(TestNamespace ns)
      throws Exception {
    final String auditor =
        bot(
            ns,
            List.of(
                grant("discover", Entity.AI_SKILL, MetadataOperation.VIEW_BASIC),
                grant("audit", Entity.AUDIT_LOG, MetadataOperation.AUDIT_LOGS)));
    final AISkill skill =
        ns.trackRoot(Entity.AI_SKILL, post(SKILLS, definition(ns), AISkill.class));
    assertThat(read(SKILLS + "/" + skill.getId(), auditor).path("instructions").asText())
        .isEqualTo("********");
    assertThat(
            getResponse(SKILLS + "/" + skill.getId() + "?fields=instructions", auditor)
                .statusCode())
        .isEqualTo(403);
    final String list = "audit/logs?entityType=aiSkill&entityFQN=" + skill.getFullyQualifiedName();
    final JsonNode entries =
        await()
            .atMost(Duration.ofSeconds(45))
            .until(() -> read(list, auditor).path("data"), data -> !data.isEmpty());
    final JsonNode recorded = entries.get(0).path("rawEventJson");
    assertThat(recorded.asText())
        .contains(skill.getInstructions(), skill.getFiles().getFirst().getContent());

    final String job = startSkillAuditExport(skill, auditor);
    final String status =
        await()
            .atMost(Duration.ofSeconds(120))
            .until(
                () -> read(job, auditor).path("status").asText(),
                current -> List.of("COMPLETED", "FAILED", "CANCELLED").contains(current));
    assertThat(status).isEqualTo("COMPLETED");
    assertThat(read(job + "/result", auditor).findValues("rawEventJson")).contains(recorded);
  }

  private static String skillAuditExport(final AISkill skill) {
    return "audit/logs/export?entityType=aiSkill&serviceName="
        + skill.getName()
        + "&startTs="
        + (skill.getUpdatedAt() - 1)
        + "&endTs="
        + System.currentTimeMillis();
  }

  private static String startSkillAuditExport(final AISkill skill, final String token)
      throws Exception {
    final var started = getResponse(skillAuditExport(skill), token);
    assertThat(started.statusCode()).as(started.body()).isEqualTo(202);
    return "audit/logs/export/" + OBJECT_MAPPER.readTree(started.body()).get("jobId").asText();
  }

  @Test
  void scopedSkillAuditSearchPagesOnlyReadableChanges(final TestNamespace ns) throws Exception {
    final String reader =
        bot(
            ns,
            List.of(
                grant("discover", Entity.AI_SKILL, MetadataOperation.VIEW_BASIC),
                grant("detail", Entity.AI_SKILL, MetadataOperation.VIEW_ALL)
                    .withCondition("matchAnyTag('PII.Sensitive')"),
                grant("tables", Entity.TABLE, MetadataOperation.VIEW_BASIC)
                    .withCondition("!matchAnyTag('PII.Sensitive')")));
    final var schema = DatabaseSchemaTestFactory.createSimple(ns);
    final var table =
        TableTestFactory.createSimpleWithName("herbarium", ns, schema.getFullyQualifiedName());
    final CreateAISkill request = definition(ns).withInstructions("marigold");
    final AISkill skill = ns.trackRoot(Entity.AI_SKILL, post(SKILLS, request, AISkill.class));
    put(SKILLS, request.withDescription("spring almanac"), AISkill.class);
    request.getFiles().getFirst().setContent("field notes");
    put(
        SKILLS,
        request
            .withInstructions("almanac clover")
            .withDataSources(List.of(table.getEntityReference())),
        AISkill.class);
    put(SKILLS, request.withDescription("summer edition"), AISkill.class);

    final String audit = "audit/logs?entityType=aiSkill&entityFQN=" + skill.getFullyQualifiedName();
    await()
        .atMost(Duration.ofSeconds(45))
        .untilAsserted(
            () ->
                assertThat(read(audit + "&q=almanac", authToken).at("/paging/total").asInt())
                    .isEqualTo(3));
    assertDescriptionSearchPages(audit, reader);

    final String relation = audit + "&q=herbarium";
    assertThat(read(relation, reader).at("/paging/total").asInt()).isEqualTo(1);
    patch(
        "tables/" + table.getId(),
        """
        [{"op":"add","path":"/tags","value":[{"tagFQN":"PII.Sensitive"}]}]
        """);
    for (final String term : List.of("instructions", "files", "marigold", "clover", "herbarium")) {
      final JsonNode result = read(audit + "&limit=1&q=" + term, reader);
      assertThat(result.required("data").size()).as(term).isZero();
      assertThat(result.requiredAt("/paging/total").intValue()).as(term).isZero();
      assertThat(result.path("paging").has("before")).as(term).isFalse();
      assertThat(result.path("paging").has("after")).as(term).isFalse();
    }
    patch(
        SKILLS + "/" + skill.getId(),
        """
        [{"op":"add","path":"/tags","value":[{"tagFQN":"PII.Sensitive"}]}]
        """);
    assertThat(read(audit + "&q=marigold", reader).at("/paging/total").asInt()).isEqualTo(1);
    assertThat(read(relation, reader).requiredAt("/paging/total").asInt()).isZero();
  }

  private static void assertDescriptionSearchPages(final String audit, final String reader)
      throws Exception {
    final JsonNode descriptions = read(audit + "&q=description", reader).path("data");
    assertThat(descriptions.size()).isEqualTo(2);
    final String query = audit + "&q=ALMANAC&limit=1";
    final JsonNode first = read(query, reader);
    assertThat(first.at("/paging/total").asInt()).isEqualTo(2);
    assertThat(first.path("data").findValuesAsText("changeEventId"))
        .containsExactly(descriptions.get(0).get("changeEventId").asText());
    assertThat(first.at("/paging/before").isMissingNode()).isTrue();
    final JsonNode second = read(query + "&after=" + first.at("/paging/after").textValue(), reader);
    assertThat(second.at("/paging/total").asInt()).isEqualTo(2);
    assertThat(second.path("data").findValuesAsText("changeEventId"))
        .containsExactly(descriptions.get(1).get("changeEventId").asText());
    assertThat(second.at("/paging/after").isMissingNode()).isTrue();
    final JsonNode back =
        read(query + "&before=" + second.at("/paging/before").textValue(), reader);
    assertThat(back).isEqualTo(first);
  }

  @Test
  void metadataPutPreservesMaskedInstructionsAndFiles(TestNamespace ns) throws Exception {
    final String editor =
        bot(
            ns,
            List.of(
                grant("discover", Entity.AI_SKILL, MetadataOperation.VIEW_BASIC),
                grant("edit", Entity.AI_SKILL, MetadataOperation.EDIT_ALL),
                grant("detail", Entity.AI_SKILL, MetadataOperation.VIEW_ALL)
                    .withCondition("matchAnyTag('PII.Sensitive')")));
    final AISkill skill =
        ns.trackRoot(
            Entity.AI_SKILL, post(SKILLS, definition(ns).withDescription(null), AISkill.class));
    final String path = SKILLS + "/" + skill.getId();
    final JsonNode original = read(path, authToken);
    final JsonNode visible = read(path, editor);
    assertThat(visible.path("instructions").asText()).isEqualTo("********");
    assertThat(visible.has("files")).isFalse();
    final var edit =
        Map.of(
            "name",
            skill.getName(),
            "description",
            "Edited metadata",
            "instructions",
            visible.get("instructions"));
    final var response = putResponse(SKILLS, edit, editor);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(response.body())
        .doesNotContain(skill.getInstructions(), skill.getFiles().getFirst().getContent());
    final JsonNode persisted = read(path, authToken);
    assertThat(persisted.path("description").asText()).isEqualTo("Edited metadata");
    assertThat(List.of(persisted.path("instructions"), persisted.path("files")))
        .containsExactly(original.get("instructions"), original.get("files"));
    assertThat(persisted.path("changeDescription").findValuesAsText("name"))
        .contains("description")
        .doesNotContain("instructions", "files");

    patch(
        path,
        """
        [{"op":"add","path":"/tags","value":[{"tagFQN":"PII.Sensitive"}]}]
        """);
    assertThat(read(path, editor).path("instructions")).isEqualTo(original.get("instructions"));
    final var replace = putResponse(SKILLS, edit, editor);
    assertThat(replace.statusCode()).as(replace.body()).isEqualTo(200);
    final JsonNode replaced = read(path, authToken);
    assertThat(replaced.path("instructions")).isEqualTo(visible.get("instructions"));
    assertThat(replaced.path("files").size()).isZero();
  }

  @Test
  void skillEditorsSeeAndReplaceOnlyReadableReferences(TestNamespace ns) throws Exception {
    final String editor =
        bot(
            ns,
            List.of(
                grant("edit", Entity.AI_SKILL, MetadataOperation.EDIT_ALL),
                grant("read", Entity.AI_SKILL, MetadataOperation.VIEW_ALL),
                grant("readTables", Entity.TABLE, MetadataOperation.VIEW_BASIC)
                    .withCondition("!matchAnyTag('PII.Sensitive')")));
    final var schema = DatabaseSchemaTestFactory.createSimple(ns);
    final var table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    patch(
        "tables/" + table.getId(),
        """
        [{"op":"add","path":"/tags","value":[{"tagFQN":"PII.Sensitive"}]}]
        """);
    final var visible =
        TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "visible");
    final AIApplication app =
        ns.trackRoot(
            Entity.AI_APPLICATION,
            post(
                "aiApplications",
                new CreateAIApplication()
                    .withName(ns.shortPrefix("loader"))
                    .withApplicationType(ApplicationType.Agent)
                    .withModelConfigurations(List.of()),
                AIApplication.class));
    final CreateAISkill request = definition(ns);
    final AISkill skill = ns.trackRoot(Entity.AI_SKILL, post(SKILLS, request, AISkill.class));
    final String path = SKILLS + "/" + skill.getId();
    request
        .withUsedByAgents(List.of(app.getEntityReference()))
        .withDataSources(List.of(table.getEntityReference(), visible.getEntityReference()));
    put(SKILLS, request, AISkill.class);
    final String agentId = app.getId().toString();
    final String assetId = table.getId().toString();
    assertThat(read(path + REFERENCES, authToken).toString()).contains(agentId, assetId);
    assertThat(getResponse("tables/" + assetId, editor).statusCode()).isEqualTo(403);
    for (String target :
        List.of(
            path + REFERENCES,
            SKILLS + REFERENCES + "&limit=1000",
            path + "/versions",
            path + "/versions/0.2")) {
      assertThat(read(target, editor).toString())
          .as(target)
          .contains(skill.getInstructions(), visible.getId().toString())
          .doesNotContain(agentId, assetId, table.getFullyQualifiedName(), app.getName());
    }
    final var details = McpTestUtils.createGetEntityToolCall(Entity.AI_SKILL, skill.getName());
    assertThat(executeMcpRequest(details, authToken).at("/result/structuredContent").toString())
        .contains(agentId, assetId);
    assertThat(read(path, editor).path("instructions").asText()).isEqualTo(skill.getInstructions());
    assertThat(executeMcpRequest(details, editor).at("/result/structuredContent").toString())
        .contains(visible.getId().toString())
        .doesNotContain(
            agentId, assetId, skill.getInstructions(), skill.getFiles().getFirst().getContent());
    final var metadataEdit =
        Map.of(
            "name",
            skill.getName(),
            "instructions",
            skill.getInstructions(),
            "files",
            skill.getFiles(),
            "description",
            "Revised metadata");
    final var omitted = putResponse(SKILLS, metadataEdit, editor);
    assertThat(omitted.statusCode()).as(omitted.body()).isEqualTo(200);
    assertThat(omitted.body()).doesNotContain(agentId, assetId);
    final JsonNode afterOmission = read(path + REFERENCES, authToken);
    assertThat(afterOmission.path("usedByAgents").toString()).contains(agentId);
    assertThat(afterOmission.path("dataSources").toString())
        .contains(assetId, visible.getId().toString());
    final HttpRequest removeVisible =
        HttpRequest.newBuilder()
            .uri(URI.create(TestSuiteBootstrap.getBaseUrl() + "/api/v1/" + path))
            .header("Content-Type", "application/json-patch+json")
            .header("Authorization", editor)
            .method(
                "PATCH",
                HttpRequest.BodyPublishers.ofString(
                    """
            [{"op":"remove","path":"/dataSources/0"}]
            """))
            .build();
    final var patched = HTTP_CLIENT.send(removeVisible, HttpResponse.BodyHandlers.ofString());
    assertThat(patched.statusCode()).as(patched.body()).isEqualTo(200);
    assertThat(patched.body()).doesNotContain(agentId, assetId);
    assertThat(read(path + REFERENCES, authToken).path("dataSources").toString())
        .contains(assetId)
        .doesNotContain(visible.getId().toString());
    final var response =
        putResponse(SKILLS, request.withDataSources(List.of()).withUsedByAgents(List.of()), editor);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(response.body()).doesNotContain(agentId, assetId);
    final JsonNode persisted = read(path + REFERENCES, authToken);
    assertThat(persisted.path("dataSources").toString()).contains(assetId);
    assertThat(persisted.path("usedByAgents").toString()).contains(agentId);
    final String search = "search/query?index=aiSkill&q=" + skill.getName();
    final JsonNode hit =
        await()
            .atMost(Duration.ofSeconds(45))
            .until(
                () -> read(search, authToken).at("/hits/hits/0/_source"),
                value ->
                    skill.getName().equals(value.path("name").asText())
                        && persisted.path("version").equals(value.path("version")));
    assertThat(hit.has("dataSources")).isFalse();
    assertThat(hit.has("usedByAgents")).isFalse();
    assertThat(hit.toString())
        .doesNotContain(
            agentId, assetId, skill.getInstructions(), skill.getFiles().getFirst().getContent());
    final AISkill removed = put(SKILLS, request, AISkill.class);
    final String version = path + "/versions/" + removed.getVersion();
    assertThat(read(version, authToken).path("changeDescription").toString())
        .contains(agentId, assetId);
    assertThat(read(version, editor).toString())
        .contains(skill.getName())
        .doesNotContain(agentId, assetId);

    final String audit = "audit/logs?entityType=aiSkill&entityFQN=" + skill.getFullyQualifiedName();
    final String visibleId = visible.getId().toString();
    await()
        .atMost(Duration.ofSeconds(45))
        .untilAsserted(
            () ->
                assertThat(read(audit, authToken).path("data").toString())
                    .contains(agentId, assetId, visibleId));
    assertThat(read(audit, editor).path("data").toString())
        .contains(skill.getInstructions(), visibleId)
        .doesNotContain(agentId, assetId);
    assertThat(deleteResponse("tables/" + visibleId + "?hardDelete=true").statusCode())
        .isBetween(200, 299);
    assertThat(read(audit, editor).path("data").toString())
        .contains(skill.getInstructions())
        .doesNotContain(agentId, assetId, visibleId);
  }

  @Test
  void applicationConsumersRespectTheReadersAppPermissions(final TestNamespace ns)
      throws Exception {
    final String reader =
        bot(
            ns,
            List.of(
                grant("readPrompts", Entity.PROMPT_TEMPLATE, MetadataOperation.VIEW_ALL),
                grant("hiddenApps", Entity.AI_APPLICATION, MetadataOperation.VIEW_BASIC)
                    .withOperations(
                        List.of(MetadataOperation.VIEW_ALL, MetadataOperation.VIEW_BASIC))
                    .withEffect(Rule.Effect.DENY)));
    final PromptTemplate prompt =
        ns.trackRoot(
            Entity.PROMPT_TEMPLATE,
            post(
                "promptTemplates",
                new CreatePromptTemplate()
                    .withName(ns.shortPrefix("prompt"))
                    .withTemplateContent("Summarize"),
                PromptTemplate.class));
    final AIApplication app =
        ns.trackRoot(
            Entity.AI_APPLICATION,
            post(
                "aiApplications",
                new CreateAIApplication()
                    .withName(ns.shortPrefix("app"))
                    .withApplicationType(ApplicationType.Agent)
                    .withPromptTemplates(List.of(prompt.getEntityReference())),
                AIApplication.class));
    final String path = "promptTemplates/" + prompt.getId();
    final String id = app.getId().toString();
    assertThat(read(path + "?fields=usedByAgents", authToken).toString()).contains(id);
    assertThat(getResponse("aiApplications/" + id, reader).statusCode()).isEqualTo(403);
    for (final String target :
        List.of(
            path + "?fields=usedByAgents",
            "promptTemplates?fields=usedByAgents&limit=100",
            path + "/versions")) {
      assertThat(read(target, reader).toString()).as(target).doesNotContain(id, app.getName());
    }
    final var details =
        McpTestUtils.createGetEntityToolCall(Entity.PROMPT_TEMPLATE, prompt.getName());
    assertThat(executeMcpRequest(details, authToken).at("/result/structuredContent").toString())
        .contains(id);
    assertThat(executeMcpRequest(details, reader).at("/result/structuredContent").toString())
        .contains(prompt.getName())
        .doesNotContain(id, app.getName());
  }

  @Test
  void declaringANewUseRequiresViewOfTheTarget(final TestNamespace ns) throws Exception {
    final String editor =
        bot(
            ns,
            List.of(
                grant("createApps", Entity.AI_APPLICATION, MetadataOperation.CREATE),
                grant("hiddenPrompts", Entity.PROMPT_TEMPLATE, MetadataOperation.VIEW_BASIC)
                    .withOperations(
                        List.of(MetadataOperation.VIEW_ALL, MetadataOperation.VIEW_BASIC))
                    .withEffect(Rule.Effect.DENY)));
    final var prompt =
        ns.trackRoot(
            Entity.PROMPT_TEMPLATE,
            post(
                "promptTemplates",
                new CreatePromptTemplate()
                    .withName(ns.shortPrefix("hiddenPrompt"))
                    .withTemplateContent("Summarize"),
                PromptTemplate.class));
    final var app =
        new CreateAIApplication()
            .withName(ns.shortPrefix("use"))
            .withApplicationType(ApplicationType.Agent);
    final var permitted = postResponse("aiApplications", app, editor);
    assertThat(permitted.statusCode()).isEqualTo(201);
    ns.trackRoot(
        Entity.AI_APPLICATION, OBJECT_MAPPER.readValue(permitted.body(), AIApplication.class));
    app.setName(ns.shortPrefix("hiddenUse"));
    assertThat(
            postResponse(
                    "aiApplications",
                    app.withPromptTemplates(List.of(prompt.getEntityReference())),
                    editor)
                .statusCode())
        .isEqualTo(403);
    assertThat(
            read("promptTemplates/" + prompt.getId() + "?fields=usedByAgents", authToken)
                .path("usedByAgents")
                .isEmpty())
        .isTrue();
  }

  private static CreateAISkill definition(TestNamespace ns) {
    return new CreateAISkill()
        .withName(ns.shortPrefix("skill"))
        .withDescription("Discoverable skill")
        .withInstructions(ns.shortPrefix("private_body"))
        .withFiles(
            List.of(
                new AISkillFile()
                    .withPath("guide.md")
                    .withKind("Reference")
                    .withContent(ns.shortPrefix("private_file"))));
  }

  private static JsonNode read(String path, String token) throws Exception {
    final var response = getResponse(path, token);
    assertThat(response.statusCode()).as(path + " " + response.body()).isEqualTo(200);
    return OBJECT_MAPPER.readTree(response.body());
  }

  private static Rule grant(String name, String resource, MetadataOperation operation) {
    return new Rule()
        .withName(name)
        .withResources(List.of(resource))
        .withOperations(List.of(operation))
        .withEffect(Rule.Effect.ALLOW);
  }

  private static String bot(TestNamespace ns, List<Rule> rules) throws Exception {
    final Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            post(
                "policies",
                new CreatePolicy().withName(ns.shortPrefix("policy")).withRules(rules),
                Policy.class));
    final Role role =
        ns.trackRoot(
            Entity.ROLE,
            post(
                "roles",
                new CreateRole()
                    .withName(ns.shortPrefix("role"))
                    .withPolicies(List.of(policy.getFullyQualifiedName())),
                Role.class));
    final String name = ns.shortPrefix("skillbot");
    final User user =
        ns.trackRoot(
            Entity.USER,
            post(
                "users",
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.openmetadata.org")
                    .withIsBot(true)
                    .withAuthenticationMechanism(
                        new AuthenticationMechanism()
                            .withAuthType(AuthenticationMechanism.AuthType.JWT)
                            .withConfig(
                                new JWTAuthMechanism()
                                    .withJWTTokenExpiry(JWTTokenExpiry.Unlimited))),
                User.class));
    patch(
        "users/" + user.getId(),
        OBJECT_MAPPER.writeValueAsString(
            List.of(
                Map.of(
                    "op",
                    "replace",
                    "path",
                    "/roles",
                    "value",
                    List.of(role.getEntityReference())))));
    return "Bearer " + tokenFor(name);
  }
}
