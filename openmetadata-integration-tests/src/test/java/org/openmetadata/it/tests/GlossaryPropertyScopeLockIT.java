package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.op;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patch;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.regulatoryScope;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.term;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.withStored;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/**
 * A write that changes property definitions holds the row of its glossary alone, and a write of a
 * term's values shares it, so neither runs beside the other. Each test stands in for one of the
 * two with a transaction of its own that holds the row, and checks that the request waits for it.
 * A request that did not take the lock would finish while the row is held.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class GlossaryPropertyScopeLockIT {
  private static final long HELD_SECONDS = 3;
  private static final long DONE_WITHIN_SECONDS = 60;
  private static final String SCOPE_IS_GDPR =
      op("add", "/propertyValues/regulatoryScope", "[\"GDPR\"]");
  private static final String DECLARE_TIER =
      op("add", "/propertyDefinitions", "[{\"name\":\"tier\",\"datatype\":\"string\"}]");

  private static ExecutorService requests;

  private final OpenMetadataClient admin = SdkClients.adminClient();

  @BeforeAll
  static void startRequests() {
    requests = Executors.newCachedThreadPool();
  }

  @AfterAll
  static void stopRequests() {
    requests.shutdownNow();
  }

  @Test
  void aValueWriteWaitsForAChangeOfTheDefinitionsInItsGlossary(TestNamespace ns) throws Exception {
    Glossary glossary = glossaryDeclaringScope(ns, "lockx");
    GlossaryTerm customer = term(glossary, null, "Customer", null, null);
    Handle definitionChange = holdRow(glossary, "FOR UPDATE");
    CompletableFuture<GlossaryTerm> valueWrite = async(() -> patch(admin, customer, SCOPE_IS_GDPR));
    try {
      assertThrows(TimeoutException.class, () -> valueWrite.get(HELD_SECONDS, TimeUnit.SECONDS));
    } finally {
      release(definitionChange);
    }

    GlossaryTerm written = valueWrite.get(DONE_WITHIN_SECONDS, TimeUnit.SECONDS);
    assertEquals(List.of("GDPR"), withStored(written).getPropertyValues().get("regulatoryScope"));
  }

  @Test
  void aTermWriteThatChangesDefinitionsWaitsForAValueWriteInItsGlossary(TestNamespace ns)
      throws Exception {
    Glossary glossary = glossaryDeclaringScope(ns, "locks");
    GlossaryTerm customer = term(glossary, null, "Customer", null, null);
    Handle valueWrite = holdRow(glossary, "FOR SHARE");
    CompletableFuture<GlossaryTerm> definitionChange =
        async(() -> patch(admin, customer, DECLARE_TIER));
    try {
      assertThrows(
          TimeoutException.class, () -> definitionChange.get(HELD_SECONDS, TimeUnit.SECONDS));
    } finally {
      release(valueWrite);
    }

    GlossaryTerm written = definitionChange.get(DONE_WITHIN_SECONDS, TimeUnit.SECONDS);
    assertEquals(
        List.of("tier"),
        withStored(written).getPropertyDefinitions().stream()
            .map(GlossaryTermProperty::getName)
            .toList());
  }

  @Test
  void valueWritesInOneGlossaryDoNotWaitForEachOther(TestNamespace ns) throws Exception {
    Glossary glossary = glossaryDeclaringScope(ns, "lockss");
    GlossaryTerm customer = term(glossary, null, "Customer", null, null);
    Handle otherValueWrite = holdRow(glossary, "FOR SHARE");
    try {
      GlossaryTerm written =
          async(() -> patch(admin, customer, SCOPE_IS_GDPR))
              .get(DONE_WITHIN_SECONDS, TimeUnit.SECONDS);

      assertEquals(List.of("GDPR"), withStored(written).getPropertyValues().get("regulatoryScope"));
    } finally {
      release(otherValueWrite);
    }
  }

  // A glossary's property reaches every term in it, so its definition may not say `inheritable`.
  private Glossary glossaryDeclaringScope(TestNamespace ns, String prefix) {
    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.shortPrefix(prefix))
            .withDescription("Glossary for property scope lock tests")
            .withPropertyDefinitions(List.of(regulatoryScope().withInheritable(null)));
    return ns.trackRoot(Entity.GLOSSARY, admin.glossaries().create(create));
  }

  /** Opens a transaction that holds the glossary's row in {@code lockMode} until it is released. */
  private static Handle holdRow(Glossary glossary, String lockMode) {
    Handle handle = TestSuiteBootstrap.getJdbi().open();
    handle.begin();
    handle
        .createQuery("SELECT id FROM glossary_entity WHERE id = :id " + lockMode)
        .bind("id", glossary.getId().toString())
        .mapTo(String.class)
        .one();
    return handle;
  }

  private static void release(Handle holder) {
    holder.rollback();
    holder.close();
  }

  private static <T> CompletableFuture<T> async(Supplier<T> request) {
    return CompletableFuture.supplyAsync(request, requests);
  }
}
