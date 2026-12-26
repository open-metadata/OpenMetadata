package org.openmetadata.it.governance.knowledge;

import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.openmetadata.it.util.RdfGraphAssertions.awaitCount;
import static org.openmetadata.it.util.RdfGraphAssertions.awaitPresent;
import static org.openmetadata.it.util.RdfGraphAssertions.iri;
import static org.openmetadata.it.util.RdfGraphAssertions.om;

import java.util.List;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.RdfTestUtils;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreatePage;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.data.Article;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.test.util.RestClient;

/**
 * Graph queries are filtered by the domain the graph holds, so content that follows its folder to
 * another domain has to be there in the graph too.
 */
@Tag(TestLane.RDF)
@ExtendWith(TestNamespaceExtension.class)
class KnowledgePageDomainGraphIT {
  private static final String PAGES = "v1/contextCenter/pages";
  private static final String DOMAIN = "domain";
  private static final String PAGE = "page";

  private final RestClient admin = RestClient.admin();

  @BeforeAll
  static void requireTheGraph() {
    assumeTrue(RdfTestUtils.isRdfEnabled(), "Run with the RDF integration-test profile");
    RdfTestUtils.enableServerRdf(TestSuiteBootstrap.getRdfConfiguration());
  }

  @Test
  void anArticleFollowsItsFolderToAnotherDomain(TestNamespace ns) throws Exception {
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Page folder = createPage(ns, "policies", PageType.FOLDER, null, finance);
    Page article = createPage(ns, "refunds", PageType.ARTICLE, folder, null);
    awaitIn(finance, article);

    Page stored = admin.getById(PAGES, folder.getId(), "domains", Page.class);
    String original = JsonUtils.pojoToJson(stored);
    stored.setDomains(List.of(retail.getEntityReference()));
    admin.patch(PAGES, folder.getId(), original, stored, Page.class);

    awaitMoved(finance, retail, article);
  }

  @Test
  void aFolderFollowsItsDataProductToAnotherDomainWithWhatItHolds(TestNamespace ns)
      throws Exception {
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    DataProduct ledger = createDataProduct(ns, finance);
    Page folder = createPage(ns, "policies", PageType.FOLDER, null, finance);
    Page article = createPage(ns, "refunds", PageType.ARTICLE, folder, null);
    Page stored = admin.getById(PAGES, folder.getId(), "dataProducts", Page.class);
    String original = JsonUtils.pojoToJson(stored);
    stored.setDataProducts(List.of(ledger.getEntityReference()));
    admin.patch(PAGES, folder.getId(), original, stored, Page.class);
    awaitIn(finance, folder);
    awaitIn(finance, article);

    SdkClients.adminClient()
        .dataProducts()
        .update(
            ledger.getId().toString(), ledger.withDomains(List.of(retail.getEntityReference())));

    awaitMoved(finance, retail, folder);
    awaitMoved(finance, retail, article);
  }

  private static void awaitMoved(Domain from, Domain to, Page page) {
    awaitIn(to, page);
    awaitCount(belongsTo(from, page), 0);
    awaitCount(has(from, page), 0);
  }

  private static void awaitIn(Domain domain, Page page) {
    awaitPresent(belongsTo(domain, page));
    awaitPresent(has(domain, page));
  }

  private static String belongsTo(Domain domain, Page page) {
    return iri(PAGE, page) + " " + om("belongsToDomain") + " " + iri(DOMAIN, domain);
  }

  private static String has(Domain domain, Page page) {
    return iri(DOMAIN, domain) + " " + om("has") + " " + iri(PAGE, page);
  }

  private Page createPage(TestNamespace ns, String name, PageType type, Page parent, Domain domain)
      throws HttpResponseException {
    return admin.create(
        PAGES,
        new CreatePage()
            .withName(ns.prefix(name))
            .withPageType(type)
            .withPage(new Article())
            .withParent(parent == null ? null : parent.getEntityReference())
            .withDomains(domain == null ? null : List.of(domain.getFullyQualifiedName())),
        Page.class);
  }

  private static Domain createDomain(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix(name))
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("Article domains in the graph"));
  }

  private static DataProduct createDataProduct(TestNamespace ns, Domain domain) {
    return SdkClients.adminClient()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix("ledger"))
                .withDescription("Article domains in the graph")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }
}
