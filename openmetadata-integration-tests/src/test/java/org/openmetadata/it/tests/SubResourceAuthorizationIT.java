package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.ApiAssertions.assertForbidden;
import static org.openmetadata.it.util.UriTestUtils.assertHttpStatusFor;
import static org.openmetadata.it.util.UriTestUtils.encodeURIComponent;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.ImpersonatingClients;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ValidateGlossaryTagsRequest;
import org.openmetadata.schema.api.VoteRequest;
import org.openmetadata.schema.api.ai.CreateAIGovernanceFramework;
import org.openmetadata.schema.api.ai.CreateAuditReport;
import org.openmetadata.schema.api.ai.ForkAIGovernanceFrameworkRequest;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.CreateTableProfile;
import org.openmetadata.schema.api.dataInsight.kpi.CreateKpiRequest;
import org.openmetadata.schema.api.dataInsight.kpi.KpiDataInsightChart;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.lineage.LineageAggregationRequest;
import org.openmetadata.schema.api.services.ingestionPipelines.CreateIngestionPipeline;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateTeam.TeamType;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateCustomMetric;
import org.openmetadata.schema.dataInsight.kpi.Kpi;
import org.openmetadata.schema.dataInsight.type.KpiTargetType;
import org.openmetadata.schema.entity.ai.AIGovernanceFramework;
import org.openmetadata.schema.entity.ai.AuditReport;
import org.openmetadata.schema.entity.ai.AuditReportStatus;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.RecognizerFeedback;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.kpi.KpiService;

/**
 * Endpoints that read or act on a single entity outside the generic CRUD paths must enforce the
 * same permission as that entity's own GET or PATCH. Each test calls the endpoint as a principal
 * denied exactly that permission, so the 403 can only come from the endpoint's own check.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class SubResourceAuthorizationIT {

  private static final String PII_SENSITIVE = "PII.Sensitive";

  // The data consumer resolves through SubjectCache; create it up front so an authorization
  // check answers 403 rather than 404 for a user this JVM has not seen yet.
  @BeforeAll
  static void ensureDataConsumerUser() {
    UserTestFactory.getDataConsumer(null);
  }

  @Test
  void tableSystemProfile_requiresViewDataProfile(TestNamespace ns) {
    Table table = createTable(ns);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("sysprofile"), "table", MetadataOperation.VIEW_DATA_PROFILE);
    String path =
        "/v1/tables/"
            + encodeURIComponent(table.getFullyQualifiedName())
            + "/systemProfile?startTs=0&endTs="
            + System.currentTimeMillis();

    assertHttpStatusFor(denied, 403, HttpMethod.GET, path, null);
    assertNotNull(adminGet(path));
  }

  /**
   * A column's profile needs ViewDataProfile on its table and its custom metrics ViewTests, as the
   * table's own profile and metric reads do. Every column read returns the columns and leaves out
   * the field the caller may not view.
   */
  @Test
  void tableColumnReads_leaveOutProfilesAndMetricsTheCallerMayNotView(TestNamespace ns) {
    Table table = createTable(ns);
    addColumnProfileAndMetric(table, "id");
    OpenMetadataClient noProfile =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("colprofile"), "table", MetadataOperation.VIEW_DATA_PROFILE);
    OpenMetadataClient noTests =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("colmetric"), "table", MetadataOperation.VIEW_TESTS);
    String fields = "fields=profile,customMetrics";
    String fqn = encodeURIComponent(table.getFullyQualifiedName());
    List<String> paths =
        List.of(
            "/v1/tables/" + table.getId() + "/columns?" + fields,
            "/v1/tables/name/" + fqn + "/columns?" + fields,
            "/v1/tables/" + table.getId() + "/columns/search?q=id&" + fields,
            "/v1/tables/name/" + fqn + "/columns/search?q=id&" + fields,
            "/v1/columns/name/"
                + encodeURIComponent(table.getFullyQualifiedName() + ".id")
                + "?entityType=table&"
                + fields);

    for (String path : paths) {
      assertColumnFields(SdkClients.adminClient(), path, true, true);
      assertColumnFields(noProfile, path, false, true);
      assertColumnFields(noTests, path, true, false);
    }
  }

  /**
   * A profile-metric sort ranks columns by their profiles, so a caller without ViewDataProfile gets
   * the default name order on every paged column read rather than the hidden ranking
   * (ADR:2026-12-16-table-columns-page-by-profile-metric).
   */
  @Test
  void tableColumnSort_byProfileMetric_needsViewDataProfile(TestNamespace ns) {
    Table table = createTable(ns);
    addColumnProfileAndMetric(table, "name");
    OpenMetadataClient noProfile =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("sortprofile"), "table", MetadataOperation.VIEW_DATA_PROFILE);
    String sort = "sortBy=valuesCount&sortOrder=desc";
    String fqn = encodeURIComponent(table.getFullyQualifiedName());
    List<String> paths =
        List.of(
            "/v1/tables/" + table.getId() + "/columns?" + sort,
            "/v1/tables/name/" + fqn + "/columns?" + sort,
            "/v1/tables/" + table.getId() + "/columns/search?" + sort,
            "/v1/tables/name/" + fqn + "/columns/search?" + sort);

    for (String path : paths) {
      assertEquals(List.of("name", "id"), columnNames(SdkClients.adminClient(), path), path);
      assertEquals(List.of("id", "name"), columnNames(noProfile, path), path);
    }
  }

  private static List<String> columnNames(OpenMetadataClient client, String path) {
    List<String> names = new ArrayList<>();
    JsonUtils.readTree(client.getHttpClient().executeForString(HttpMethod.GET, path, null))
        .path("data")
        .forEach(column -> names.add(column.path("name").asText()));
    return names;
  }

  /**
   * {@code fields=*} stands for the column fields each endpoint returns for it, each held to its own
   * operation. A column search returns tags, custom metrics and extension for it, so a caller with
   * ViewTests or ViewDataProfile alone still gets the tags; the other column reads return none of
   * the restricted fields for it, to anyone.
   */
  @Test
  void tableColumnWildcard_returnsTheColumnFieldsTheCallerMayView(TestNamespace ns) {
    Table table = createTableWithTaggedId(ns);
    addColumnProfileAndMetric(table, "id");
    OpenMetadataClient admin = SdkClients.adminClient();
    OpenMetadataClient viewTestsOnly =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("starprofile"), "table", MetadataOperation.VIEW_DATA_PROFILE);
    OpenMetadataClient viewDataProfileOnly =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("startests"), "table", MetadataOperation.VIEW_TESTS);
    String fqn = encodeURIComponent(table.getFullyQualifiedName());
    List<String> searches =
        List.of(
            "/v1/tables/" + table.getId() + "/columns/search?q=id&fields=*",
            "/v1/tables/name/" + fqn + "/columns/search?q=id&fields=*");
    List<String> reads =
        List.of(
            "/v1/tables/" + table.getId() + "/columns?fields=*",
            "/v1/tables/name/" + fqn + "/columns?fields=*",
            "/v1/columns/name/"
                + encodeURIComponent(table.getFullyQualifiedName() + ".id")
                + "?entityType=table&fields=*");

    for (String path : searches) {
      assertWildcardColumn(admin, path, true, true);
      assertWildcardColumn(viewTestsOnly, path, true, true);
      assertWildcardColumn(viewDataProfileOnly, path, true, false);
    }
    for (String path : reads) {
      boolean adminGetsTags = !idColumn(admin, path).path("tags").isEmpty();
      for (OpenMetadataClient client : List.of(admin, viewTestsOnly, viewDataProfileOnly)) {
        assertWildcardColumn(client, path, adminGetsTags, false);
      }
    }
  }

  @Test
  void tableEntityRelationship_requiresViewOnTheRootTable(TestNamespace ns) {
    Table table = createTable(ns);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("tablerel"), "table", MetadataOperation.VIEW_BASIC);
    String fqnQuery = "?fqn=" + encodeURIComponent(table.getFullyQualifiedName());

    assertHttpStatusFor(
        denied, 403, HttpMethod.GET, "/v1/tables/entityRelationship" + fqnQuery, null);
    assertHttpStatusFor(
        denied, 403, HttpMethod.GET, "/v1/tables/entityRelationship/Upstream" + fqnQuery, null);
    assertNotNull(adminGet("/v1/tables/entityRelationship" + fqnQuery));
  }

  /**
   * The RDF diff reads stored versions directly, past the redaction each entity's own versions
   * endpoint applies, so viewing the entity is not enough to read it.
   */
  @Test
  void rdfEntityDiff_isAdminOnly(TestNamespace ns) {
    Table table = createTable(ns);
    String path = "/v1/rdf/entity/table/" + table.getId() + "/diff?fromVersion=0.1&toVersion=0.1";

    assertHttpStatusFor(SdkClients.dataConsumerClient(), 403, HttpMethod.GET, path, null);
    assertNotNull(adminGet(path));
  }

  @Test
  void schemaEntityRelationship_requiresViewOnTheSchema(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("schemarel"), "databaseSchema", MetadataOperation.VIEW_BASIC);
    String path =
        "/v1/databaseSchemas/entityRelationship?fqn="
            + encodeURIComponent(schema.getFullyQualifiedName());

    assertHttpStatusFor(denied, 403, HttpMethod.GET, path, null);
    assertNotNull(adminGet(path));
  }

  @Test
  void ingestionPipelineStatusHistory_requiresViewAll(TestNamespace ns) {
    IngestionPipeline pipeline = createIngestionPipeline(ns);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("pipestatus"), "ingestionPipeline", MetadataOperation.VIEW_ALL);
    String path =
        "/v1/services/ingestionPipelines/"
            + encodeURIComponent(pipeline.getFullyQualifiedName())
            + "/pipelineStatus";

    assertHttpStatusFor(denied, 403, HttpMethod.GET, path, null);
    assertNotNull(
        SdkClients.ingestionBotClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, path, null));
  }

  @Test
  void kpiResults_requireViewOnTheKpi(TestNamespace ns) {
    Kpi kpi =
        new KpiService(SdkClients.adminClient().getHttpClient())
            .create(
                new CreateKpiRequest()
                    .withName(ns.prefix("kpi"))
                    .withDescription("KPI whose results a denied user must not read")
                    .withDataInsightChart(
                        KpiDataInsightChart.PERCENTAGE_OF_DATA_ASSET_WITH_DESCRIPTION_KPI)
                    .withMetricType(KpiTargetType.PERCENTAGE)
                    .withTargetValue(80.0)
                    .withStartDate(System.currentTimeMillis())
                    .withEndDate(System.currentTimeMillis() + Duration.ofDays(30).toMillis()));
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("kpiresult"), "kpi", MetadataOperation.VIEW_BASIC);
    String kpiPath = "/v1/kpi/" + encodeURIComponent(kpi.getName());

    assertHttpStatusFor(
        denied,
        403,
        HttpMethod.GET,
        kpiPath + "/kpiResult?startTs=0&endTs=" + System.currentTimeMillis(),
        null);
    assertHttpStatusFor(denied, 403, HttpMethod.GET, kpiPath + "/latestKpiResult", null);
  }

  @Test
  void reportList_requiresView(TestNamespace ns) {
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("reports"), "report", MetadataOperation.VIEW_BASIC);

    assertHttpStatusFor(denied, 403, HttpMethod.GET, "/v1/reports", null);
    assertNotNull(adminGet("/v1/reports"));
  }

  /**
   * A tag-conditioned deny only matches once the context resolves the table itself. GET by id used
   * to build a type-only context, so it served usage that GET by name refused.
   */
  @Test
  void usageById_appliesEntityConditionedPolicies(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table sensitive = createTable(ns, schema, "sensitive", List.of(piiSensitiveTag()));
    Table plain = createTable(ns, schema, "plain", List.of());
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("usage"),
            "table",
            MetadataOperation.VIEW_USAGE,
            "matchAnyTag('" + PII_SENSITIVE + "')");

    assertHttpStatusFor(
        denied, 403, HttpMethod.GET, "/v1/usage/table/" + sensitive.getId() + "?days=1", null);
    assertNotNull(
        denied
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/usage/table/" + plain.getId() + "?days=1", null));
  }

  @Test
  void lineageEdge_requiresViewOnBothEnds(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table upstream = createTable(ns, schema, "edge_from", List.of());
    Table downstream = createTable(ns, schema, "edge_to", List.of());
    addLineage(upstream, downstream);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("lineageedge"), "table", MetadataOperation.VIEW_BASIC);
    String byId = "/v1/lineage/getLineageEdge/" + upstream.getId() + "/" + downstream.getId();
    String byName =
        "/v1/lineage/getLineageEdge/table/name/"
            + encodeURIComponent(upstream.getFullyQualifiedName())
            + "/table/name/"
            + encodeURIComponent(downstream.getFullyQualifiedName());

    assertHttpStatusFor(denied, 403, HttpMethod.GET, byId, null);
    assertHttpStatusFor(denied, 403, HttpMethod.GET, byName, null);
    assertNotNull(adminGet(byId));
    assertNotNull(adminGet(byName));
  }

  @Test
  void dataContractValidation_requiresViewOnTheTargetEntity(TestNamespace ns) {
    Table table = createTable(ns);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("contractval"), "table", MetadataOperation.VIEW_BASIC);
    CreateDataContract probe =
        new CreateDataContract()
            .withName(ns.prefix("probe"))
            .withEntity(table.getEntityReference().withFullyQualifiedName("not_the_real_name"))
            .withSchema(List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)));
    String yamlProbe =
        "name: "
            + ns.prefix("yaml_probe")
            + "\nentity:\n  id: "
            + table.getId()
            + "\n  type: table\n";

    OpenMetadataException jsonDenied =
        assertForbidden(
            () -> denied.dataContracts().validateContract(probe),
            "a schema probe must not run against a table the caller cannot view");
    assertFalse(
        String.valueOf(jsonDenied.getMessage()).contains(table.getFullyQualifiedName()),
        "the denial must not reveal the table's real name: " + jsonDenied.getMessage());
    assertForbidden(
        () -> denied.dataContracts().validateContractYaml(yamlProbe),
        "the YAML variant must apply the same check");
    assertForbidden(
        () ->
            denied.dataContracts().validateODCSYaml("kind: DataContract\n", table.getId(), "table"),
        "the ODCS variant must apply the same check");
    assertNotNull(
        SdkClients.adminClient()
            .dataContracts()
            .validateContract(probe.withEntity(table.getEntityReference())));
  }

  @Test
  void auditReportCancel_requiresEditOnTheReport(TestNamespace ns) {
    AuditReport report =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/auditReports",
                new CreateAuditReport().withName(ns.prefix("audit")),
                AuditReport.class);

    assertHttpStatusFor(
        SdkClients.dataConsumerClient(),
        403,
        HttpMethod.POST,
        "/v1/auditReports/" + report.getId() + "/cancel",
        null);
    AuditReport after =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.GET, "/v1/auditReports/" + report.getId(), null, AuditReport.class);
    assertNotEquals(AuditReportStatus.Cancelled, after.getStatus());
  }

  @Test
  void workflowDefinitionTriggerAndRedeploy_requireEditOnTheWorkflow(TestNamespace ns) {
    WorkflowDefinition workflow = createNoOpWorkflow(ns);
    OpenMetadataClient viewer = SdkClients.user3Client();

    assertHttpStatusFor(
        viewer,
        403,
        HttpMethod.POST,
        "/v1/governance/workflowDefinitions/name/"
            + encodeURIComponent(workflow.getFullyQualifiedName())
            + "/trigger",
        null);
    assertHttpStatusFor(
        viewer,
        403,
        HttpMethod.POST,
        "/v1/governance/workflowDefinitions/" + workflow.getId() + "/redeploy",
        null);
  }

  @Test
  void aiGovernanceFrameworkFork_requiresCreate(TestNamespace ns) {
    AIGovernanceFramework framework =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/aiGovernanceFrameworks",
                new CreateAIGovernanceFramework().withName(ns.prefix("framework")),
                AIGovernanceFramework.class);
    String forkName = ns.prefix("framework_fork");

    assertHttpStatusFor(
        SdkClients.dataConsumerClient(),
        403,
        HttpMethod.POST,
        "/v1/aiGovernanceFrameworks/" + framework.getId() + "/fork",
        new ForkAIGovernanceFrameworkRequest().withName(forkName));
    assertHttpStatusFor(
        SdkClients.adminClient(),
        404,
        HttpMethod.GET,
        "/v1/aiGovernanceFrameworks/name/" + encodeURIComponent(forkName),
        null);
  }

  @Test
  void domainAssets_requireViewOnTheDomain(TestNamespace ns) {
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("domain"))
                    .withDomainType(DomainType.AGGREGATE)
                    .withDescription("Domain whose assets a denied user must not list"));

    assertAssetListingsDenied(
        ns,
        "domain",
        "/v1/domains/" + domain.getId() + "/assets",
        "/v1/domains/name/" + encodeURIComponent(domain.getFullyQualifiedName()) + "/assets");
  }

  @Test
  void glossaryTermAssets_requireViewOnTheTerm(TestNamespace ns) {
    GlossaryTerm term =
        GlossaryTermTestFactory.createSimple(ns, GlossaryTestFactory.createSimple(ns));

    assertAssetListingsDenied(
        ns,
        "glossaryTerm",
        "/v1/glossaryTerms/" + term.getId() + "/assets",
        "/v1/glossaryTerms/name/" + encodeURIComponent(term.getFullyQualifiedName()) + "/assets");
  }

  @Test
  void glossaryTermTagValidation_requiresTagEditOnTheTerm(TestNamespace ns) {
    GlossaryTerm term =
        GlossaryTermTestFactory.createSimple(ns, GlossaryTestFactory.createSimple(ns));
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("termtags"), "glossaryTerm", MetadataOperation.EDIT_ALL);

    assertHttpStatusFor(
        denied,
        403,
        HttpMethod.PUT,
        "/v1/glossaryTerms/" + term.getId() + "/tags/validate",
        new ValidateGlossaryTagsRequest().withDryRun(true).withGlossaryTags(List.of()));
  }

  @Test
  void tagAssets_requireViewOnTheTag(TestNamespace ns) {
    Tag tag = SdkClients.adminClient().tags().getByName(PII_SENSITIVE);

    assertAssetListingsDenied(
        ns,
        "tag",
        "/v1/tags/" + tag.getId() + "/assets",
        "/v1/tags/name/" + encodeURIComponent(PII_SENSITIVE) + "/assets");
  }

  @Test
  void teamAssets_requireViewOnTheTeam(TestNamespace ns) {
    Team team =
        SdkClients.adminClient()
            .teams()
            .create(new CreateTeam().withName(ns.prefix("team")).withTeamType(TeamType.GROUP));

    assertAssetListingsDenied(
        ns,
        "team",
        "/v1/teams/" + team.getId() + "/assets",
        "/v1/teams/name/" + encodeURIComponent(team.getName()) + "/assets");
  }

  @Test
  void userAssets_requireViewOnTheUser(TestNamespace ns) {
    User owner = SharedEntities.get().USER2;

    assertAssetListingsDenied(
        ns,
        "user",
        "/v1/users/" + owner.getId() + "/assets",
        "/v1/users/name/" + encodeURIComponent(owner.getName()) + "/assets");
  }

  /** A vote answers with the whole entity, so voting takes the same view as reading. */
  @Test
  void voting_requiresViewOnTheEntity(TestNamespace ns) {
    Table table = createTable(ns);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("vote"), "table", MetadataOperation.VIEW_BASIC);
    String path = "/v1/tables/" + table.getId() + "/vote";
    VoteRequest upVote = new VoteRequest().withUpdatedVoteType(VoteRequest.VoteType.VOTED_UP);

    assertHttpStatusFor(denied, 403, HttpMethod.PUT, path, upVote);
    assertNotNull(
        SdkClients.dataConsumerClient()
            .getHttpClient()
            .executeForString(HttpMethod.PUT, path, upVote));
  }

  /**
   * Both directions answer with the entity, so a user who follows it from before losing access must
   * not be able to read it back by unfollowing either.
   */
  @Test
  void following_requiresViewOnTheEntity(TestNamespace ns) {
    Table table = createTable(ns);
    String prefix = ns.shortPrefix("follow");
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(prefix, "table", MetadataOperation.VIEW_BASIC);
    User deniedUser = SdkClients.adminClient().users().getByName(prefix + "_user");
    String followers = "/v1/tables/" + table.getId() + "/followers";

    assertHttpStatusFor(denied, 403, HttpMethod.PUT, followers, deniedUser.getId());
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.PUT, followers, deniedUser.getId());
    assertHttpStatusFor(denied, 403, HttpMethod.DELETE, followers + "/" + deniedUser.getId(), null);
  }

  @Test
  void recognizerFeedback_requiresTagEditOnTheAsset(TestNamespace ns) {
    Table table = createTable(ns);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("feedback"), "table", MetadataOperation.EDIT_TAGS);
    RecognizerFeedback feedback =
        new RecognizerFeedback()
            .withEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">")
            .withTagFQN(PII_SENSITIVE)
            .withFeedbackType(RecognizerFeedback.FeedbackType.FALSE_POSITIVE);

    assertHttpStatusFor(
        denied,
        403,
        HttpMethod.POST,
        "/v1/tags/name/" + encodeURIComponent(PII_SENSITIVE) + "/feedback",
        feedback);
  }

  @Test
  void knowledgePageHierarchy_requiresView(TestNamespace ns) {
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("pages"), "page", MetadataOperation.VIEW_BASIC);

    assertHttpStatusFor(denied, 403, HttpMethod.GET, "/v1/contextCenter/pages/hierarchy", null);
    assertHttpStatusFor(
        denied, 403, HttpMethod.GET, "/v1/contextCenter/pages/search/hierarchy", null);
  }

  @Test
  void lineageGraph_requiresViewOnTheRootAndPrunesDeniedNeighbours(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table open = createTable(ns, schema, "graph_open", List.of());
    Table sensitive = createTable(ns, schema, "graph_sensitive", List.of(piiSensitiveTag()));
    addLineage(open, sensitive);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("graph"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String sensitiveFqn = encodeURIComponent(sensitive.getFullyQualifiedName());

    assertHttpStatusFor(
        denied, 403, HttpMethod.GET, "/v1/lineage/table/name/" + sensitiveFqn, null);
    assertHttpStatusFor(
        denied,
        403,
        HttpMethod.GET,
        "/v1/lineage/getLineage?type=table&upstreamDepth=1&downstreamDepth=1&fqn=" + sensitiveFqn,
        null);
    String openGraph =
        "/v1/lineage/table/name/"
            + encodeURIComponent(open.getFullyQualifiedName())
            + "?downstreamDepth=1";
    String deniedGraph = denied.getHttpClient().executeForString(HttpMethod.GET, openGraph, null);
    assertFalse(deniedGraph.contains(sensitive.getId().toString()), deniedGraph);
    assertTrue(adminGet(openGraph).contains(sensitive.getId().toString()));
  }

  /**
   * The root check must hold whatever type is sent: none (resolved from search), or none on the
   * other search endpoints. A wrong type resolves no entity, so it is a 404, never the root's graph.
   */
  @Test
  void lineageSearch_checksTheIndexedRootWhateverTypeIsSent(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table open = createTable(ns, schema, "root_open", List.of());
    Table sensitive = createTable(ns, schema, "root_sensitive", List.of(piiSensitiveTag()));
    addLineage(open, sensitive);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("root"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String fqn = encodeURIComponent(sensitive.getFullyQualifiedName());
    String untyped = "/v1/lineage/getLineage?upstreamDepth=1&downstreamDepth=1&fqn=" + fqn;
    // Without a usable type only the indexed root can be checked, so wait until search has it.
    Awaitility.await("root table searchable for lineage")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> adminGet(untyped).contains(sensitive.getId().toString()));

    assertHttpStatusFor(
        denied,
        404,
        HttpMethod.GET,
        "/v1/lineage/getLineage?type=dashboard&upstreamDepth=1&downstreamDepth=1&fqn=" + fqn,
        null);
    for (String path :
        List.of(
            untyped,
            "/v1/lineage/getLineage/Downstream?fqn=" + fqn,
            "/v1/lineage/getPaginationInfo?fqn=" + fqn,
            "/v1/lineage/export?upstreamDepth=1&downstreamDepth=1&fqn=" + fqn)) {
      assertHttpStatusFor(denied, 403, HttpMethod.GET, path, null);
    }
  }

  /**
   * Search lineage checks the root, and must also leave out the neighbours the caller cannot view:
   * their documents, the edges to them, and their entries in a kept node's upstream lineage.
   */
  @Test
  void lineageSearch_leavesOutNeighboursTheCallerCannotView(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table open = createTable(ns, schema, "nb_open", List.of());
    Table sensitive = createTable(ns, schema, "nb_sensitive", List.of(piiSensitiveTag()));
    addLineage(sensitive, open);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("neighbours"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String fqn = encodeURIComponent(open.getFullyQualifiedName());
    List<String> paths =
        List.of(
            "/v1/lineage/getLineage?type=table&upstreamDepth=1&downstreamDepth=1&fqn=" + fqn,
            "/v1/lineage/getLineage/Upstream?type=table&upstreamDepth=1&downstreamDepth=0&fqn="
                + fqn,
            "/v1/lineage/getLineageByEntityCount?entityType=table&direction=Upstream&nodeDepth=1&fqn="
                + fqn,
            "/v1/lineage/export?type=table&upstreamDepth=1&downstreamDepth=1&fqn=" + fqn);
    Awaitility.await("the admin finds the upstream neighbour on every path")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              for (String path : paths) {
                assertTrue(adminGet(path).contains(sensitive.getFullyQualifiedName()), path);
              }
            });

    for (String path : paths) {
      String view = denied.getHttpClient().executeForString(HttpMethod.GET, path, null);
      assertFalse(view.contains(sensitive.getFullyQualifiedName()), path + " -> " + view);
      assertFalse(view.contains(sensitive.getId().toString()), path + " -> " + view);
    }
    String graph = denied.getHttpClient().executeForString(HttpMethod.GET, paths.getFirst(), null);
    assertTrue(graph.contains(open.getFullyQualifiedName()), graph);
  }

  /**
   * The lineage filter options must name what the lineage graph shows and leave out what it leaves
   * out: a neighbour the caller cannot view, and an asset reachable only through it. A root the
   * caller cannot view is a 403, as on the graph.
   */
  @Test
  void lineageAggregate_leavesOutNeighboursTheCallerCannotView(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table open = createTable(ns, schema, "agg_open", List.of());
    Table sensitive = createTable(ns, schema, "agg_sensitive", List.of(piiSensitiveTag()));
    Table behind = createTable(ns, schema, "agg_behind", List.of());
    Table visible = createTable(ns, schema, "agg_visible", List.of());
    addLineage(behind, sensitive);
    addLineage(sensitive, open);
    addLineage(visible, open);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("aggregate"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    LineageAggregationRequest request = fqnAggregation(open);
    Set<String> everyNode = lowerFqns(open, sensitive, behind, visible);
    Awaitility.await("the admin aggregate names every node of the lineage")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> bucketKeys(SdkClients.adminClient(), request).containsAll(everyNode));

    assertEquals(lowerFqns(open, visible), bucketKeys(denied, request));
    assertHttpStatusFor(
        denied, 403, HttpMethod.POST, "/v1/lineage/aggregate", fqnAggregation(sensitive));
  }

  /**
   * A user limited to their domains gets filter options from the assets of the lineage they can
   * reach in it, and only those: not an asset of another domain, nor one reachable only through it.
   */
  @Test
  void lineageAggregate_leavesOutAssetsOutsideTheCallersDomains(TestNamespace ns) {
    Domain allowed = createDomain(ns, "agg_allowed");
    Domain foreign = createDomain(ns, "agg_foreign");
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table root = createTableInDomain(ns, schema, "dom_root", allowed);
    Table outside = createTableInDomain(ns, schema, "dom_outside", foreign);
    Table behind = createTableInDomain(ns, schema, "dom_behind", allowed);
    Table inside = createTableInDomain(ns, schema, "dom_inside", allowed);
    addLineage(behind, outside);
    addLineage(outside, root);
    addLineage(inside, root);
    OpenMetadataClient restricted = domainOnlyClient(ns, "domonly", allowed);
    LineageAggregationRequest request = fqnAggregation(root);
    Awaitility.await("the admin aggregate names every node of the lineage")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () ->
                bucketKeys(SdkClients.adminClient(), request)
                    .containsAll(lowerFqns(root, outside, behind, inside)));

    assertEquals(lowerFqns(root, inside), bucketKeys(restricted, request));
  }

  /**
   * A filtered Load more pages a node's children out of the walk from the root. It must show what
   * asking for that node as the root shows: not a neighbour the caller cannot view, nor an asset
   * reachable only through it, and a node the caller cannot view is a 403.
   */
  @Test
  void lineageParentPage_leavesOutWhatIsReachableOnlyThroughAHiddenAsset(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table root = createTable(ns, schema, "pp_root", List.of());
    Table parent = createTable(ns, schema, "pp_parent", List.of());
    Table open = createTable(ns, schema, "pp_open", List.of());
    Table sensitive = createTable(ns, schema, "pp_sensitive", List.of(piiSensitiveTag()));
    Table behind = createTable(ns, schema, "pp_behind", List.of());
    addLineage(root, parent);
    addLineage(parent, open);
    addLineage(parent, sensitive);
    addLineage(sensitive, behind);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("parentpage"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String page = parentPagePath(root, parent);
    Awaitility.await("the admin's page of the parent's children reaches the asset behind")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> adminGet(page).contains(behind.getFullyQualifiedName()));

    String view = denied.getHttpClient().executeForString(HttpMethod.GET, page, null);

    assertTrue(view.contains(open.getFullyQualifiedName()), view);
    assertFalse(view.contains(sensitive.getFullyQualifiedName()), view);
    assertFalse(view.contains(behind.getFullyQualifiedName()), view);
    assertHttpStatusFor(denied, 403, HttpMethod.GET, parentPagePath(root, sensitive), null);
  }

  /**
   * A domain-restricted user pages a node's children like anyone else: the domain filter keeps what
   * is reachable from that node within their domain, not an asset of another domain nor one behind
   * it, and not nothing because the page leaves out the root.
   */
  @Test
  void lineageParentPage_showsADomainUserTheChildrenInTheirDomain(TestNamespace ns) {
    Domain allowed = createDomain(ns, "pp_allowed");
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Domain foreign = createDomain(ns, "pp_foreign");
    Table root = createTableInDomain(ns, schema, "ppd_root", allowed);
    Table parent = createTableInDomain(ns, schema, "ppd_parent", allowed);
    Table child = createTableInDomain(ns, schema, "ppd_child", allowed);
    Table outside = createTableInDomain(ns, schema, "ppd_outside", foreign);
    Table behind = createTableInDomain(ns, schema, "ppd_behind", allowed);
    addLineage(root, parent);
    addLineage(parent, child);
    addLineage(parent, outside);
    addLineage(outside, behind);
    OpenMetadataClient restricted = domainOnlyClient(ns, "ppdomain", allowed);
    String page = parentPagePath(root, parent);
    Awaitility.await("the admin's page of the parent's children reaches the asset behind")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> adminGet(page).contains(behind.getFullyQualifiedName()));

    String view = restricted.getHttpClient().executeForString(HttpMethod.GET, page, null);

    assertTrue(view.contains(child.getFullyQualifiedName()), view);
    assertFalse(view.contains(outside.getFullyQualifiedName()), view);
    assertFalse(view.contains(behind.getFullyQualifiedName()), view);
  }

  /** A filtered Load more: the children of {@code parent}, walked from {@code root}. */
  private static String parentPagePath(Table root, Table parent) {
    String filter =
        "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"serviceType\":\""
            + root.getServiceType().value()
            + "\"}}]}}}";
    return "/v1/lineage/getLineage/Downstream?type=table&upstreamDepth=0&downstreamDepth=3"
        + "&from=0&size=10&fqn="
        + encodeURIComponent(root.getFullyQualifiedName())
        + "&parent_fqn="
        + encodeURIComponent(parent.getFullyQualifiedName())
        + "&query_filter="
        + encodeURIComponent(filter);
  }

  private static OpenMetadataClient domainOnlyClient(TestNamespace ns, String name, Domain domain) {
    String email = ns.shortPrefix(name) + "@test.openmetadata.org";
    SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(ns.shortPrefix(name))
                .withEmail(email)
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withRoles(
                    List.of(
                        SdkClients.adminClient()
                            .roles()
                            .getByName("DomainOnlyAccessRole")
                            .getId())));
    return SdkClients.createClient(email, email, new String[] {});
  }

  private static Domain createDomain(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix(name))
                .withDomainType(DomainType.AGGREGATE)
                .withDescription("Lineage aggregate domain scope"));
  }

  private static Table createTableInDomain(
      TestNamespace ns, DatabaseSchema schema, String baseName, Domain domain) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.prefix(baseName))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)))
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static LineageAggregationRequest fqnAggregation(Table root) {
    return new LineageAggregationRequest()
        .withFqn(root.getFullyQualifiedName())
        .withType("table")
        .withUpstreamDepth(2)
        .withDownstreamDepth(0)
        .withAggregation(
            new AggregationRequest()
                .withIndex("all")
                .withFieldName("fullyQualifiedName")
                .withFieldValue(".*")
                .withSize(10));
  }

  private static Set<String> bucketKeys(
      OpenMetadataClient client, LineageAggregationRequest request) {
    String response =
        client.getHttpClient().executeForString(HttpMethod.POST, "/v1/lineage/aggregate", request);
    Set<String> keys = new HashSet<>();
    JsonUtils.readTree(response)
        .path("aggregations")
        .forEach(
            aggregation ->
                aggregation
                    .path("buckets")
                    .forEach(bucket -> keys.add(bucket.path("key").asText())));
    return keys;
  }

  private static Set<String> lowerFqns(Table... tables) {
    Set<String> fqns = new HashSet<>();
    for (Table table : tables) {
      fqns.add(table.getFullyQualifiedName().toLowerCase(Locale.ROOT));
    }
    return fqns;
  }

  /**
   * An async lineage export runs after the request, as the user who asked. A deny that holds only
   * for impersonated requests must hold for the export a bot started on that user's behalf too, on
   * both export routes.
   */
  @Test
  void lineageAsyncExport_keepsTheImpersonationItWasRequestedUnder(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table open = createTable(ns, schema, "imp_open", List.of());
    Table sensitive = createTable(ns, schema, "imp_sensitive", List.of(piiSensitiveTag()));
    addLineage(sensitive, open);
    User target =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("impexport"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "isImpersonated() && matchAnyTag('" + PII_SENSITIVE + "')");
    OpenMetadataClient botForTarget = ImpersonatingClients.actingAs(ns, target.getName());
    String fqn = encodeURIComponent(open.getFullyQualifiedName());
    String syncExport =
        "/v1/lineage/export?type=table&upstreamDepth=1&downstreamDepth=1&fqn=" + fqn;
    Awaitility.await("the admin export names the upstream neighbour")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertTrue(adminGet(syncExport).contains(sensitive.getFullyQualifiedName())));
    assertFalse(
        botForTarget
            .getHttpClient()
            .executeForString(HttpMethod.GET, syncExport, null)
            .contains(sensitive.getFullyQualifiedName()),
        "the deny holds for the impersonated request itself");

    for (String asyncExport :
        List.of(
            "/v1/lineage/exportAsync?type=table&upstreamDepth=1&downstreamDepth=1&fqn=" + fqn,
            "/v1/lineage/exportByEntityCountAsync?entityType=table&direction=Upstream&nodeDepth=1&fqn="
                + fqn)) {
      String csv = asyncExportResult(botForTarget, asyncExport);
      assertFalse(csv.contains(sensitive.getFullyQualifiedName()), asyncExport + " -> " + csv);
    }
  }

  /**
   * An entity-count page is one window of the nodes up to a depth, sorted by depth, so the node that
   * links a deeper one to the root can sit on an earlier page. Reachability is decided on the whole
   * graph before the page is cut; decided on the page, a node the caller can view would drop out.
   */
  @Test
  void lineageByEntityCount_keepsANodeWhoseLinkToTheRootIsOnAnotherPage(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table root = createTable(ns, schema, "page_root", List.of());
    Table middle = createTable(ns, schema, "page_middle", List.of());
    Table leaf = createTable(ns, schema, "page_leaf", List.of());
    addLineage(root, middle);
    addLineage(middle, leaf);
    OpenMetadataClient restricted =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("pagereach"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String secondPage =
        "/v1/lineage/getLineageByEntityCount?entityType=table&direction=Downstream&nodeDepth=2"
            + "&from=1&size=1&fqn="
            + encodeURIComponent(root.getFullyQualifiedName());
    Awaitility.await("the admin finds the second-depth node alone on the second page")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertTrue(adminGet(secondPage).contains(leaf.getFullyQualifiedName())));

    String page = restricted.getHttpClient().executeForString(HttpMethod.GET, secondPage, null);

    assertTrue(page.contains(leaf.getFullyQualifiedName()), page);
  }

  private static String asyncExportResult(OpenMetadataClient client, String exportPath) {
    String jobId =
        JsonUtils.readTree(
                client.getHttpClient().executeForString(HttpMethod.GET, exportPath, null))
            .path("jobId")
            .asText();
    String jobPath = "/v1/csvAsyncJobs/" + jobId;
    Awaitility.await("export job " + jobId + " completes")
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () -> {
              String status =
                  JsonUtils.readTree(
                          client.getHttpClient().executeForString(HttpMethod.GET, jobPath, null))
                      .path("status")
                      .asText();
              assertNotEquals("FAILED", status, exportPath);
              return "COMPLETED".equals(status);
            });
    return client.getHttpClient().executeForString(HttpMethod.GET, jobPath + "/result", null);
  }

  /**
   * A pipeline shown as an edge is no end of the edges it carries, so its own lineage reaches its
   * assets only through them: a caller who can view those assets sees them, as an admin does.
   */
  @Test
  void lineageSearch_aPipelineReachesTheAssetsItsEdgesConnect(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table source = createTable(ns, schema, "pl_source", List.of());
    Table target = createTable(ns, schema, "pl_target", List.of());
    Pipeline pipeline =
        SdkClients.adminClient()
            .pipelines()
            .create(
                new CreatePipeline()
                    .withName(ns.prefix("pl_edge"))
                    .withService(
                        PipelineServiceTestFactory.createAirflow(ns).getFullyQualifiedName()));
    addLineage(source, target, pipeline);
    OpenMetadataClient restricted =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("pipelineroot"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String path =
        "/v1/lineage/getLineage?type=pipeline&upstreamDepth=1&downstreamDepth=1&fqn="
            + encodeURIComponent(pipeline.getFullyQualifiedName());
    List<String> tables = List.of(source.getFullyQualifiedName(), target.getFullyQualifiedName());
    Awaitility.await("the admin finds both tables in the pipeline's lineage")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertTrue(nodeKeys(adminGet(path)).containsAll(tables)));

    Set<String> nodes =
        nodeKeys(restricted.getHttpClient().executeForString(HttpMethod.GET, path, null));

    assertTrue(nodes.containsAll(tables), nodes.toString());
  }

  /**
   * A pipeline reaches the table it writes only through the edge it carries. A filter that matches
   * that table keeps the edge whole, with the table it reads, so a caller who can view both sees
   * them joined as an admin does.
   */
  @Test
  void lineageSearch_aFilteredPipelineKeepsTheTableItWrites(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table source = createTable(ns, schema, "plf_source", List.of());
    Table target = createTable(ns, schema, "plf_target", List.of());
    Pipeline pipeline =
        SdkClients.adminClient()
            .pipelines()
            .create(
                new CreatePipeline()
                    .withName(ns.prefix("plf_edge"))
                    .withService(
                        PipelineServiceTestFactory.createAirflow(ns).getFullyQualifiedName()));
    addLineage(source, target, pipeline);
    OpenMetadataClient restricted =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("pipelinefilter"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String onlyTheTarget =
        "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"fullyQualifiedName\":\""
            + target.getFullyQualifiedName()
            + "\"}}]}}}";
    // A pipeline's walk reaches the tables its edges write through its upstream lineage.
    String path =
        "/v1/lineage/getLineage?type=pipeline&upstreamDepth=1&downstreamDepth=0&fqn="
            + encodeURIComponent(pipeline.getFullyQualifiedName())
            + "&query_filter="
            + encodeURIComponent(onlyTheTarget);
    Set<String> expected =
        Set.of(
            pipeline.getFullyQualifiedName(),
            source.getFullyQualifiedName(),
            target.getFullyQualifiedName());
    Awaitility.await("the admin's filtered pipeline lineage keeps the edge it carries")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals(expected, nodeKeys(adminGet(path))));

    String view = restricted.getHttpClient().executeForString(HttpMethod.GET, path, null);

    assertEquals(expected, nodeKeys(view));
    assertEquals(
        Set.of(source.getFullyQualifiedName() + "->" + target.getFullyQualifiedName()),
        edgeKeys(view));
  }

  /**
   * A filtered page draws each node under one parent. A node whose drawn parent the caller cannot
   * view, but which the root reaches another way through nodes they can view, is still shown, as it
   * is without the filter; and so in a filtered export and a filtered Impact Analysis.
   */
  @Test
  void lineageFilteredPage_keepsANodeTheRootReachesAnotherWay(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table root = createTable(ns, schema, "sl_root", List.of());
    Table hidden = createTable(ns, schema, "sl_hidden", List.of(piiSensitiveTag()));
    Table open = createTable(ns, schema, "sl_open", List.of());
    Table beside = createTable(ns, schema, "sl_beside", List.of());
    Table match = createTable(ns, schema, "sl_match", List.of());
    addLineage(root, hidden);
    addLineage(hidden, match);
    addLineage(root, open);
    addLineage(open, beside);
    addLineage(beside, match);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("samelevel"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String fqn = encodeURIComponent(root.getFullyQualifiedName());
    String filter = "&query_filter=" + encodeURIComponent(fqnFilter(match, beside));
    String graph =
        "/v1/lineage/getLineage?type=table&upstreamDepth=0&downstreamDepth=3&fqn=" + fqn + filter;
    List<String> paths =
        List.of(
            graph,
            "/v1/lineage/export?type=table&upstreamDepth=0&downstreamDepth=3&fqn=" + fqn + filter,
            "/v1/lineage/getLineageByEntityCount?entityType=table&direction=Downstream"
                + "&nodeDepth=3&fqn="
                + fqn
                + filter);
    Awaitility.await("the admin finds the match on every path")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              for (String path : paths) {
                assertTrue(adminGet(path).contains(match.getFullyQualifiedName()), path);
              }
            });

    for (String path : paths) {
      String view = denied.getHttpClient().executeForString(HttpMethod.GET, path, null);
      assertTrue(view.contains(match.getFullyQualifiedName()), path + " -> " + view);
      assertFalse(view.contains(hidden.getFullyQualifiedName()), path + " -> " + view);
    }
  }

  /**
   * A cross link can name a node on another page of the graph. The hidden table feeds the match,
   * so it is kept on the longer route to it, and sorts after the match, so a page of one child
   * shows only the match: the hidden table reaches that page only as the source of a cross link,
   * which must go with it.
   */
  @Test
  void lineageFilteredPage_dropsACrossLinkFromAHiddenNodeOnAnotherPage(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table root = createTable(ns, schema, "cx_root", List.of());
    Table match = createTable(ns, schema, "cx_match", List.of());
    Table hidden = createTable(ns, schema, "cx_zhidden", List.of(piiSensitiveTag()));
    addLineage(root, match);
    addLineage(root, hidden);
    addLineage(hidden, match);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("crosslink"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String page =
        "/v1/lineage/getLineage?type=table&upstreamDepth=0&downstreamDepth=2&size=1&fqn="
            + encodeURIComponent(root.getFullyQualifiedName())
            + "&query_filter="
            + encodeURIComponent(fqnFilter(match));
    Awaitility.await("the admin's page links the hidden table to the match across pages")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              JsonNode adminView = JsonUtils.readTree(adminGet(page));
              assertFalse(adminView.path("nodes").has(hidden.getFullyQualifiedName()));
              assertTrue(
                  adminView.path("crossEdges").toString().contains(hidden.getFullyQualifiedName()));
            });

    String view = denied.getHttpClient().executeForString(HttpMethod.GET, page, null);

    assertTrue(view.contains(match.getFullyQualifiedName()), view);
    assertFalse(view.contains(hidden.getFullyQualifiedName()), view);
  }

  /**
   * A filtered export keeps what the root reaches through nodes the caller can view on the whole
   * lineage, not only on the paths the filter keeps: X is kept as the path to the match through a
   * node they cannot view, and the root reaches it another way, through nodes the filter leaves
   * out.
   */
  @Test
  void lineageFilteredExport_keepsWhatTheRootReachesOnTheWholeLineage(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table root = createTable(ns, schema, "fx_root", List.of());
    Table hidden = createTable(ns, schema, "fx_hidden", List.of(piiSensitiveTag()));
    Table path = createTable(ns, schema, "fx_path", List.of());
    Table match = createTable(ns, schema, "fx_match", List.of());
    Table around = createTable(ns, schema, "fx_around", List.of());
    Table beside = createTable(ns, schema, "fx_beside", List.of());
    addLineage(root, hidden);
    addLineage(hidden, path);
    addLineage(path, match);
    addLineage(root, around);
    addLineage(around, beside);
    addLineage(beside, path);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("filteredexport"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String export =
        "/v1/lineage/export?type=table&upstreamDepth=0&downstreamDepth=3&fqn="
            + encodeURIComponent(root.getFullyQualifiedName())
            + "&query_filter="
            + encodeURIComponent(fqnFilter(match));
    Awaitility.await("the admin's filtered export lists the match")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> adminGet(export).contains(match.getFullyQualifiedName()));

    String view = denied.getHttpClient().executeForString(HttpMethod.GET, export, null);

    assertTrue(view.contains(match.getFullyQualifiedName()), view);
    assertTrue(view.contains(path.getFullyQualifiedName()), view);
    assertFalse(view.contains(hidden.getFullyQualifiedName()), view);
  }

  /**
   * A page of a node's children shows only what the root reaches through nodes the caller can
   * view: a node behind an asset they cannot view has no children to page, even though they can
   * view it.
   */
  @Test
  void lineageParentPage_ofANodeBehindAHiddenAssetIsEmpty(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table root = createTable(ns, schema, "pb_root", List.of());
    Table hidden = createTable(ns, schema, "pb_hidden", List.of(piiSensitiveTag()));
    Table behind = createTable(ns, schema, "pb_behind", List.of());
    Table further = createTable(ns, schema, "pb_further", List.of());
    addLineage(root, hidden);
    addLineage(hidden, behind);
    addLineage(behind, further);
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("parentbehind"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String page = parentPagePath(root, behind);
    Awaitility.await("the admin's page of the node's children holds the node further on")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(() -> adminGet(page).contains(further.getFullyQualifiedName()));

    String view = denied.getHttpClient().executeForString(HttpMethod.GET, page, null);

    assertFalse(view.contains(behind.getFullyQualifiedName()), view);
    assertFalse(view.contains(further.getFullyQualifiedName()), view);
  }

  /** A node-level filter matching exactly {@code tables}. */
  private static String fqnFilter(Table... tables) {
    StringBuilder should = new StringBuilder();
    for (Table table : tables) {
      should
          .append(should.isEmpty() ? "" : ",")
          .append("{\"term\":{\"fullyQualifiedName\":\"")
          .append(table.getFullyQualifiedName())
          .append("\"}}");
    }
    return "{\"query\":{\"bool\":{\"must\":[{\"bool\":{\"should\":[" + should + "]}}]}}}";
  }

  private static Set<String> edgeKeys(String lineage) {
    Set<String> keys = new HashSet<>();
    JsonNode tree = JsonUtils.readTree(lineage);
    for (String field : List.of("upstreamEdges", "downstreamEdges")) {
      tree.path(field)
          .forEach(
              edge ->
                  keys.add(
                      edge.path("fromEntity").path("fullyQualifiedName").asText()
                          + "->"
                          + edge.path("toEntity").path("fullyQualifiedName").asText()));
    }
    return keys;
  }

  private static Set<String> nodeKeys(String lineage) {
    Set<String> keys = new HashSet<>();
    JsonUtils.readTree(lineage).path("nodes").fieldNames().forEachRemaining(keys::add);
    return keys;
  }

  /** Platform lineage is every asset's lineage at once, unfiltered, so it is admin only. */
  @Test
  void platformLineage_isAdminOnly() {
    String path = "/v1/lineage/getPlatformLineage?view=service";

    assertHttpStatusFor(SdkClients.dataConsumerClient(), 403, HttpMethod.GET, path, null);
    assertNotNull(adminGet(path));
  }

  /** Column search walks every table, so it must leave out the tables the caller cannot view. */
  @Test
  void columnSearch_leavesOutTablesTheCallerCannotView(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table sensitive = createTable(ns, schema, "col_sensitive", List.of(piiSensitiveTag()));
    Table open = createTable(ns, schema, "col_open", List.of());
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("colsearch"),
            "table",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String path =
        "/v1/columns/search?columnName=id&serviceName="
            + encodeURIComponent(schema.getService().getName());

    String deniedView = denied.getHttpClient().executeForString(HttpMethod.GET, path, null);
    assertFalse(deniedView.contains(sensitive.getFullyQualifiedName()), deniedView);
    assertTrue(deniedView.contains(open.getFullyQualifiedName()), deniedView);
    assertTrue(adminGet(path).contains(sensitive.getFullyQualifiedName()));
  }

  private static void assertAssetListingsDenied(
      TestNamespace ns, String resource, String byIdPath, String byNamePath) {
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix(resource + "assets"), resource, MetadataOperation.VIEW_BASIC);

    assertHttpStatusFor(denied, 403, HttpMethod.GET, byIdPath, null);
    assertHttpStatusFor(denied, 403, HttpMethod.GET, byNamePath, null);
    assertNotNull(adminGet(byIdPath));
  }

  private static String adminGet(String path) {
    return SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.GET, path, null);
  }

  private static void addColumnProfileAndMetric(Table table, String columnName) {
    long timestamp = System.currentTimeMillis();
    CreateTableProfile profile =
        new CreateTableProfile()
            .withTableProfile(
                new TableProfile().withTimestamp(timestamp).withRowCount(10.0).withColumnCount(2.0))
            .withColumnProfile(
                List.of(
                    new ColumnProfile()
                        .withName(columnName)
                        .withTimestamp(timestamp)
                        .withValuesCount(10.0)
                        .withNullCount(1.0)));
    OpenMetadataClient admin = SdkClients.adminClient();
    admin
        .getHttpClient()
        .execute(
            HttpMethod.PUT, "/v1/tables/" + table.getId() + "/tableProfile", profile, Table.class);
    admin
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/tables/" + table.getId() + "/customMetric",
            new CreateCustomMetric()
                .withName("non_null_" + columnName)
                .withColumnName(columnName)
                .withExpression("count(" + columnName + ")"),
            Table.class);
  }

  private static void assertColumnFields(
      OpenMetadataClient client, String path, boolean hasProfile, boolean hasMetrics) {
    JsonNode column = idColumn(client, path);
    String context = path + " -> " + column;
    assertEquals(hasProfile, column.hasNonNull("profile"), context);
    assertEquals(hasMetrics, !column.path("customMetrics").isEmpty(), context);
  }

  /** {@code fields=*} never returns a column's profile, on any column endpoint. */
  private static void assertWildcardColumn(
      OpenMetadataClient client, String path, boolean hasTags, boolean hasMetrics) {
    JsonNode column = idColumn(client, path);
    String context = path + " -> " + column;
    assertEquals(hasTags, !column.path("tags").isEmpty(), context);
    assertEquals(hasMetrics, !column.path("customMetrics").isEmpty(), context);
    assertFalse(column.hasNonNull("profile"), context);
  }

  /** {@code path} answers the {@code id} column, alone or in a page. */
  private static JsonNode idColumn(OpenMetadataClient client, String path) {
    JsonNode body =
        JsonUtils.readTree(client.getHttpClient().executeForString(HttpMethod.GET, path, null));
    JsonNode column = body;
    for (JsonNode listed : body.path("data")) {
      if ("id".equals(listed.path("name").asText())) {
        column = listed;
      }
    }
    assertEquals("id", column.path("name").asText(), path + " -> " + body);
    return column;
  }

  private static Table createTable(TestNamespace ns) {
    return TableTestFactory.createSimple(
        ns, DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName());
  }

  private static Table createTableWithTaggedId(TestNamespace ns) {
    TagLabel tag =
        new TagLabel()
            .withTagFQN("PII.NonSensitive")
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.prefix("wildcard"))
                .withDatabaseSchema(
                    DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName())
                .withColumns(
                    List.of(
                        new Column()
                            .withName("id")
                            .withDataType(ColumnDataType.BIGINT)
                            .withTags(List.of(tag)),
                        new Column()
                            .withName("name")
                            .withDataType(ColumnDataType.VARCHAR)
                            .withDataLength(255))));
  }

  private static Table createTable(
      TestNamespace ns, DatabaseSchema schema, String baseName, List<TagLabel> tags) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.prefix(baseName))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)))
                .withTags(tags));
  }

  private static TagLabel piiSensitiveTag() {
    return new TagLabel()
        .withTagFQN(PII_SENSITIVE)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static void addLineage(Table from, Table to) {
    addLineage(
        new EntitiesEdge()
            .withFromEntity(from.getEntityReference())
            .withToEntity(to.getEntityReference()));
  }

  private static void addLineage(Table from, Table to, Pipeline through) {
    addLineage(
        new EntitiesEdge()
            .withFromEntity(from.getEntityReference())
            .withToEntity(to.getEntityReference())
            .withLineageDetails(new LineageDetails().withPipeline(through.getEntityReference())));
  }

  private static void addLineage(EntitiesEdge edge) {
    AddLineage addLineage = new AddLineage().withEdge(edge);
    Awaitility.await("lineage edge between freshly created tables")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> {
              SdkClients.adminClient().lineage().addLineage(addLineage);
              return true;
            });
  }

  private static IngestionPipeline createIngestionPipeline(TestNamespace ns) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    return SdkClients.adminClient()
        .ingestionPipelines()
        .create(
            new CreateIngestionPipeline()
                .withName(ns.prefix("pipeline"))
                .withPipelineType(PipelineType.METADATA)
                .withService(service.getEntityReference())
                .withSourceConfig(
                    new SourceConfig().withConfig(new DatabaseServiceMetadataPipeline()))
                .withAirflowConfig(new AirflowConfig().withStartDate(new Date())));
  }

  private static WorkflowDefinition createNoOpWorkflow(TestNamespace ns) {
    String workflowJson =
        """
        {
          "name": "%s",
          "description": "No-op workflow a viewer must not trigger or redeploy",
          "trigger": {"type": "noOp"},
          "nodes": [
            {"type": "startEvent", "subType": "startEvent", "name": "start"},
            {"type": "endEvent", "subType": "endEvent", "name": "end"}
          ],
          "edges": [{"from": "start", "to": "end"}]
        }
        """
            .formatted(ns.prefix("noop_workflow"));
    return SdkClients.adminClient()
        .workflowDefinitions()
        .create(JsonUtils.readValue(workflowJson, CreateWorkflowDefinition.class));
  }
}
