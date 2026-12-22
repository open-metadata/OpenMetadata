/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.UriTestUtils.assertHttpStatusFor;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.GovernanceWorkflowActions;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDataProduct.DataProductType;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.governance.CreateIntakeForm;
import org.openmetadata.schema.api.governance.CreateIntakeForm.TargetEntityType;
import org.openmetadata.schema.entity.Type;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.governance.IntakeForm;
import org.openmetadata.schema.entity.governance.IntakeFormField;
import org.openmetadata.schema.entity.governance.IntakeFormRequiredField;
import org.openmetadata.schema.entity.governance.IntakeFormRequiredField.FieldKind;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.entity.type.CustomProperty;
import org.openmetadata.schema.type.CustomPropertyConfig;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.customProperties.EnumConfig;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * Integration tests for the IntakeForm entity and the validation it enforces on DataProduct,
 * Domain, and GlossaryTerm creation/update. Covers the full matrix requested:
 * IntakeForm-required, enable/disable, custom-property vs native fields, add/remove required
 * fields mid-flight, and the update path.
 *
 * <p>Runs {@link Isolated isolated} from other test classes: an IntakeForm applies to ALL
 * entities of its target type (dataProduct/domain/glossaryTerm), so while these tests seed
 * forms, any parallel test class that creates a governance entity (e.g. {@code
 * DataInsightAggregationIT} creating GlossaryTerms) would be rejected mid-flight by the
 * server-side validator. {@link TestLane#SERIAL} ensures no other class runs concurrently with
 * this one. Within this class the tests also run {@code SAME_THREAD} because IntakeForm is
 * singleton-per-entityType — parallel methods would collide on the uniqueness constraint.
 */
// IntakeForms apply server-wide per entity type; serialize with all other ITs
@Tag(TestLane.SERIAL)
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
public class IntakeFormResourceIT {

  private static final String INTAKE_FORMS_PATH = "/v1/governance/intakeForms";
  private static final Double INITIAL_ENTITY_VERSION = 0.1;
  private static final String FORM_FIELDS_FIELD = "formFields";
  private static final String INTAKE_FORM_ENTITY_TYPE = "intakeForm";
  private static final String RISK_PROPERTY = "intakeRiskAssessment";
  private static final String DOMAIN_OWNER_PROPERTY = "intakeDomainOwner";
  private static final String DOMAIN_AUDIENCE_PROPERTY = "intakeDomainAudience";
  private static final String DOMAIN_SOURCE_PROPERTY = "intakeDomainSource";
  private static final String GLOSSARY_TERM_STEWARD_PROPERTY = "intakeTermSteward";
  private static final String GLOSSARY_TERM_AUDIENCE_PROPERTY = "intakeTermAudience";
  private static final String GLOSSARY_TERM_SOURCE_PROPERTY = "intakeTermSource";
  private static final String DP_STEWARD_REF_PROPERTY = "intakeStewardUserRef";
  private static final String DP_STEWARDS_REF_LIST_PROPERTY = "intakeStewardsList";
  private static final String DP_PRIORITY_ENUM_PROPERTY = "intakePriorityEnum";
  private static final String DP_COST_INTEGER_PROPERTY = "intakeCostInteger";
  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private static Glossary sharedGlossary;

  @BeforeAll
  static void setupCustomProperties() throws Exception {
    ensureStringCustomProperty("dataProduct", RISK_PROPERTY);
    ensureStringCustomProperty("domain", DOMAIN_OWNER_PROPERTY);
    ensureStringCustomProperty("domain", DOMAIN_AUDIENCE_PROPERTY);
    ensureStringCustomProperty("domain", DOMAIN_SOURCE_PROPERTY);
    ensureStringCustomProperty("glossaryTerm", GLOSSARY_TERM_STEWARD_PROPERTY);
    ensureStringCustomProperty("glossaryTerm", GLOSSARY_TERM_AUDIENCE_PROPERTY);
    ensureStringCustomProperty("glossaryTerm", GLOSSARY_TERM_SOURCE_PROPERTY);
    ensureEntityReferenceCustomProperty("dataProduct", DP_STEWARD_REF_PROPERTY, "user");
    ensureEntityReferenceListCustomProperty("dataProduct", DP_STEWARDS_REF_LIST_PROPERTY, "user");
    ensureEnumCustomProperty(
        "dataProduct", DP_PRIORITY_ENUM_PROPERTY, List.of("critical", "high", "medium", "low"));
    ensureIntegerCustomProperty("dataProduct", DP_COST_INTEGER_PROPERTY);
    sharedGlossary = ensureGlossary("intake-form-it-glossary");
  }

  /**
   * Defensive cleanup: tests in this suite wrap intake-form creation in try/finally, but if a
   * test fails before the finally runs (timeout, assertion in setup) the form would leak and —
   * because intake forms apply server-wide to all entities of their target type — poison
   * unrelated tests that create DataProduct/Domain/GlossaryTerm entities. Runs both before AND
   * after every test for maximum safety: {@code @BeforeEach} catches any forms a prior crashed
   * test left behind; {@code @AfterEach} does the normal post-test cleanup.
   *
   * <p>Uses the paginated list endpoint (not {@code /entityType/…}) so disabled forms are also
   * found; {@code findEnabledForEntityType} returns {@code null} for disabled forms and would
   * leave them behind.
   */
  @BeforeEach
  void purgeIntakeFormsBeforeTest() {
    purgeAllIntakeFormsForGovernanceEntities();
  }

  @AfterEach
  void purgeIntakeFormsAfterTest() {
    purgeAllIntakeFormsForGovernanceEntities();
  }

  private static void purgeAllIntakeFormsForGovernanceEntities() {
    try {
      String body =
          SdkClients.adminClient()
              .getHttpClient()
              .executeForString(HttpMethod.GET, INTAKE_FORMS_PATH + "?limit=100&include=all", null);
      ObjectMapper mapper = new ObjectMapper();
      com.fasterxml.jackson.databind.JsonNode root = mapper.readTree(body);
      com.fasterxml.jackson.databind.JsonNode data = root.path("data");
      if (!data.isArray()) {
        return;
      }
      for (com.fasterxml.jackson.databind.JsonNode form : data) {
        String entityType = form.path("entityType").asText();
        if (!GOVERNANCE_ENTITY_TYPES.contains(entityType)) {
          continue;
        }
        String idStr = form.path("id").asText();
        if (idStr.isEmpty()) {
          continue;
        }
        try {
          deleteIntakeForm(UUID.fromString(idStr));
        } catch (Exception ignored) {
          // best-effort — a concurrent test in this class (same thread) would
          // have already deleted it, or the server is shutting down
        }
      }
    } catch (Exception ignored) {
      // list endpoint unavailable or empty — nothing to purge
    }
  }

  private static final List<String> GOVERNANCE_ENTITY_TYPES =
      List.of("dataProduct", "domain", "glossary", "glossaryTerm", "metric");

  @ParameterizedTest
  @EnumSource(
      value = HttpMethod.class,
      names = {"POST", "PUT"})
  void metric_botCreationSkipsIntakeRequirements(HttpMethod method, TestNamespace ns)
      throws Exception {
    final IntakeForm form = metricFormRequiringBusinessName(ns);
    final var request = new CreateMetric().withName(ns.prefix("ingested-" + method));
    try {
      final Metric created =
          SdkClients.ingestionBotClient()
              .getHttpClient()
              .execute(method, "/v1/metrics", request, Metric.class);
      try {
        assertNull(created.getDisplayName());
        assertEquals("ingestion-bot", created.getUpdatedBy());
        assertNotNull(SdkClients.adminClient().metrics().get(created.getId().toString()));
        final var manual = new CreateMetric().withName(ns.prefix("manual-" + method));
        final InvalidRequestException error =
            assertThrows(
                InvalidRequestException.class,
                () ->
                    SdkClients.adminClient()
                        .getHttpClient()
                        .execute(method, "/v1/metrics", manual, Metric.class));
        assertTrue(error.getMessage().contains("Business name"));
      } finally {
        SdkClients.adminClient()
            .metrics()
            .delete(created.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
      }
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void metric_botBulkCreationSkipsIntakeRequirements(TestNamespace ns) throws Exception {
    final IntakeForm form = metricFormRequiringBusinessName(ns);
    final List<CreateMetric> requests =
        List.of(
            new CreateMetric().withName(ns.prefix("bulk-missing-business-name")),
            new CreateMetric()
                .withName(ns.prefix("bulk-with-business-name"))
                .withDisplayName("Revenue"));
    try {
      final var result = SdkClients.ingestionBotClient().metrics().bulkCreateOrUpdate(requests);
      assertEquals(2, result.getNumberOfRowsPassed());
      assertEquals(0, result.getNumberOfRowsFailed());
      for (CreateMetric request : requests) {
        final Metric stored = SdkClients.adminClient().metrics().getByName(request.getName());
        assertEquals("ingestion-bot", stored.getUpdatedBy());
        SdkClients.adminClient()
            .metrics()
            .delete(stored.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
      }
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  private static IntakeForm metricFormRequiringBusinessName(TestNamespace ns) throws Exception {
    return createIntakeForm(
        new CreateIntakeForm()
            .withName(ns.prefix("metric-bot-intake"))
            .withEntityType(TargetEntityType.METRIC)
            .withEnabled(true)
            .withFormFields(
                List.of(
                    new IntakeFormField()
                        .withFieldPath("displayName")
                        .withFieldLabel("Business name")
                        .withFieldKind(IntakeFormField.FieldKind.NATIVE)
                        .withRequired(true))));
  }

  @Test
  void metric_nativeIntakeFieldsEnforcedOnCreationWithoutBlockingUpdates(TestNamespace ns)
      throws Exception {
    Metric legacy =
        SdkClients.adminClient()
            .metrics()
            .create(new CreateMetric().withName(ns.prefix("legacy-metric")));
    IntakeForm form =
        createIntakeForm(
            new CreateIntakeForm()
                .withName(ns.prefix("metric-intake"))
                .withEntityType(TargetEntityType.METRIC)
                .withEnabled(true)
                .withFormFields(
                    List.of(
                        new IntakeFormField()
                            .withFieldPath("displayName")
                            .withFieldLabel("Business name")
                            .withFieldKind(IntakeFormField.FieldKind.NATIVE)
                            .withRequired(true))));
    try {
      assertEquals(form.getId(), getIntakeFormByEntityType("metric").getId());
      for (String missing : new String[] {null, "", "   "}) {
        InvalidRequestException error =
            assertThrows(
                InvalidRequestException.class,
                () ->
                    SdkClients.adminClient()
                        .metrics()
                        .create(
                            new CreateMetric()
                                .withName(ns.prefix("missing-name"))
                                .withDisplayName(missing)));
        assertTrue(error.getMessage().contains("Business name"));
      }
      Metric metric =
          SdkClients.adminClient()
              .metrics()
              .create(
                  new CreateMetric()
                      .withName(ns.prefix("valid-metric"))
                      .withDisplayName("Revenue"));
      assertNotNull(metric.getId());
      assertThrows(
          InvalidRequestException.class,
          () ->
              SdkClients.adminClient()
                  .getHttpClient()
                  .execute(
                      HttpMethod.PUT,
                      "/v1/metrics",
                      new CreateMetric().withName(ns.prefix("missing-upsert-name")),
                      Metric.class));
      Metric updated =
          SdkClients.adminClient()
              .getHttpClient()
              .execute(
                  HttpMethod.PUT,
                  "/v1/metrics",
                  new CreateMetric()
                      .withName(legacy.getName())
                      .withDescription("Existing metric can be edited"),
                  Metric.class);
      assertEquals(legacy.getId(), updated.getId());
      assertEquals("Existing metric can be edited", updated.getDescription());
      GovernanceWorkflowActions.moveToStage("metric", legacy.getId(), EntityStatus.DRAFT);
      Metric transitioned = SdkClients.adminClient().metrics().get(legacy.getId().toString());
      assertEquals("Draft", transitioned.getEntityStatus().value());
      ArrayNode patch = OBJECT_MAPPER.createArrayNode();
      patch.addObject().put("op", "remove").put("path", "/displayName");
      SdkClients.adminClient().metrics().patch(metric.getId(), patch);
      Metric editable = SdkClients.adminClient().metrics().get(metric.getId().toString());
      assertNull(editable.getDisplayName());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void metric_customIntakeFieldsHandleZeroOptionalAndDisableReenable(TestNamespace ns)
      throws Exception {
    String cost = ns.prefix("metricCost").replace("-", "");
    String notes = ns.prefix("metricNotes").replace("-", "");
    ensureIntegerCustomProperty("metric", cost);
    ensureStringCustomProperty("metric", notes);
    IntakeForm form =
        createIntakeForm(
            new CreateIntakeForm()
                .withName(ns.prefix("metric-custom-intake"))
                .withEntityType(TargetEntityType.METRIC)
                .withEnabled(true)
                .withFormFields(
                    List.of(
                        customPropertyFormField(cost, true),
                        customPropertyFormField(notes, false))));
    try {
      assertThrows(
          InvalidRequestException.class,
          () ->
              SdkClients.adminClient()
                  .metrics()
                  .create(new CreateMetric().withName(ns.prefix("missing-cost"))));
      Metric metric =
          SdkClients.adminClient()
              .metrics()
              .create(
                  new CreateMetric()
                      .withName(ns.prefix("zero-cost"))
                      .withExtension(Map.of(cost, 0)));
      assertNotNull(metric.getId());
      form.setEnabled(false);
      putIntakeForm(toCreate(form));
      assertNotNull(
          SdkClients.adminClient()
              .metrics()
              .create(new CreateMetric().withName(ns.prefix("disabled-intake")))
              .getId());
      form.setEnabled(true);
      putIntakeForm(toCreate(form));
      assertThrows(
          InvalidRequestException.class,
          () ->
              SdkClients.adminClient()
                  .metrics()
                  .create(new CreateMetric().withName(ns.prefix("reenabled-intake"))));
    } finally {
      deleteIntakeForm(form.getId());
    }
    assertNotNull(
        SdkClients.adminClient()
            .metrics()
            .create(new CreateMetric().withName(ns.prefix("deleted-intake")))
            .getId());
  }

  // ---------------------------------------------------------------------------
  // CRUD on IntakeForm itself
  // ---------------------------------------------------------------------------

  @Test
  void intakeForm_crud_basicLifecycle(TestNamespace ns) throws Exception {
    CreateIntakeForm create = minimalDataProductForm(ns.prefix("dp-intake"));
    IntakeForm created = createIntakeForm(create);
    try {
      assertNotNull(created.getId());
      assertEquals(TargetEntityType.DATA_PRODUCT, created.getEntityType());
      assertTrue(created.getEnabled());

      IntakeForm byId = getIntakeFormById(created.getId());
      assertEquals(created.getId(), byId.getId());

      IntakeForm byName = getIntakeFormByName(created.getName());
      assertEquals(created.getId(), byName.getId());

      IntakeForm byEntityType = getIntakeFormByEntityType("dataProduct");
      assertEquals(created.getId(), byEntityType.getId());
    } finally {
      deleteIntakeForm(created.getId());
    }
  }

  @Test
  void intakeForm_updatesKeepIncludedAndRequiredStateIndependentForEveryEntityType(TestNamespace ns)
      throws Exception {
    assertSelectionUpdateLifecycle(
        ns.prefix("dp-selection-update"),
        TargetEntityType.DATA_PRODUCT,
        RISK_PROPERTY,
        DP_COST_INTEGER_PROPERTY,
        DP_PRIORITY_ENUM_PROPERTY);
    assertSelectionUpdateLifecycle(
        ns.prefix("domain-selection-update"),
        TargetEntityType.DOMAIN,
        DOMAIN_OWNER_PROPERTY,
        DOMAIN_AUDIENCE_PROPERTY,
        DOMAIN_SOURCE_PROPERTY);
    assertSelectionUpdateLifecycle(
        ns.prefix("glossary-selection-update"),
        TargetEntityType.GLOSSARY_TERM,
        GLOSSARY_TERM_STEWARD_PROPERTY,
        GLOSSARY_TERM_AUDIENCE_PROPERTY,
        GLOSSARY_TERM_SOURCE_PROPERTY);
  }

  @Test
  void intakeForm_hardDeletePreservesCustomPropertyDefinitions() throws Exception {
    IntakeForm dataProductForm =
        createIntakeForm(
            customPropertyForm(
                "dataProduct",
                TargetEntityType.DATA_PRODUCT,
                customPropertyFormField(RISK_PROPERTY, false)));
    IntakeForm domainForm =
        createIntakeForm(
            customPropertyForm(
                "domain",
                TargetEntityType.DOMAIN,
                customPropertyFormField(DOMAIN_OWNER_PROPERTY, false)));
    IntakeForm glossaryTermForm =
        createIntakeForm(
            customPropertyForm(
                "glossaryTerm",
                TargetEntityType.GLOSSARY_TERM,
                customPropertyFormField(GLOSSARY_TERM_STEWARD_PROPERTY, false)));

    deleteIntakeForm(dataProductForm.getId());
    deleteIntakeForm(domainForm.getId());
    deleteIntakeForm(glossaryTermForm.getId());

    assertCustomPropertyExists("dataProduct", RISK_PROPERTY);
    assertCustomPropertyExists("domain", DOMAIN_OWNER_PROPERTY);
    assertCustomPropertyExists("glossaryTerm", GLOSSARY_TERM_STEWARD_PROPERTY);
  }

  @Test
  void intakeForm_create_rejectsDuplicateEntityType(TestNamespace ns) throws Exception {
    IntakeForm first = createIntakeForm(minimalDataProductForm(ns.prefix("dp-intake-a")));
    try {
      InvalidRequestException ex =
          assertThrows(
              InvalidRequestException.class,
              () -> createIntakeForm(minimalDataProductForm(ns.prefix("dp-intake-b"))));
      assertEquals(400, ex.getStatusCode());
      assertTrue(ex.getMessage().toLowerCase().contains("already exists"));
    } finally {
      deleteIntakeForm(first.getId());
    }
  }

  @Test
  void intakeForm_onePerEntityType_enforcedViaPOSTAndPUT(TestNamespace ns) throws Exception {
    // First: POST creates successfully
    IntakeForm first = createIntakeForm(minimalDataProductForm(ns.prefix("dp-one-a")));
    try {
      // Second POST with a different name but same entityType → rejected
      InvalidRequestException postEx =
          assertThrows(
              InvalidRequestException.class,
              () -> createIntakeForm(minimalDataProductForm(ns.prefix("dp-one-b"))));
      assertEquals(400, postEx.getStatusCode());
      assertTrue(postEx.getMessage().toLowerCase().contains("already exists"));

      // PUT with a DIFFERENT name but the same entityType must also be rejected —
      // createOrUpdate cannot be used to sneak in a second form.
      InvalidRequestException putEx =
          assertThrows(
              InvalidRequestException.class,
              () ->
                  SdkClients.adminClient()
                      .getHttpClient()
                      .execute(
                          HttpMethod.PUT,
                          INTAKE_FORMS_PATH,
                          minimalDataProductForm(ns.prefix("dp-one-c")),
                          IntakeForm.class));
      assertTrue(putEx.getMessage().toLowerCase().contains("already exists"));

      // PUT with the SAME name + entityType as the existing form updates in place → OK
      CreateIntakeForm updateRequest = toCreate(first);
      updateRequest.setDescription("Updated description via PUT");
      IntakeForm updated = putIntakeForm(updateRequest);
      assertEquals(first.getId(), updated.getId());
      assertEquals("Updated description via PUT", updated.getDescription());
    } finally {
      deleteIntakeForm(first.getId());
    }
  }

  @Test
  void intakeForm_differentEntityTypes_canCoexist(TestNamespace ns) throws Exception {
    IntakeForm dpForm = createIntakeForm(minimalDataProductForm(ns.prefix("dp-coexist")));
    IntakeForm domainForm =
        createIntakeForm(
            new CreateIntakeForm()
                .withName(ns.prefix("dom-coexist"))
                .withEntityType(TargetEntityType.DOMAIN)
                .withEnabled(Boolean.TRUE)
                .withRequiredFields(List.of()));
    IntakeForm gtForm =
        createIntakeForm(
            new CreateIntakeForm()
                .withName(ns.prefix("gt-coexist"))
                .withEntityType(TargetEntityType.GLOSSARY_TERM)
                .withEnabled(Boolean.TRUE)
                .withRequiredFields(List.of()));
    try {
      assertNotNull(dpForm.getId());
      assertNotNull(domainForm.getId());
      assertNotNull(gtForm.getId());
      // Each entity type is independently configured
      assertEquals(TargetEntityType.DATA_PRODUCT, dpForm.getEntityType());
      assertEquals(TargetEntityType.DOMAIN, domainForm.getEntityType());
      assertEquals(TargetEntityType.GLOSSARY_TERM, gtForm.getEntityType());
    } finally {
      deleteIntakeForm(dpForm.getId());
      deleteIntakeForm(domainForm.getId());
      deleteIntakeForm(gtForm.getId());
    }
  }

  @Test
  void intakeForm_nonAdmin_cannotCreate(TestNamespace ns) {
    CreateIntakeForm create = minimalDataProductForm(ns.prefix("non-admin-create"));
    Exception ex =
        assertThrows(
            Exception.class,
            () ->
                SdkClients.testUserClient()
                    .getHttpClient()
                    .execute(HttpMethod.POST, INTAKE_FORMS_PATH, create, IntakeForm.class));
    String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase();
    assertTrue(
        msg.contains("admin") || msg.contains("forbidden") || msg.contains("403"),
        "Expected admin-only / 403 error but got: " + ex.getMessage());
  }

  @Test
  void intakeForm_nonAdmin_canRead(TestNamespace ns) throws Exception {
    // Admin creates the form
    IntakeForm form = createIntakeForm(minimalDataProductForm(ns.prefix("non-admin-read")));
    try {
      // Non-admin can list/get it
      IntakeForm fetched =
          SdkClients.testUserClient()
              .getHttpClient()
              .execute(
                  HttpMethod.GET, INTAKE_FORMS_PATH + "/" + form.getId(), null, IntakeForm.class);
      assertEquals(form.getId(), fetched.getId());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void intakeForm_nonAdmin_cannotDelete(TestNamespace ns) throws Exception {
    IntakeForm form = createIntakeForm(minimalDataProductForm(ns.prefix("non-admin-delete")));
    try {
      Exception ex =
          assertThrows(
              Exception.class,
              () ->
                  SdkClients.testUserClient()
                      .getHttpClient()
                      .execute(
                          HttpMethod.DELETE,
                          INTAKE_FORMS_PATH + "/" + form.getId() + "?hardDelete=true",
                          null,
                          Void.class));
      String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase();
      assertTrue(
          msg.contains("admin") || msg.contains("forbidden") || msg.contains("403"),
          "Expected admin-only / 403 error but got: " + ex.getMessage());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void intakeForm_getByEntityType_viewDeniedUserGets403(TestNamespace ns) throws Exception {
    IntakeForm form = createIntakeForm(minimalDataProductForm(ns.prefix("view-denied-by-type")));
    try {
      OpenMetadataClient denied =
          DenyPolicyPrincipals.clientDenied(
              ns.shortPrefix("intake_view_denied"),
              INTAKE_FORM_ENTITY_TYPE,
              MetadataOperation.VIEW_BASIC);
      String byType = INTAKE_FORMS_PATH + "/entityType/" + TargetEntityType.DATA_PRODUCT.value();

      assertHttpStatusFor(denied, 403, HttpMethod.GET, byType, null);
      IntakeForm visible =
          SdkClients.testUserClient()
              .getHttpClient()
              .execute(HttpMethod.GET, byType, null, IntakeForm.class);
      assertEquals(form.getId(), visible.getId());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void intakeForm_getByEntityType_returns404WhenNoFormConfigured() {
    // No IntakeForm configured for glossaryTerm by default in a clean test
    Exception ex = assertThrows(Exception.class, () -> getIntakeFormByEntityType("glossaryTerm"));
    String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase();
    assertTrue(
        msg.contains("404") || msg.contains("not found") || msg.contains("no enabled intakeform"),
        "Expected 404-like error but got: " + ex.getMessage());
  }

  // ---------------------------------------------------------------------------
  // DataProduct — Layer 2 enforcement
  // ---------------------------------------------------------------------------

  @Test
  void dataProduct_create_succeedsWhenNoIntakeFormConfigured(TestNamespace ns) {
    Domain domain = createDomain(ns);
    CreateDataProduct req = minimalDataProductRequest(ns, domain, "no-intake");

    DataProduct created = SdkClients.adminClient().dataProducts().create(req);
    assertNotNull(created.getId());
  }

  @Test
  void dataProduct_create_rejectedWhenIntakeFormRequiresNativeFieldAndMissing(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-req-type"),
                "dataProductType",
                "Data Product Type",
                FieldKind.NATIVE));
    try {
      CreateDataProduct req = minimalDataProductRequest(ns, domain, "missing-type");

      InvalidRequestException ex =
          assertThrows(
              InvalidRequestException.class,
              () -> SdkClients.adminClient().dataProducts().create(req));
      assertEquals(400, ex.getStatusCode());
      assertTrue(ex.getMessage().contains("intake form"));
      assertTrue(ex.getMessage().contains("Data Product Type"));
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void dataProduct_create_succeedsWhenAllIntakeFormRequiredFieldsSet(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-req-type-ok"),
                "dataProductType",
                "Data Product Type",
                FieldKind.NATIVE));
    try {
      CreateDataProduct req =
          minimalDataProductRequest(ns, domain, "with-type")
              .withDataProductType(DataProductType.DATASET);

      DataProduct created = SdkClients.adminClient().dataProducts().create(req);
      assertNotNull(created.getId());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void dataProduct_create_passesWhenIntakeFormIsDisabled(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns);
    CreateIntakeForm req =
        dataProductFormRequiring(
                ns.prefix("intake-disabled"), "dataProductType", "Type", FieldKind.NATIVE)
            .withEnabled(Boolean.FALSE);
    IntakeForm form = createIntakeForm(req);
    try {
      CreateDataProduct dpReq = minimalDataProductRequest(ns, domain, "disabled-form");

      DataProduct created = SdkClients.adminClient().dataProducts().create(dpReq);
      assertNotNull(created.getId());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void dataProduct_create_startsFailingAfterIntakeFormToggledOn(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns);
    CreateIntakeForm req =
        dataProductFormRequiring(
                ns.prefix("intake-toggle"), "dataProductType", "Type", FieldKind.NATIVE)
            .withEnabled(Boolean.FALSE);
    IntakeForm form = createIntakeForm(req);
    try {
      // disabled → pass
      assertNotNull(
          SdkClients.adminClient()
              .dataProducts()
              .create(minimalDataProductRequest(ns, domain, "toggle-off-pass")));

      // enable
      form.setEnabled(Boolean.TRUE);
      putIntakeForm(toCreate(form));

      // enabled + missing required → 400
      CreateDataProduct dpReq = minimalDataProductRequest(ns, domain, "toggle-on-fail");
      InvalidRequestException ex =
          assertThrows(
              InvalidRequestException.class,
              () -> SdkClients.adminClient().dataProducts().create(dpReq));
      assertEquals(400, ex.getStatusCode());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  /**
   * The settings pages switch a form off with a PATCH of `/enabled` alone, so its fields must
   * survive and enforcement must stop.
   */
  @Test
  void intakeForm_patchEnabledOff_keepsFieldsAndStopsEnforcement(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-patch-off"), "dataProductType", "Type", FieldKind.NATIVE));
    try {
      patchEntity(
          INTAKE_FORMS_PATH + "/" + form.getId(),
          "[{\"op\":\"replace\",\"path\":\"/enabled\",\"value\":false}]");

      IntakeForm patched = getIntakeFormById(form.getId());
      assertFalse(patched.getEnabled());
      assertEquals(
          List.of("dataProductType"),
          patched.getRequiredFields().stream().map(IntakeFormRequiredField::getFieldPath).toList());
      assertNotNull(
          SdkClients.adminClient()
              .dataProducts()
              .create(minimalDataProductRequest(ns, domain, "patched-off"))
              .getId());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void dataProduct_create_startsPassingAfterRequiredFieldRemovedFromIntakeForm(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-remove"), "dataProductType", "Type", FieldKind.NATIVE));
    try {
      // enforced → 400
      CreateDataProduct blocked = minimalDataProductRequest(ns, domain, "remove-before");
      assertThrows(
          InvalidRequestException.class,
          () -> SdkClients.adminClient().dataProducts().create(blocked));

      // drop the required field
      form.setFormFields(List.of());
      form.setRequiredFields(List.of());
      putIntakeForm(toCreate(form));

      // unblocked → 200
      CreateDataProduct unblocked = minimalDataProductRequest(ns, domain, "remove-after");
      assertNotNull(SdkClients.adminClient().dataProducts().create(unblocked));
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void dataProduct_create_rejectedWhenCustomPropertyIsRequiredAndMissing(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-custom"),
                "extension." + RISK_PROPERTY,
                "Risk Assessment",
                FieldKind.CUSTOM_PROPERTY));
    try {
      CreateDataProduct req = minimalDataProductRequest(ns, domain, "missing-custom");

      InvalidRequestException ex =
          assertThrows(
              InvalidRequestException.class,
              () -> SdkClients.adminClient().dataProducts().create(req));
      assertEquals(400, ex.getStatusCode());
      assertTrue(ex.getMessage().contains("Risk Assessment"));
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void dataProduct_create_includesOptionalCustomPropertyWithoutEnforcingIt(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    CreateIntakeForm request =
        new CreateIntakeForm()
            .withName(ns.prefix("intake-optional-property"))
            .withEntityType(TargetEntityType.DATA_PRODUCT)
            .withEnabled(Boolean.TRUE)
            .withFormFields(
                List.of(
                    new IntakeFormField()
                        .withFieldPath("extension." + RISK_PROPERTY)
                        .withFieldLabel("Risk Assessment")
                        .withFieldKind(IntakeFormField.FieldKind.CUSTOM_PROPERTY)
                        .withRequired(false),
                    new IntakeFormField()
                        .withFieldPath("dataProductType")
                        .withFieldLabel("Data Product Type")
                        .withFieldKind(IntakeFormField.FieldKind.NATIVE)
                        .withRequired(true)));
    IntakeForm form = createIntakeForm(request);
    try {
      assertEquals(2, form.getFormFields().size());
      assertEquals(1, form.getRequiredFields().size());

      DataProduct created =
          SdkClients.adminClient()
              .dataProducts()
              .create(
                  minimalDataProductRequest(ns, domain, "optional-property")
                      .withDataProductType(DataProductType.DATASET));
      assertNotNull(created.getId());

      assertThrows(
          InvalidRequestException.class,
          () ->
              SdkClients.adminClient()
                  .dataProducts()
                  .create(minimalDataProductRequest(ns, domain, "missing-required-type")));
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void dataProduct_create_succeedsWhenCustomPropertyIsRequiredAndSet(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-custom-ok"),
                "extension." + RISK_PROPERTY,
                "Risk Assessment",
                FieldKind.CUSTOM_PROPERTY));
    try {
      Map<String, Object> ext = new LinkedHashMap<>();
      ext.put(RISK_PROPERTY, "Low");
      CreateDataProduct req =
          minimalDataProductRequest(ns, domain, "with-custom").withExtension(ext);

      DataProduct created = SdkClients.adminClient().dataProducts().create(req);
      assertNotNull(created.getId());
      assertNotNull(created.getExtension());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void dataProduct_update_notBlockedByFieldMissingBeforeFormWasEnabled(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    DataProduct dp =
        SdkClients.adminClient()
            .dataProducts()
            .create(minimalDataProductRequest(ns, domain, "update-flow"));

    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-update-req"),
                "dataProductType",
                "Data Product Type",
                FieldKind.NATIVE));
    try {
      dp.setDescription("Updated description without type");
      DataProduct updated =
          SdkClients.adminClient().dataProducts().update(dp.getId().toString(), dp);
      assertEquals("Updated description without type", updated.getDescription());

      updated.setDataProductType(DataProductType.DATASET);
      updated = SdkClients.adminClient().dataProducts().update(dp.getId().toString(), updated);
      assertEquals(DataProductType.DATASET, updated.getDataProductType());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  /** Issue #35382: the UI saves one custom property per PATCH. */
  @Test
  void dataProduct_PATCH_fillsRequiredCustomPropertiesOneAtATime(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    DataProduct dp =
        SdkClients.adminClient()
            .dataProducts()
            .create(minimalDataProductRequest(ns, domain, "dp-patch-one-by-one"));

    IntakeForm form =
        createIntakeForm(
            customPropertyForm(
                ns.prefix("intake-patch-one-by-one"),
                TargetEntityType.DATA_PRODUCT,
                customPropertyFormField(RISK_PROPERTY, true),
                customPropertyFormField(DP_COST_INTEGER_PROPERTY, true)));
    try {
      String path = "/v1/dataProducts/" + dp.getId();
      patchEntity(
          path,
          "[{\"op\":\"add\",\"path\":\"/extension\",\"value\":{\""
              + RISK_PROPERTY
              + "\":\"low\"}}]");
      patchEntity(
          path,
          "[{\"op\":\"add\",\"path\":\"/extension/"
              + DP_COST_INTEGER_PROPERTY
              + "\",\"value\":42}]");

      DataProduct reloaded =
          SdkClients.adminClient().dataProducts().get(dp.getId().toString(), "extension");
      Map<?, ?> extension = (Map<?, ?>) reloaded.getExtension();
      assertEquals("low", extension.get(RISK_PROPERTY));
      assertEquals(42, ((Number) extension.get(DP_COST_INTEGER_PROPERTY)).intValue());

      Exception ex =
          assertThrows(
              Exception.class,
              () ->
                  patchEntity(
                      path, "[{\"op\":\"remove\",\"path\":\"/extension/" + RISK_PROPERTY + "\"}]"));
      assertTrue(
          ex.getMessage().contains(RISK_PROPERTY),
          "Expected IntakeForm error naming " + RISK_PROPERTY + ", got: " + ex.getMessage());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  /** A PUT update carries a fresh id, so the stored entity is found by its name. */
  @Test
  void dataProduct_PUT_updateNotBlockedByFieldMissingBeforeFormWasEnabled(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    CreateDataProduct request = minimalDataProductRequest(ns, domain, "put-update");
    DataProduct dp = SdkClients.adminClient().dataProducts().create(request);

    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-put-update"),
                "dataProductType",
                "Data Product Type",
                FieldKind.NATIVE));
    try {
      DataProduct updated =
          SdkClients.adminClient()
              .getHttpClient()
              .execute(
                  HttpMethod.PUT,
                  "/v1/dataProducts",
                  request.withDescription("Updated through PUT without type"),
                  DataProduct.class);
      assertEquals(dp.getId(), updated.getId());
      assertEquals("Updated through PUT without type", updated.getDescription());

      CreateDataProduct newProduct = minimalDataProductRequest(ns, domain, "put-create");
      Exception ex =
          assertThrows(
              Exception.class,
              () ->
                  SdkClients.adminClient()
                      .getHttpClient()
                      .execute(HttpMethod.PUT, "/v1/dataProducts", newProduct, DataProduct.class));
      assertTrue(
          ex.getMessage().contains("Data Product Type"),
          "A PUT that creates must stay strict, got: " + ex.getMessage());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  /** A glossary term's fully qualified name is only built in prepare, before validation. */
  @Test
  void glossaryTerm_PUT_updateNotBlockedByFieldMissingBeforeFormWasEnabled(TestNamespace ns)
      throws Exception {
    CreateGlossaryTerm request = minimalGlossaryTermRequest(ns, "gt-put-update");
    GlossaryTerm term = SdkClients.adminClient().glossaryTerms().create(request);

    IntakeForm form =
        createIntakeForm(
            glossaryTermFormRequiring(
                ns.prefix("gt-intake-put-update"),
                "extension." + GLOSSARY_TERM_STEWARD_PROPERTY,
                "Steward",
                FieldKind.CUSTOM_PROPERTY));
    try {
      GlossaryTerm updated =
          SdkClients.adminClient()
              .getHttpClient()
              .execute(
                  HttpMethod.PUT,
                  "/v1/glossaryTerms",
                  request.withDescription("Updated through PUT without steward"),
                  GlossaryTerm.class);
      assertEquals(term.getId(), updated.getId());
      assertEquals("Updated through PUT without steward", updated.getDescription());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  // ---------------------------------------------------------------------------
  // Layering: schema-required still enforced independently
  // ---------------------------------------------------------------------------

  @Test
  void dataProduct_create_rejectsMissingSchemaRequiredFieldWhenNoIntakeForm(TestNamespace ns) {
    Domain domain = createDomain(ns);
    CreateDataProduct req =
        new CreateDataProduct()
            .withName(ns.prefix("no-desc"))
            .withDomains(List.of(domain.getFullyQualifiedName()));
    // description is schema-required (required at both the request DTO layer and inside prepare)

    assertThrows(Exception.class, () -> SdkClients.adminClient().dataProducts().create(req));
  }

  // ---------------------------------------------------------------------------
  // Domain — same matrix, minimal coverage
  // ---------------------------------------------------------------------------

  @Test
  void domain_create_rejectedWhenIntakeFormRequiresCustomProperty(TestNamespace ns)
      throws Exception {
    IntakeForm form =
        createIntakeForm(
            domainFormRequiring(
                ns.prefix("dom-intake"),
                "extension." + DOMAIN_OWNER_PROPERTY,
                "Owner Custom Field",
                FieldKind.CUSTOM_PROPERTY));
    try {
      CreateDomain req =
          new CreateDomain()
              .withName(ns.prefix("dom-missing-custom"))
              .withDescription("Test domain")
              .withDomainType(DomainType.AGGREGATE);

      InvalidRequestException ex =
          assertThrows(
              InvalidRequestException.class, () -> SdkClients.adminClient().domains().create(req));
      assertEquals(400, ex.getStatusCode());
      assertTrue(ex.getMessage().contains("Owner Custom Field"));
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void domain_create_succeedsWhenAllIntakeFormRequiredFieldsSatisfied(TestNamespace ns)
      throws Exception {
    IntakeForm form =
        createIntakeForm(
            domainFormRequiring(
                ns.prefix("dom-intake-ok"),
                "extension." + DOMAIN_OWNER_PROPERTY,
                "Owner Custom Field",
                FieldKind.CUSTOM_PROPERTY));
    try {
      Map<String, Object> ext = new LinkedHashMap<>();
      ext.put(DOMAIN_OWNER_PROPERTY, "finance-team");
      CreateDomain req =
          new CreateDomain()
              .withName(ns.prefix("dom-with-custom"))
              .withDescription("Test domain")
              .withDomainType(DomainType.AGGREGATE)
              .withExtension(ext);

      Domain created = SdkClients.adminClient().domains().create(req);
      assertNotNull(created.getId());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void domain_create_includesThreeCustomPropertiesAndEnforcesOnlyRequiredOne(TestNamespace ns)
      throws Exception {
    IntakeForm form =
        createIntakeForm(
            customPropertySelectionForm(
                ns.prefix("dom-intake-selection"),
                TargetEntityType.DOMAIN,
                DOMAIN_OWNER_PROPERTY,
                DOMAIN_AUDIENCE_PROPERTY,
                DOMAIN_SOURCE_PROPERTY));
    try {
      assertEquals(3, form.getFormFields().size());
      assertEquals(1, form.getRequiredFields().size());

      Map<String, Object> extension = new LinkedHashMap<>();
      extension.put(DOMAIN_OWNER_PROPERTY, "finance-team");
      Domain created =
          SdkClients.adminClient()
              .domains()
              .create(
                  minimalDomainRequest(ns, "dom-selection-with-required").withExtension(extension));
      assertNotNull(created.getId());
      assertFalse(OBJECT_MAPPER.valueToTree(created.getExtension()).has(DOMAIN_AUDIENCE_PROPERTY));
      assertFalse(OBJECT_MAPPER.valueToTree(created.getExtension()).has(DOMAIN_SOURCE_PROPERTY));

      assertThrows(
          InvalidRequestException.class,
          () ->
              SdkClients.adminClient()
                  .domains()
                  .create(minimalDomainRequest(ns, "dom-selection-missing-required")));
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  // ---------------------------------------------------------------------------
  // GlossaryTerm — POST, PUT, PATCH matrix
  // ---------------------------------------------------------------------------

  @Test
  void glossaryTerm_POST_rejectedWhenIntakeFormRequiresCustomProperty(TestNamespace ns)
      throws Exception {
    IntakeForm form =
        createIntakeForm(
            glossaryTermFormRequiring(
                ns.prefix("gt-intake-missing"),
                "extension." + GLOSSARY_TERM_STEWARD_PROPERTY,
                "Steward",
                FieldKind.CUSTOM_PROPERTY));
    try {
      CreateGlossaryTerm req = minimalGlossaryTermRequest(ns, "gt-missing-custom");

      InvalidRequestException ex =
          assertThrows(
              InvalidRequestException.class,
              () -> SdkClients.adminClient().glossaryTerms().create(req));
      assertEquals(400, ex.getStatusCode());
      assertTrue(
          ex.getMessage().contains("Steward"),
          "Expected IntakeForm error mentioning Steward, got: " + ex.getMessage());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void glossaryTerm_POST_succeedsWhenIntakeFormRequiredCustomPropertySet(TestNamespace ns)
      throws Exception {
    IntakeForm form =
        createIntakeForm(
            glossaryTermFormRequiring(
                ns.prefix("gt-intake-ok"),
                "extension." + GLOSSARY_TERM_STEWARD_PROPERTY,
                "Steward",
                FieldKind.CUSTOM_PROPERTY));
    try {
      Map<String, Object> ext = new LinkedHashMap<>();
      ext.put(GLOSSARY_TERM_STEWARD_PROPERTY, "data-stewards@example.com");
      CreateGlossaryTerm req = minimalGlossaryTermRequest(ns, "gt-with-custom").withExtension(ext);

      GlossaryTerm created = SdkClients.adminClient().glossaryTerms().create(req);
      assertNotNull(created.getId());
      assertNotNull(created.getExtension());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void glossaryTerm_create_includesThreeCustomPropertiesAndEnforcesOnlyRequiredOne(TestNamespace ns)
      throws Exception {
    IntakeForm form =
        createIntakeForm(
            customPropertySelectionForm(
                ns.prefix("gt-intake-selection"),
                TargetEntityType.GLOSSARY_TERM,
                GLOSSARY_TERM_STEWARD_PROPERTY,
                GLOSSARY_TERM_AUDIENCE_PROPERTY,
                GLOSSARY_TERM_SOURCE_PROPERTY));
    try {
      assertEquals(3, form.getFormFields().size());
      assertEquals(1, form.getRequiredFields().size());

      Map<String, Object> extension = new LinkedHashMap<>();
      extension.put(GLOSSARY_TERM_STEWARD_PROPERTY, "data-stewards@example.com");
      GlossaryTerm created =
          SdkClients.adminClient()
              .glossaryTerms()
              .create(
                  minimalGlossaryTermRequest(ns, "gt-selection-with-required")
                      .withExtension(extension));
      assertNotNull(created.getId());
      assertFalse(
          OBJECT_MAPPER.valueToTree(created.getExtension()).has(GLOSSARY_TERM_AUDIENCE_PROPERTY));
      assertFalse(
          OBJECT_MAPPER.valueToTree(created.getExtension()).has(GLOSSARY_TERM_SOURCE_PROPERTY));

      assertThrows(
          InvalidRequestException.class,
          () ->
              SdkClients.adminClient()
                  .glossaryTerms()
                  .create(minimalGlossaryTermRequest(ns, "gt-selection-missing-required")));
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void glossaryTerm_POST_succeedsWhenNoIntakeForm(TestNamespace ns) {
    CreateGlossaryTerm req = minimalGlossaryTermRequest(ns, "gt-no-intake");

    GlossaryTerm created = SdkClients.adminClient().glossaryTerms().create(req);
    assertNotNull(created.getId());
  }

  @Test
  void glossaryTerm_PUT_rejectedWhenIntakeFormRequiresCustomProperty(TestNamespace ns)
      throws Exception {
    IntakeForm form =
        createIntakeForm(
            glossaryTermFormRequiring(
                ns.prefix("gt-intake-put"),
                "extension." + GLOSSARY_TERM_STEWARD_PROPERTY,
                "Steward",
                FieldKind.CUSTOM_PROPERTY));
    try {
      CreateGlossaryTerm req = minimalGlossaryTermRequest(ns, "gt-put-missing");

      Exception ex =
          assertThrows(
              Exception.class,
              () ->
                  SdkClients.adminClient()
                      .getHttpClient()
                      .execute(HttpMethod.PUT, "/v1/glossaryTerms", req, GlossaryTerm.class));
      assertTrue(
          ex.getMessage().contains("Steward"),
          "Expected IntakeForm error mentioning Steward, got: " + ex.getMessage());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void glossaryTerm_PUT_succeedsWhenIntakeFormSatisfied(TestNamespace ns) throws Exception {
    IntakeForm form =
        createIntakeForm(
            glossaryTermFormRequiring(
                ns.prefix("gt-intake-put-ok"),
                "extension." + GLOSSARY_TERM_STEWARD_PROPERTY,
                "Steward",
                FieldKind.CUSTOM_PROPERTY));
    try {
      Map<String, Object> ext = new LinkedHashMap<>();
      ext.put(GLOSSARY_TERM_STEWARD_PROPERTY, "stewards@example.com");
      CreateGlossaryTerm req = minimalGlossaryTermRequest(ns, "gt-put-ok").withExtension(ext);

      GlossaryTerm upserted =
          SdkClients.adminClient()
              .getHttpClient()
              .execute(HttpMethod.PUT, "/v1/glossaryTerms", req, GlossaryTerm.class);
      assertNotNull(upserted.getId());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void glossaryTerm_PATCH_rejectedWhenClearsRequiredCustomProperty(TestNamespace ns)
      throws Exception {
    // Create term WITH the custom property before any IntakeForm exists
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(GLOSSARY_TERM_STEWARD_PROPERTY, "initial@example.com");
    GlossaryTerm term =
        SdkClients.adminClient()
            .glossaryTerms()
            .create(minimalGlossaryTermRequest(ns, "gt-patch-clear").withExtension(ext));

    IntakeForm form =
        createIntakeForm(
            glossaryTermFormRequiring(
                ns.prefix("gt-intake-patch"),
                "extension." + GLOSSARY_TERM_STEWARD_PROPERTY,
                "Steward",
                FieldKind.CUSTOM_PROPERTY));
    try {
      // PATCH that clears the required extension property should be rejected
      ArrayNode patch = OBJECT_MAPPER.createArrayNode();
      ObjectNode op = patch.addObject();
      op.put("op", "remove");
      op.put("path", "/extension/" + GLOSSARY_TERM_STEWARD_PROPERTY);

      Exception ex =
          assertThrows(
              Exception.class,
              () -> patchEntity("/v1/glossaryTerms/" + term.getId(), patch.toString()));
      assertTrue(
          ex.getMessage().contains("Steward"),
          "Expected IntakeForm error, got: " + ex.getMessage());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void glossaryTerm_PATCH_succeedsWhenRequiredFieldPreserved(TestNamespace ns) throws Exception {
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(GLOSSARY_TERM_STEWARD_PROPERTY, "keep@example.com");
    GlossaryTerm term =
        SdkClients.adminClient()
            .glossaryTerms()
            .create(minimalGlossaryTermRequest(ns, "gt-patch-keep").withExtension(ext));

    IntakeForm form =
        createIntakeForm(
            glossaryTermFormRequiring(
                ns.prefix("gt-intake-patch-keep"),
                "extension." + GLOSSARY_TERM_STEWARD_PROPERTY,
                "Steward",
                FieldKind.CUSTOM_PROPERTY));
    try {
      // PATCH that only changes description — required field remains set
      ArrayNode patch = OBJECT_MAPPER.createArrayNode();
      ObjectNode op = patch.addObject();
      op.put("op", "replace");
      op.put("path", "/description");
      op.put("value", "Updated description with required field intact");

      patchEntity("/v1/glossaryTerms/" + term.getId(), patch.toString());

      GlossaryTerm reloaded = SdkClients.adminClient().glossaryTerms().get(term.getId().toString());
      assertEquals("Updated description with required field intact", reloaded.getDescription());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  // ---------------------------------------------------------------------------
  // DataProduct — PATCH enforcement
  // ---------------------------------------------------------------------------

  @Test
  void dataProduct_PATCH_rejectedWhenClearsRequiredField(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns);
    // Create DP with the field set, BEFORE any IntakeForm exists
    DataProduct dp =
        SdkClients.adminClient()
            .dataProducts()
            .create(
                minimalDataProductRequest(ns, domain, "dp-patch-clear")
                    .withDataProductType(DataProductType.DATASET));

    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-patch-dp"),
                "dataProductType",
                "Data Product Type",
                FieldKind.NATIVE));
    try {
      // PATCH that removes dataProductType should be rejected
      ArrayNode patch = OBJECT_MAPPER.createArrayNode();
      ObjectNode op = patch.addObject();
      op.put("op", "remove");
      op.put("path", "/dataProductType");

      Exception ex =
          assertThrows(
              Exception.class,
              () -> patchEntity("/v1/dataProducts/" + dp.getId(), patch.toString()));
      assertTrue(
          ex.getMessage().contains("Data Product Type"),
          "Expected IntakeForm error, got: " + ex.getMessage());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void dataProduct_PATCH_succeedsWhenRequiredFieldStillSet(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns);
    DataProduct dp =
        SdkClients.adminClient()
            .dataProducts()
            .create(
                minimalDataProductRequest(ns, domain, "dp-patch-keep")
                    .withDataProductType(DataProductType.DATASET));

    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-patch-dp-keep"),
                "dataProductType",
                "Data Product Type",
                FieldKind.NATIVE));
    try {
      ArrayNode patch = OBJECT_MAPPER.createArrayNode();
      ObjectNode op = patch.addObject();
      op.put("op", "replace");
      op.put("path", "/description");
      op.put("value", "Updated description, type preserved");

      patchEntity("/v1/dataProducts/" + dp.getId(), patch.toString());

      DataProduct reloaded = SdkClients.adminClient().dataProducts().get(dp.getId().toString());
      assertEquals("Updated description, type preserved", reloaded.getDescription());
      assertEquals(DataProductType.DATASET, reloaded.getDataProductType());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  // ---------------------------------------------------------------------------
  // Domain — PATCH enforcement
  // ---------------------------------------------------------------------------

  @Test
  void domain_PATCH_rejectedWhenClearsRequiredCustomProperty(TestNamespace ns) throws Exception {
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(DOMAIN_OWNER_PROPERTY, "initial-owner");
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("dom-patch-clear"))
                    .withDescription("Domain for patch test")
                    .withDomainType(DomainType.AGGREGATE)
                    .withExtension(ext));

    IntakeForm form =
        createIntakeForm(
            domainFormRequiring(
                ns.prefix("intake-patch-dom"),
                "extension." + DOMAIN_OWNER_PROPERTY,
                "Owner",
                FieldKind.CUSTOM_PROPERTY));
    try {
      ArrayNode patch = OBJECT_MAPPER.createArrayNode();
      ObjectNode op = patch.addObject();
      op.put("op", "remove");
      op.put("path", "/extension/" + DOMAIN_OWNER_PROPERTY);

      Exception ex =
          assertThrows(
              Exception.class,
              () -> patchEntity("/v1/domains/" + domain.getId(), patch.toString()));
      assertTrue(
          ex.getMessage().contains("Owner"),
          "Expected IntakeForm error mentioning Owner, got: " + ex.getMessage());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void deletingRequiredCustomPropertiesPrunesAllIntakeFormsAndEntitiesContinueWorking(
      TestNamespace ns) throws Exception {
    String dataProductProperty = uniqueCustomPropertyName("intakeDeletedDataProduct");
    String domainProperty = uniqueCustomPropertyName("intakeDeletedDomain");
    String glossaryTermProperty = uniqueCustomPropertyName("intakeDeletedGlossaryTerm");
    String survivingDataProductProperty = uniqueCustomPropertyName("intakeSurvivingDataProduct");
    String survivingDomainProperty = uniqueCustomPropertyName("intakeSurvivingDomain");
    String survivingGlossaryTermProperty = uniqueCustomPropertyName("intakeSurvivingGlossaryTerm");
    ensureStringCustomProperty("dataProduct", dataProductProperty);
    ensureStringCustomProperty("domain", domainProperty);
    ensureStringCustomProperty("glossaryTerm", glossaryTermProperty);
    ensureStringCustomProperty("dataProduct", survivingDataProductProperty);
    ensureStringCustomProperty("domain", survivingDomainProperty);
    ensureStringCustomProperty("glossaryTerm", survivingGlossaryTermProperty);

    Map<String, Object> domainExtension = new LinkedHashMap<>();
    domainExtension.put(domainProperty, "domain-value");
    domainExtension.put(survivingDomainProperty, "surviving-domain-value");
    Domain existingDomain =
        SdkClients.adminClient()
            .domains()
            .create(
                minimalDomainRequest(ns, "domain-before-property-delete")
                    .withExtension(domainExtension));

    Map<String, Object> dataProductExtension = new LinkedHashMap<>();
    dataProductExtension.put(dataProductProperty, "data-product-value");
    dataProductExtension.put(survivingDataProductProperty, "surviving-data-product-value");
    DataProduct existingDataProduct =
        SdkClients.adminClient()
            .dataProducts()
            .create(
                minimalDataProductRequest(ns, existingDomain, "data-product-before-property-delete")
                    .withExtension(dataProductExtension));

    Map<String, Object> glossaryTermExtension = new LinkedHashMap<>();
    glossaryTermExtension.put(glossaryTermProperty, "glossary-term-value");
    glossaryTermExtension.put(survivingGlossaryTermProperty, "surviving-glossary-term-value");
    GlossaryTerm existingGlossaryTerm =
        SdkClients.adminClient()
            .glossaryTerms()
            .create(
                minimalGlossaryTermRequest(ns, "glossary-term-before-property-delete")
                    .withExtension(glossaryTermExtension));

    IntakeForm dataProductForm = null;
    IntakeForm domainForm = null;
    IntakeForm glossaryTermForm = null;
    try {
      dataProductForm =
          createIntakeForm(
              customPropertyForm(
                  ns.prefix("dp-delete-property"),
                  TargetEntityType.DATA_PRODUCT,
                  customPropertyFormField(dataProductProperty, true),
                  customPropertyFormField(survivingDataProductProperty, false)));
      domainForm =
          createIntakeForm(
              customPropertyForm(
                  ns.prefix("domain-delete-property"),
                  TargetEntityType.DOMAIN,
                  customPropertyFormField(domainProperty, true),
                  customPropertyFormField(survivingDomainProperty, false)));
      glossaryTermForm =
          createIntakeForm(
              customPropertyForm(
                  ns.prefix("glossary-delete-property"),
                  TargetEntityType.GLOSSARY_TERM,
                  customPropertyFormField(glossaryTermProperty, true),
                  customPropertyFormField(survivingGlossaryTermProperty, false)));

      long pruneStartTs = System.currentTimeMillis();
      deleteCustomProperty("dataProduct", dataProductProperty);
      deleteCustomProperty("domain", domainProperty);
      deleteCustomProperty("glossaryTerm", glossaryTermProperty);

      assertPruneEmittedChangeEvent(dataProductForm.getId(), pruneStartTs);
      assertDeletedPropertyPruned(
          getIntakeFormById(dataProductForm.getId()),
          dataProductProperty,
          survivingDataProductProperty);
      assertDeletedPropertyPruned(
          getIntakeFormById(domainForm.getId()), domainProperty, survivingDomainProperty);
      assertDeletedPropertyPruned(
          getIntakeFormById(glossaryTermForm.getId()),
          glossaryTermProperty,
          survivingGlossaryTermProperty);

      DataProduct reloadedDataProduct =
          SdkClients.adminClient()
              .dataProducts()
              .get(existingDataProduct.getId().toString(), "extension");
      Domain reloadedDomain =
          SdkClients.adminClient().domains().get(existingDomain.getId().toString(), "extension");
      GlossaryTerm reloadedGlossaryTerm =
          SdkClients.adminClient()
              .glossaryTerms()
              .get(existingGlossaryTerm.getId().toString(), "extension");
      assertDeletedAndSurvivingExtensionValues(
          reloadedDataProduct.getExtension(),
          dataProductProperty,
          survivingDataProductProperty,
          "surviving-data-product-value");
      assertDeletedAndSurvivingExtensionValues(
          reloadedDomain.getExtension(),
          domainProperty,
          survivingDomainProperty,
          "surviving-domain-value");
      assertDeletedAndSurvivingExtensionValues(
          reloadedGlossaryTerm.getExtension(),
          glossaryTermProperty,
          survivingGlossaryTermProperty,
          "surviving-glossary-term-value");

      assertNotNull(
          SdkClients.adminClient()
              .dataProducts()
              .create(
                  minimalDataProductRequest(
                      ns, existingDomain, "data-product-after-property-delete")));
      assertNotNull(
          SdkClients.adminClient()
              .domains()
              .create(minimalDomainRequest(ns, "domain-after-property-delete")));
      assertNotNull(
          SdkClients.adminClient()
              .glossaryTerms()
              .create(minimalGlossaryTermRequest(ns, "glossary-term-after-property-delete")));
    } finally {
      deleteCustomProperty("dataProduct", dataProductProperty);
      deleteCustomProperty("domain", domainProperty);
      deleteCustomProperty("glossaryTerm", glossaryTermProperty);
      deleteCustomProperty("dataProduct", survivingDataProductProperty);
      deleteCustomProperty("domain", survivingDomainProperty);
      deleteCustomProperty("glossaryTerm", survivingGlossaryTermProperty);
      if (dataProductForm != null) {
        deleteIntakeForm(dataProductForm.getId());
      }
      if (domainForm != null) {
        deleteIntakeForm(domainForm.getId());
      }
      if (glossaryTermForm != null) {
        deleteIntakeForm(glossaryTermForm.getId());
      }
    }
  }

  // ---------------------------------------------------------------------------
  // Glossary — native required field
  // ---------------------------------------------------------------------------

  @Test
  void glossary_create_enforcesIntakeFormRequiredNativeField(TestNamespace ns) throws Exception {
    IntakeForm form =
        createIntakeForm(
            new CreateIntakeForm()
                .withName(ns.prefix("glossary-intake"))
                .withEntityType(TargetEntityType.GLOSSARY)
                .withEnabled(Boolean.TRUE)
                .withRequiredFields(
                    List.of(
                        new IntakeFormRequiredField()
                            .withFieldPath("displayName")
                            .withFieldLabel("Business name")
                            .withFieldKind(FieldKind.NATIVE))));
    try {
      CreateGlossary missing =
          new CreateGlossary()
              .withName(ns.prefix("glossary-missing-name"))
              .withDescription("IntakeForm integration test glossary");
      InvalidRequestException ex =
          assertThrows(
              InvalidRequestException.class,
              () -> SdkClients.adminClient().glossaries().create(missing));
      assertEquals(400, ex.getStatusCode());
      assertTrue(
          ex.getMessage().contains("Business name"),
          "Expected IntakeForm error mentioning Business name, got: %s".formatted(ex.getMessage()));

      Glossary created =
          SdkClients.adminClient()
              .glossaries()
              .create(
                  new CreateGlossary()
                      .withName(ns.prefix("glossary-with-name"))
                      .withDisplayName("Reviewed glossary")
                      .withDescription("IntakeForm integration test glossary"));
      assertNotNull(created.getId());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void glossary_update_ignoresIntakeFormAddedAfterCreation(TestNamespace ns) throws Exception {
    Glossary existing =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("glossary-before-intake"))
                    .withDescription("Created before the intake form"));
    IntakeForm form =
        createIntakeForm(
            new CreateIntakeForm()
                .withName(ns.prefix("glossary-intake-later"))
                .withEntityType(TargetEntityType.GLOSSARY)
                .withEnabled(Boolean.TRUE)
                .withRequiredFields(
                    List.of(
                        new IntakeFormRequiredField()
                            .withFieldPath("displayName")
                            .withFieldLabel("Business name")
                            .withFieldKind(FieldKind.NATIVE))));
    try {
      existing.setDescription("Edited after the intake form");
      Glossary updated =
          SdkClients.adminClient().glossaries().update(existing.getId().toString(), existing);
      assertEquals("Edited after the intake form", updated.getDescription());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  // ---------------------------------------------------------------------------
  // IntakeForm lifecycle affects enforcement
  // ---------------------------------------------------------------------------

  @Test
  void intakeForm_deletion_stopsEnforcement(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns);

    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-delete-stop"),
                "dataProductType",
                "Data Product Type",
                FieldKind.NATIVE));

    // Enforcement active → rejected
    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient()
                .dataProducts()
                .create(minimalDataProductRequest(ns, domain, "before-delete")));

    // Delete the form
    deleteIntakeForm(form.getId());

    // Enforcement gone → create without dataProductType should succeed
    DataProduct created =
        SdkClients.adminClient()
            .dataProducts()
            .create(minimalDataProductRequest(ns, domain, "after-delete"));
    assertNotNull(created.getId());
  }

  @Test
  void intakeForm_disableReenable_flipsEnforcementForDomain(TestNamespace ns) throws Exception {
    CreateIntakeForm req =
        domainFormRequiring(
                ns.prefix("dom-intake-flip"),
                "extension." + DOMAIN_OWNER_PROPERTY,
                "Owner",
                FieldKind.CUSTOM_PROPERTY)
            .withEnabled(Boolean.FALSE);
    IntakeForm form = createIntakeForm(req);
    try {
      // Disabled → create without required custom property succeeds
      Domain d1 =
          SdkClients.adminClient()
              .domains()
              .create(
                  new CreateDomain()
                      .withName(ns.prefix("dom-flip-off"))
                      .withDescription("Domain when disabled")
                      .withDomainType(DomainType.AGGREGATE));
      assertNotNull(d1.getId());

      // Enable it
      form.setEnabled(Boolean.TRUE);
      putIntakeForm(toCreate(form));

      // Now missing required custom property is rejected
      assertThrows(
          InvalidRequestException.class,
          () ->
              SdkClients.adminClient()
                  .domains()
                  .create(
                      new CreateDomain()
                          .withName(ns.prefix("dom-flip-on"))
                          .withDescription("Domain when enabled")
                          .withDomainType(DomainType.AGGREGATE)));
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  // ---------------------------------------------------------------------------
  // Entity-reference custom property deep validation
  // ---------------------------------------------------------------------------

  @Test
  void dataProduct_create_rejectsEntityReferenceToNonExistentUser(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-ref-missing"),
                "extension." + DP_STEWARD_REF_PROPERTY,
                "Steward",
                FieldKind.CUSTOM_PROPERTY));
    try {
      Map<String, Object> stewardRef = new LinkedHashMap<>();
      stewardRef.put("id", UUID.randomUUID().toString());
      stewardRef.put("type", "user");
      Map<String, Object> ext = new LinkedHashMap<>();
      ext.put(DP_STEWARD_REF_PROPERTY, stewardRef);
      CreateDataProduct req =
          minimalDataProductRequest(ns, domain, "ref-missing").withExtension(ext);

      InvalidRequestException ex =
          assertThrows(
              InvalidRequestException.class,
              () -> SdkClients.adminClient().dataProducts().create(req));
      assertEquals(400, ex.getStatusCode());
      assertTrue(
          ex.getMessage().toLowerCase().contains("does not exist"),
          "Expected 'does not exist' error, got: " + ex.getMessage());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void dataProduct_create_acceptsEntityReferenceToExistingUser(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns);
    User admin = SdkClients.adminClient().users().getByName("admin");
    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-ref-ok"),
                "extension." + DP_STEWARD_REF_PROPERTY,
                "Steward",
                FieldKind.CUSTOM_PROPERTY));
    try {
      Map<String, Object> stewardRef = new LinkedHashMap<>();
      stewardRef.put("id", admin.getId().toString());
      stewardRef.put("type", "user");
      Map<String, Object> ext = new LinkedHashMap<>();
      ext.put(DP_STEWARD_REF_PROPERTY, stewardRef);
      CreateDataProduct req = minimalDataProductRequest(ns, domain, "ref-ok").withExtension(ext);

      DataProduct created = SdkClients.adminClient().dataProducts().create(req);
      assertNotNull(created.getId());
      assertNotNull(created.getExtension());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  /**
   * The Add Data Product form sends each custom-property type in one shape (dates and times as
   * formatted strings, numbers as JSON numbers, references as objects); the server must take all of
   * them when every one is required.
   */
  @Test
  void dataProduct_create_acceptsEveryCustomPropertyTypeTheFormSends(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    GlossaryTerm term =
        SdkClients.adminClient().glossaryTerms().create(minimalGlossaryTermRequest(ns, "cp-ref"));
    Map<String, Object> termRef = new LinkedHashMap<>();
    termRef.put("id", term.getId().toString());
    termRef.put("type", "glossaryTerm");
    Map<String, Object> link = new LinkedHashMap<>();
    link.put("url", "https://example.com/product");
    link.put("displayText", "Product documentation");

    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(ensureTypedCustomProperty("entityReference", List.of("glossaryTerm")), termRef);
    ext.put(ensureTypedCustomProperty("hyperlink-cp", null), link);
    ext.put(ensureTypedCustomProperty("integer", null), 42);
    ext.put(ensureTypedCustomProperty("number", null), 42.5);
    ext.put(ensureTypedCustomProperty("date-cp", "yyyy-MM-dd"), "2026-01-23");
    ext.put(ensureTypedCustomProperty("dateTime-cp", "yyyy-MM-dd HH:mm:ss"), "2026-01-23 09:30:00");
    ext.put(ensureTypedCustomProperty("time-cp", "HH:mm:ss"), "08:45:00");
    ext.put(ensureTypedCustomProperty("timestamp", null), 1706000000000L);
    ext.put(
        ensureTypedCustomProperty("entityReferenceList", List.of("glossaryTerm")),
        List.of(termRef));

    IntakeForm form =
        createIntakeForm(
            new CreateIntakeForm()
                .withName(ns.prefix("intake-every-type"))
                .withEntityType(TargetEntityType.DATA_PRODUCT)
                .withEnabled(Boolean.TRUE)
                .withFormFields(
                    ext.keySet().stream()
                        .map(name -> customPropertyFormField(name, true))
                        .toList()));
    try {
      DataProduct created =
          SdkClients.adminClient()
              .dataProducts()
              .create(minimalDataProductRequest(ns, domain, "every-type").withExtension(ext));

      Map<String, Object> stored =
          OBJECT_MAPPER.convertValue(created.getExtension(), new TypeReference<>() {});
      assertEquals(ext.keySet(), stored.keySet());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  /** A dataProduct custom property of `typeName`, named after its type, created once. */
  private static String ensureTypedCustomProperty(String typeName, Object config) throws Exception {
    String propertyName = "intakeEvery" + typeName.replace("-cp", "").replace("-", "");
    OpenMetadataClient client = SdkClients.adminClient();
    Type type = getTypeByName(client, "dataProduct");
    if (type.getCustomProperties() != null
        && type.getCustomProperties().stream().anyMatch(cp -> propertyName.equals(cp.getName()))) {
      return propertyName;
    }
    CustomProperty prop = new CustomProperty();
    prop.setName(propertyName);
    prop.setDescription("Custom property registered by IntakeFormResourceIT tests");
    prop.setPropertyType(getTypeByName(client, typeName).getEntityReference());
    if (config != null) {
      CustomPropertyConfig propertyConfig = new CustomPropertyConfig();
      propertyConfig.setConfig(config);
      prop.setCustomPropertyConfig(propertyConfig);
    }
    client
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/metadata/types/" + type.getId(), prop, Type.class);

    return propertyName;
  }

  @Test
  void dataProduct_create_rejectsEntityReferenceMissingIdOrType(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns);
    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-ref-malformed"),
                "extension." + DP_STEWARD_REF_PROPERTY,
                "Steward",
                FieldKind.CUSTOM_PROPERTY));
    try {
      // Missing 'type' key — must reject
      Map<String, Object> stewardRef = new LinkedHashMap<>();
      stewardRef.put("id", UUID.randomUUID().toString());
      Map<String, Object> ext = new LinkedHashMap<>();
      ext.put(DP_STEWARD_REF_PROPERTY, stewardRef);
      CreateDataProduct req =
          minimalDataProductRequest(ns, domain, "ref-malformed").withExtension(ext);

      Exception ex =
          assertThrows(Exception.class, () -> SdkClients.adminClient().dataProducts().create(req));
      assertTrue(
          ex.getMessage().toLowerCase().contains("id")
              || ex.getMessage().toLowerCase().contains("type")
              || ex.getMessage().toLowerCase().contains("required"),
          "Expected malformed-reference error, got: " + ex.getMessage());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void dataProduct_create_rejectsEntityReferenceWithInvalidUuid(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns);
    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-ref-bad-uuid"),
                "extension." + DP_STEWARD_REF_PROPERTY,
                "Steward",
                FieldKind.CUSTOM_PROPERTY));
    try {
      Map<String, Object> stewardRef = new LinkedHashMap<>();
      stewardRef.put("id", "not-a-uuid");
      stewardRef.put("type", "user");
      Map<String, Object> ext = new LinkedHashMap<>();
      ext.put(DP_STEWARD_REF_PROPERTY, stewardRef);
      CreateDataProduct req =
          minimalDataProductRequest(ns, domain, "ref-bad-uuid").withExtension(ext);

      Exception ex =
          assertThrows(Exception.class, () -> SdkClients.adminClient().dataProducts().create(req));
      assertTrue(
          ex.getMessage().toLowerCase().contains("uuid")
              || ex.getMessage().toLowerCase().contains("invalid")
              || ex.getMessage().toLowerCase().contains("not-a-uuid"),
          "Expected invalid-UUID error, got: " + ex.getMessage());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  @Test
  void dataProduct_create_entityReference_acceptsFqnWithoutId(TestNamespace ns) {
    // The EntityReference JSON Schema treats 'id' and 'fullyQualifiedName' as
    // alternative identifiers (both + type is a valid lookup). Clients (incl.
    // ColumnCustomPropertiesIT) rely on passing only {type, fullyQualifiedName}
    // when the caller doesn't know the UUID yet.
    Domain domain = createDomain(ns);
    Map<String, Object> stewardRef = new LinkedHashMap<>();
    stewardRef.put("type", "user");
    stewardRef.put("fullyQualifiedName", "admin");
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(DP_STEWARD_REF_PROPERTY, stewardRef);
    CreateDataProduct req =
        minimalDataProductRequest(ns, domain, "ref-fqn-only").withExtension(ext);

    DataProduct created = SdkClients.adminClient().dataProducts().create(req);
    assertNotNull(created.getId());
    assertNotNull(created.getExtension());
  }

  @Test
  void dataProduct_create_entityReference_rejectsFqnForNonExistentUser(TestNamespace ns) {
    Domain domain = createDomain(ns);
    Map<String, Object> stewardRef = new LinkedHashMap<>();
    stewardRef.put("type", "user");
    stewardRef.put("fullyQualifiedName", "definitely-not-a-real-user-42");
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(DP_STEWARD_REF_PROPERTY, stewardRef);
    CreateDataProduct req =
        minimalDataProductRequest(ns, domain, "ref-fqn-missing").withExtension(ext);

    InvalidRequestException ex =
        assertThrows(
            InvalidRequestException.class,
            () -> SdkClients.adminClient().dataProducts().create(req));
    assertTrue(
        ex.getMessage().toLowerCase().contains("does not exist"),
        "Expected 'does not exist' for FQN-only lookup of a missing user, got: " + ex.getMessage());
  }

  @Test
  void dataProduct_create_entityRefValidatedEvenWhenNotRequiredByIntakeForm(TestNamespace ns) {
    Domain domain = createDomain(ns);
    // No IntakeForm — entity reference resolution happens via the general
    // validateAndTransformExtension path (not just IntakeForm enforcement).
    Map<String, Object> stewardRef = new LinkedHashMap<>();
    stewardRef.put("id", UUID.randomUUID().toString());
    stewardRef.put("type", "user");
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(DP_STEWARD_REF_PROPERTY, stewardRef);
    CreateDataProduct req =
        minimalDataProductRequest(ns, domain, "ref-no-intake").withExtension(ext);

    InvalidRequestException ex =
        assertThrows(
            InvalidRequestException.class,
            () -> SdkClients.adminClient().dataProducts().create(req));
    assertTrue(
        ex.getMessage().toLowerCase().contains("does not exist"),
        "Expected 'does not exist' error, got: " + ex.getMessage());
  }

  // ---------------------------------------------------------------------------
  // Advanced custom property types: entityReferenceList, enum, integer
  // ---------------------------------------------------------------------------

  @Test
  void dataProduct_create_entityReferenceList_acceptsMultipleExistingUsers(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    User admin = SdkClients.adminClient().users().getByName("admin");
    Map<String, Object> userRef = new LinkedHashMap<>();
    userRef.put("id", admin.getId().toString());
    userRef.put("type", "user");
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(DP_STEWARDS_REF_LIST_PROPERTY, List.of(userRef));
    CreateDataProduct req = minimalDataProductRequest(ns, domain, "ref-list-ok").withExtension(ext);

    DataProduct created = SdkClients.adminClient().dataProducts().create(req);
    assertNotNull(created.getId());
    assertNotNull(created.getExtension());
  }

  @Test
  void dataProduct_create_entityReferenceList_rejectsIfAnyEntryMissing(TestNamespace ns) {
    Domain domain = createDomain(ns);
    Map<String, Object> validRef = new LinkedHashMap<>();
    try {
      User admin = SdkClients.adminClient().users().getByName("admin");
      validRef.put("id", admin.getId().toString());
      validRef.put("type", "user");
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
    Map<String, Object> missingRef = new LinkedHashMap<>();
    missingRef.put("id", UUID.randomUUID().toString());
    missingRef.put("type", "user");
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(DP_STEWARDS_REF_LIST_PROPERTY, List.of(validRef, missingRef));
    CreateDataProduct req =
        minimalDataProductRequest(ns, domain, "ref-list-bad").withExtension(ext);

    InvalidRequestException ex =
        assertThrows(
            InvalidRequestException.class,
            () -> SdkClients.adminClient().dataProducts().create(req));
    assertEquals(400, ex.getStatusCode());
    assertTrue(
        ex.getMessage().toLowerCase().contains("does not exist"),
        "Expected 'does not exist', got: " + ex.getMessage());
  }

  @Test
  void dataProduct_create_entityReferenceList_rejectsWhenPassedAsObjectNotArray(TestNamespace ns) {
    Domain domain = createDomain(ns);
    Map<String, Object> userRef = new LinkedHashMap<>();
    userRef.put("id", UUID.randomUUID().toString());
    userRef.put("type", "user");
    Map<String, Object> ext = new LinkedHashMap<>();
    // Wrong shape: single object instead of array
    ext.put(DP_STEWARDS_REF_LIST_PROPERTY, userRef);
    CreateDataProduct req =
        minimalDataProductRequest(ns, domain, "ref-list-shape").withExtension(ext);

    Exception ex =
        assertThrows(Exception.class, () -> SdkClients.adminClient().dataProducts().create(req));
    assertTrue(
        ex.getMessage().toLowerCase().contains("array")
            || ex.getMessage().toLowerCase().contains("invalid")
            || ex.getMessage().toLowerCase().contains("must"),
        "Expected shape error for array-expected property, got: " + ex.getMessage());
  }

  @Test
  void dataProduct_create_entityReferenceList_rejectsWhenElementIsString(TestNamespace ns) {
    // Array containing a primitive string instead of an entity-ref object should fail
    // with a message that points at the element shape, not a generic NPE from reading
    // 'id'/'type' on a non-object.
    Domain domain = createDomain(ns);
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(DP_STEWARDS_REF_LIST_PROPERTY, List.of("not-an-object"));
    CreateDataProduct req =
        minimalDataProductRequest(ns, domain, "ref-list-str-element").withExtension(ext);

    Exception ex =
        assertThrows(Exception.class, () -> SdkClients.adminClient().dataProducts().create(req));
    String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase();
    assertTrue(
        msg.contains("object")
            || msg.contains("'id'")
            || msg.contains("'type'")
            || msg.contains("index"),
        "Expected non-object element error, got: " + ex.getMessage());
  }

  @Test
  void dataProduct_create_entityReferenceList_rejectsWhenElementIsNumber(TestNamespace ns) {
    Domain domain = createDomain(ns);
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(DP_STEWARDS_REF_LIST_PROPERTY, List.of(42));
    CreateDataProduct req =
        minimalDataProductRequest(ns, domain, "ref-list-num-element").withExtension(ext);

    Exception ex =
        assertThrows(Exception.class, () -> SdkClients.adminClient().dataProducts().create(req));
    String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase();
    assertTrue(
        msg.contains("object")
            || msg.contains("'id'")
            || msg.contains("'type'")
            || msg.contains("index"),
        "Expected non-object element error, got: " + ex.getMessage());
  }

  @Test
  void dataProduct_create_enum_acceptsValueFromConfiguredSet(TestNamespace ns) {
    Domain domain = createDomain(ns);
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(DP_PRIORITY_ENUM_PROPERTY, List.of("high"));
    CreateDataProduct req = minimalDataProductRequest(ns, domain, "enum-ok").withExtension(ext);

    DataProduct created = SdkClients.adminClient().dataProducts().create(req);
    assertNotNull(created.getId());
  }

  @Test
  void dataProduct_create_enum_rejectsValueOutsideConfiguredSet(TestNamespace ns) {
    Domain domain = createDomain(ns);
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(DP_PRIORITY_ENUM_PROPERTY, List.of("not-in-the-list"));
    CreateDataProduct req = minimalDataProductRequest(ns, domain, "enum-bad").withExtension(ext);

    Exception ex =
        assertThrows(Exception.class, () -> SdkClients.adminClient().dataProducts().create(req));
    assertTrue(
        ex.getMessage().toLowerCase().contains("enum")
            || ex.getMessage().toLowerCase().contains("invalid")
            || ex.getMessage().toLowerCase().contains("not-in-the-list"),
        "Expected enum-validation error, got: " + ex.getMessage());
  }

  @Test
  void dataProduct_create_integer_acceptsValidInteger(TestNamespace ns) {
    Domain domain = createDomain(ns);
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(DP_COST_INTEGER_PROPERTY, 42);
    CreateDataProduct req = minimalDataProductRequest(ns, domain, "int-ok").withExtension(ext);

    DataProduct created = SdkClients.adminClient().dataProducts().create(req);
    assertNotNull(created.getId());
  }

  @Test
  void dataProduct_create_integer_rejectsNonNumericString(TestNamespace ns) {
    Domain domain = createDomain(ns);
    Map<String, Object> ext = new LinkedHashMap<>();
    ext.put(DP_COST_INTEGER_PROPERTY, "not-a-number");
    CreateDataProduct req = minimalDataProductRequest(ns, domain, "int-bad").withExtension(ext);

    Exception ex =
        assertThrows(Exception.class, () -> SdkClients.adminClient().dataProducts().create(req));
    assertTrue(
        ex.getMessage().toLowerCase().contains("integer")
            || ex.getMessage().toLowerCase().contains("number")
            || ex.getMessage().toLowerCase().contains("invalid"),
        "Expected integer-validation error, got: " + ex.getMessage());
  }

  @Test
  void dataProduct_create_intakeFormRequiredEnum_rejectsWhenMissing(TestNamespace ns)
      throws Exception {
    Domain domain = createDomain(ns);
    IntakeForm form =
        createIntakeForm(
            dataProductFormRequiring(
                ns.prefix("intake-enum-missing"),
                "extension." + DP_PRIORITY_ENUM_PROPERTY,
                "Priority",
                FieldKind.CUSTOM_PROPERTY));
    try {
      CreateDataProduct req = minimalDataProductRequest(ns, domain, "enum-intake-missing");

      InvalidRequestException ex =
          assertThrows(
              InvalidRequestException.class,
              () -> SdkClients.adminClient().dataProducts().create(req));
      assertEquals(400, ex.getStatusCode());
      assertTrue(
          ex.getMessage().contains("Priority"),
          "Expected IntakeForm error mentioning Priority, got: " + ex.getMessage());
    } finally {
      deleteIntakeForm(form.getId());
    }
  }

  // ---------------------------------------------------------------------------
  // Helpers — CustomProperty registration
  // ---------------------------------------------------------------------------

  private static void ensureStringCustomProperty(String entityType, String propertyName)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Type type = getTypeByName(client, entityType);
    if (type.getCustomProperties() != null
        && type.getCustomProperties().stream().anyMatch(cp -> propertyName.equals(cp.getName()))) {
      return;
    }
    Type stringType = getTypeByName(client, "string");
    CustomProperty prop = new CustomProperty();
    prop.setName(propertyName);
    prop.setDescription("Custom property registered by IntakeFormResourceIT tests");
    prop.setPropertyType(stringType.getEntityReference());
    client
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/metadata/types/" + type.getId(), prop, Type.class);
  }

  private static void ensureEntityReferenceCustomProperty(
      String entityType, String propertyName, String... allowedTypes) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Type type = getTypeByName(client, entityType);
    if (type.getCustomProperties() != null
        && type.getCustomProperties().stream().anyMatch(cp -> propertyName.equals(cp.getName()))) {
      return;
    }
    Type entityRefType = getTypeByName(client, "entityReference");
    CustomProperty prop = new CustomProperty();
    prop.setName(propertyName);
    prop.setDescription("Entity reference custom property registered by IntakeFormResourceIT");
    prop.setPropertyType(entityRefType.getEntityReference());
    CustomPropertyConfig config = new CustomPropertyConfig();
    config.setConfig(List.of(allowedTypes));
    prop.setCustomPropertyConfig(config);
    client
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/metadata/types/" + type.getId(), prop, Type.class);
  }

  private static void ensureEntityReferenceListCustomProperty(
      String entityType, String propertyName, String... allowedTypes) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Type type = getTypeByName(client, entityType);
    if (type.getCustomProperties() != null
        && type.getCustomProperties().stream().anyMatch(cp -> propertyName.equals(cp.getName()))) {
      return;
    }
    Type refListType = getTypeByName(client, "entityReferenceList");
    CustomProperty prop = new CustomProperty();
    prop.setName(propertyName);
    prop.setDescription("Entity reference list registered by IntakeFormResourceIT");
    prop.setPropertyType(refListType.getEntityReference());
    CustomPropertyConfig config = new CustomPropertyConfig();
    config.setConfig(List.of(allowedTypes));
    prop.setCustomPropertyConfig(config);
    client
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/metadata/types/" + type.getId(), prop, Type.class);
  }

  private static void ensureEnumCustomProperty(
      String entityType, String propertyName, List<String> values) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Type type = getTypeByName(client, entityType);
    if (type.getCustomProperties() != null
        && type.getCustomProperties().stream().anyMatch(cp -> propertyName.equals(cp.getName()))) {
      return;
    }
    Type enumType = getTypeByName(client, "enum");
    CustomProperty prop = new CustomProperty();
    prop.setName(propertyName);
    prop.setDescription("Enum custom property registered by IntakeFormResourceIT");
    prop.setPropertyType(enumType.getEntityReference());
    EnumConfig enumConfig = new EnumConfig();
    enumConfig.setValues(values);
    CustomPropertyConfig config = new CustomPropertyConfig();
    config.setConfig(enumConfig);
    prop.setCustomPropertyConfig(config);
    client
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/metadata/types/" + type.getId(), prop, Type.class);
  }

  private static void ensureIntegerCustomProperty(String entityType, String propertyName)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Type type = getTypeByName(client, entityType);
    if (type.getCustomProperties() != null
        && type.getCustomProperties().stream().anyMatch(cp -> propertyName.equals(cp.getName()))) {
      return;
    }
    Type integerType = getTypeByName(client, "integer");
    CustomProperty prop = new CustomProperty();
    prop.setName(propertyName);
    prop.setDescription("Integer custom property registered by IntakeFormResourceIT");
    prop.setPropertyType(integerType.getEntityReference());
    client
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/metadata/types/" + type.getId(), prop, Type.class);
  }

  private static void deleteCustomProperty(String entityType, String propertyName)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Type type = getTypeByName(client, entityType);
    if (type.getCustomProperties() == null) {
      return;
    }
    int propertyIndex = -1;
    for (int index = 0; index < type.getCustomProperties().size(); index++) {
      if (propertyName.equals(type.getCustomProperties().get(index).getName())) {
        propertyIndex = index;
        break;
      }
    }
    if (propertyIndex < 0) {
      return;
    }

    ArrayNode patch = OBJECT_MAPPER.createArrayNode();
    ObjectNode testOperation = patch.addObject();
    testOperation.put("op", "test");
    testOperation.put("path", "/customProperties/" + propertyIndex + "/name");
    testOperation.put("value", propertyName);
    ObjectNode removeOperation = patch.addObject();
    removeOperation.put("op", "remove");
    removeOperation.put("path", "/customProperties/" + propertyIndex);
    patchEntity("/v1/metadata/types/" + type.getId(), patch.toString());
  }

  private static String uniqueCustomPropertyName(String prefix) {
    return prefix + UUID.randomUUID().toString().replace("-", "");
  }

  private static void assertDeletedPropertyPruned(
      IntakeForm form, String deletedProperty, String survivingProperty) {
    assertEquals(1, form.getFormFields().size());
    assertEquals("extension." + survivingProperty, form.getFormFields().get(0).getFieldPath());
    assertFalse(
        form.getFormFields().stream()
            .anyMatch(field -> ("extension." + deletedProperty).equals(field.getFieldPath())));
    assertTrue(form.getRequiredFields().isEmpty());
    assertPruneWasVersioned(form, deletedProperty);
  }

  /**
   * Change events are emitted by ChangeEventHandler, a REST response filter that only ever sees the
   * Type request driving this cascade. Without an explicit event the IntakeForm changes version with
   * nothing for subscribers to consume, so assert one was recorded.
   */
  private static void assertPruneEmittedChangeEvent(UUID formId, long sinceTs) throws Exception {
    ObjectNode events =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/events?entityUpdated=" + INTAKE_FORM_ENTITY_TYPE + "&timestamp=" + sinceTs,
                null,
                ObjectNode.class);
    ArrayNode data = (ArrayNode) events.path("data");
    boolean emitted = false;
    for (int i = 0; i < data.size(); i++) {
      if (formId.toString().equals(data.get(i).path("entityId").asText())) {
        emitted = true;

        break;
      }
    }
    assertTrue(
        emitted,
        "Pruning a custom property must record an "
            + INTAKE_FORM_ENTITY_TYPE
            + " change event for form "
            + formId);
  }

  /**
   * The prune must go through the standard update path: storing the mutated form directly would
   * leave the version untouched, so a client holding a pre-prune copy could PUT it back and still
   * pass the optimistic-lock check.
   */
  private static void assertPruneWasVersioned(IntakeForm form, String deletedProperty) {
    assertTrue(
        form.getVersion() > INITIAL_ENTITY_VERSION,
        "Pruning custom property '"
            + deletedProperty
            + "' must increment the IntakeForm version, but it stayed at "
            + form.getVersion());
    assertNotNull(form.getUpdatedBy());
    assertNotNull(form.getChangeDescription());
    assertTrue(
        form.getChangeDescription().getFieldsUpdated().stream()
            .anyMatch(field -> FORM_FIELDS_FIELD.equals(field.getName())),
        "Pruning must record a '"
            + FORM_FIELDS_FIELD
            + "' change, got: "
            + form.getChangeDescription().getFieldsUpdated());
  }

  private static void assertDeletedAndSurvivingExtensionValues(
      Object extension, String deletedProperty, String survivingProperty, String survivingValue) {
    assertNotNull(extension);
    ObjectNode extensionNode = OBJECT_MAPPER.valueToTree(extension);
    assertFalse(extensionNode.has(deletedProperty));
    assertEquals(survivingValue, extensionNode.path(survivingProperty).asText());
  }

  private static void assertCustomPropertyExists(String entityType, String propertyName)
      throws Exception {
    Type type = getTypeByName(SdkClients.adminClient(), entityType);
    assertNotNull(type.getCustomProperties());
    assertTrue(
        type.getCustomProperties().stream()
            .anyMatch(property -> propertyName.equals(property.getName())));
  }

  private static Type getTypeByName(OpenMetadataClient client, String name) throws Exception {
    String json =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/metadata/types/name/" + name + "?fields=customProperties",
                null);
    return OBJECT_MAPPER.readValue(json, Type.class);
  }

  // ---------------------------------------------------------------------------
  // Helpers — IntakeForm CRUD over raw HTTP (no SDK yet)
  // ---------------------------------------------------------------------------

  private static IntakeForm createIntakeForm(CreateIntakeForm request) throws Exception {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.POST, INTAKE_FORMS_PATH, request, IntakeForm.class);
  }

  private static IntakeForm putIntakeForm(CreateIntakeForm request) throws Exception {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, INTAKE_FORMS_PATH, request, IntakeForm.class);
  }

  private static IntakeForm getIntakeFormById(UUID id) throws Exception {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.GET, INTAKE_FORMS_PATH + "/" + id, null, IntakeForm.class);
  }

  private static IntakeForm getIntakeFormByName(String name) throws Exception {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.GET, INTAKE_FORMS_PATH + "/name/" + name, null, IntakeForm.class);
  }

  private static IntakeForm getIntakeFormByEntityType(String entityType) throws Exception {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            INTAKE_FORMS_PATH + "/entityType/" + entityType,
            null,
            IntakeForm.class);
  }

  private static void deleteIntakeForm(UUID id) throws Exception {
    try {
      SdkClients.adminClient()
          .getHttpClient()
          .execute(
              HttpMethod.DELETE,
              INTAKE_FORMS_PATH + "/" + id + "?hardDelete=true",
              null,
              Void.class);
    } catch (Exception ignored) {
      // Best-effort cleanup — a follow-up test shouldn't fail because teardown errored.
    }
  }

  private static CreateIntakeForm toCreate(IntakeForm form) {
    return new CreateIntakeForm()
        .withName(form.getName())
        .withDisplayName(form.getDisplayName())
        .withDescription(form.getDescription())
        .withEntityType(form.getEntityType())
        .withEnabled(form.getEnabled())
        .withFormFields(form.getFormFields())
        .withRequiredFields(form.getRequiredFields());
  }

  // ---------------------------------------------------------------------------
  // Fixtures
  // ---------------------------------------------------------------------------

  private static CreateIntakeForm minimalDataProductForm(String name) {
    return new CreateIntakeForm()
        .withName(name)
        .withEntityType(TargetEntityType.DATA_PRODUCT)
        .withEnabled(Boolean.TRUE)
        .withRequiredFields(List.of());
  }

  private static CreateIntakeForm dataProductFormRequiring(
      String name, String fieldPath, String label, FieldKind kind) {
    return new CreateIntakeForm()
        .withName(name)
        .withEntityType(TargetEntityType.DATA_PRODUCT)
        .withEnabled(Boolean.TRUE)
        .withRequiredFields(
            List.of(
                new IntakeFormRequiredField()
                    .withFieldPath(fieldPath)
                    .withFieldLabel(label)
                    .withFieldKind(kind)));
  }

  private static CreateIntakeForm domainFormRequiring(
      String name, String fieldPath, String label, FieldKind kind) {
    return new CreateIntakeForm()
        .withName(name)
        .withEntityType(TargetEntityType.DOMAIN)
        .withEnabled(Boolean.TRUE)
        .withRequiredFields(
            List.of(
                new IntakeFormRequiredField()
                    .withFieldPath(fieldPath)
                    .withFieldLabel(label)
                    .withFieldKind(kind)));
  }

  private static CreateIntakeForm customPropertySelectionForm(
      String name,
      TargetEntityType entityType,
      String requiredProperty,
      String firstOptionalProperty,
      String secondOptionalProperty) {
    return customPropertyForm(
        name,
        entityType,
        customPropertyFormField(requiredProperty, true),
        customPropertyFormField(firstOptionalProperty, false),
        customPropertyFormField(secondOptionalProperty, false));
  }

  private static CreateIntakeForm customPropertyForm(
      String name, TargetEntityType entityType, IntakeFormField... formFields) {
    return new CreateIntakeForm()
        .withName(name)
        .withEntityType(entityType)
        .withEnabled(Boolean.TRUE)
        .withFormFields(List.of(formFields));
  }

  private static void assertSelectionUpdateLifecycle(
      String name,
      TargetEntityType entityType,
      String requiredProperty,
      String removedOptionalProperty,
      String survivingOptionalProperty)
      throws Exception {
    IntakeForm created =
        createIntakeForm(
            customPropertySelectionForm(
                name,
                entityType,
                requiredProperty,
                removedOptionalProperty,
                survivingOptionalProperty));
    try {
      assertEquals(3, created.getFormFields().size());
      assertEquals(1, created.getRequiredFields().size());

      IntakeForm optionalRemoved =
          putIntakeForm(
              customPropertyForm(
                  name,
                  entityType,
                  customPropertyFormField(requiredProperty, true),
                  customPropertyFormField(survivingOptionalProperty, false)));
      assertEquals(2, optionalRemoved.getFormFields().size());
      assertEquals(1, optionalRemoved.getRequiredFields().size());
      assertFalse(
          optionalRemoved.getFormFields().stream()
              .anyMatch(
                  field -> ("extension." + removedOptionalProperty).equals(field.getFieldPath())));

      IntakeForm requiredChangedToOptional =
          putIntakeForm(
              customPropertyForm(
                  name,
                  entityType,
                  customPropertyFormField(requiredProperty, false),
                  customPropertyFormField(survivingOptionalProperty, false)));
      assertEquals(2, requiredChangedToOptional.getFormFields().size());
      assertTrue(requiredChangedToOptional.getRequiredFields().isEmpty());

      IntakeForm formerlyRequiredRemoved =
          putIntakeForm(
              customPropertyForm(
                  name, entityType, customPropertyFormField(survivingOptionalProperty, false)));
      assertEquals(1, formerlyRequiredRemoved.getFormFields().size());
      assertEquals(
          "extension." + survivingOptionalProperty,
          formerlyRequiredRemoved.getFormFields().get(0).getFieldPath());
      assertTrue(formerlyRequiredRemoved.getRequiredFields().isEmpty());
    } finally {
      deleteIntakeForm(created.getId());
    }
  }

  private static IntakeFormField customPropertyFormField(String propertyName, boolean required) {
    return new IntakeFormField()
        .withFieldPath("extension." + propertyName)
        .withFieldLabel(propertyName)
        .withFieldKind(IntakeFormField.FieldKind.CUSTOM_PROPERTY)
        .withRequired(required);
  }

  private static Domain createDomain(TestNamespace ns) {
    String domainName = ns.prefix("intake-test-domain");
    try {
      return SdkClients.adminClient().domains().getByName(domainName);
    } catch (Exception e) {
      return SdkClients.adminClient()
          .domains()
          .create(
              new CreateDomain()
                  .withName(domainName)
                  .withDescription("Test domain for IntakeForm integration tests")
                  .withDomainType(DomainType.AGGREGATE));
    }
  }

  private static CreateDomain minimalDomainRequest(TestNamespace ns, String suffix) {
    return new CreateDomain()
        .withName(ns.prefix(suffix))
        .withDescription("IntakeForm integration test domain")
        .withDomainType(DomainType.AGGREGATE);
  }

  private static CreateDataProduct minimalDataProductRequest(
      TestNamespace ns, Domain domain, String suffix) {
    return new CreateDataProduct()
        .withName(ns.prefix("dp-" + suffix))
        .withDescription("IntakeForm integration test data product")
        .withDomains(List.of(domain.getFullyQualifiedName()));
  }

  private static Glossary ensureGlossary(String name) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    try {
      return client.glossaries().getByName(name);
    } catch (Exception e) {
      CreateGlossary create =
          new CreateGlossary()
              .withName(name)
              .withDescription("Glossary for IntakeForm integration tests");
      return client.glossaries().create(create);
    }
  }

  private static CreateGlossaryTerm minimalGlossaryTermRequest(TestNamespace ns, String suffix) {
    return new CreateGlossaryTerm()
        .withName(ns.prefix("gt-" + suffix))
        .withDescription("IntakeForm integration test glossary term")
        .withGlossary(sharedGlossary.getFullyQualifiedName());
  }

  private static CreateIntakeForm glossaryTermFormRequiring(
      String name, String fieldPath, String label, FieldKind kind) {
    return new CreateIntakeForm()
        .withName(name)
        .withEntityType(TargetEntityType.GLOSSARY_TERM)
        .withEnabled(Boolean.TRUE)
        .withRequiredFields(
            List.of(
                new IntakeFormRequiredField()
                    .withFieldPath(fieldPath)
                    .withFieldLabel(label)
                    .withFieldKind(kind)));
  }

  private static void patchEntity(String path, String patchJson) throws Exception {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            path,
            patchJson,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());
  }
}
