package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.glossary;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.property;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.term;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.GlossaryTermMoveCheck;
import org.openmetadata.schema.api.data.GlossaryTermMoveProblem;
import org.openmetadata.schema.api.data.GlossaryTermMoveProblem.MoveProblemKind;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.service.exception.CustomExceptionMessage;

class GlossaryTermMoveProblemsTest {
  private static final GlossaryTermPropertyDatatype STRING = GlossaryTermPropertyDatatype.STRING;

  private final Glossary plain = glossary("G", List.of());

  @Test
  void valueNoPropertyCoversNamesTheTermAndTheProperty() {
    final GlossaryTerm phone =
        term("G.Customer.Phone", null, Map.of("regulatoryScope", List.of("GDPR")));
    final GlossaryTermMoveProblems problems = new GlossaryTermMoveProblems();

    problems.collect(phone, List.of(), plain);

    assertEquals(
        List.of(problem("G.Customer.Phone", "regulatoryScope", MoveProblemKind.ValueNotCovered)),
        problems.toCheck().getProblems());
    final CustomExceptionMessage refusal =
        assertThrows(CustomExceptionMessage.class, () -> problems.throwIfAny("G.Customer.Phone"));
    assertEquals(409, refusal.getResponse().getStatus());
    assertEquals(
        "Moving 'G.Customer.Phone' is not possible: 'G.Customer.Phone' holds a value for"
            + " 'regulatoryScope' that no property at the new parent or glossary accepts. Remove"
            + " the value, or declare 'regulatoryScope' there so that it accepts the value.",
        refusal.getMessage());
  }

  @Test
  void nameClashIsFoundAgainstTheGlossaryIgnoringCase() {
    final Glossary withTier = glossary("H", List.of(property("tier", STRING)));
    final GlossaryTerm gold = term("G.Gold", List.of(property("TIER", STRING)), null);
    final GlossaryTermMoveProblems problems = new GlossaryTermMoveProblems();

    problems.collect(gold, List.of(), withTier);

    assertEquals(
        List.of(problem("G.Gold", "TIER", MoveProblemKind.NameClash)),
        problems.toCheck().getProblems());
    assertEquals(
        "'G.Gold' declares 'TIER', and the new parent or glossary already declares a property"
            + " with that name. Rename one of them first.",
        GlossaryTermMoveProblems.sentence(problems.toCheck().getProblems().get(0)));
  }

  @Test
  void aMissingRequiredValueIsABadRequestNamingTheProperty() {
    final Glossary required = glossary("H", List.of(property("owner", STRING).withRequired(true)));
    final GlossaryTerm bare = term("G.Bare", null, null);
    final GlossaryTermMoveProblems problems = new GlossaryTermMoveProblems();

    problems.collect(bare, List.of(), required);

    assertEquals(
        List.of(problem("G.Bare", "owner", MoveProblemKind.RequiredValueMissing)),
        problems.toCheck().getProblems());
    final IllegalArgumentException refusal =
        assertThrows(IllegalArgumentException.class, () -> problems.throwIfAny("G.Bare"));
    assertEquals(
        "Moving 'G.Bare' is not possible: 'G.Bare' has no value for 'owner', which is required at"
            + " the new parent or glossary. Add the value first.",
        refusal.getMessage());
  }

  @Test
  void aConflictOutranksAMissingValueInTheRefusalButBothAreListed() {
    final Glossary both =
        glossary(
            "H", List.of(property("owner", STRING).withRequired(true), property("tier", STRING)));
    final GlossaryTerm clashing = term("G.A", List.of(property("tier", STRING)), null);
    final GlossaryTermMoveProblems problems = new GlossaryTermMoveProblems();

    problems.collect(clashing, List.of(), both);

    final GlossaryTermMoveCheck check = problems.toCheck();
    assertEquals(2, check.getTotal());
    assertEquals(
        List.of(MoveProblemKind.NameClash, MoveProblemKind.RequiredValueMissing),
        check.getProblems().stream().map(GlossaryTermMoveProblem::getKind).toList());
    assertEquals(
        409,
        assertThrows(CustomExceptionMessage.class, () -> problems.throwIfAny("G.A"))
            .getResponse()
            .getStatus());
  }

  @Test
  void anAllowedMoveHasNoProblemsAndDoesNotThrow() {
    final GlossaryTermMoveProblems problems = new GlossaryTermMoveProblems();

    problems.collect(term("G.Fine", null, null), List.of(), plain);
    problems.throwIfAny("G.Fine");

    assertTrue(problems.isEmpty());
    assertEquals(0, problems.toCheck().getTotal());
    assertEquals(List.of(), problems.toCheck().getProblems());
  }

  @Test
  void fiftyProblemsAreListedTheRestAreCountedAndTheMessageSaysSo() {
    final GlossaryTermMoveProblems problems = new GlossaryTermMoveProblems();
    IntStream.range(0, 53)
        .forEach(
            index ->
                problems.collect(
                    term("G.T" + index, null, Map.of("p", List.of("v"))), List.of(), plain));

    final GlossaryTermMoveCheck check = problems.toCheck();
    assertEquals(50, check.getProblems().size());
    assertEquals(53, check.getTotal());
    final String message =
        GlossaryTermMoveProblems.message("G", check.getProblems(), check.getTotal());
    assertTrue(message.startsWith("Moving 'G' is not possible: 'G.T0' holds a value for 'p'"));
    assertTrue(message.endsWith("so that it accepts the value. And 3 more."));
  }

  private static GlossaryTermMoveProblem problem(
      final String term, final String property, final MoveProblemKind kind) {
    return new GlossaryTermMoveProblem().withTerm(term).withProperty(property).withKind(kind);
  }
}
