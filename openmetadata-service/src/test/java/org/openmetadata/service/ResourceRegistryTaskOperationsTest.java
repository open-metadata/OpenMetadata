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
package org.openmetadata.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.ResourceDescriptor;

class ResourceRegistryTaskOperationsTest {

  @Test
  void common_operations_include_create_task_and_edit_task() {
    String resource = "resourceRegistryTaskTest";
    ResourceRegistry.addResource(resource, List.of(), Collections.emptySet());

    ResourceDescriptor descriptor = ResourceRegistry.getResourceDescriptor(resource);
    List<MetadataOperation> ops = descriptor.getOperations();

    assertTrue(
        ops.contains(MetadataOperation.CREATE_TASK),
        "CreateTask must be exposed on every entity so per-entity authz works");
    assertTrue(
        ops.contains(MetadataOperation.EDIT_TASK),
        "EditTask must be exposed on every entity so per-entity authz works");
  }

  @Test
  void non_entity_resource_exposes_only_its_own_operations() {
    ResourceRegistry.addNonEntityResource(
        "nonEntityResourceTest", List.of(MetadataOperation.EXECUTE_SPARQL_QUERY));

    assertEquals(
        List.of(MetadataOperation.EXECUTE_SPARQL_QUERY),
        ResourceRegistry.getResourceDescriptor("nonEntityResourceTest").getOperations());
  }

  @Test
  void last_registered_resource_is_listed_in_name_order() {
    ResourceRegistry.addNonEntityResource("orderTestB", List.of(MetadataOperation.VIEW_ALL));
    ResourceRegistry.addNonEntityResource("orderTestA", List.of(MetadataOperation.VIEW_ALL));

    assertEquals(
        List.of("orderTestA", "orderTestB"),
        ResourceRegistry.listResourceDescriptors().stream()
            .map(ResourceDescriptor::getName)
            .filter(name -> name.startsWith("orderTest"))
            .toList());
  }

  @Test
  void internal_resource_stays_listed_and_is_flagged() {
    ResourceRegistry.addNonEntityResource(
        "internalResourceTest", List.of(MetadataOperation.VIEW_ALL));

    ResourceRegistry.markInternal("internalResourceTest");

    assertEquals(
        List.of(true),
        ResourceRegistry.listResourceDescriptors().stream()
            .filter(descriptor -> "internalResourceTest".equals(descriptor.getName()))
            .map(ResourceDescriptor::getInternal)
            .toList());
  }

  @Test
  void allServiceTypesBelongToServices() {
    assertEquals(
        List.of("Services"),
        Entity.getServiceEntityTypes().stream()
            .map(ResourceRegistry::resourceGroup)
            .distinct()
            .toList());
  }

  @Test
  void extensionResourceMayOptIntoAGroupWithoutChangingItsName() {
    final String name = "extensionResource";
    ResourceRegistry.addNonEntityResource(name, List.of(MetadataOperation.VIEW_BASIC));
    assertEquals("Other", ResourceRegistry.getResourceDescriptor(name).getGroup());
    ResourceRegistry.registerResourceGroup(name, "Extension");
    assertEquals("Extension", ResourceRegistry.getResourceDescriptor(name).getGroup());
    assertEquals(name, ResourceRegistry.getResourceDescriptor(name).getName());
  }
}
