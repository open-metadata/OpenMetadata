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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.service.jdbi3.OntologyTestDatabase.migrate;
import static org.openmetadata.service.jdbi3.OntologyTestDatabase.withDatabase;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.schema.type.OntologyDeclinedDefinition;
import org.openmetadata.schema.type.OntologyDeclinedDefinitionPage;
import org.openmetadata.service.jdbi3.OntologyDeclinedDefinitionDAO.StoredDeclinedDefinition;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.ontology.OntologyDeclinedDefinitions;

class OntologyDeclinedDefinitionDaoTest {
  private static final UUID ONTOLOGY = new UUID(0xb1, 0);
  private static final UUID OTHER_ONTOLOGY = new UUID(0xb2, 0);
  private static final String IRI = "https://example.org/sales/Order";

  @ParameterizedTest
  @EnumSource(
      value = ConnectionType.class,
      names = {"MYSQL", "POSTGRES"})
  void theMigrationRunsTwiceAndLeavesTheRowsItHolds(final ConnectionType dialect) {
    withDatabase(
        dialect,
        handle -> {
          handle.execute("DROP TABLE IF EXISTS ontology_declined_definition");
          migrate(handle, dialect);
          final var dao = handle.attach(CollectionDAO.class).ontologyDeclinedDefinitionDAO();
          dao.insertIfAbsent(row(ONTOLOGY, IRI, "a", 10L, "ana"));

          migrate(handle, dialect);

          assertEquals(1, dao.findByIriHashes(ONTOLOGY.toString(), List.of(hash(IRI))).size());
        });
  }

  @ParameterizedTest
  @EnumSource(
      value = ConnectionType.class,
      names = {"MYSQL", "POSTGRES"})
  void aDefinitionDeclinedTwiceKeepsItsFirstDecision(final ConnectionType dialect) {
    withDatabase(
        dialect,
        handle -> {
          handle.execute("DROP TABLE IF EXISTS ontology_declined_definition");
          migrate(handle, dialect);
          final var dao = handle.attach(CollectionDAO.class).ontologyDeclinedDefinitionDAO();

          dao.insertIfAbsent(row(ONTOLOGY, IRI, "a", 10L, "ana"));
          dao.insertIfAbsent(row(ONTOLOGY, IRI, "a", 20L, "bo"));
          dao.insertIfAbsent(row(ONTOLOGY, IRI, "b", 30L, "bo"));
          dao.insertIfAbsent(row(OTHER_ONTOLOGY, IRI, "a", 40L, "bo"));

          final List<OntologyDeclinedDefinition> found =
              dao.findByIriHashes(ONTOLOGY.toString(), List.of(hash(IRI)));
          assertEquals(2, found.size());
          final OntologyDeclinedDefinition first =
              found.stream()
                  .filter(row -> row.getPayloadDigest().startsWith("a"))
                  .findFirst()
                  .get();
          assertEquals("ana", first.getDeclinedBy());
          assertEquals(10L, first.getDeclinedAt());
          assertNull(first.getReason());
          assertEquals(IRI, first.getIri().toString());
        });
  }

  @ParameterizedTest
  @EnumSource(
      value = ConnectionType.class,
      names = {"MYSQL", "POSTGRES"})
  void pagesRecordsInTheOrderTheyWereDeclinedEvenWhenTheyShareATime(final ConnectionType dialect) {
    withDatabase(
        dialect,
        handle -> {
          handle.execute("DROP TABLE IF EXISTS ontology_declined_definition");
          migrate(handle, dialect);
          final var dao = handle.attach(CollectionDAO.class).ontologyDeclinedDefinitionDAO();
          for (int index = 0; index < 7; index++) {
            dao.insertIfAbsent(
                row(ONTOLOGY, IRI + index, "d" + index, index < 4 ? 100L : 200L + index, "ana"));
          }
          dao.insertIfAbsent(row(OTHER_ONTOLOGY, IRI, "z", 1L, "ana"));
          final var declined = new OntologyDeclinedDefinitions(dao, Clock.systemUTC());

          final List<Long> times = new ArrayList<>();
          final List<String> digests = new ArrayList<>();
          int pages = 0;
          String after = null;
          do {
            final OntologyDeclinedDefinitionPage page = declined.list(ONTOLOGY, 3, after);
            page.getRecords()
                .forEach(
                    record -> {
                      times.add(record.getDeclinedAt());
                      digests.add(record.getPayloadDigest());
                    });
            after = page.getAfter();
            pages++;
          } while (after != null);

          assertEquals(3, pages);
          assertEquals(List.of(100L, 100L, 100L, 100L, 205L, 206L, 207L).size(), times.size());
          assertEquals(times.stream().sorted().toList(), times);
          assertEquals(7, digests.stream().distinct().count());
        });
  }

  private static StoredDeclinedDefinition row(
      final UUID ontology,
      final String iri,
      final String digestPrefix,
      final long declinedAt,
      final String by) {
    return new StoredDeclinedDefinition(
        ontology.toString(),
        "UPSERT_CONCEPT",
        iri,
        hash(iri),
        digestPrefix + "0".repeat(63 - digestPrefix.length() + 1),
        by,
        declinedAt,
        null,
        new UUID(0xc1, 0).toString(),
        UUID.randomUUID().toString());
  }

  private static String hash(final String iri) {
    return DigestUtils.sha256Hex(iri);
  }
}
