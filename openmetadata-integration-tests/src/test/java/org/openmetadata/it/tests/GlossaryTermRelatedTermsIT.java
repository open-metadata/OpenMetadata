package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.sdk.client.OpenMetadataClient;

/**
 * Glossary term ITs: Related terms: adding and removing them, relation types, and the inverse
 * relation on the other term.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class GlossaryTermRelatedTermsIT extends GlossaryTermITSupport {
  // ===================================================================
  // ADDITIONAL GLOSSARY TERM TESTS - Migrated from GlossaryTermResourceTest
  // ===================================================================

  @Test
  void post_glossaryTermWithRelatedTerms_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create first term
    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_related_1"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First related term");
    GlossaryTerm term1 = createEntity(request1);

    // Create second term with related term reference
    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_related_2"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Second related term")
            .withRelatedTerms(List.of(term1.getFullyQualifiedName()));
    GlossaryTerm term2 = createEntity(request2);

    assertNotNull(term2);
    GlossaryTerm fetchedTerm2 =
        SdkClients.adminClient().glossaryTerms().get(term2.getId().toString(), "relatedTerms");
    assertNotNull(fetchedTerm2.getRelatedTerms());
    assertTrue(fetchedTerm2.getRelatedTerms().size() >= 1);
  }

  @Test
  void patch_addSameRelatedTermWithDifferentRelationTypes(TestNamespace ns) {
    // Reproduces the bug where adding the same related term with multiple relation types
    // via separate PATCH calls collapses to a single relation. The entity_relationship row
    // is keyed on (fromId, toId, relation) without the JSON-encoded relationType, so the
    // second add UPSERTs over the first one and only the last relationType survives.
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm sourceRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_multi_rel_source"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Source term for multi relation-type test");
    GlossaryTerm sourceTerm = createEntity(sourceRequest);

    CreateGlossaryTerm relatedRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_multi_rel_target"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Related term referenced with multiple relation types");
    GlossaryTerm relatedTerm = createEntity(relatedRequest);

    GlossaryTerm v1 = client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    v1.setRelatedTerms(
        List.of(
            new TermRelation()
                .withTerm(relatedTerm.getEntityReference())
                .withRelationType("synonym")));
    patchEntity(v1.getId().toString(), v1);

    GlossaryTerm afterFirstPatch =
        client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    assertNotNull(afterFirstPatch.getRelatedTerms());
    assertEquals(1, afterFirstPatch.getRelatedTerms().size());
    assertEquals(relatedTerm.getId(), afterFirstPatch.getRelatedTerms().get(0).getTerm().getId());
    assertEquals("synonym", afterFirstPatch.getRelatedTerms().get(0).getRelationType());

    GlossaryTerm v2 = client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    List<TermRelation> bothRelations = new ArrayList<>(v2.getRelatedTerms());
    bothRelations.add(
        new TermRelation().withTerm(relatedTerm.getEntityReference()).withRelationType("seeAlso"));
    v2.setRelatedTerms(bothRelations);
    patchEntity(v2.getId().toString(), v2);

    GlossaryTerm afterSecondPatch =
        client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    assertNotNull(afterSecondPatch.getRelatedTerms());

    List<String> relationTypesForRelatedTerm =
        afterSecondPatch.getRelatedTerms().stream()
            .filter(tr -> tr.getTerm() != null && relatedTerm.getId().equals(tr.getTerm().getId()))
            .map(TermRelation::getRelationType)
            .sorted()
            .toList();

    assertEquals(
        List.of("seeAlso", "synonym"),
        relationTypesForRelatedTerm,
        "Both relation types should be preserved when the same term is added with different "
            + "relationship types; got "
            + relationTypesForRelatedTerm);
    assertEquals(
        2,
        afterSecondPatch.getRelatedTerms().size(),
        "relatedTerms should contain two entries for the same target term, one per relation type");
  }

  @Test
  void patch_removeOneRelationTypeKeepsOtherTypeForSameTerm(TestNamespace ns) {
    // Companion to patch_addSameRelatedTermWithDifferentRelationTypes: verifies the delete path
    // for the multi-row case. With relationType in the entity_relationship primary key the same
    // (fromId, toId, RELATED_TO) pair carries one row per type, so the PATCH that drops one type
    // must delete only that row and leave the other intact.
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm sourceRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_remove_one_source"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Source term for remove-one-relation-type test");
    GlossaryTerm sourceTerm = createEntity(sourceRequest);

    CreateGlossaryTerm relatedRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_remove_one_target"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Target term reached with two relation types");
    GlossaryTerm relatedTerm = createEntity(relatedRequest);

    GlossaryTerm withBoth =
        client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    withBoth.setRelatedTerms(
        List.of(
            new TermRelation()
                .withTerm(relatedTerm.getEntityReference())
                .withRelationType("synonym"),
            new TermRelation()
                .withTerm(relatedTerm.getEntityReference())
                .withRelationType("seeAlso")));
    patchEntity(withBoth.getId().toString(), withBoth);

    GlossaryTerm beforeRemoval =
        client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    assertEquals(2, beforeRemoval.getRelatedTerms().size());

    beforeRemoval.setRelatedTerms(
        beforeRemoval.getRelatedTerms().stream()
            .filter(tr -> !"synonym".equals(tr.getRelationType()))
            .toList());
    patchEntity(beforeRemoval.getId().toString(), beforeRemoval);

    GlossaryTerm afterRemoval =
        client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    assertNotNull(afterRemoval.getRelatedTerms());

    List<String> remainingTypes =
        afterRemoval.getRelatedTerms().stream()
            .filter(tr -> tr.getTerm() != null && relatedTerm.getId().equals(tr.getTerm().getId()))
            .map(TermRelation::getRelationType)
            .toList();
    assertEquals(
        List.of("seeAlso"),
        remainingTypes,
        "Removing the synonym relation must leave seeAlso intact; got " + remainingTypes);
  }

  @Test
  void test_glossaryTermWithMultipleRelatedTerms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create multiple terms
    List<GlossaryTerm> relatedTerms = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      CreateGlossaryTerm relatedRequest =
          new CreateGlossaryTerm()
              .withName(ns.prefix("related_multi_" + i))
              .withGlossary(glossary.getFullyQualifiedName())
              .withDescription("Related term " + i);
      relatedTerms.add(createEntity(relatedRequest));
    }

    // Create term with multiple related terms
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_multi_related"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with multiple related terms")
            .withRelatedTerms(
                relatedTerms.stream()
                    .map(t -> t.getFullyQualifiedName())
                    .collect(Collectors.toList()));
    GlossaryTerm term = createEntity(request);
    assertNotNull(term.getRelatedTerms());
    assertEquals(3, term.getRelatedTerms().size());
  }

  @Test
  void patch_addDeleteRelatedTerms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_related_patch_1"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First term");
    GlossaryTerm term1 = createEntity(request1);

    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_related_patch_2"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Second term");
    GlossaryTerm term2 = createEntity(request2);

    term2.setRelatedTerms(
        List.of(
            new TermRelation().withTerm(term1.getEntityReference()).withRelationType("relatedTo")));
    GlossaryTerm updated = patchEntity(term2.getId().toString(), term2);
    assertNotNull(updated.getRelatedTerms());
    assertTrue(updated.getRelatedTerms().size() >= 1);

    // Clearing related terms via PATCH requires setting to empty list, not null
    // Setting to null is a no-op in PATCH (field is not included in patch)
    updated.setRelatedTerms(new ArrayList<>());
    GlossaryTerm updated2 = patchEntity(updated.getId().toString(), updated);
    // After clearing, the server may return null or empty list
    assertTrue(updated2.getRelatedTerms() == null || updated2.getRelatedTerms().isEmpty());
  }

  /**
   * A relation is read from the other term too, with its inverse type: relatedTo stays relatedTo,
   * narrower is broader there, hasPart is partOf. That is what the term page shows on each side.
   */
  @Test
  void relatedTerms_theOtherTermCarriesTheInverseType(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);
    GlossaryTerm from = createEntity(termIn(ns.prefix("inv_from"), glossary));
    GlossaryTerm to = createEntity(termIn(ns.prefix("inv_to"), glossary));
    GlossaryTerm whole = createEntity(termIn(ns.prefix("inv_whole"), glossary));
    GlossaryTerm part = createEntity(termIn(ns.prefix("inv_part"), glossary));
    GlossaryTerm one = createEntity(termIn(ns.prefix("inv_one"), glossary));
    GlossaryTerm other = createEntity(termIn(ns.prefix("inv_other"), glossary));

    for (List<?> pair :
        List.of(
            List.of(from, to, "narrower"),
            List.of(whole, part, "hasPart"),
            List.of(one, other, "relatedTo"))) {
      GlossaryTerm source = (GlossaryTerm) pair.get(0);
      GlossaryTerm current = client.glossaryTerms().get(source.getId().toString(), "relatedTerms");
      current.setRelatedTerms(
          List.of(
              new TermRelation()
                  .withTerm(((GlossaryTerm) pair.get(1)).getEntityReference())
                  .withRelationType((String) pair.get(2))));
      patchEntity(current.getId().toString(), current);
    }

    assertEquals(List.of("narrower"), relationTypes(client, from, to));
    assertEquals(List.of("broader"), relationTypes(client, to, from));
    assertEquals(List.of("hasPart"), relationTypes(client, whole, part));
    assertEquals(List.of("partOf"), relationTypes(client, part, whole));
    assertEquals(List.of("relatedTo"), relationTypes(client, other, one));
  }

  /** The relation types `term` reads for `other`. */
  private static List<String> relationTypes(
      OpenMetadataClient client, GlossaryTerm term, GlossaryTerm other) {
    return client
        .glossaryTerms()
        .get(term.getId().toString(), "relatedTerms")
        .getRelatedTerms()
        .stream()
        .filter(r -> r.getTerm().getId().equals(other.getId()))
        .map(TermRelation::getRelationType)
        .toList();
  }
}
