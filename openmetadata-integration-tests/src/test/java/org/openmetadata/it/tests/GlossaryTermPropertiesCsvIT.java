package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.op;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patch;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patchDocument;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.property;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.removeOp;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.term;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.withStored;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/** The {@code properties} column of the glossary CSV: export, import, authorization, old files. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class GlossaryTermPropertiesCsvIT {
  private static final int PROPERTIES_COLUMN = 15;
  private static final int COLUMNS = 16;
  private static final int NAME_COLUMN = 1;
  private static final int DESCRIPTION_COLUMN = 3;

  private final OpenMetadataClient admin = SdkClients.adminClient();

  private Glossary glossary(TestNamespace ns, String prefix, GlossaryTermProperty... definitions) {
    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.shortPrefix(prefix))
            .withDescription("Glossary for CSV property tests")
            .withPropertyDefinitions(definitions.length == 0 ? null : List.of(definitions));
    return ns.trackRoot(Entity.GLOSSARY, admin.glossaries().create(create));
  }

  private Team team(TestNamespace ns, String name, User owner) {
    CreateTeam request =
        new CreateTeam().withName(ns.shortPrefix(name)).withTeamType(CreateTeam.TeamType.GROUP);
    if (owner != null) {
      request.withOwners(List.of(owner.getEntityReference()));
    }
    return ns.trackRoot(Entity.TEAM, admin.teams().create(request));
  }

  private static GlossaryTermProperty region() {
    return property("region", GlossaryTermPropertyDatatype.ENUM)
        .withEnumValues(new LinkedHashSet<>(List.of("EU", "US")));
  }

  private static GlossaryTermProperty labels() {
    return property("labels", GlossaryTermPropertyDatatype.STRING).withMultiValued(true);
  }

  private static GlossaryTermProperty stewards() {
    return property("stewards", GlossaryTermPropertyDatatype.ENTITY_REFERENCE)
        .withEntityTypes(new LinkedHashSet<>(Set.of(Entity.TEAM)))
        .withMultiValued(true);
  }

  private static GlossaryTermProperty notes() {
    return property("notes", GlossaryTermPropertyDatatype.MARKDOWN);
  }

  private static List<CSVRecord> records(String csv) {
    try {
      return CSVFormat.DEFAULT.parse(new StringReader(csv)).getRecords();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String csvOf(List<List<String>> rows) {
    StringWriter writer = new StringWriter();
    try (CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT)) {
      for (List<String> row : rows) {
        printer.printRecord(row);
      }
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    return writer.toString();
  }

  private static List<List<String>> rowsOf(String csv) {
    return records(csv).stream()
        .map(CSVRecord::toList)
        .map(ArrayList::new)
        .collect(java.util.stream.Collectors.toList());
  }

  private static List<String> rowFor(List<List<String>> rows, String termName) {
    return rows.stream()
        .skip(1)
        .filter(row -> row.get(NAME_COLUMN).equals(termName))
        .findFirst()
        .orElseThrow();
  }

  private String exportOf(OpenMetadataClient client, Glossary glossary) {
    return client.glossaries().exportCsv(glossary.getName(), true);
  }

  private String importOf(
      OpenMetadataClient client, Glossary glossary, String csv, boolean dryRun) {
    return client.glossaries().importCsv(glossary.getName(), csv, dryRun, true);
  }

  private static String newRow(Glossary glossary, String name, String properties) {
    List<String> row = new ArrayList<>(java.util.Collections.nCopies(COLUMNS, ""));
    row.set(NAME_COLUMN, name);
    row.set(DESCRIPTION_COLUMN, "Row " + name);
    row.set(PROPERTIES_COLUMN, properties);
    return csvOf(List.of(row)).stripTrailing();
  }

  private String withNewRow(Glossary glossary, String row) {
    return exportOf(admin, glossary).stripTrailing() + "\n" + row + "\n";
  }

  @Test
  void exportWritesTheOwnValuesAndReimportRestoresThemIdentically(TestNamespace ns) {
    Team team = team(ns, "csvteam", null);
    Glossary glossary = glossary(ns, "csvround", region(), labels(), stewards(), notes());
    GlossaryTerm term =
        term(
            glossary,
            null,
            "Round",
            null,
            Map.of(
                "region", List.of("EU"),
                "labels", List.of("a;b", "c|d", "say \"hi\"", "plain"),
                "stewards", List.of(team.getId().toString()),
                "notes", List.of("# Title\nline two, with comma")));
    String csv = exportOf(admin, glossary);
    List<String> header = rowsOf(csv).getFirst();
    assertEquals("properties", header.get(PROPERTIES_COLUMN));
    assertEquals(COLUMNS, header.size());
    assertTrue(
        rowFor(rowsOf(csv), "Round")
            .get(PROPERTIES_COLUMN)
            .contains("stewards:team:" + team.getName()),
        csv);
    patch(admin, term, removeOp("/propertyValues"));
    assertNull(withStored(term).getPropertyValues());

    String result = importOf(admin, glossary, csv, false);

    assertFalse(result.contains("failure"), result);
    assertEquals(
        Map.of(
            "region", List.of("EU"),
            "labels", List.of("a;b", "c|d", "say \"hi\"", "plain"),
            "stewards", List.of(team.getId().toString()),
            "notes", List.of("# Title\nline two, with comma")),
        withStored(term).getPropertyValues());
  }

  @Test
  void aNamedPropertyIsSetAndTheOthersAreKept(TestNamespace ns) {
    Glossary glossary = glossary(ns, "csvmerge", region(), labels());
    GlossaryTerm term =
        term(
            glossary, null, "Merge", null, Map.of("region", List.of("EU"), "labels", List.of("x")));
    List<List<String>> rows = rowsOf(exportOf(admin, glossary));
    rowFor(rows, "Merge").set(PROPERTIES_COLUMN, "labels:y|z");

    String result = importOf(admin, glossary, csvOf(rows), false);

    assertFalse(result.contains("failure"), result);
    assertEquals(
        Map.of("region", List.of("EU"), "labels", List.of("y", "z")),
        withStored(term).getPropertyValues());
  }

  @Test
  void anEmptyCellKeepsTheStoredValues(TestNamespace ns) {
    Glossary glossary = glossary(ns, "csvempty", region());
    GlossaryTerm term = term(glossary, null, "Keep", null, Map.of("region", List.of("US")));
    List<List<String>> rows = rowsOf(exportOf(admin, glossary));
    rowFor(rows, "Keep").set(PROPERTIES_COLUMN, "");
    rowFor(rows, "Keep").set(DESCRIPTION_COLUMN, "changed through csv");

    String result = importOf(admin, glossary, csvOf(rows), false);

    assertFalse(result.contains("failure"), result);
    assertEquals(List.of("US"), withStored(term).getPropertyValues().get("region"));
    assertEquals(
        "changed through csv",
        admin.glossaryTerms().get(term.getId().toString(), "").getDescription());
  }

  @Test
  void anEmptyCellKeepsTheValuesAnEarlierRowOfTheSameTermSet(final TestNamespace ns) {
    final Glossary glossary = glossary(ns, "csvrepeat", region());
    final GlossaryTerm term = term(glossary, null, "Twice", null, Map.of("region", List.of("US")));
    final List<List<String>> rows = rowsOf(exportOf(admin, glossary));
    final List<String> first = rowFor(rows, "Twice");
    final List<String> second = new ArrayList<>(first);
    first.set(PROPERTIES_COLUMN, "region:EU");
    second.set(PROPERTIES_COLUMN, "");
    second.set(DESCRIPTION_COLUMN, "second row");
    rows.add(second);

    final String result = importOf(admin, glossary, csvOf(rows), false);

    assertFalse(result.contains("failure"), result);
    assertEquals(List.of("EU"), withStored(term).getPropertyValues().get("region"));
  }

  @Test
  void anOldFileWithoutTheColumnImportsAndKeepsTheStoredValues(TestNamespace ns) {
    Glossary glossary = glossary(ns, "csvold", region());
    GlossaryTerm term = term(glossary, null, "Old", null, Map.of("region", List.of("EU")));
    List<List<String>> rows = rowsOf(exportOf(admin, glossary));
    rows.forEach(row -> row.remove(PROPERTIES_COLUMN));
    rowFor(rows, "Old").set(DESCRIPTION_COLUMN, "from an old file");

    String result = importOf(admin, glossary, csvOf(rows), false);

    assertFalse(result.contains("failure"), result);
    assertEquals(List.of("EU"), withStored(term).getPropertyValues().get("region"));
    assertEquals(
        "from an old file",
        admin.glossaryTerms().get(term.getId().toString(), "").getDescription());
  }

  @Test
  void aBadValueFailsItsRowAndChangesNothing(TestNamespace ns) {
    Glossary glossary = glossary(ns, "csvbad", region(), stewards());
    GlossaryTerm term = term(glossary, null, "Bad", null, Map.of("region", List.of("EU")));
    for (String bad :
        List.of("region:ASIA", "bogus:1", "stewards:team:no-such-team", "stewards:nocolon")) {
      List<List<String>> rows = rowsOf(exportOf(admin, glossary));
      rowFor(rows, "Bad").set(PROPERTIES_COLUMN, bad);

      String result = importOf(admin, glossary, csvOf(rows), false);

      assertTrue(result.contains("failure"), bad + " -> " + result);
      assertEquals(List.of("EU"), withStored(term).getPropertyValues().get("region"));
    }
  }

  @Test
  void aNewTermMissingARequiredValueFailsNamingThePropertyInDryRunAndRealImport(TestNamespace ns) {
    Glossary glossary =
        glossary(
            ns,
            "csvreq",
            property("costCenter", GlossaryTermPropertyDatatype.STRING).withRequired(true));
    String missing = withNewRow(glossary, newRow(glossary, "Needy", ""));

    for (boolean dryRun : List.of(true, false)) {
      String result = importOf(admin, glossary, missing, dryRun);
      assertTrue(result.contains("failure"), result);
      assertTrue(result.contains("costCenter"), result);
    }
    String supplied = withNewRow(glossary, newRow(glossary, "Needy", "costCenter:CC-7"));
    assertFalse(importOf(admin, glossary, supplied, true).contains("failure"));
    assertFalse(importOf(admin, glossary, supplied, false).contains("failure"));
    GlossaryTerm created =
        admin.glossaryTerms().getByName(glossary.getName() + ".Needy", "propertyValues");
    assertEquals(List.of("CC-7"), created.getPropertyValues().get("costCenter"));
  }

  @Test
  void anExistingTermWhoseRowSetsNoPropertiesReimportsWithoutANewRequiredValue(TestNamespace ns) {
    Glossary glossary =
        glossary(ns, "csvlater", property("costCenter", GlossaryTermPropertyDatatype.STRING));
    term(glossary, null, "Older", null, null);
    admin
        .glossaries()
        .patch(
            glossary.getId().toString(),
            patchDocument(op("replace", "/propertyDefinitions/0/required", "true")));
    String reimport = exportOf(admin, glossary);

    for (boolean dryRun : List.of(true, false)) {
      String result = importOf(admin, glossary, reimport, dryRun);
      assertFalse(result.contains("failure"), result);
    }
  }

  @Test
  void anUnchangedRowOfATermWithValuesReimportsButAChangedOneNeedsTheNewRequiredValue(
      TestNamespace ns) {
    Glossary glossary =
        glossary(
            ns, "csvsame", region(), property("costCenter", GlossaryTermPropertyDatatype.STRING));
    term(glossary, null, "Held", null, Map.of("region", List.of("EU")));
    admin
        .glossaries()
        .patch(
            glossary.getId().toString(),
            patchDocument(op("replace", "/propertyDefinitions/1/required", "true")));
    String unchanged = exportOf(admin, glossary);
    assertTrue(unchanged.contains("region:EU"), unchanged);

    for (boolean dryRun : List.of(true, false)) {
      String result = importOf(admin, glossary, unchanged, dryRun);
      assertFalse(result.contains("failure"), result);
    }
    String changed = importOf(admin, glossary, unchanged.replace("region:EU", "region:US"), true);
    assertTrue(changed.contains("failure"), changed);
    assertTrue(changed.contains("costCenter"), changed);
  }

  @Test
  void aRowMayReferenceATermAnEarlierRowOfTheSameFileCreates(TestNamespace ns) {
    Glossary glossary =
        glossary(
            ns,
            "csvearly",
            property("related", GlossaryTermPropertyDatatype.ENTITY_REFERENCE)
                .withEntityTypes(new LinkedHashSet<>(Set.of(Entity.GLOSSARY_TERM))));
    String earlier = glossary.getName() + ".Early";
    String csv =
        withNewRow(glossary, newRow(glossary, "Early", ""))
            .stripTrailing()
            .concat("\n")
            .concat(newRow(glossary, "Late", "related:glossaryTerm:" + earlier))
            .concat("\n");

    for (boolean dryRun : List.of(true, false)) {
      String result = importOf(admin, glossary, csv, dryRun);
      assertFalse(result.contains("failure"), result);
    }
    GlossaryTerm early = admin.glossaryTerms().getByName(earlier, "");
    GlossaryTerm late =
        admin.glossaryTerms().getByName(glossary.getName() + ".Late", "propertyValues");
    assertEquals(List.of(early.getId().toString()), late.getPropertyValues().get("related"));
  }

  @Test
  void aDenyOfEditPropertyValuesBlocksTheRowThatChangesValuesOnly(TestNamespace ns) {
    Glossary glossary = glossary(ns, "csvdeny", region());
    GlossaryTerm term = term(glossary, null, "Guarded", null, Map.of("region", List.of("EU")));
    OpenMetadataClient editor =
        clientWithRules(
            ns,
            "csvdeny",
            rule(Rule.Effect.ALLOW, MetadataOperation.EDIT_ALL, MetadataOperation.VIEW_ALL),
            rule(Rule.Effect.DENY, MetadataOperation.EDIT_PROPERTY_VALUES));
    List<List<String>> rows = rowsOf(exportOf(editor, glossary));
    rowFor(rows, "Guarded").set(PROPERTIES_COLUMN, "region:US");

    for (boolean dryRun : List.of(true, false)) {
      String result = importOf(editor, glossary, csvOf(rows), dryRun);
      assertTrue(result.contains("failure"), result);
    }
    assertEquals(List.of("EU"), withStored(term).getPropertyValues().get("region"));

    rowFor(rows, "Guarded").set(PROPERTIES_COLUMN, "");
    rowFor(rows, "Guarded").set(DESCRIPTION_COLUMN, "description only");
    assertFalse(importOf(editor, glossary, csvOf(rows), false).contains("failure"));
  }

  @Test
  void anEditorWithoutADenyChangesValuesThroughTheFile(TestNamespace ns) {
    Glossary glossary = glossary(ns, "csvallow", region());
    GlossaryTerm term = term(glossary, null, "Open", null, Map.of("region", List.of("EU")));
    OpenMetadataClient editor =
        clientWithRules(
            ns,
            "csvallow",
            rule(Rule.Effect.ALLOW, MetadataOperation.EDIT_ALL, MetadataOperation.VIEW_ALL));
    List<List<String>> rows = rowsOf(exportOf(editor, glossary));
    rowFor(rows, "Open").set(PROPERTIES_COLUMN, "region:US");

    String result = importOf(editor, glossary, csvOf(rows), false);

    assertFalse(result.contains("failure"), result);
    assertEquals(List.of("US"), withStored(term).getPropertyValues().get("region"));
  }

  @Test
  void aReferenceTheExporterMayNotViewIsLeftOutAndSurvivesTheReimport(TestNamespace ns) {
    OpenMetadataClient client = hidingClient(ns);
    User user = admin.users().getByName(clientUserName);
    Team hidden = team(ns, "csvhidden", null);
    Team shown = team(ns, "csvshown", user);
    Glossary glossary = glossary(ns, "csvhide", stewards());
    GlossaryTerm term =
        term(
            glossary,
            null,
            "Seen",
            null,
            Map.of("stewards", List.of(hidden.getId().toString(), shown.getId().toString())));

    String csv = exportOf(client, glossary);
    String cell = rowFor(rowsOf(csv), "Seen").get(PROPERTIES_COLUMN);

    assertEquals("stewards:team:" + shown.getName(), cell);
    assertFalse(csv.contains(hidden.getName()), csv);
    String result = importOf(client, glossary, csv, false);
    assertFalse(result.contains("failure"), result);
    assertEquals(
        List.of(hidden.getId().toString(), shown.getId().toString()),
        withStored(term).getPropertyValues().get("stewards"));
  }

  private String clientUserName;

  private static Rule rule(Rule.Effect effect, MetadataOperation... operations) {
    return new Rule()
        .withName("r" + effect + operations[0])
        .withResources(List.of("all"))
        .withOperations(List.of(operations))
        .withEffect(effect);
  }

  private OpenMetadataClient hidingClient(TestNamespace ns) {
    Rule hide =
        new Rule()
            .withName("hideUnownedTeams")
            .withResources(List.of(Entity.TEAM))
            .withOperations(List.of(MetadataOperation.VIEW_ALL))
            .withEffect(Rule.Effect.DENY)
            .withCondition("!isOwner()");
    return clientWithRules(
        ns,
        "csvhider",
        hide,
        rule(Rule.Effect.ALLOW, MetadataOperation.EDIT_ALL, MetadataOperation.VIEW_ALL));
  }

  private OpenMetadataClient clientWithRules(TestNamespace ns, String label, Rule... rules) {
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.shortPrefix("p_" + label))
                    .withDescription("CSV property access")
                    .withRules(List.of(rules)));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.shortPrefix("r_" + label))
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String name = ns.shortPrefix(label);
    String email = name + "@test.openmetadata.org";
    ns.trackRoot(
        Entity.USER,
        admin
            .users()
            .create(
                new CreateUser().withName(name).withEmail(email).withRoles(List.of(role.getId()))));
    clientUserName = name;
    return SdkClients.createClient(name, email, new String[] {});
  }
}
