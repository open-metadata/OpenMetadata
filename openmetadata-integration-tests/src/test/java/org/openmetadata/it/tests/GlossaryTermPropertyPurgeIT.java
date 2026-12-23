package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.glossary;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.op;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patch;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patchDocument;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.property;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.regulatoryScope;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.removeOp;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.stored;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.term;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.withStored;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.ChangeEventLog;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/**
 * A definition that stops reaching a term takes the term's value with it. The term did not ask for
 * the change, so each test checks that it is recorded as a write of that term all the same: a new
 * version that lists the value it lost, and a change event that names who removed the property.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class GlossaryTermPropertyPurgeIT {
  private static final String SCOPE = "regulatoryScope";
  private static final String SCOPE_CHANGE = "propertyValues." + SCOPE;
  private static final String TIER_CHANGE = "propertyValues.tier";
  private static final String ADMIN = "admin";

  private final OpenMetadataClient admin = SdkClients.adminClient();

  @Test
  void deletingAGlossaryPropertyVersionsAndAnnouncesEachTermThatHeldAValue(TestNamespace ns) {
    long since = System.currentTimeMillis();
    Glossary glossary = glossaryDeclaring(ns, "gpurge", scopeOfAGlossary());
    GlossaryTerm root = term(glossary, null, "Customer", null, Map.of(SCOPE, List.of("GDPR")));
    GlossaryTerm child = term(glossary, root, "Phone", null, Map.of(SCOPE, List.of("CCPA")));
    GlossaryTerm email = stored(term(glossary, root, "Email", null, null).getId());
    GlossaryTerm customer = stored(root.getId());
    GlossaryTerm phone = stored(child.getId());

    admin
        .glossaries()
        .patch(glossary.getId().toString(), patchDocument(removeOp("/propertyDefinitions/0")));

    assertLostScope(customer, "[\"GDPR\"]", since);
    assertLostScope(phone, "[\"CCPA\"]", since);
    assertEquals(email.getVersion(), stored(email.getId()).getVersion());
    assertEquals(
        List.of("GDPR"),
        admin
            .glossaryTerms()
            .getVersion(customer.getId(), customer.getVersion())
            .getPropertyValues()
            .get(SCOPE));
  }

  @Test
  void deletingATermPropertyVersionsAndAnnouncesTheTermsBelowIncludingADeletedOne(
      TestNamespace ns) {
    long since = System.currentTimeMillis();
    Glossary glossary = glossary(ns, "tpurge", null);
    GlossaryTerm customer =
        term(
            glossary, null, "Customer", List.of(regulatoryScope()), Map.of(SCOPE, List.of("GDPR")));
    GlossaryTerm child = term(glossary, customer, "Phone", null, Map.of(SCOPE, List.of("CCPA")));
    GlossaryTerm mobile = term(glossary, child, "Mobile", null, Map.of(SCOPE, List.of("GDPR")));
    GlossaryTerm work = stored(term(glossary, customer, "Work", null, null).getId());
    admin.glossaryTerms().delete(mobile.getId().toString());
    GlossaryTerm deletedMobile = stored(mobile.getId());
    GlossaryTerm phone = stored(child.getId());

    patch(
        admin,
        customer,
        op("test", "/propertyDefinitions/0/name", "\"regulatoryScope\""),
        removeOp("/propertyDefinitions/0"));

    assertLostScope(phone, "[\"CCPA\"]", since);
    assertLostScope(deletedMobile, "[\"GDPR\"]", since);
    assertTrue(stored(mobile.getId()).getDeleted());
    assertEquals(work.getVersion(), stored(work.getId()).getVersion());
  }

  @Test
  void aPropertyThatStopsBeingInheritedVersionsAndAnnouncesTheTermsBelow(TestNamespace ns) {
    long since = System.currentTimeMillis();
    Glossary glossary = glossary(ns, "local", null);
    GlossaryTerm customer =
        term(
            glossary, null, "Customer", List.of(regulatoryScope()), Map.of(SCOPE, List.of("GDPR")));
    GlossaryTerm phone =
        stored(term(glossary, customer, "Phone", null, Map.of(SCOPE, List.of("CCPA"))).getId());

    patch(admin, customer, op("replace", "/propertyDefinitions/0/inheritable", "false"));

    assertLostScope(phone, "[\"CCPA\"]", since);
    assertEquals(List.of("GDPR"), withStored(customer).getPropertyValues().get(SCOPE));
  }

  @Test
  void aTermThatHeldValuesOfTwoDeletedPropertiesGetsOneVersionAndOneEventForBoth(TestNamespace ns) {
    long since = System.currentTimeMillis();
    GlossaryTermProperty tier = property("tier", GlossaryTermPropertyDatatype.STRING);
    Glossary glossary = glossaryDeclaring(ns, "both", scopeOfAGlossary(), tier);
    Map<String, List<String>> both = Map.of(SCOPE, List.of("GDPR"), "tier", List.of("gold"));
    GlossaryTerm customer = stored(term(glossary, null, "Customer", null, both).getId());

    admin
        .glossaries()
        .patch(
            glossary.getId().toString(),
            patchDocument(removeOp("/propertyDefinitions/1"), removeOp("/propertyDefinitions/0")));

    GlossaryTerm now = stored(customer.getId());
    assertEquals(customer.getVersion() + 0.1, now.getVersion(), 0.001);
    assertEquals(
        List.of(lost(SCOPE_CHANGE, "[\"GDPR\"]"), lost(TIER_CHANGE, "[\"gold\"]")),
        now.getChangeDescription().getFieldsDeleted());
    List<JsonNode> events =
        ChangeEventLog.awaitUpdates(Entity.GLOSSARY_TERM, customer.getId(), TIER_CHANGE, since, 1);
    assertEquals(1, events.size());
    assertEquals(2, events.getFirst().path("changeDescription").path("fieldsDeleted").size());
  }

  /** The term lost its only value, as one version on from {@code before}, and an event says so. */
  private void assertLostScope(GlossaryTerm before, String lostValues, long since) {
    GlossaryTerm now = stored(before.getId());
    assertNull(now.getPropertyValues());
    assertEquals(before.getVersion() + 0.1, now.getVersion(), 0.001);
    assertEquals(before.getVersion(), now.getChangeDescription().getPreviousVersion());
    assertEquals(
        List.of(lost(SCOPE_CHANGE, lostValues)), now.getChangeDescription().getFieldsDeleted());
    assertEquals(ADMIN, now.getUpdatedBy());

    List<JsonNode> events =
        ChangeEventLog.awaitUpdates(Entity.GLOSSARY_TERM, before.getId(), SCOPE_CHANGE, since, 1);
    assertEquals(1, events.size());
    JsonNode event = events.getFirst();
    JsonNode deleted = event.path("changeDescription").path("fieldsDeleted");
    assertEquals(ADMIN, event.path("userName").asText());
    assertEquals(now.getVersion(), event.path("currentVersion").asDouble(), 0.001);
    assertEquals(before.getVersion(), event.path("previousVersion").asDouble(), 0.001);
    assertEquals(1, deleted.size());
    assertEquals(SCOPE_CHANGE, deleted.path(0).path("name").asText());
    assertEquals(lostValues, deleted.path(0).path("oldValue").asText());
  }

  private static FieldChange lost(String field, String values) {
    return new FieldChange().withName(field).withOldValue(values);
  }

  // A glossary's property reaches every term in it, so its definition may not say `inheritable`.
  private static GlossaryTermProperty scopeOfAGlossary() {
    return regulatoryScope().withInheritable(null);
  }

  private Glossary glossaryDeclaring(
      TestNamespace ns, String prefix, GlossaryTermProperty... definitions) {
    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.shortPrefix(prefix))
            .withDescription("Glossary for term property purge tests")
            .withPropertyDefinitions(List.of(definitions));
    return ns.trackRoot(Entity.GLOSSARY, admin.glossaries().create(create));
  }
}
