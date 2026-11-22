package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.schema.utils.JsonUtils;

class OntologyReleaseContentDigestTest {
  private static final UUID RELEASE = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

  /** The fields a property member sealed before display-name intent existed. */
  private static final List<String> SEALED_BEFORE =
      List.of(
          "id",
          "name",
          "fullyQualifiedName",
          "displayName",
          "description",
          "ontology",
          "iri",
          "kind",
          "domain",
          "range",
          "enumValues",
          "unit",
          "isIdentifier",
          "inverse",
          "characteristics",
          "propertyChain",
          "disjointWith",
          "superProperties",
          "deprecated",
          "replacedBy");

  @Test
  void aPropertyWithoutTheFlagSealsTheDigestItAlwaysHad() {
    final OntologyProperty property = property();
    final ObjectNode earlier = JsonUtils.getObjectMapper().valueToTree(property);
    earlier.retain(SEALED_BEFORE);
    earlier.with("ontology").retain("id", "type");

    assertFalse(OntologyReleaseContent.project(property).has("isDisplayName"));
    assertEquals(earlier, OntologyReleaseContent.project(property));
    assertEquals(digest(earlier), digest(OntologyReleaseContent.project(property)));
    assertEquals(
        digest(earlier), digest(OntologyReleaseContent.project(property.withIsDisplayName(null))));
  }

  @Test
  void aPropertyWithTheFlagSealsItAndChangesTheDigest() {
    final OntologyProperty property = property();
    final String without = digest(OntologyReleaseContent.project(property));
    final ObjectNode with = OntologyReleaseContent.project(property.withIsDisplayName(true));

    assertTrue(with.path("isDisplayName").asBoolean());
    assertNotEquals(without, digest(with));
  }

  private static OntologyProperty property() {
    return new OntologyProperty()
        .withId(UUID.fromString("00000000-0000-0000-0000-0000000000b1"))
        .withName("name")
        .withIri(URI.create("https://example.org/name"))
        .withKind(OntologyPropertyKind.DATA)
        .withOntology(
            new org.openmetadata.schema.type.EntityReference()
                .withId(UUID.fromString("00000000-0000-0000-0000-0000000000c1"))
                .withType("ontology"));
  }

  private static String digest(final ObjectNode payload) {
    return OntologyReleaseManifest.digest(
        List.of(
            OntologyReleaseManifest.member(
                RELEASE,
                MemberKind.PROPERTY,
                UUID.fromString("00000000-0000-0000-0000-0000000000b1"),
                payload)));
  }
}
