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
package org.openmetadata.service.rdf.translator;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ServiceAttributes;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.Task;
import org.openmetadata.service.Entity;

class RdfPropertyMapperPolicyTagsTest {

  private static final String BASE_URI = "https://open-metadata.org/";
  private static final String OM_NS = "https://open-metadata.org/ontology/";

  @BeforeEach
  void registerEntityNames() {
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent("table", Entity.TABLE);
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent("pipeline", Entity.PIPELINE);
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent(
        "databaseservice", Entity.DATABASE_SERVICE);
  }

  @Test
  void projectsNestedColumnAndPipelineTaskPolicyTagsAsOmPolicyTagFqn() {
    RdfPropertyMapper mapper =
        new RdfPropertyMapper(
            BASE_URI,
            new ObjectMapper(),
            Map.of("dataAsset-complete", Map.of(), "service", Map.of(), "base", Map.of()),
            (type, fqns) -> Map.of(),
            ReferenceScope.ALL);

    Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName("customers")
            .withFullyQualifiedName("svc.db.schema.customers")
            .withTags(List.of(new TagLabel().withTagFQN("Tier.Tier1")))
            .withColumns(
                List.of(
                    new Column()
                        .withName("ssn")
                        .withFullyQualifiedName("svc.db.schema.customers.ssn")
                        .withTags(List.of(new TagLabel().withTagFQN("PII.Sensitive")))));
    Model tableModel = ModelFactory.createDefaultModel();
    Resource tableResource =
        tableModel.createResource(BASE_URI + "entity/table/" + table.getId().toString());
    mapper.mapEntityToRdf(table, tableResource, tableModel);

    Property policyTagProp = tableModel.createProperty(OM_NS, "policyTagFQN");
    Set<String> tablePolicyTags =
        tableResource.listProperties(policyTagProp).toList().stream()
            .map(stmt -> stmt.getObject().asLiteral().getString())
            .collect(Collectors.toSet());
    assertEquals(Set.of("Tier.Tier1", "PII.Sensitive"), tablePolicyTags);

    Pipeline pipeline =
        new Pipeline()
            .withId(UUID.randomUUID())
            .withName("etl_customers")
            .withFullyQualifiedName("airflow.etl_customers")
            .withTasks(
                List.of(
                    new Task()
                        .withName("load_pii")
                        .withTags(List.of(new TagLabel().withTagFQN("PII.Sensitive")))));
    Model pipelineModel = ModelFactory.createDefaultModel();
    Resource pipelineResource =
        pipelineModel.createResource(BASE_URI + "entity/pipeline/" + pipeline.getId().toString());
    mapper.mapEntityToRdf(pipeline, pipelineResource, pipelineModel);

    Set<String> pipelinePolicyTags =
        pipelineResource
            .listProperties(pipelineModel.createProperty(OM_NS, "policyTagFQN"))
            .toList()
            .stream()
            .map(stmt -> stmt.getObject().asLiteral().getString())
            .collect(Collectors.toSet());
    assertEquals(Set.of("PII.Sensitive"), pipelinePolicyTags);

    DatabaseService prodService =
        new DatabaseService()
            .withId(UUID.randomUUID())
            .withName("snowflake_prod")
            .withServiceAttributes(
                new ServiceAttributes().withEnvironment(ServiceAttributes.Environment.PRODUCTION));
    Model serviceModel = ModelFactory.createDefaultModel();
    Resource serviceResource =
        serviceModel.createResource(
            BASE_URI + "entity/databaseService/" + prodService.getId().toString());
    mapper.mapEntityToRdf(prodService, serviceResource, serviceModel);

    Set<String> environments =
        serviceResource
            .listProperties(serviceModel.createProperty(OM_NS, "serviceEnvironment"))
            .toList()
            .stream()
            .map(stmt -> stmt.getObject().asLiteral().getString())
            .collect(Collectors.toSet());
    assertEquals(Set.of("Production"), environments);
  }
}
