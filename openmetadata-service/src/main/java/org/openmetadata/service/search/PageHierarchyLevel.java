package org.openmetadata.service.search;

/**
 * One level of the knowledge page tree: the pages directly under {@code parentFqn}, or the
 * top-level pages when it is empty. A top level can be narrowed to the pages of one domain, or to
 * the pages that belong to no domain.
 */
public record PageHierarchyLevel(
    String parentFqn, String pageType, String domainFqn, boolean withoutDomain) {

  public static PageHierarchyLevel under(final String parentFqn, final String pageType) {
    return new PageHierarchyLevel(parentFqn, pageType, null, false);
  }
}
