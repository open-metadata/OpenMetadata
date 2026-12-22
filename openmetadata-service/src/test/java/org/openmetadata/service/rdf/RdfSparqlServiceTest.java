/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.rdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.rdf.federation.SparqlFederationGuard;
import org.openmetadata.service.rdf.federation.SparqlFederationGuard.FederationDisallowedException;
import org.openmetadata.service.rdf.storage.RdfStorageInterface;
import org.openmetadata.service.rdf.translator.JsonLdTranslator;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class RdfSparqlServiceTest {
  private static final AccessScope TEST_SCOPE =
      AccessScope.system(AccessScope.SystemReason.UNIT_TEST);

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void unfilteredReadsPreserveTheCallerAtStorage(boolean admin) throws Exception {
    var config =
        new RdfConfiguration()
            .withEnabled(true)
            .withStorageType(RdfConfiguration.StorageType.FUSEKI)
            .withMaterializedInferenceEnabled(true);
    var storage = mock(RdfStorageInterface.class);
    when(storage.readSparqlQuery(anyString(), anyString(), any(AccessScope.class)))
        .thenCallRealMethod();
    var repository = new RdfRepository(config, storage, mock(JsonLdTranslator.class));
    var scope =
        AccessScope.forUser(
            new SubjectContext(new User().withName("rdf-reader").withIsAdmin(admin), null));
    String query = "SELECT ?value WHERE { VALUES ?value { 1 } }";
    var enforced =
        admin
            ? new PolicyEnforcement.Surface[] {PolicyEnforcement.Surface.KNOWLEDGE_GRAPH}
            : new PolicyEnforcement.Surface[0];
    try (var settings = PolicyEnforcementStubs.storing(enforced)) {
      service(repository).query(query, "json", "none", scope);
      service(repository).selectJsonWithoutInference(query, scope);
      service(repository).query(query, "json", "custom", scope);
    }
    verify(storage, times(3))
        .executeSparqlQuery(anyString(), eq("application/sparql-results+json"), eq(scope));
  }

  @Test
  void executesAReadQueryWithTypedWireMetadata() {
    RdfRepository repository = mock(RdfRepository.class);
    String query = "SELECT * WHERE { ?subject ?predicate ?object }";
    when(repository.executeAssertedSparqlQuery(anyString(), eq("text/csv"), eq(TEST_SCOPE)))
        .thenReturn("subject\n");

    RdfSparqlService.QueryResult result =
        service(repository).query(query, "csv", "none", TEST_SCOPE);

    assertEquals("subject\n", result.body());
    assertEquals("csv", result.format());
    assertEquals("text/csv", result.mediaType());
    ArgumentCaptor<String> queryCaptor = ArgumentCaptor.forClass(String.class);
    verify(repository)
        .executeAssertedSparqlQuery(queryCaptor.capture(), eq("text/csv"), eq(TEST_SCOPE));
    assertTrue(queryCaptor.getValue().contains("LIMIT"));
    assertTrue(queryCaptor.getValue().contains("1000"));
  }

  @Test
  void preservesInferenceWarnings() {
    RdfRepository repository = mock(RdfRepository.class);
    String query = "SELECT * WHERE { ?subject ?predicate ?object }";
    when(repository.executeSparqlQueryWithInferenceResult(
            anyString(), eq("application/sparql-results+json"), eq("rdfs"), eq(TEST_SCOPE)))
        .thenReturn(new RdfRepository.InferenceQueryResult("{}", "limited inference"));

    RdfSparqlService.QueryResult result =
        service(repository).query(query, "json", "rdfs", TEST_SCOPE);

    assertEquals("limited inference", result.warning());
  }

  @Test
  void rejectsMalformedAndUpdateQueriesOnTheReadPath() {
    RdfRepository repository = mock(RdfRepository.class);

    assertThrows(
        IllegalArgumentException.class,
        () -> service(repository).query("not sparql", "json", "none", TEST_SCOPE));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            service(repository)
                .query(
                    "INSERT DATA { <urn:subject> <urn:predicate> <urn:object> }",
                    "json",
                    "none",
                    TEST_SCOPE));
  }

  @Test
  void validatesThenExecutesUpdates() {
    RdfRepository repository = mock(RdfRepository.class);
    String update = "INSERT DATA { <urn:subject> <urn:predicate> <urn:object> }";

    service(repository).update(update);

    verify(repository).executeSparqlUpdate(update);
  }

  @Test
  void rejectsDisallowedFederatedUpdatesBeforeRepositoryExecution() {
    final RdfRepository repository = mock(RdfRepository.class);
    final String update =
        "INSERT { ?subject <urn:copied> ?object } WHERE { "
            + "SERVICE <https://exfil.example.com/sparql> { ?subject ?predicate ?object } }";

    assertThrows(FederationDisallowedException.class, () -> service(repository).update(update));

    verifyNoInteractions(repository);
  }

  @Test
  void rejectsReadQueriesOnTheUpdatePath() {
    RdfRepository repository = mock(RdfRepository.class);

    assertThrows(
        IllegalArgumentException.class,
        () -> service(repository).update("SELECT * WHERE { ?subject ?predicate ?object }"));
  }

  @Test
  void rejectsMultipleWhereBearingUpdateOperationsBeforeRepositoryExecution() {
    RdfRepository repository = mock(RdfRepository.class);
    String update =
        "DELETE WHERE { <urn:first> ?predicate ?object }; "
            + "DELETE WHERE { <urn:second> ?predicate ?object }";

    IllegalArgumentException exception =
        assertThrows(IllegalArgumentException.class, () -> service(repository).update(update));

    assertTrue(exception.getMessage().contains("at most one WHERE-bearing operation"));
    verifyNoInteractions(repository);
  }

  @Test
  void allowsOneWhereBearingOperationWithDataOnlyOperations() {
    RdfRepository repository = mock(RdfRepository.class);
    String update =
        "DELETE WHERE { <urn:first> ?predicate ?object }; "
            + "INSERT DATA { <urn:first> <urn:predicate> <urn:object> }";

    service(repository).update(update);

    verify(repository).executeSparqlUpdate(update);
  }

  @Test
  void recordsAnUpdateWhoseOutcomeIsUnknownAsAnUntrackedWrite()
      throws ReflectiveOperationException {
    RdfRepository repository = mock(RdfRepository.class);
    String update = "INSERT DATA { <urn:subject> <urn:predicate> <urn:object> }";
    doThrow(new IllegalStateException("Timed out after Fuseki applied the update"))
        .when(repository)
        .executeSparqlUpdate(update);
    RdfLiveWriteStore store = mock(RdfLiveWriteStore.class);
    Field storeField = RdfUpdater.class.getDeclaredField("liveWriteStore");
    storeField.setAccessible(true);
    Object originalStore = storeField.get(null);
    storeField.set(null, store);
    try {
      assertThrows(IllegalStateException.class, () -> service(repository).update(update));

      verify(store).recordUntrackedWrite();
    } finally {
      storeField.set(null, originalStore);
    }
  }

  @Test
  void ownsFormatAndInferenceValidationForEveryTransport() {
    RdfRepository repository = mock(RdfRepository.class);
    String graphQuery =
        "CONSTRUCT { ?subject ?predicate ?object } WHERE { ?subject ?predicate ?object }";
    when(repository.executeAssertedSparqlQuery(anyString(), eq("text/turtle"), eq(TEST_SCOPE)))
        .thenReturn("");

    RdfSparqlService.QueryResult result =
        service(repository).query(graphQuery, null, null, TEST_SCOPE);

    assertEquals("turtle", result.format());
    assertThrows(
        IllegalArgumentException.class,
        () -> service(repository).query(graphQuery, "csv", "none", TEST_SCOPE));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            service(repository)
                .query(
                    "SELECT * WHERE { ?subject ?predicate ?object }",
                    "json",
                    "invalid",
                    TEST_SCOPE));
  }

  @Test
  void rejectsOversizedQueriesAndResultLimits() {
    RdfRepository repository = mock(RdfRepository.class);
    String oversizedQuery = "#".repeat(SparqlQueryLimits.MAX_QUERY_CHARACTERS + 1);

    assertThrows(
        IllegalArgumentException.class,
        () -> service(repository).query(oversizedQuery, "json", "none", TEST_SCOPE));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            service(repository)
                .query(
                    "SELECT * WHERE { ?subject ?predicate ?object } LIMIT 10001",
                    "json",
                    "none",
                    TEST_SCOPE));
  }

  @Test
  void rejectsOversizedSerializedResults() {
    RdfRepository repository = mock(RdfRepository.class);
    when(repository.executeAssertedSparqlQuery(
            anyString(), eq("application/sparql-results+json"), eq(TEST_SCOPE)))
        .thenReturn("x".repeat(SparqlQueryLimits.MAX_OUTPUT_BYTES + 1));

    IllegalStateException exception =
        assertThrows(
            IllegalStateException.class,
            () ->
                service(repository)
                    .query(
                        "SELECT * WHERE { ?subject ?predicate ?object }",
                        "json",
                        "none",
                        TEST_SCOPE));

    assertTrue(exception.getMessage().contains("maximum response size"));
  }

  private static RdfSparqlService service(RdfRepository repository) {
    return new RdfSparqlService(repository, new SparqlFederationGuard(null));
  }
}
