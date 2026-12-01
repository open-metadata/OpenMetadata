package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.STORED_FIELDS;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.op;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patch;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patchDocument;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.property;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.removeOp;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.term;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.withEffective;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.withStored;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.GlossaryTermPropertyImpact;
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
import org.openmetadata.schema.type.EffectiveGlossaryTermProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ConflictException;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Glossary-level properties, values that are never inherited, strict required properties,
 * reference and markdown values, and the four property operations.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class GlossaryPropertiesIT {
  private final OpenMetadataClient admin = SdkClients.adminClient();

  private Glossary glossary(TestNamespace ns, String prefix, GlossaryTermProperty... definitions) {
    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.shortPrefix(prefix))
            .withDescription("Glossary for property tests")
            .withPropertyDefinitions(definitions.length == 0 ? null : List.of(definitions));
    return ns.trackRoot(Entity.GLOSSARY, admin.glossaries().create(create));
  }

  private Glossary storedGlossary(Glossary glossary) {
    return admin.glossaries().get(glossary.getId().toString(), "propertyDefinitions");
  }

  private static EffectiveGlossaryTermProperty effective(GlossaryTerm term, String name) {
    return term.getEffectiveProperties().stream()
        .filter(entry -> entry.getProperty().getName().equals(name))
        .findFirst()
        .orElse(null);
  }

  private GlossaryTermPropertyImpact impact(String path) {
    return JsonUtils.readValue(
        admin.getHttpClient().executeForString(HttpMethod.GET, path, null),
        GlossaryTermPropertyImpact.class);
  }

  @Test
  void glossaryPropertiesApplyToEveryTermAndValuesAreNeverInherited(TestNamespace ns) {
    Glossary glossary =
        glossary(ns, "scope", property("owner", GlossaryTermPropertyDatatype.STRING));
    GlossaryTerm parent = term(glossary, null, "Parent", null, Map.of("owner", List.of("finance")));
    GlossaryTerm child = term(glossary, parent, "Child", null, null);

    EffectiveGlossaryTermProperty onParent = effective(withEffective(admin, parent), "owner");
    EffectiveGlossaryTermProperty onChild = effective(withEffective(admin, child), "owner");

    assertEquals(List.of("finance"), onParent.getValues());
    assertEquals(
        glossary.getFullyQualifiedName(), onParent.getDeclaredBy().getFullyQualifiedName());
    assertEquals(List.of(), onChild.getValues());
    assertTrue(onChild.getInherited());
    assertEquals(1, storedGlossary(glossary).getPropertyDefinitions().size());
  }

  @Test
  void aGlossaryDefinitionThatCarriesInheritableIsRejected(TestNamespace ns) {
    assertThrows(
        InvalidRequestException.class,
        () ->
            glossary(
                ns,
                "inheritable",
                property("owner", GlossaryTermPropertyDatatype.STRING).withInheritable(true)));
  }

  @Test
  void aTermNameThatClashesWithAGlossaryPropertyIsAConflictAndSoIsTheReverse(TestNamespace ns) {
    Glossary glossary =
        glossary(ns, "clash", property("owner", GlossaryTermPropertyDatatype.STRING));
    GlossaryTerm existing =
        term(
            glossary,
            null,
            "Existing",
            List.of(property("Tier", GlossaryTermPropertyDatatype.STRING)),
            null);

    assertThrows(
        ConflictException.class,
        () ->
            term(
                glossary,
                null,
                "Clashing",
                List.of(property("OWNER", GlossaryTermPropertyDatatype.STRING)),
                null));
    assertThrows(
        ConflictException.class,
        () ->
            admin
                .glossaries()
                .patch(
                    glossary.getId().toString(),
                    patchDocument(
                        op(
                            "add",
                            "/propertyDefinitions/-",
                            "{\"name\":\"tier\",\"datatype\":\"string\"}"))));
    assertEquals(1, storedGlossary(glossary).getPropertyDefinitions().size());
    assertEquals("Existing", existing.getName());
  }

  @Test
  void deletingAGlossaryPropertyRemovesTheValuesOfItsTermsAndTheImpactCountsThem(TestNamespace ns) {
    Glossary glossary =
        glossary(ns, "delete", property("owner", GlossaryTermPropertyDatatype.STRING));
    GlossaryTerm with = term(glossary, null, "With", null, Map.of("owner", List.of("a")));
    term(glossary, with, "Without", null, null);

    GlossaryTermPropertyImpact impact =
        impact("/v1/glossaries/" + glossary.getId() + "/propertyDefinitions/owner/impact");
    admin
        .glossaries()
        .patch(
            glossary.getId().toString(),
            patchDocument(
                op("test", "/propertyDefinitions/0/name", "\"owner\""),
                "{\"op\":\"remove\",\"path\":\"/propertyDefinitions/0\"}"));

    assertEquals(1, impact.getTermsWithValues());
    assertEquals(1, impact.getTermsMissingValue());
    assertNull(GlossaryTermPropertyFixtures.stored(with.getId()).getPropertyValues());
  }

  @Test
  void requiredIsEnforcedOnCreateAndEveryUpdateExceptDelete(TestNamespace ns) {
    Glossary glossary = glossary(ns, "required");
    GlossaryTerm early = term(glossary, null, "Early", null, null);
    GlossaryTerm doomed = term(glossary, null, "Doomed", null, null);

    admin
        .glossaries()
        .patch(
            glossary.getId().toString(),
            patchDocument(
                op(
                    "add",
                    "/propertyDefinitions",
                    "[{\"name\":\"owner\",\"datatype\":\"string\",\"required\":true}]")));

    InvalidRequestException create =
        assertThrows(InvalidRequestException.class, () -> term(glossary, null, "Late", null, null));
    assertTrue(create.getMessage().contains("owner"), create.getMessage());
    assertThrows(
        InvalidRequestException.class,
        () -> patch(admin, early, op("add", "/description", "\"changed\"")));
    GlossaryTerm filled =
        patch(
            admin,
            early,
            op("add", "/propertyValues", "{\"owner\":[\"finance\"]}"),
            op("add", "/description", "\"changed\""));
    assertEquals("changed", filled.getDescription());
    admin.glossaries().get(glossary.getId().toString());
    admin.glossaryTerms().delete(doomed.getId().toString());
    assertTrue(admin.glossaryTerms().get(doomed.getId().toString(), "", "all").getDeleted());
  }

  @Test
  void markdownValuesHoldUpToSixtyFiveThousandCharacters(TestNamespace ns) {
    Glossary glossary =
        glossary(ns, "markdown", property("notes", GlossaryTermPropertyDatatype.MARKDOWN));
    GlossaryTerm term = term(glossary, null, "Notes", null, null);
    String longest = "x".repeat(65_536);

    patch(admin, term, op("add", "/propertyValues", "{\"notes\":[\"" + longest + "\"]}"));

    assertEquals(65_536, withStored(term).getPropertyValues().get("notes").getFirst().length());
    assertThrows(
        InvalidRequestException.class,
        () -> patch(admin, term, op("add", "/propertyValues/notes", "[\"" + longest + "x\"]")));
  }

  @Test
  void referenceValuesNameStoredEntitiesOfTheListedTypesAndDropWhenTheTargetIsHardDeleted(
      TestNamespace ns) {
    Team team = team(ns, "refTarget", null);
    Team other = team(ns, "refOther", null);
    Glossary glossary =
        glossary(
            ns,
            "reference",
            property("steward", GlossaryTermPropertyDatatype.ENTITY_REFERENCE)
                .withEntityTypes(new LinkedHashSet<>(Set.of(Entity.TEAM)))
                .withMultiValued(true));
    GlossaryTerm term =
        term(
            glossary,
            null,
            "Held",
            null,
            Map.of("steward", List.of(team.getId().toString(), other.getId().toString())));

    GlossaryTerm read = withEffective(admin, term);
    assertEquals(
        Set.of(team.getId(), other.getId()),
        Set.copyOf(
            effective(read, "steward").getReferences().stream()
                .map(EntityReference::getId)
                .toList()));
    assertThrows(
        InvalidRequestException.class,
        () ->
            patch(
                admin,
                term,
                op("add", "/propertyValues/steward", "[\"" + UUID.randomUUID() + "\"]")));
    assertThrows(
        InvalidRequestException.class,
        () ->
            patch(
                admin,
                term,
                op(
                    "add",
                    "/propertyValues/steward",
                    "[\""
                        + SdkClients.adminClient().users().list().getData().getFirst().getId()
                        + "\"]")));

    admin
        .teams()
        .delete(team.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    assertEquals(
        List.of(other.getId().toString()),
        effective(withEffective(admin, term), "steward").getValues());
    patch(admin, term, op("add", "/description", "\"rewritten\""));
    assertEquals(
        List.of(other.getId().toString()), withStored(term).getPropertyValues().get("steward"));
  }

  @Test
  void aCallerWhoMayNotViewAReferenceTargetDoesNotSeeItAndKeepsItWhenWriting(TestNamespace ns) {
    User editor = editorHidingUnownedTeams(ns);
    OpenMetadataClient client =
        SdkClients.createClient(editor.getEmail(), editor.getEmail(), new String[] {});
    Team hidden = team(ns, "hidden", null);
    Team shown = team(ns, "shown", editor.getEntityReference());
    Glossary glossary =
        glossary(
            ns,
            "hiding",
            property("steward", GlossaryTermPropertyDatatype.ENTITY_REFERENCE)
                .withEntityTypes(new LinkedHashSet<>(Set.of(Entity.TEAM)))
                .withMultiValued(true));
    GlossaryTerm term =
        term(
            glossary,
            null,
            "Guarded",
            null,
            Map.of("steward", List.of(hidden.getId().toString(), shown.getId().toString())));

    GlossaryTerm seen =
        client.glossaryTerms().get(term.getId().toString(), "propertyValues,effectiveProperties");
    assertEquals(List.of(shown.getId().toString()), seen.getPropertyValues().get("steward"));
    assertEquals(List.of(shown.getId().toString()), effective(seen, "steward").getValues());

    patch(client, term, op("replace", "/propertyValues/steward/0", "\"" + shown.getId() + "\""));

    assertEquals(
        Set.of(hidden.getId().toString(), shown.getId().toString()),
        Set.copyOf(withStored(term).getPropertyValues().get("steward")));
  }

  @Test
  void eachOfTheFourOperationsIsCheckedOnItsOwnAndADenyBeatsEditAll(TestNamespace ns) {
    Glossary glossary = glossary(ns, "ops", property("owner", GlossaryTermPropertyDatatype.STRING));
    GlossaryTerm term = term(glossary, null, "Ops", null, null);
    OpenMetadataClient creator =
        clientWith(ns, "creator", rule("c", Rule.Effect.ALLOW, MetadataOperation.CREATE_PROPERTY));
    OpenMetadataClient valueEditor =
        clientWith(
            ns, "values", rule("v", Rule.Effect.ALLOW, MetadataOperation.EDIT_PROPERTY_VALUES));
    OpenMetadataClient deleter =
        clientWith(ns, "deleter", rule("d", Rule.Effect.ALLOW, MetadataOperation.DELETE_PROPERTY));
    OpenMetadataClient denied =
        clientWith(
            ns,
            "denied",
            rule("all", Rule.Effect.ALLOW, MetadataOperation.EDIT_ALL),
            rule("no", Rule.Effect.DENY, MetadataOperation.DELETE_PROPERTY));
    String define =
        op("add", "/propertyDefinitions", "[{\"name\":\"tier\",\"datatype\":\"string\"}]");
    String setValue = op("add", "/propertyValues", "{\"owner\":[\"a\"]}");

    patch(creator, term, define);
    assertThrows(ForbiddenException.class, () -> patch(creator, term, setValue));
    patch(valueEditor, term, setValue);
    assertThrows(
        ForbiddenException.class,
        () ->
            patch(
                valueEditor,
                term,
                op("test", "/propertyDefinitions/0/name", "\"tier\""),
                "{\"op\":\"remove\",\"path\":\"/propertyDefinitions/0\"}"));
    assertThrows(
        ForbiddenException.class,
        () ->
            patch(
                denied,
                term,
                op("test", "/propertyDefinitions/0/name", "\"tier\""),
                "{\"op\":\"remove\",\"path\":\"/propertyDefinitions/0\"}"));
    patch(
        deleter,
        term,
        op("test", "/propertyDefinitions/0/name", "\"tier\""),
        "{\"op\":\"remove\",\"path\":\"/propertyDefinitions/0\"}");
    assertNull(withStored(term).getPropertyDefinitions());
  }

  @Test
  void aSecondGlossaryPatchInTheSameSessionKeepsTheValuesOfAPropertyTheFirstAdded(
      TestNamespace ns) {
    Glossary glossary = glossary(ns, "session");
    GlossaryTerm term = term(glossary, null, "Holder", null, null);
    String glossaryId = glossary.getId().toString();
    admin
        .glossaries()
        .patch(
            glossaryId,
            patchDocument(
                op(
                    "add",
                    "/propertyDefinitions",
                    "[{\"name\":\"owner\",\"datatype\":\"string\"}]")));
    patch(admin, term, op("add", "/propertyValues", "{\"owner\":[\"finance\"]}"));

    admin.glossaries().patch(glossaryId, patchDocument(op("add", "/description", "\"edited\"")));

    assertEquals(List.of("finance"), withStored(term).getPropertyValues().get("owner"));
  }

  @Test
  void aPropertyDeletedAndRedeclaredWithAnotherTypeInOneSessionIsCheckedAgainstTheStoredGlossary(
      TestNamespace ns) {
    Glossary glossary =
        glossary(ns, "redeclare", property("size", GlossaryTermPropertyDatatype.INTEGER));
    String glossaryId = glossary.getId().toString();
    admin
        .glossaries()
        .patch(
            glossaryId,
            patchDocument(
                op("test", "/propertyDefinitions/0/name", "\"size\""),
                removeOp("/propertyDefinitions/0")));

    admin
        .glossaries()
        .patch(
            glossaryId,
            patchDocument(
                op(
                    "add",
                    "/propertyDefinitions",
                    "[{\"name\":\"size\",\"datatype\":\"string\"}]")));

    assertEquals(
        GlossaryTermPropertyDatatype.STRING,
        storedGlossary(glossary).getPropertyDefinitions().getFirst().getDatatype());
  }

  @Test
  void renamingAGlossaryAndDeletingAPropertyInOnePatchRemovesTheValuesOfItsTerms(TestNamespace ns) {
    Glossary glossary =
        glossary(ns, "renamed", property("owner", GlossaryTermPropertyDatatype.STRING));
    GlossaryTerm term = term(glossary, null, "Holder", null, Map.of("owner", List.of("a")));

    admin
        .glossaries()
        .patch(
            glossary.getId().toString(),
            patchDocument(
                op("replace", "/name", "\"" + ns.shortPrefix("renamedTo") + "\""),
                op("test", "/propertyDefinitions/0/name", "\"owner\""),
                removeOp("/propertyDefinitions/0")));

    assertNull(GlossaryTermPropertyFixtures.stored(term.getId()).getPropertyValues());
  }

  @Test
  void aCopyOutOfADefinitionIntoAnotherFieldNeedsTheOperationOfThatField(TestNamespace ns) {
    Glossary glossary =
        glossary(ns, "copy", property("owner", GlossaryTermPropertyDatatype.STRING));
    GlossaryTerm term =
        term(
            glossary,
            null,
            "Copy",
            List.of(property("tier", GlossaryTermPropertyDatatype.STRING)),
            null);
    OpenMetadataClient viewer =
        clientWith(
            ns,
            "basic",
            rule("b", Rule.Effect.ALLOW, MetadataOperation.VIEW_BASIC)
                .withResources(List.of(Entity.GLOSSARY, Entity.GLOSSARY_TERM)));
    String copy = "{\"op\":\"copy\",\"from\":\"/propertyDefinitions/0/name\",\"path\":\"/name\"}";

    assertThrows(ForbiddenException.class, () -> patch(viewer, term, copy));
    assertThrows(
        ForbiddenException.class,
        () -> viewer.glossaries().patch(glossary.getId().toString(), patchDocument(copy)));
  }

  @Test
  void searchHidesTheReferenceValuesTheCallerMayNotView(TestNamespace ns) {
    User editor = editorHidingUnownedTeams(ns);
    OpenMetadataClient client =
        SdkClients.createClient(editor.getEmail(), editor.getEmail(), new String[] {});
    Team hidden = team(ns, "shidden", null);
    Team shown = team(ns, "sshown", editor.getEntityReference());
    Glossary glossary = glossary(ns, "searching", stewardProperty());
    GlossaryTerm term =
        term(
            glossary,
            null,
            "Findable",
            null,
            Map.of("steward", List.of(hidden.getId().toString(), shown.getId().toString())));

    String body =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/glossaryTerms/search",
                null,
                RequestOptions.builder()
                    .queryParam("q", "Findable")
                    .queryParam("glossaryFqn", glossary.getFullyQualifiedName())
                    .queryParam("fields", "propertyValues")
                    .build());

    JsonNode found = JsonUtils.readTree(body).get("data").get(0);
    assertEquals(term.getId().toString(), found.get("id").asText());
    assertEquals(
        List.of(shown.getId().toString()),
        List.of(found.get("propertyValues").get("steward").get(0).asText()));
    assertEquals(1, found.get("propertyValues").get("steward").size());
  }

  @Test
  void listingTermsHidesTheReferenceValuesTheCallerMayNotView(TestNamespace ns) {
    User editor = editorHidingUnownedTeams(ns);
    OpenMetadataClient client =
        SdkClients.createClient(editor.getEmail(), editor.getEmail(), new String[] {});
    Team hidden = team(ns, "lhidden", null);
    Team shown = team(ns, "lshown", editor.getEntityReference());
    Glossary glossary = glossary(ns, "listing", stewardProperty());
    term(
        glossary,
        null,
        "Listed",
        null,
        Map.of("steward", List.of(hidden.getId().toString(), shown.getId().toString())));

    String body =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/glossaryTerms",
                null,
                RequestOptions.builder()
                    .queryParam("directChildrenOf", glossary.getFullyQualifiedName())
                    .queryParam("fields", "propertyValues")
                    .build());

    JsonNode steward =
        JsonUtils.readTree(body).get("data").get(0).get("propertyValues").get("steward");
    assertEquals(1, steward.size());
    assertEquals(shown.getId().toString(), steward.get(0).asText());
  }

  @Test
  void createManyNeedsCreatePropertyForDeclaredDefinitions(TestNamespace ns) {
    Glossary glossary = glossary(ns, "many");
    OpenMetadataClient creator =
        clientWith(ns, "creates", rule("c", Rule.Effect.ALLOW, MetadataOperation.CREATE));
    CreateGlossaryTerm declaring =
        GlossaryTermPropertyFixtures.createRequest(
            glossary,
            null,
            "Declares",
            List.of(property("tier", GlossaryTermPropertyDatatype.STRING)),
            null);
    CreateGlossaryTerm plain =
        GlossaryTermPropertyFixtures.createRequest(glossary, null, "Plain", null, null);

    assertThrows(
        ForbiddenException.class,
        () ->
            creator
                .getHttpClient()
                .executeForString(
                    HttpMethod.POST, "/v1/glossaryTerms/createMany", List.of(declaring)));
    creator
        .getHttpClient()
        .executeForString(HttpMethod.POST, "/v1/glossaryTerms/createMany", List.of(plain));
  }

  @Test
  void aSingleValuedValueTheCallerSetsReplacesTheOneItMayNotView(TestNamespace ns) {
    User editor = editorHidingUnownedTeams(ns);
    OpenMetadataClient client =
        SdkClients.createClient(editor.getEmail(), editor.getEmail(), new String[] {});
    Team hidden = team(ns, "single_hidden", null);
    Team shown = team(ns, "single_shown", editor.getEntityReference());
    Glossary glossary =
        glossary(ns, "single", stewardProperty().withName("lead").withMultiValued(false));
    GlossaryTerm term =
        term(glossary, null, "Led", null, Map.of("lead", List.of(hidden.getId().toString())));

    patch(client, term, op("add", "/propertyValues/lead", "[\"" + shown.getId() + "\"]"));

    assertEquals(
        List.of(shown.getId().toString()), withStored(term).getPropertyValues().get("lead"));
  }

  @Test
  void aGetThenPutNeedsNoRightToEditValuesWhenTheCallerWasShownLessThanIsStored(TestNamespace ns) {
    OpenMetadataClient client = editorHidingTeamsAndDenyingValueEdits(ns);
    Team hidden = team(ns, "put_hidden", null);
    Glossary glossary = glossary(ns, "putting", stewardProperty());
    GlossaryTerm term =
        term(glossary, null, "Held", null, Map.of("steward", List.of(hidden.getId().toString())));
    GlossaryTerm read = client.glossaryTerms().get(term.getId().toString(), STORED_FIELDS);

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/glossaryTerms",
            GlossaryTermPropertyFixtures.createRequest(
                glossary, null, "Held", read.getPropertyDefinitions(), read.getPropertyValues()));

    assertEquals(
        List.of(hidden.getId().toString()), withStored(term).getPropertyValues().get("steward"));
  }

  private static GlossaryTermProperty stewardProperty() {
    return property("steward", GlossaryTermPropertyDatatype.ENTITY_REFERENCE)
        .withEntityTypes(new LinkedHashSet<>(Set.of(Entity.TEAM)))
        .withMultiValued(true);
  }

  private OpenMetadataClient editorHidingTeamsAndDenyingValueEdits(TestNamespace ns) {
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.shortPrefix("p_deny"))
                    .withDescription("Hides teams, edits all, denies value edits")
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("hideUnownedTeams")
                                .withResources(List.of(Entity.TEAM))
                                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                                .withEffect(Rule.Effect.DENY)
                                .withCondition("!isOwner()"),
                            rule("all", Rule.Effect.ALLOW, MetadataOperation.EDIT_ALL),
                            rule("no", Rule.Effect.DENY, MetadataOperation.EDIT_PROPERTY_VALUES))));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.shortPrefix("r_deny"))
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String name = ns.shortPrefix("denier");
    String email = name + "@test.openmetadata.org";
    ns.trackRoot(
        Entity.USER,
        admin
            .users()
            .create(
                new CreateUser().withName(name).withEmail(email).withRoles(List.of(role.getId()))));
    return SdkClients.createClient(name, email, new String[] {});
  }

  private Team team(TestNamespace ns, String name, EntityReference owner) {
    CreateTeam request =
        new CreateTeam().withName(ns.shortPrefix(name)).withTeamType(CreateTeam.TeamType.GROUP);
    if (owner != null) {
      request.withOwners(List.of(owner));
    }
    return ns.trackRoot(Entity.TEAM, admin.teams().create(request));
  }

  private static Rule rule(String name, Rule.Effect effect, MetadataOperation... operations) {
    return new Rule()
        .withName(name)
        .withResources(List.of(Entity.GLOSSARY_TERM))
        .withOperations(List.of(operations))
        .withEffect(effect);
  }

  private OpenMetadataClient clientWith(TestNamespace ns, String label, Rule... rules) {
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.shortPrefix("p_" + label))
                    .withDescription("Property operations")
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
    return SdkClients.createClient(name, email, new String[] {});
  }

  private User editorHidingUnownedTeams(TestNamespace ns) {
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.shortPrefix("p_hide"))
                    .withDescription("Hides the teams the user does not own")
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("hideUnownedTeams")
                                .withResources(List.of(Entity.TEAM))
                                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                                .withEffect(Rule.Effect.DENY)
                                .withCondition("!isOwner()"),
                            rule(
                                "edit",
                                Rule.Effect.ALLOW,
                                MetadataOperation.EDIT_PROPERTY_VALUES))));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.shortPrefix("r_hide"))
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String name = ns.shortPrefix("hider");
    return ns.trackRoot(
        Entity.USER,
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.openmetadata.org")
                    .withRoles(List.of(role.getId()))));
  }
}
