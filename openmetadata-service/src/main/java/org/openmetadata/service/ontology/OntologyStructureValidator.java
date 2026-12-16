package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.apache.jena.vocabulary.OWL2;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.api.data.OntologyConceptDeleteImpact;
import org.openmetadata.schema.api.data.OntologyProfileReport;
import org.openmetadata.schema.api.data.OntologyReleaseStructureReport;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyAxiomType;
import org.openmetadata.schema.type.OntologyProfileViolation;
import org.openmetadata.schema.type.OntologyProfileViolationCode;
import org.openmetadata.schema.type.OntologyProfileViolationSeverity;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyReferenceRole;
import org.openmetadata.schema.type.OntologyReleaseMember;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.schema.type.OntologyReleaseStructureIssue;
import org.openmetadata.service.exception.OntologyValidationException;
import org.openmetadata.service.rdf.OwlEntityDeclarations;
import org.openmetadata.service.rdf.OwlEntityDeclarations.EntityKind;

/** Structural and OWL 2 DL checks for the supported authoring model; no logical reasoning. */
public final class OntologyStructureValidator {
  private static final int MAX_FINDINGS = 1000;
  private static final Set<String> INDIVIDUAL_IDENTITY =
      Set.of(OWL2.sameAs.getURI(), OWL2.differentFrom.getURI());

  private final Set<String> concepts;
  private final Map<String, List<OntologyProperty>> properties;
  private final OntologyPropertyHierarchy propertyHierarchy;
  private final OntologyClassHierarchy hierarchy;
  private final List<OntologyReleaseStructureIssue> findings = new ArrayList<>();
  private final Map<UUID, List<OntologyDisjointnessClashes.Clash>> clashesBySubject;
  private int violationCount;

  private OntologyStructureValidator(
      final List<Definition> definitions, final boolean blockOnClashes) {
    clashesBySubject =
        blockOnClashes
            ? OntologyDisjointnessClashes.find(definitions.stream().map(Definition::value).toList())
                .stream()
                .collect(Collectors.groupingBy(clash -> clash.subject().getId()))
            : Map.of();
    hierarchy = new OntologyClassHierarchy(definitions.stream().map(Definition::value).toList());
    concepts =
        definitions.stream()
            .map(Definition::value)
            .filter(OntologyConcept.class::isInstance)
            .map(concept -> ((OntologyConcept) concept).getIri().toString())
            .collect(Collectors.toUnmodifiableSet());
    properties =
        definitions.stream()
            .map(Definition::value)
            .filter(OntologyProperty.class::isInstance)
            .map(OntologyProperty.class::cast)
            .collect(Collectors.groupingBy(property -> property.getIri().toString()));
    propertyHierarchy =
        new OntologyPropertyHierarchy(properties.values().stream().flatMap(List::stream).toList());
  }

  public static OntologyReleaseStructureReport validate(
      final OntologyRelease release, final List<OntologyReleaseMember> members) {
    OntologyReleaseReader.requireBounds(
        members.size(), members.stream().mapToLong(OntologyReleaseMember::getPayloadBytes).sum());
    final var definitions =
        members.stream()
            .sorted(
                Comparator.comparing(
                        (OntologyReleaseMember member) -> member.getReleaseId().toString())
                    .thenComparing(member -> member.getMemberKind().value())
                    .thenComparing(member -> member.getMemberId().toString()))
            .map(member -> new Definition(member, OntologyReleaseReader.definition(member)))
            .toList();
    final var validator = new OntologyStructureValidator(definitions, true);
    definitions.forEach(validator::validate);
    return new OntologyReleaseStructureReport()
        .withReleaseId(release.getId())
        .withContentDigest(release.getContentDigest())
        .withValid(validator.violationCount == 0)
        .withViolationCount(validator.violationCount)
        .withViolations(List.copyOf(validator.findings));
  }

  public static void requireValid(
      final OntologyRelease release, final List<OntologyReleaseMember> members) {
    final var report = validate(release, members);
    if (!report.getValid()) {
      throw new OntologyValidationException(report.getViolationCount(), report.getViolations());
    }
  }

  public static void requireValidWorking(final List<OntologyDefinition> values) {
    requireValidWorking(
        values, values.stream().map(OntologyDefinition::getId).collect(Collectors.toSet()));
  }

  public static void requireValidWorking(
      final List<OntologyDefinition> values, final Set<UUID> affected) {
    final var validator = validateWorkingDefinitions(values, affected);
    if (validator.violationCount != 0) {
      throw new OntologyValidationException(validator.violationCount, validator.findings);
    }
  }

  /**
   * The first error each affected definition draws from the checks a save runs, by definition id.
   * An import uses it to drop what applying would refuse before it writes the plan.
   */
  public static Map<UUID, String> workingErrors(
      final List<OntologyDefinition> values, final Set<UUID> affected) {
    final Map<UUID, String> errors = new LinkedHashMap<>();
    validateWorkingDefinitions(values, affected).findings.stream()
        .filter(
            issue -> issue.getViolation().getSeverity() == OntologyProfileViolationSeverity.ERROR)
        .forEach(
            issue -> errors.putIfAbsent(issue.getMemberId(), issue.getViolation().getMessage()));
    return errors;
  }

  public static OntologyProfileReport validateWorking(final List<OntologyDefinition> values) {
    return validateWorking(
        values, values.stream().map(OntologyDefinition::getId).collect(Collectors.toSet()));
  }

  public static OntologyProfileReport validateWorking(
      final List<OntologyDefinition> values, final Set<UUID> affected) {
    final var validator = validateWorkingDefinitions(values, affected);
    final var violations =
        new ArrayList<>(
            validator.findings.stream().map(OntologyReleaseStructureIssue::getViolation).toList());
    OntologyDisjointnessClashes.find(values)
        .forEach(
            clash ->
                violations.add(
                    clashViolation(clash).withSeverity(OntologyProfileViolationSeverity.WARNING)));
    return new OntologyProfileReport()
        .withValid(validator.violationCount == 0)
        .withViolations(List.copyOf(violations));
  }

  /**
   * Checks every definition of a working draft the way capture will, so a clash that a single
   * save could not see (a new subclass edge above classes already under a disjoint pair) shows up
   * before the release is captured. Clashes are errors here because capture rejects them.
   */
  public static OntologyProfileReport validateDraft(final List<OntologyDefinition> values) {
    final var validator =
        validateWorkingDefinitions(
            values, values.stream().map(OntologyDefinition::getId).collect(Collectors.toSet()));
    final var violations =
        new ArrayList<>(
            validator.findings.stream().map(OntologyReleaseStructureIssue::getViolation).toList());
    OntologyDisjointnessClashes.find(values)
        .forEach(clash -> violations.add(clashViolation(clash)));
    return new OntologyProfileReport()
        .withValid(violations.isEmpty())
        .withViolations(List.copyOf(violations));
  }

  private static OntologyProfileViolation clashViolation(
      final OntologyDisjointnessClashes.Clash clash) {
    return new OntologyProfileViolation()
        .withCode(OntologyProfileViolationCode.DISJOINT_CLASH)
        .withPath("/expressions")
        .withMessage(clash.message())
        .withConceptIds(clash.conceptIds())
        .withSeverity(OntologyProfileViolationSeverity.ERROR);
  }

  private static OntologyStructureValidator validateWorkingDefinitions(
      final List<OntologyDefinition> values, final Set<UUID> affected) {
    final var definitions =
        values.stream()
            .map(
                value ->
                    new Definition(
                        new OntologyReleaseMember()
                            .withMemberId(value.getId())
                            .withMemberKind(
                                switch (value) {
                                  case Ontology ontology -> MemberKind.ONTOLOGY;
                                  case OntologyConcept concept -> MemberKind.CONCEPT;
                                  case OntologyProperty property -> MemberKind.PROPERTY;
                                  case OntologyAxiom axiom -> MemberKind.AXIOM;
                                  case OntologyShape shape -> MemberKind.SHAPE;
                                  default -> throw new IllegalArgumentException(
                                      "Unsupported ontology definition");
                                }),
                        value))
            .toList();
    final var validator = new OntologyStructureValidator(definitions, false);
    definitions.stream()
        .filter(definition -> affected.contains(definition.value().getId()))
        .forEach(validator::validate);
    return validator;
  }

  /**
   * Classifies what deleting {@code concept} touches. {@code context} holds the definitions that
   * name its IRI plus the concepts declared by the subjects of those axioms; anything else in it is
   * ignored. Axioms are removed with the concept, so the caller deletes {@code relationships} and
   * {@code rules} before the concept itself.
   */
  public static OntologyConceptDeleteImpact deletionImpact(
      final OntologyConcept concept, final List<? extends OntologyDefinition> context) {
    final String iri = concept.getIri().toString();
    final var children = new ArrayList<EntityReference>();
    final var relationships = new ArrayList<EntityReference>();
    final var rules = new ArrayList<EntityReference>();
    final var blockers = new ArrayList<EntityReference>();
    final Map<String, List<OntologyConcept>> declared =
        context.stream()
            .filter(OntologyConcept.class::isInstance)
            .map(OntologyConcept.class::cast)
            .filter(other -> !other.getId().equals(concept.getId()))
            .collect(Collectors.groupingBy(other -> other.getIri().toString()));
    final var ordered =
        context.stream()
            .sorted(
                Comparator.comparing(
                    (OntologyDefinition value) -> String.valueOf(value.getName()),
                    String.CASE_INSENSITIVE_ORDER))
            .toList();
    for (final OntologyDefinition value : ordered) {
      if (value.getId().equals(concept.getId()) || Boolean.TRUE.equals(value.getDeleted())) {
        continue;
      }
      switch (value) {
        case OntologyAxiom axiom -> {
          if (OntologyReferences.collect(axiom).stream()
              .noneMatch(reference -> reference.getIri().toString().equals(iri))) {
            break;
          }
          final boolean hierarchy = axiom.getAxiomType() == OntologyAxiomType.SUBCLASS_OF;
          (hierarchy ? relationships : rules).add(axiom.getEntityReference());
          if (hierarchy
              && axiom.getSubjectIri() != null
              && OntologyClassHierarchy.namedParents(axiom).stream()
                  .anyMatch(parent -> parent.toString().equals(iri))) {
            declared
                .getOrDefault(axiom.getSubjectIri().toString(), List.of())
                .forEach(child -> children.add(child.getEntityReference()));
          }
        }
        case OntologyProperty property -> {
          if (names(property.getDomain(), iri) || names(property.getRange(), iri)) {
            blockers.add(property.getEntityReference());
          }
        }
        case OntologyConcept other -> {
          if (other.getReplacedBy() != null && other.getReplacedBy().toString().equals(iri)) {
            blockers.add(other.getEntityReference());
          }
        }
        case OntologyShape shape -> {
          if (OntologyReferences.collect(shape).stream()
              .anyMatch(reference -> reference.getIri().toString().equals(iri))) {
            blockers.add(shape.getEntityReference());
          }
        }
        default -> {}
      }
    }
    return new OntologyConceptDeleteImpact()
        .withConcept(concept.getEntityReference())
        .withChildren(children.stream().distinct().toList())
        .withRelationships(relationships)
        .withRules(rules)
        .withBlockers(blockers);
  }

  private static boolean names(final List<URI> iris, final String iri) {
    return listOrEmpty(iris).stream().anyMatch(value -> value.toString().equals(iri));
  }

  private void validate(final Definition definition) {
    hierarchy.validate(definition.value(), violation -> add(definition.member(), violation));
    switch (definition.value()) {
      case OntologyConcept concept -> {
        requireReplacement(
            definition.member(),
            concept.getIri(),
            concept.getReplacedBy(),
            concepts::contains,
            OntologyProfileViolationCode.UNDECLARED_CLASS);
        clashesBySubject
            .getOrDefault(concept.getId(), List.of())
            .forEach(clash -> add(definition.member(), clashViolation(clash)));
      }
      case OntologyProperty property -> {
        validateProperty(definition.member(), property);
        requireReplacement(
            definition.member(),
            property.getIri(),
            property.getReplacedBy(),
            properties::containsKey,
            OntologyProfileViolationCode.UNDECLARED_PROPERTY);
      }
      case OntologyAxiom axiom -> validateAxiom(definition.member(), axiom);
      case OntologyShape shape -> validateShape(definition.member(), shape);
      default -> {}
    }
  }

  private void requireReplacement(
      final OntologyReleaseMember member,
      final URI iri,
      final URI replacement,
      final Predicate<String> declared,
      final OntologyProfileViolationCode code) {
    if (replacement != null
        && (replacement.toString().equals(iri.toString())
            || !declared.test(replacement.toString()))) {
      add(
          member,
          code,
          "/replacedBy",
          "A replacement must be another definition of the same kind in this ontology: "
              + replacement);
    }
  }

  private void validateAxiom(final OntologyReleaseMember member, final OntologyAxiom axiom) {
    final var guard = new OwlProfileGuard(this::property, propertyHierarchy::isNonSimple);
    final var report = guard.validate(axiom);
    report.getViolations().forEach(violation -> add(member, violation));
    if (report.getValid()) {
      OntologyReferences.collect(axiom).stream()
          .filter(reference -> reference.getRole() == OntologyReferenceRole.PROPERTY)
          .filter(reference -> !isIdentityAssertion(axiom))
          .forEach(reference -> requireProperty(member, reference.getIri(), null, "/propertyIri"));
    }
  }

  /**
   * A shape holds up only if the class it targets and every class and property it names exist in
   * the same release, and its constraints can be satisfied at all.
   */
  private void validateShape(final OntologyReleaseMember member, final OntologyShape shape) {
    OntologyShapeRules.validate(shape).forEach(violation -> add(member, violation));
    requireClass(member, shape.getTargetConcept(), "/targetConcept");
    final var constraints = listOrEmpty(shape.getConstraints());
    for (int index = 0; index < constraints.size(); index++) {
      final var constraint = constraints.get(index);
      if (constraint == null) {
        continue;
      }
      final String path = "/constraints/" + index;
      if (constraint.getPath() != null) {
        requireProperty(member, constraint.getPath(), null, path + "/path");
      }
      if (constraint.getClassIri() != null) {
        requireClass(member, constraint.getClassIri(), path + "/classIri");
      }
    }
  }

  private void requireClass(final OntologyReleaseMember member, final URI iri, final String path) {
    if (iri != null
        && !concepts.contains(iri.toString())
        && OwlEntityDeclarations.vocabularyKind(iri.toString()) != EntityKind.CLASS) {
      add(
          member,
          OntologyProfileViolationCode.UNDECLARED_CLASS,
          path,
          "Declare or import the referenced class: " + iri);
    }
  }

  private static boolean isIdentityAssertion(final OntologyAxiom axiom) {
    return axiom.getAxiomType() == OntologyAxiomType.OBJECT_PROPERTY_ASSERTION
        && axiom.getPropertyIri() != null
        && INDIVIDUAL_IDENTITY.contains(axiom.getPropertyIri().toString());
  }

  private void validateProperty(
      final OntologyReleaseMember member, final OntologyProperty property) {
    final OntologyProperty vocabulary = vocabularyProperty(property.getIri());
    if ((vocabulary != null && vocabulary.getKind() != property.getKind())
        || INDIVIDUAL_IDENTITY.contains(property.getIri().toString())
        || OWL2.topDataProperty.getURI().equals(property.getIri().toString())
        || (vocabulary == null && OwlEntityDeclarations.isBuiltIn(property.getIri().toString()))) {
      add(
          member,
          OntologyProfileViolationCode.ILLEGAL_PUNNING,
          "/kind",
          "The declaration conflicts with the fixed vocabulary meaning: " + property.getIri());
    }
    if (properties.get(property.getIri().toString()).stream()
            .map(OntologyProperty::getKind)
            .distinct()
            .count()
        > 1) {
      add(
          member,
          OntologyProfileViolationCode.ILLEGAL_PUNNING,
          "/kind",
          "The closure declares incompatible property kinds for " + property.getIri());
    }
    validateDisplayName(member, property);
    if (property.getInverse() != null) {
      requireProperty(member, property.getInverse(), OntologyPropertyKind.OBJECT, "/inverse");
    }
    listOrEmpty(property.getPropertyChain())
        .forEach(
            iri -> requireProperty(member, iri, OntologyPropertyKind.OBJECT, "/propertyChain"));
    listOrEmpty(property.getDisjointWith())
        .forEach(iri -> requireProperty(member, iri, property.getKind(), "/disjointWith"));
    listOrEmpty(property.getSuperProperties())
        .forEach(iri -> requireProperty(member, iri, property.getKind(), "/superProperties"));
    final boolean cyclic = propertyHierarchy.isCyclic(property.getIri());
    if (cyclic) {
      add(
          member,
          OntologyProfileViolationCode.SUBPROPERTY_CYCLE,
          "/superProperties",
          "Superproperty links must not form a cycle: " + property.getIri());
    }
    validateSimplePropertyUse(member, property);
    if (!cyclic && propertyHierarchy.isIrregular(property.getIri())) {
      add(
          member,
          OntologyProfileViolationCode.PROPERTY_CHAIN_REGULARITY,
          nullOrEmpty(property.getPropertyChain()) && !nullOrEmpty(property.getSuperProperties())
              ? "/superProperties"
              : "/propertyChain",
          "Property chains, inverses and superproperties do not admit a regular property order");
    }
  }

  /** A class has at most one data property that names its instances. */
  private void validateDisplayName(
      final OntologyReleaseMember member, final OntologyProperty property) {
    if (!Boolean.TRUE.equals(property.getIsDisplayName())) {
      return;
    }
    final Set<String> domain =
        listOrEmpty(property.getDomain()).stream().map(URI::toString).collect(Collectors.toSet());
    properties.values().stream()
        .flatMap(List::stream)
        .filter(other -> !other.getId().equals(property.getId()))
        .filter(other -> Boolean.TRUE.equals(other.getIsDisplayName()))
        .filter(other -> !Boolean.TRUE.equals(other.getDeleted()))
        .filter(
            other ->
                listOrEmpty(other.getDomain()).stream()
                    .map(URI::toString)
                    .anyMatch(domain::contains))
        .findFirst()
        .ifPresent(
            other ->
                add(
                    member,
                    OntologyProfileViolationCode.DUPLICATE_DISPLAY_NAME,
                    "/isDisplayName",
                    "A class has at most one display-name property, but "
                        + property.getIri()
                        + " and "
                        + other.getIri()
                        + " both name the same class"));
  }

  private void validateSimplePropertyUse(
      final OntologyReleaseMember member, final OntologyProperty property) {
    if (propertyHierarchy.isNonSimple(property.getIri())
        && OntologyPropertyHierarchy.requiresSimplicity(property)) {
      add(
          member,
          OntologyProfileViolationCode.NON_SIMPLE_PROPERTY,
          "/characteristics",
          "A non-simple object property cannot be functional, inverse-functional, asymmetric, irreflexive or disjoint");
    }
    listOrEmpty(property.getDisjointWith()).stream()
        .filter(propertyHierarchy::isNonSimple)
        .forEach(
            iri ->
                add(
                    member,
                    OntologyProfileViolationCode.NON_SIMPLE_PROPERTY,
                    "/disjointWith",
                    "Property disjointness requires a simple object property: " + iri));
    propertyHierarchy
        .simpleOnlyAncestors(property)
        .forEach(
            iri ->
                add(
                    member,
                    OntologyProfileViolationCode.NON_SIMPLE_PROPERTY,
                    "/superProperties",
                    "A non-simple object property cannot specialize a functional, inverse-functional, asymmetric, irreflexive or disjoint property: "
                        + iri));
  }

  private void requireProperty(
      final OntologyReleaseMember member,
      final URI iri,
      final OntologyPropertyKind expected,
      final String path) {
    final OntologyProperty target = property(iri);
    if (target == null) {
      add(
          member,
          OntologyProfileViolationCode.UNDECLARED_PROPERTY,
          path,
          "Declare or import the referenced property: " + iri);
    } else if (expected != null && target.getKind() != expected) {
      add(
          member,
          OntologyProfileViolationCode.ILLEGAL_PUNNING,
          path,
          "The referenced property must have kind " + expected + ": " + iri);
    }
  }

  private OntologyProperty property(final URI iri) {
    final var declarations = properties.get(iri.toString());
    return declarations == null ? vocabularyProperty(iri) : declarations.getFirst();
  }

  private static OntologyProperty vocabularyProperty(final URI iri) {
    final OntologyPropertyKind kind =
        switch (OwlEntityDeclarations.vocabularyKind(iri.toString())) {
          case OBJECT_PROPERTY -> OntologyPropertyKind.OBJECT;
          case DATA_PROPERTY -> OntologyPropertyKind.DATA;
          case ANNOTATION_PROPERTY -> OntologyPropertyKind.ANNOTATION;
          case CLASS, DATATYPE, NAMED_INDIVIDUAL -> null;
          case null -> null;
        };
    return kind == null ? null : new OntologyProperty().withIri(iri).withKind(kind);
  }

  private void add(
      final OntologyReleaseMember member,
      final OntologyProfileViolationCode code,
      final String path,
      final String message) {
    add(
        member,
        new OntologyProfileViolation()
            .withCode(code)
            .withPath(path)
            .withMessage(message)
            .withSeverity(OntologyProfileViolationSeverity.ERROR));
  }

  private void add(final OntologyReleaseMember member, final OntologyProfileViolation violation) {
    violationCount++;
    if (findings.size() < MAX_FINDINGS) {
      findings.add(
          new OntologyReleaseStructureIssue()
              .withReleaseId(member.getReleaseId())
              .withMemberId(member.getMemberId())
              .withMemberKind(member.getMemberKind())
              .withViolation(violation));
    }
  }

  private record Definition(OntologyReleaseMember member, OntologyDefinition value) {}
}
