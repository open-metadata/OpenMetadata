/*
 *  Copyright 2026 Collate.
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.FieldDataType;
import org.openmetadata.schema.type.MessageSchema;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.LabelType;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

class ServiceAssetJsonTest {
  private static Topic topic() {
    Field street =
        new Field()
            .withName("street")
            .withDataType(FieldDataType.STRING)
            .withFullyQualifiedName("kafka.orders.address.street");
    Field address =
        new Field()
            .withName("address")
            .withDataType(FieldDataType.RECORD)
            .withFullyQualifiedName("kafka.orders.address")
            .withChildren(List.of(street));
    Field id =
        new Field()
            .withName("id")
            .withDataType(FieldDataType.INT)
            .withFullyQualifiedName("kafka.orders.id");
    return new Topic()
        .withName("orders")
        .withFullyQualifiedName("kafka.orders")
        .withMessageSchema(new MessageSchema().withSchemaFields(List.of(id, address)));
  }

  @Test
  void nestedFieldsAreListedDepthFirstWithTheirRowType() {
    List<ServiceAssetJson.NestedNode> nested =
        ServiceAssetJson.nestedNodes(Entity.TOPIC, JsonUtils.valueToTree(topic()));

    assertEquals(
        List.of("kafka.orders.id", "kafka.orders.address", "kafka.orders.address.street"),
        nested.stream().map(n -> n.node().get("fullyQualifiedName").asText()).toList());
    assertTrue(nested.stream().allMatch(n -> "topic.field".equals(n.rowType())));
  }

  @Test
  void aNestedFieldIsFoundByItsFullyQualifiedNameAndEditedInPlace() {
    JsonNode asset = JsonUtils.valueToTree(topic());

    ObjectNode street =
        ServiceAssetJson.findNested(Entity.TOPIC, asset, "kafka.orders.address.street");
    ServiceAssetJson.setText(street, "description", "Straße");
    Topic edited = JsonUtils.treeToValue(asset, Topic.class);

    assertEquals(
        "Straße",
        edited
            .getMessageSchema()
            .getSchemaFields()
            .get(1)
            .getChildren()
            .getFirst()
            .getDescription());
    assertNull(ServiceAssetJson.findNested(Entity.TOPIC, asset, "kafka.orders.missing"));
  }

  @Test
  void rowTypesAreRecognisedPerAsset() {
    assertTrue(ServiceAssetJson.isKnownNestedRowType("pipeline.task"));
    assertTrue(ServiceAssetJson.isKnownNestedRowType("apiEndpoint.field"));
    assertFalse(ServiceAssetJson.isKnownNestedRowType("chart.column"));
    assertEquals("dashboardDataModel", ServiceAssetJson.assetTypeOf("dashboardDataModel.column"));
    assertEquals("dashboard", ServiceAssetJson.assetTypeOf("dashboard"));
  }

  @Test
  void systemGeneratedTagsSurviveAnEditThatDoesNotMentionThem() {
    TagLabel derived =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withSource(TagSource.CLASSIFICATION)
            .withLabelType(LabelType.DERIVED);
    ObjectNode node = (ObjectNode) JsonUtils.valueToTree(new Field().withTags(List.of(derived)));
    TagLabel manual =
        new TagLabel()
            .withTagFQN("Tier.Tier2")
            .withSource(TagSource.CLASSIFICATION)
            .withLabelType(LabelType.MANUAL);

    ServiceAssetJson.setTags(node, List.of(manual));

    assertEquals(
        List.of("Tier.Tier2", "PII.Sensitive"),
        ServiceAssetJson.tagsOf(node).stream().map(TagLabel::getTagFQN).toList());
  }

  @Test
  void unchangedReferencesAndCertificationLeaveTheStoredJsonAlone() {
    UUID owner = UUID.randomUUID();
    ObjectNode node = JsonUtils.getObjectMapper().createObjectNode();
    JsonNode storedOwners =
        JsonUtils.valueToTree(
            List.of(new EntityReference().withId(owner).withType("user").withName("alice")));
    node.set("owners", storedOwners);
    node.set(
        "certification",
        JsonUtils.valueToTree(
            new AssetCertification()
                .withTagLabel(new TagLabel().withTagFQN("Certification.Gold"))
                .withAppliedDate(1L)));

    ServiceAssetJson.setReferences(
        node, "owners", List.of(new EntityReference().withId(owner).withType("user")));
    ServiceAssetJson.setCertification(
        node,
        new AssetCertification()
            .withTagLabel(new TagLabel().withTagFQN("Certification.Gold"))
            .withAppliedDate(99L));

    assertSame(storedOwners, node.get("owners"));
    assertEquals(1L, node.get("certification").get("appliedDate").asLong());
  }

  @Test
  void everyNestedRowTypeIsComparedOnlyOnTheCellsItWrites() {
    assertEquals(
        Set.of(
            "dashboardDataModel.column",
            "container.column",
            "topic.field",
            "searchIndex.field",
            "apiEndpoint.field",
            "pipeline.task",
            "mlmodel.feature"),
        ServiceAssetsCsv.UPDATABLE_HEADERS_BY_ROW_TYPE.keySet());
    assertEquals(
        Set.of("displayName", "description", "tags", "glossaryTerms", "tiers"),
        ServiceAssetsCsv.UPDATABLE_HEADERS_BY_ROW_TYPE.get("topic.field"));
  }
}
