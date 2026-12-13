package org.openmetadata.schema;

/**
 * A child field that carries custom-property values: a table or data-model column, or a topic
 * schema field. A separate interface rather than defaults on {@link FieldInterface}, so the
 * children that have no custom properties (Task, MlFeature, SearchIndexField) do not gain an
 * {@code extension} property in their JSON and OpenAPI shape. API endpoint schema fields share the
 * topic's {@code Field} class, so they carry the property too, but no custom-property type applies
 * to them and their search mapping leaves it unindexed.
 */
public interface ExtensibleFieldInterface extends FieldInterface {
  Object getExtension();

  void setExtension(Object extension);
}
