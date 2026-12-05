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

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyColumnBindingChange;
import org.openmetadata.schema.type.OntologyJoinChange;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;

class OntologyDeclinedBindingShapeKeysTest {
  private static final URI ORDER = URI.create("https://example.org/sales/Order");
  private static final URI TOTAL = URI.create("https://example.org/sales/total");
  private static final URI PLACED_BY = URI.create("https://example.org/sales/placedBy");
  private static final UUID ORDERS = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
  private static final UUID ARCHIVE = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
  private static final UUID CUSTOMERS = UUID.fromString("00000000-0000-0000-0000-0000000000c3");

  @Test
  void aBindingStandsUnderItsClassAndTheSameBindingGivesTheSameKey() {
    final OntologyDeclinedDefinitions.Key key = OntologyDeclinedDefinitions.keyOf(bind(binding()));

    assertEquals(OntologyChangeOperationType.UPSERT_BINDING, key.type());
    assertEquals(ORDER, key.iri());
    assertEquals(
        "3993fb92667097975f2d0bf71b5f1d64deb049cd20614bd7590571b0b90cee03", key.payloadDigest());
    assertEquals(key, OntologyDeclinedDefinitions.keyOf(bind(binding())));
  }

  @Test
  void theOrderOfColumnsAndOfJoinPairsDoesNotChangeTheKey() {
    final OntologyChangeOperation forward = bind(binding());
    final OntologyChangeOperation reversed =
        bind(
            binding()
                .withColumns(
                    List.of(
                        column(PLACED_BY, "customer_id").withJoin(join(true)),
                        column(TOTAL, "total"))));

    assertEquals(
        OntologyDeclinedDefinitions.keyOf(forward), OntologyDeclinedDefinitions.keyOf(reversed));
  }

  @Test
  void anotherTableKeyRoleFilterOrColumnGivesAnotherKey() {
    final String base = digest(bind(binding()));

    assertNotEquals(base, digest(bind(binding().withTableId(ARCHIVE))));
    assertNotEquals(base, digest(bind(binding().withSubjectKey(List.of(List.of("customer_id"))))));
    assertNotEquals(base, digest(bind(binding().withRole(OntologyBindingRole.CONTRIBUTING))));
    assertNotEquals(base, digest(bind(binding().withColumns(List.of(column(TOTAL, "amount"))))));
  }

  @Test
  void aBindingWithoutAClassOrAPayloadHasNoKey() {
    assertNull(OntologyDeclinedDefinitions.keyOf(bind(binding().withClassIri(null))));
    assertNull(OntologyDeclinedDefinitions.keyOf(bind(null)));
  }

  @Test
  void aShapeStandsUnderItsTargetAndTheSameConstraintsGiveTheSameKeyUnderFreshIds() {
    final OntologyDeclinedDefinitions.Key key = OntologyDeclinedDefinitions.keyOf(shape(1));

    assertEquals(OntologyChangeOperationType.UPSERT_SHAPE, key.type());
    assertEquals(ORDER, key.iri());
    assertEquals(
        "af92f5f77002c55066295abe459c9a12c9a4541ba6dc491296552bd1c80c5a7e", key.payloadDigest());
    assertEquals(key, OntologyDeclinedDefinitions.keyOf(shape(1)));
  }

  @Test
  void anotherConstraintGivesAnotherShapeKey() {
    assertNotEquals(digest(shape(1)), digest(shape(2)));
    final OntologyChangeOperation otherPath = shape(1);
    otherPath.getShape().getConstraints().getFirst().setPath(PLACED_BY);
    assertNotEquals(digest(shape(1)), digest(otherPath));
  }

  @Test
  void aShapeWithoutATargetHasNoKey() {
    final OntologyChangeOperation untargeted = shape(1);
    untargeted.getShape().setTargetConcept(null);
    assertNull(OntologyDeclinedDefinitions.keyOf(untargeted));
  }

  private static String digest(final OntologyChangeOperation operation) {
    return OntologyDeclinedDefinitions.keyOf(operation).payloadDigest();
  }

  private static OntologyChangeOperation bind(final OntologyBindingChange binding) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.UPSERT_BINDING)
        .withBinding(binding);
  }

  private static OntologyBindingChange binding() {
    return new OntologyBindingChange()
        .withClassIri(ORDER)
        .withTableId(ORDERS)
        .withRole(OntologyBindingRole.IDENTITY)
        .withSubjectKey(List.of(List.of("order_id")))
        .withColumns(
            List.of(
                column(TOTAL, "total"), column(PLACED_BY, "customer_id").withJoin(join(false))));
  }

  private static OntologyColumnBindingChange column(final URI property, final String column) {
    return new OntologyColumnBindingChange()
        .withPropertyIri(property)
        .withColumnPath(List.of(column));
  }

  private static OntologyJoinChange join(final boolean reversed) {
    final List<OntologyJoinColumnPair> pairs =
        List.of(pair("customer_id", "id"), pair("region", "region"));
    return new OntologyJoinChange()
        .withTargetAssetId(CUSTOMERS)
        .withOn(reversed ? pairs.reversed() : pairs);
  }

  private static OntologyJoinColumnPair pair(final String child, final String parent) {
    return new OntologyJoinColumnPair().withChild(List.of(child)).withParent(List.of(parent));
  }

  private static OntologyChangeOperation shape(final int minCount) {
    return new OntologyChangeOperation()
        .withId(UUID.randomUUID())
        .withOperationType(OntologyChangeOperationType.UPSERT_SHAPE)
        .withShape(
            new OntologyShape()
                .withId(UUID.randomUUID())
                .withName("orderShape")
                .withTargetConcept(ORDER)
                .withSeverity(OntologyShapeSeverity.VIOLATION)
                .withConstraints(
                    List.of(
                        new OntologyShapeConstraint()
                            .withId("stated")
                            .withPath(TOTAL)
                            .withMinCount(minCount))));
  }
}
