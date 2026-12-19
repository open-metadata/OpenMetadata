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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.health;
import static org.openmetadata.it.tests.OntologyMappingFixtures.mappingSource;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.setMappingSource;
import static org.openmetadata.it.tests.OntologyMappingFixtures.summary;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;

/** The database an ontology names as its mapping source is shown only to a reader who may view it. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class IndependentOntologyMappingSourceReadIT extends BaseOntologyApprovalIT {
  private static final String PII_SENSITIVE = "PII.Sensitive";

  @Test
  void aReaderDeniedTheMappingSourceDatabaseSeesNoReferenceToIt(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var open = schema(ns);
    final Database sensitive = tagged(schema(ns).getDatabase().getId().toString());
    put(
        admin(),
        order,
        binding(
            table(open, "orders", column("order_id", ColumnDataType.BIGINT)),
            OntologyBindingRole.IDENTITY,
            "order_id"),
        0L);
    setMappingSource(admin(), ontology, sensitive.getEntityReference());
    final OpenMetadataClient reader =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("mapSrc"),
            "database",
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");

    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class,
                () -> reader.databases().get(sensitive.getId().toString()))
            .getStatusCode());

    final var seenHealth = health(reader, ontology, "");
    final var seenOntology = reader.ontologies().get(ontology.getId().toString(), "mappingSource");

    assertNull(seenHealth.getMappingSource());
    assertNull(mappingSource(reader, ontology));
    assertEquals(List.of("outsideMappingSource Order orders"), summary(seenHealth.getEntries()));
    for (final String body :
        List.of(JsonUtils.pojoToJson(seenHealth), JsonUtils.pojoToJson(seenOntology))) {
      assertFalse(body.contains(sensitive.getId().toString()), body);
    }
    assertEquals(sensitive.getId(), health(admin(), ontology, "").getMappingSource().getId());
    assertEquals(sensitive.getId(), mappingSource(admin(), ontology).getId());
  }

  private static Database tagged(final String id) {
    final Database database = admin().databases().get(id);
    final TagLabel tag =
        new TagLabel()
            .withTagFQN(PII_SENSITIVE)
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    database.setTags(List.of(tag));
    return admin().databases().update(id, database);
  }
}
