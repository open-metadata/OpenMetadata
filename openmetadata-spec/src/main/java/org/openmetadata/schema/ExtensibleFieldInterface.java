package org.openmetadata.schema;

/**
 * A child field that carries custom-property values: a table or data-model column, or a topic
 * schema field. A separate interface rather than defaults on {@link FieldInterface}, so the
 * children that have no custom properties (Task, MlFeature, SearchIndexField) do not gain an
 * {@code extension} property in their JSON and OpenAPI shape.
 */
public interface ExtensibleFieldInterface extends FieldInterface {
  Object getExtension();

  void setExtension(Object extension);
}
