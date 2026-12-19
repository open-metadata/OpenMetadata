package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.glossary;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.op;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patch;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.property;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.regulatoryScope;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.term;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.GlossaryTermMoveCheck;
import org.openmetadata.schema.api.data.GlossaryTermMoveProblem;
import org.openmetadata.schema.api.data.GlossaryTermMoveProblem.MoveProblemKind;
import org.openmetadata.schema.api.data.MoveGlossaryTermRequest;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * The move check and the refusal of a move, over a term Phone under Customer that holds a value of
 * Customer's inheritable property.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class GlossaryTermMoveCheckIT {
  private final OpenMetadataClient admin = SdkClients.adminClient();

  private record Fixture(Glossary glossary, GlossaryTerm customer, GlossaryTerm phone) {}

  private Fixture fixture(TestNamespace ns) {
    Glossary glossary = glossary(ns, "move", null);
    GlossaryTerm customer = term(glossary, null, "Customer", List.of(regulatoryScope()), null);
    GlossaryTerm phone =
        term(glossary, customer, "Phone", null, Map.of("regulatoryScope", List.of("CCPA")));
    return new Fixture(glossary, customer, phone);
  }

  @Test
  void aValueNoPropertyCoversIsNamedByTheCheckAndTheRefusalAndNothingMoves(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    GlossaryTerm bare = term(fixture.glossary(), null, "Bare", null, null);
    String phoneFqn = fixture.phone().getFullyQualifiedName();

    GlossaryTermMoveCheck check = moveCheck(admin, fixture.phone(), bare);

    assertEquals(1, check.getTotal());
    assertEquals(
        List.of(problem(phoneFqn, "regulatoryScope", MoveProblemKind.ValueNotCovered)),
        check.getProblems());
    String sentence =
        "'%s' holds a value for 'regulatoryScope' that no property at the new parent or glossary accepts. Remove the value, or declare 'regulatoryScope' there so that it accepts the value."
            .formatted(phoneFqn);
    String refusal = "Moving '%s' is not possible: %s".formatted(phoneFqn, sentence);
    ConflictException onPatch =
        assertThrows(
            ConflictException.class,
            () -> patch(admin, fixture.phone(), op("replace", "/parent", reference(bare))));
    ConflictException onMove =
        assertThrows(ConflictException.class, () -> moveAsync(fixture.phone(), bare));
    assertTrue(onPatch.getMessage().contains(refusal), onPatch.getMessage());
    assertTrue(onMove.getMessage().contains(refusal), onMove.getMessage());
    assertEquals(
        fixture.customer().getFullyQualifiedName(),
        admin
            .glossaryTerms()
            .get(fixture.phone().getId().toString(), "parent")
            .getParent()
            .getFullyQualifiedName());
  }

  @Test
  void aNameTheNewParentAlreadyDeclaresIsANameClash(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    GlossaryTerm gold = term(fixture.glossary(), null, "Gold", List.of(tier()), null);
    GlossaryTerm tiered = term(fixture.glossary(), null, "Tiered", List.of(tier()), null);

    GlossaryTermMoveCheck check = moveCheck(admin, gold, tiered);

    assertEquals(1, check.getTotal());
    assertEquals(
        List.of(problem(gold.getFullyQualifiedName(), "tier", MoveProblemKind.NameClash)),
        check.getProblems());
    ConflictException refusal =
        assertThrows(ConflictException.class, () -> moveAsync(gold, tiered));
    assertTrue(
        refusal
            .getMessage()
            .contains(
                "'%s' declares 'tier', and the new parent or glossary already declares a property with that name. Rename one of them first."
                    .formatted(gold.getFullyQualifiedName())),
        refusal.getMessage());
  }

  @Test
  void aRequiredPropertyTheTermHasNoValueForIsABadRequestEverywhere(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    GlossaryTerm loose = term(fixture.glossary(), null, "Loose", null, null);
    GlossaryTerm owned =
        term(
            fixture.glossary(),
            null,
            "Owned",
            List.of(
                property("owner", GlossaryTermPropertyDatatype.STRING)
                    .withRequired(true)
                    .withInheritable(true)),
            Map.of("owner", List.of("data-team")));
    String looseFqn = loose.getFullyQualifiedName();

    GlossaryTermMoveCheck check = moveCheck(admin, loose, owned);

    assertEquals(
        List.of(problem(looseFqn, "owner", MoveProblemKind.RequiredValueMissing)),
        check.getProblems());
    assertEquals(1, check.getTotal());
    InvalidRequestException onPatch =
        assertThrows(
            InvalidRequestException.class,
            () -> patch(admin, loose, op("replace", "/parent", reference(owned))));
    InvalidRequestException onMove =
        assertThrows(InvalidRequestException.class, () -> moveAsync(loose, owned));
    String refusal =
        "Moving '%s' is not possible: '%s' has no value for 'owner', which is required at the new parent or glossary. Add the value first."
            .formatted(looseFqn, looseFqn);
    assertTrue(onPatch.getMessage().contains(refusal), onPatch.getMessage());
    assertTrue(onMove.getMessage().contains(refusal), onMove.getMessage());
  }

  @Test
  void aMoveThatFitsHasNoProblemsAndTheCheckMovesNothing(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    GlossaryTerm other = term(fixture.glossary(), null, "Other", List.of(regulatoryScope()), null);

    GlossaryTermMoveCheck check = moveCheck(admin, fixture.phone(), other);

    assertEquals(0, check.getTotal());
    assertEquals(List.of(), check.getProblems());
    assertEquals(
        fixture.customer().getFullyQualifiedName(),
        admin
            .glossaryTerms()
            .get(fixture.phone().getId().toString(), "parent")
            .getParent()
            .getFullyQualifiedName());
  }

  @Test
  void aTermCannotBeCheckedForAMoveUnderItsOwnDescendant(TestNamespace ns) {
    Fixture fixture = fixture(ns);

    assertThrows(
        InvalidRequestException.class, () -> moveCheck(admin, fixture.customer(), fixture.phone()));
  }

  @Test
  void aCallerWhoMayNotMoveTheTermMayNotCheckTheMoveEither(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    GlossaryTerm other = term(fixture.glossary(), null, "Other", List.of(regulatoryScope()), null);
    String name = ns.shortPrefix("checker");
    String email = name + "@test.openmetadata.org";
    ns.trackRoot(
        Entity.USER, admin.users().create(new CreateUser().withName(name).withEmail(email)));
    OpenMetadataClient plain = SdkClients.createClient(name, email, new String[] {});

    assertThrows(ForbiddenException.class, () -> moveCheck(plain, fixture.phone(), other));
  }

  private static GlossaryTermProperty tier() {
    return property("tier", GlossaryTermPropertyDatatype.STRING).withInheritable(true);
  }

  private static GlossaryTermMoveProblem problem(
      String term, String property, MoveProblemKind kind) {
    return new GlossaryTermMoveProblem().withTerm(term).withProperty(property).withKind(kind);
  }

  private static String reference(GlossaryTerm parent) {
    return "{\"id\":\"%s\",\"type\":\"glossaryTerm\"}".formatted(parent.getId());
  }

  private GlossaryTermMoveCheck moveCheck(
      OpenMetadataClient client, GlossaryTerm term, GlossaryTerm newParent) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/glossaryTerms/" + term.getId() + "/moveCheck",
            new MoveGlossaryTermRequest().withParent(newParent.getEntityReference()),
            GlossaryTermMoveCheck.class);
  }

  private void moveAsync(GlossaryTerm term, GlossaryTerm newParent) {
    admin
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/glossaryTerms/" + term.getId() + "/moveAsync",
            new MoveGlossaryTermRequest().withParent(newParent.getEntityReference()));
  }
}
