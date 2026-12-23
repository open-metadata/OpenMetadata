package org.openmetadata.it.factories;

import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;

public final class ClassificationTestFactory {

  private ClassificationTestFactory() {}

  /** Creates a classification holding one tag and returns the tag's FQN. */
  public static String createClassificationWithTag(
      OpenMetadataClient client, String classificationName, String tagName) {
    CreateClassification createClassification =
        new CreateClassification()
            .withName(classificationName)
            .withDescription("Classification for column tag filter test");
    client
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/classifications", createClassification, Classification.class);

    CreateTag createTag =
        new CreateTag()
            .withName(tagName)
            .withDescription("Tag for column tag filter test")
            .withClassification(classificationName);
    client.getHttpClient().execute(HttpMethod.PUT, "/v1/tags", createTag, Tag.class);
    return classificationName + "." + tagName;
  }

  public static TagLabel manualClassificationLabel(String tagFqn) {
    return new TagLabel()
        .withTagFQN(tagFqn)
        .withSource(TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }
}
