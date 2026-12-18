package org.openmetadata.service.rules;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * The {@code hasParent} rule operator: whether the element a {@code some} is checking sits under
 * one of the given parents. Each parent is an entity link, so it names its kind as well as its FQN,
 * and only an element of that kind matches:
 *
 * <ul>
 *   <li>a tag label, whose kind is its {@code source}: {@code <#E::classification::PII>} matches
 *       classification tags under PII, {@code <#E::glossary::PII>} terms of the glossary PII;
 *   <li>an entity reference, whose kind is its {@code type}: {@code <#E::domain::Engineering>}
 *       matches the subdomains of Engineering.
 * </ul>
 */
@Slf4j
final class ParentMatcher {

  private static final String SOURCE_KEY = "source";
  private static final String TYPE_KEY = "type";
  // <#E::{kind}::{fqn}>. Not MessageParser.EntityLink: it rejects '<', which a name may hold. A
  // name
  // cannot hold '::' or '>', so the first '::' ends the kind and the final '>' ends the FQN.
  private static final Pattern PARENT_LINK = Pattern.compile("^<#E::(\\w+)::(.+)>$");
  private static final Map<String, String> KIND_BY_TAG_SOURCE =
      Map.of(
          TagSource.CLASSIFICATION.value(), Entity.CLASSIFICATION,
          TagSource.GLOSSARY.value(), Entity.GLOSSARY);

  private record Parent(String kind, List<String> segments) {}

  private ParentMatcher() {}

  // json-logic hands an operator its evaluated arguments, and the element `some` is checking, as
  // untyped Objects: the element is a Map, its FQN a String and the parents a List only when the
  // rule is well formed, so anything else is no match.
  static boolean hasParent(final Object element, final Object fqn, final Object parentLinks) {
    boolean matches = false;
    if (element instanceof Map<?, ?> values
        && fqn instanceof String elementFqn
        && parentLinks instanceof List<?> links) {
      final String kind = kindOf(values);
      final List<String> segments = segmentsOf(elementFqn);
      matches =
          links.stream()
              .anyMatch(link -> link instanceof String text && isUnder(kind, segments, text));
    }
    return matches;
  }

  // A tag label names its kind through its source, an entity reference through its type.
  private static String kindOf(final Map<?, ?> element) {
    final Object source = element.get(SOURCE_KEY);
    final Object type = element.get(TYPE_KEY);
    return source != null
        ? KIND_BY_TAG_SOURCE.get(String.valueOf(source))
        : Objects.toString(type, null);
  }

  // Whole segments from the quote-aware split are compared, so "pii.v2".email is under "pii.v2"
  // and PIIx.Sensitive is not under PII. Any depth counts: Business.Finance.Revenue is under
  // Business. An element is not under itself.
  private static boolean isUnder(
      final String kind, final List<String> segments, final String parentLink) {
    final Parent parent = parentOf(parentLink);
    return parent != null
        && parent.kind().equals(kind)
        && segments.size() > parent.segments().size()
        && segments.subList(0, parent.segments().size()).equals(parent.segments());
  }

  // A link that does not parse names no parent.
  private static Parent parentOf(final String parentLink) {
    final Matcher link = PARENT_LINK.matcher(parentLink);
    final List<String> segments = link.matches() ? segmentsOf(link.group(2)) : List.of();
    return segments.isEmpty() ? null : new Parent(link.group(1), segments);
  }

  // A malformed FQN (an unbalanced quote) has no segments, so it is under nothing.
  private static List<String> segmentsOf(final String fqn) {
    List<String> segments = List.of();
    try {
      segments = List.of(FullyQualifiedName.split(fqn));
    } catch (IllegalArgumentException e) {
      LOG.debug("hasParent skipped malformed FQN '{}'", fqn, e);
    }
    return segments;
  }
}
