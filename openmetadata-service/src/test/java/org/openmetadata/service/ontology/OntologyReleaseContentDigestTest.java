package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.schema.type.OntologyTextAnnotation;

class OntologyReleaseContentDigestTest {
  private static final UUID RELEASE = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

  /**
   * The sealed content and digest of this property, computed on the commit before display-name
   * intent existed. Both are literals, so a change to the generated classes or to the sealed fields
   * that touches an unflagged property fails here.
   */
  private static final String SEALED_BEFORE =
      "{\"id\":\"00000000-0000-0000-0000-0000000000b1\",\"name\":\"name\","
          + "\"ontology\":{\"id\":\"00000000-0000-0000-0000-0000000000c1\",\"type\":\"ontology\"},"
          + "\"iri\":\"https://example.org/name\",\"kind\":\"DATA\",\"domain\":[],\"range\":[],"
          + "\"enumValues\":[],\"isIdentifier\":false,\"characteristics\":[],\"propertyChain\":[],"
          + "\"disjointWith\":[],\"superProperties\":[],\"deprecated\":false}";

  private static final String DIGEST_BEFORE =
      "21498bea62f55ff6341537c8a8344d8f9b8628ce4fd5a3bbaf80485961fe2f3a";

  @Test
  void aPropertyWithoutTheFlagSealsTheDigestItAlwaysHad() {
    final OntologyProperty property = property();

    assertFalse(OntologyReleaseContent.project(property).has("isDisplayName"));
    assertEquals(SEALED_BEFORE, OntologyReleaseContent.project(property).toString());
    assertEquals(DIGEST_BEFORE, digest(OntologyReleaseContent.project(property)));
    assertEquals(
        DIGEST_BEFORE, digest(OntologyReleaseContent.project(property.withIsDisplayName(null))));
  }

  @Test
  void aPropertyWithTheFlagSealsItAndChangesTheDigest() {
    final OntologyProperty property = property();
    final String without = digest(OntologyReleaseContent.project(property));
    final ObjectNode with = OntologyReleaseContent.project(property.withIsDisplayName(true));

    assertTrue(with.path("isDisplayName").asBoolean());
    assertNotEquals(without, digest(with));
  }

  @Test
  void annotationContentChangesTheDigestButSetOrderDoesNot() {
    final var french =
        new OntologyTextAnnotation()
            .withPredicate(OntologyTextAnnotation.Predicate.RDFS_LABEL)
            .withValue("nom")
            .withLanguage("fr");
    final var english =
        new OntologyTextAnnotation()
            .withPredicate(OntologyTextAnnotation.Predicate.RDFS_LABEL)
            .withValue("name")
            .withLanguage("en");
    final var labels = List.of(french, english);
    final OntologyProperty property = property().withTextAnnotations(new LinkedHashSet<>(labels));
    final String annotated = digest(OntologyReleaseContent.project(property));
    assertNotEquals(DIGEST_BEFORE, annotated);
    property.setTextAnnotations(new LinkedHashSet<>(labels.reversed()));
    assertEquals(annotated, digest(OntologyReleaseContent.project(property)));
    property.setTextAnnotations(Set.of(english));
    assertNotEquals(annotated, digest(OntologyReleaseContent.project(property)));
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
