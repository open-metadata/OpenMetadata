package org.openmetadata.service.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Glossary;

class ValidatorUtilTest {
  @Test
  void testValidator() {
    // Required parameters name, description, and id missing
    Glossary glossary = new Glossary().withName("name").withDescription("description");
    assertEquals("[id must not be null]", ValidatorUtil.validate(glossary));

    glossary.withId(UUID.randomUUID()).withName(null);
    assertEquals("[name must not be null]", ValidatorUtil.validate(glossary));

    glossary.withName("name").withDescription(null);
    assertEquals("[description must not be null]", ValidatorUtil.validate(glossary));

    // Invalid name
    glossary.withName("invalid::Name").withDescription("description");
    assertEquals(
        "[name must match \"^((?!::)[^>\"\\x00-\\x1f])*$\"]", ValidatorUtil.validate(glossary));

    // No error
    glossary.withName("validName").withId(UUID.randomUUID()).withDescription("description");
    assertNull(ValidatorUtil.validate(glossary));

    glossary.withName("valid<Name|");
    assertNull(ValidatorUtil.validate(glossary));
  }

  @Test
  void validateProperty_reportsOnlyTheNamedProperty() {
    Glossary glossary = new Glossary().withName("invalid::Name");

    assertEquals(
        "[name must match \"^((?!::)[^>\"\\x00-\\x1f])*$\"]",
        ValidatorUtil.validateProperty(glossary, "name"));
    assertEquals("[id must not be null]", ValidatorUtil.validateProperty(glossary, "id"));
    assertNull(ValidatorUtil.validateProperty(glossary.withName("validName"), "name"));
  }
}
