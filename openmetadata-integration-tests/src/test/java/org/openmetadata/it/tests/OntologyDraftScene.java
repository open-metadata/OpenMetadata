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

package org.openmetadata.it.tests;

import static org.openmetadata.it.tests.OntologyDraftFixtures.CHANGE_SETS;
import static org.openmetadata.it.tests.OntologyDraftFixtures.bindingOf;
import static org.openmetadata.it.tests.OntologyDraftFixtures.binds;
import static org.openmetadata.it.tests.OntologyDraftFixtures.creates;
import static org.openmetadata.it.tests.OntologyDraftFixtures.draft;
import static org.openmetadata.it.tests.OntologyDraftFixtures.lease;
import static org.openmetadata.it.tests.OntologyDraftFixtures.proposedClass;
import static org.openmetadata.it.tests.OntologyDraftFixtures.replaceOperations;
import static org.openmetadata.it.tests.OntologyMappingFixtures.CUSTOMER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.filter;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import java.util.ArrayList;
import java.util.List;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyEditLeaseToken;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * A draft with one table binding, built and run by an admin, for tests in other packages that
 * watch what leaves the server about it. Its table, key column and filter value are strings no
 * other draft holds.
 */
public final class OntologyDraftScene extends BaseOntologyApprovalIT {
  public static final String COLUMN = "scene_key_column_4417";
  public static final String VALUE = "scene_filter_value_4417";

  /** The draft with the table it binds, and the lease its builder holds. */
  public record Built(OntologyChangeSet draft, Table table, Ontology ontology) {}

  private OntologyDraftScene() {}

  public static Built build(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    declareClass(ontology, "Order", ORDER);
    final Table table = table(schema(ns), "scenehidden", column(COLUMN, ColumnDataType.VARCHAR));
    final OntologyChangeSet draft =
        draft(
            admin(),
            ns,
            ontology,
            binds(
                bindingOf(ORDER, table)
                    .withRole(OntologyBindingRole.IDENTITY)
                    .withSubjectKey(List.of(List.of(COLUMN)))
                    .withRowFilter(filter(COLUMN, OntologyRowFilterOperator.EQUALS, VALUE))));
    return new Built(draft, table, ontology);
  }

  /** Adds a class to the draft in a second save, then applies it. */
  public static OntologyChangeSet saveAgainAndApply(final Built scene) {
    final OntologyEditLeaseToken lease = lease(admin(), scene.draft());
    final List<OntologyChangeOperation> operations = new ArrayList<>(scene.draft().getOperations());
    operations.add(creates(proposedClass(scene.ontology(), "Customer", CUSTOMER)));
    replaceOperations(admin(), scene.draft(), lease, operations);
    return OntologyDraftFixtures.apply(admin(), scene.draft(), lease);
  }

  /** The draft as its reader sees it, operations included. */
  public static String read(final Built scene) {
    return admin()
        .getHttpClient()
        .executeForString(
            HttpMethod.GET, CHANGE_SETS + "/" + scene.draft().getId() + "?fields=operations", null);
  }

  public static String versions(final Built scene) {
    return admin()
        .getHttpClient()
        .executeForString(
            HttpMethod.GET, CHANGE_SETS + "/" + scene.draft().getId() + "/versions", null);
  }
}
