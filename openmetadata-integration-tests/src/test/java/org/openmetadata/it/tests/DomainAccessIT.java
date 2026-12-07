package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * Who may read and edit a domain beyond its owner: a domain-only user reaches the subdomains of
 * their domain, and a domain's or data product's expert may edit its description and tags. The
 * server half of playwright/e2e/Pages/DomainAdvanced.spec.ts's "Subdomain Permissions" and "Domain
 * Expert Permissions" groups.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class DomainAccessIT {

  private static String unique(TestNamespace ns, String name) {
    return ns.prefix(name + "_" + UUID.randomUUID().toString().substring(0, 8));
  }

  private static Domain domain(TestNamespace ns, String name, String parent, List<String> experts) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(unique(ns, name))
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("Access test")
                .withParent(parent)
                .withExperts(experts));
  }

  private static User user(TestNamespace ns, List<String> domains, List<UUID> roles) {
    // The short prefix keeps the email within the server's 127-character limit.
    String name = ns.shortPrefix() + "_" + UUID.randomUUID().toString().substring(0, 8);
    return SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(name)
                .withEmail(name + "@test.openmetadata.org")
                .withDomains(domains)
                .withRoles(roles));
  }

  private static OpenMetadataClient clientOf(User user) {
    return SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
  }

  /** The operations `client` is allowed on `type` named `fqn`. */
  private static Set<String> allowed(OpenMetadataClient client, String type, String fqn) {
    JsonNode permissions =
        JsonUtils.readTree(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET, "/v1/permissions/" + type + "/name/" + fqn, null));
    Set<String> operations = new HashSet<>();
    permissions
        .path("permissions")
        .forEach(
            p -> {
              if ("allow".equalsIgnoreCase(p.path("access").asText())) {
                operations.add(p.path("operation").asText());
              }
            });
    return operations;
  }

  @Test
  void aDomainOnlyUserReachesTheSubdomainsOfTheirDomain(TestNamespace ns) {
    Domain parent = domain(ns, "parent", null, null);
    Domain sub = domain(ns, "sub", parent.getFullyQualifiedName(), null);
    Role domainOnly = SdkClients.adminClient().roles().getByName("DomainOnlyAccessRole");
    OpenMetadataClient restricted =
        clientOf(user(ns, List.of(parent.getFullyQualifiedName()), List.of(domainOnly.getId())));

    assertEquals(sub.getId(), restricted.domains().getByName(sub.getFullyQualifiedName()).getId());
    JsonNode children =
        JsonUtils.readTree(
            restricted
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/domains?limit=1000&parent=" + parent.getFullyQualifiedName(),
                    null));
    Set<String> names = new HashSet<>();
    children.path("data").forEach(d -> names.add(d.path("fullyQualifiedName").asText()));
    assertTrue(names.contains(sub.getFullyQualifiedName()), "the subdomain is listed: " + names);
  }

  @Test
  void aDomainsExpertMayEditItsDescriptionAndTags(TestNamespace ns) {
    User expert = user(ns, null, null);
    Domain domain = domain(ns, "expert", null, List.of(expert.getName()));

    Set<String> operations = allowed(clientOf(expert), "domain", domain.getFullyQualifiedName());

    assertTrue(
        operations.containsAll(List.of("EditDescription", "EditTags")), operations.toString());
  }

  @Test
  void aDataProductsExpertMayEditItsDescription(TestNamespace ns) {
    User expert = user(ns, null, null);
    Domain domain = domain(ns, "dp_domain", null, null);
    DataProduct product =
        SdkClients.adminClient()
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(unique(ns, "dp"))
                    .withDescription("Expert-edited")
                    .withDomains(List.of(domain.getFullyQualifiedName()))
                    .withExperts(List.of(expert.getName())));

    Set<String> operations =
        allowed(clientOf(expert), "dataProduct", product.getFullyQualifiedName());

    assertTrue(operations.contains("EditDescription"), operations.toString());
  }
}
