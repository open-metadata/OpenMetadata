package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.FullyQualifiedName;

class ColumnUtilTest {
  private static final String LOWERCASE_COORDINATE = "coord";
  private static final String UPPERCASE_COORDINATE = "COORD";
  private static final String MIXED_CASE_COORDINATE = "Coord";
  private static final String LOWERCASE_HEADING = "heading";
  private static final String UPPERCASE_HEADING = "HEADING";

  @Test
  void columnUpdateDistinguishesCaseVariantsThatAreAddedOrRemoved() {
    Column lower = column(LOWERCASE_COORDINATE, ColumnDataType.NUMERIC);
    Column upper = column(UPPERCASE_COORDINATE, ColumnDataType.NUMERIC);
    List<Column> single = List.of(lower);
    List<Column> siblings = List.of(upper, lower);
    BiPredicate<Column, Column> addition =
        ColumnUtil.disambiguateColumnMatch(single, siblings, EntityUtil.columnMatch);
    BiPredicate<Column, Column> removal =
        ColumnUtil.disambiguateColumnMatch(siblings, single, EntityUtil.columnMatch);

    assertFalse(addition.test(lower, upper));
    assertFalse(removal.test(upper, lower));
    assertTrue(addition.test(lower, lower));
    assertTrue(removal.test(lower, lower));
  }

  @Test
  void columnUpdatePairsCaseRenamesByCompatibleType() {
    Column original = column(LOWERCASE_COORDINATE, ColumnDataType.NUMERIC);
    Column renamed = column(UPPERCASE_COORDINATE, ColumnDataType.NUMERIC);
    Column sibling = column(MIXED_CASE_COORDINATE, ColumnDataType.STRING);
    Column renamedSibling = column("cOoRd", ColumnDataType.STRING);
    BiPredicate<Column, Column> match =
        ColumnUtil.disambiguateColumnMatch(
            List.of(original, sibling), List.of(renamed, renamedSibling), EntityUtil.columnMatch);

    assertTrue(match.test(original, renamed));
    assertTrue(match.test(renamed, original));
    assertTrue(match.test(sibling, renamedSibling));
    assertFalse(match.test(sibling, renamed));
  }

  @Test
  void columnUpdateDoesNotRenameColumnsThatChangeTypesAtTheSameName() {
    Column lowerNumber = column(LOWERCASE_COORDINATE, ColumnDataType.NUMERIC);
    Column upperString = column(UPPERCASE_COORDINATE, ColumnDataType.STRING);
    Column lowerString = column(LOWERCASE_COORDINATE, ColumnDataType.STRING);
    Column upperNumber = column(UPPERCASE_COORDINATE, ColumnDataType.NUMERIC);
    BiPredicate<Column, Column> match =
        ColumnUtil.disambiguateColumnMatch(
            List.of(lowerNumber, upperString),
            List.of(lowerString, upperNumber),
            EntityUtil.columnMatch);

    assertFalse(match.test(lowerNumber, lowerString));
    assertFalse(match.test(lowerNumber, upperNumber));
    assertFalse(match.test(upperString, lowerString));
  }

  @Test
  void columnUpdateRequiresTheCaseRenameToBeUniqueInBothDirections() {
    Column lower = column(LOWERCASE_COORDINATE, ColumnDataType.NUMERIC);
    Column upper = column(UPPERCASE_COORDINATE, ColumnDataType.NUMERIC);
    Column mixed = column(MIXED_CASE_COORDINATE, ColumnDataType.NUMERIC);
    BiPredicate<Column, Column> split =
        ColumnUtil.disambiguateColumnMatch(
            List.of(lower), List.of(mixed, upper), EntityUtil.columnMatch);
    BiPredicate<Column, Column> merge =
        ColumnUtil.disambiguateColumnMatch(
            List.of(mixed, upper), List.of(lower), EntityUtil.columnMatch);

    assertFalse(split.test(lower, upper));
    assertFalse(merge.test(upper, lower));
  }

  @Test
  void columnUpdateRetainsMatchingForRepeatedExactHeaders() {
    Column originalHeader = column(LOWERCASE_HEADING, ColumnDataType.STRING);
    Column firstHeader = column(UPPERCASE_HEADING, ColumnDataType.STRING);
    Column secondHeader = column(UPPERCASE_HEADING, ColumnDataType.STRING);
    Column lower = column(LOWERCASE_COORDINATE, ColumnDataType.NUMERIC);
    Column upper = column(UPPERCASE_COORDINATE, ColumnDataType.NUMERIC);
    BiPredicate<Column, Column> match =
        ColumnUtil.disambiguateColumnMatch(
            List.of(originalHeader, lower, upper),
            List.of(firstHeader, secondHeader, lower, upper),
            EntityUtil.columnMatch);

    assertTrue(match.test(originalHeader, firstHeader));
    assertTrue(match.test(secondHeader, originalHeader));
    assertFalse(match.test(lower, upper));
  }

  @Test
  void repeatedHeadersHaveNoRenameAliasWhenARetainedSpellingAlsoMatches() {
    final Column lower = column(LOWERCASE_HEADING, ColumnDataType.STRING);
    final Column retained = column("Heading", ColumnDataType.STRING);
    final Column upper = column(UPPERCASE_HEADING, ColumnDataType.STRING);
    final ColumnUtil.ColumnNameMatches matches =
        ColumnUtil.matchColumnNames(
            List.of(retained, lower), List.of(retained, upper, upper), EntityUtil.columnMatch);

    assertTrue(matches.caseOnlyMatches().isEmpty());
  }

  private Column column(String name, ColumnDataType dataType, Column... children) {
    return new Column()
        .withName(name)
        .withDataType(dataType)
        .withChildren(List.of(children))
        .withTags(List.of());
  }

  @Test
  void resolveColumnByPathReturnsTheNestedColumnForADottedPath() {
    List<Column> columns =
        List.of(
            column("id", ColumnDataType.NUMERIC),
            column("address", ColumnDataType.STRUCT, column("city", ColumnDataType.STRING)));
    assertEquals("city", ColumnUtil.resolveColumnByPath(columns, "address.city").getName());
  }

  @Test
  void resolveColumnByPathWalksMultipleNestingLevels() {
    Column leaf = column("name", ColumnDataType.STRING);
    List<Column> columns =
        List.of(
            column(
                "party",
                ColumnDataType.STRUCT,
                column(
                    "contact",
                    ColumnDataType.STRUCT,
                    column("address", ColumnDataType.STRUCT, leaf))));
    assertEquals(
        "name", ColumnUtil.resolveColumnByPath(columns, "party.contact.address.name").getName());
  }

  @Test
  void resolveColumnByPathMatchesSegmentsCaseInsensitively() {
    List<Column> columns =
        List.of(column("Address", ColumnDataType.STRUCT, column("City", ColumnDataType.STRING)));
    assertEquals("City", ColumnUtil.resolveColumnByPath(columns, "address.city").getName());
  }

  @Test
  void resolveColumnByPathPrefersTheExactCaseMatch() {
    // The case-variant child is listed first, so the query must pick the exact-case child on the
    // exact pass rather than whichever sibling a case-insensitive first-match would return.
    List<Column> columns =
        List.of(
            column(
                "address",
                ColumnDataType.STRUCT,
                column("CITY", ColumnDataType.STRING),
                column("city", ColumnDataType.STRING)));
    assertEquals("city", ColumnUtil.resolveColumnByPath(columns, "address.city").getName());
    assertEquals("CITY", ColumnUtil.resolveColumnByPath(columns, "address.CITY").getName());
  }

  @Test
  void resolveColumnByPathReturnsTheTopLevelColumnForAPlainName() {
    List<Column> columns = List.of(column("id", ColumnDataType.NUMERIC));
    assertEquals("id", ColumnUtil.resolveColumnByPath(columns, "id").getName());
  }

  @Test
  void resolveColumnByPathReturnsNullWhenASegmentIsMissing() {
    List<Column> columns =
        List.of(column("address", ColumnDataType.STRUCT, column("city", ColumnDataType.STRING)));
    assertNullPath(columns, "address.state");
    assertNullPath(columns, "street.city");
  }

  private void assertNullPath(List<Column> columns, String path) {
    assertTrue(
        ColumnUtil.resolveColumnByPath(columns, path) == null, "expected no match for " + path);
  }

  @Test
  void resolveColumnByPathTreatsAQuotedDottedSegmentAsASingleColumnName() {
    // A column literally named "a.b" arrives quoted in the entityLink path; the path must not be
    // split into two segments.
    List<Column> columns = List.of(column("a.b", ColumnDataType.STRING));
    assertEquals("a.b", ColumnUtil.resolveColumnByPath(columns, "\"a.b\"").getName());
  }

  @Test
  void resolveColumnByPathMatchesAnUnquotedDottedNameOfALiteralColumn() {
    // Legacy entityLinks carry a dotted column name unquoted; when it is not a nested path it
    // must still resolve to the literal column.
    List<Column> columns = List.of(column("a.b", ColumnDataType.STRING));
    assertEquals("a.b", ColumnUtil.resolveColumnByPath(columns, "a.b").getName());
  }

  @Test
  void resolveColumnByPathResolvesNamesTheFqnParserCannotSplitAsAWholeName() {
    // validateFqnName accepts raw column names that do not parse as FQN paths (edge quotes,
    // empty segments); they must match whole, not throw.
    List<Column> columns =
        List.of(
            column("a..b", ColumnDataType.STRING),
            column(".a", ColumnDataType.STRING),
            column("a.", ColumnDataType.STRING),
            column("a\"b", ColumnDataType.STRING));
    assertEquals("a..b", ColumnUtil.resolveColumnByPath(columns, "a..b").getName());
    assertEquals(".a", ColumnUtil.resolveColumnByPath(columns, ".a").getName());
    assertEquals("a.", ColumnUtil.resolveColumnByPath(columns, "a.").getName());
    assertEquals("a\"b", ColumnUtil.resolveColumnByPath(columns, "a\"b").getName());
  }

  @Test
  void validateColumnPathAcceptsLiteralNamesTheFqnParserCannotSplit() {
    List<Column> columns = List.of(column("a..b", ColumnDataType.STRING));
    ColumnUtil.validateColumnPath(columns, "a..b");
  }

  @Test
  void resolveColumnByPathKeepsUnquotedSegmentsSeparate() {
    List<Column> columns =
        List.of(
            column("a", ColumnDataType.STRUCT, column("b", ColumnDataType.STRING)),
            column("c", ColumnDataType.STRING));
    assertEquals("b", ColumnUtil.resolveColumnByPath(columns, "a.b").getName());
    assertNotNull(ColumnUtil.resolveColumnByPath(columns, "c"));
  }

  @Test
  void validateColumnPathAcceptsAllAndValidLeafSegments() {
    List<Column> columns =
        List.of(column("address", ColumnDataType.STRUCT, column("city", ColumnDataType.STRING)));
    ColumnUtil.validateColumnPath(columns, "all");
    ColumnUtil.validateColumnPath(columns, "address");
    ColumnUtil.validateColumnPath(columns, "address.city");
  }

  @Test
  void validateColumnPathRejectsAnUnknownPath() {
    List<Column> columns =
        List.of(column("address", ColumnDataType.STRUCT, column("city", ColumnDataType.STRING)));
    IllegalArgumentException exception =
        assertThrows(
            IllegalArgumentException.class,
            () -> ColumnUtil.validateColumnPath(columns, "address.state"));
    assertEquals("Invalid column name address.state", exception.getMessage());
  }

  @Test
  void columnFqnKeepsANestedPathAsSeparateSegmentsThatRoundTrip() {
    List<Column> columns =
        List.of(column("address", ColumnDataType.STRUCT, column("city", ColumnDataType.STRING)));
    String fqn = ColumnUtil.columnFqn("svc.db.sch.tbl", "address.city");
    assertEquals("svc.db.sch.tbl.address.city", fqn);

    // The CSV-import decode of that entityFQN must yield the same column path again
    assertEquals("address.city", decodeColumnPart(fqn, 4));
    ColumnUtil.validateColumnPath(columns, decodeColumnPart(fqn, 4));
  }

  @Test
  void columnFqnKeepsALiteralDottedColumnAsOneQuotedSegment() {
    List<Column> columns = List.of(column("a.b", ColumnDataType.STRING));
    String fqn = ColumnUtil.columnFqn("svc.db.sch.tbl", "\"a.b\"");
    assertEquals("svc.db.sch.tbl.\"a.b\"", fqn);
    ColumnUtil.validateColumnPath(columns, decodeColumnPart(fqn, 4));
  }

  @Test
  void columnFqnQuotesNestedChildrenLiteralsPerSegment() {
    List<Column> columns =
        List.of(column("address", ColumnDataType.STRUCT, column("a.b", ColumnDataType.STRING)));
    String fqn = ColumnUtil.columnFqn("svc.db.sch.tbl", "address.\"a.b\"");
    assertEquals("svc.db.sch.tbl.address.\"a.b\"", fqn);
    ColumnUtil.validateColumnPath(columns, decodeColumnPart(fqn, 4));
  }

  @Test
  void columnFqnQuotesWholeAPathTheFqnGrammarCannotSplit() {
    String fqn = ColumnUtil.columnFqn("svc.db.sch.tbl", "a\"b");
    assertEquals("svc.db.sch.tbl.\"a\"\"b\"", fqn);
    assertEquals("a\"b", FullyQualifiedName.unquoteName(decodeColumnPart(fqn, 4)));
  }

  private String decodeColumnPart(String fqn, int tablePartCount) {
    String[] parts = FullyQualifiedName.split(fqn);
    return Arrays.stream(parts)
        .skip(tablePartCount)
        .map(FullyQualifiedName::quoteName)
        .collect(Collectors.joining("."));
  }
}
