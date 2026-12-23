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

package org.openmetadata.service.seeding;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.entities.docStore.Document;
import org.openmetadata.schema.utils.JsonUtils;

class PrebuiltPersonaLayoutSeedTest {
  private static final String DOCS_PATH = "json/data/document/docs/";

  // Resetting a prebuilt persona copies the default document over its layout, so a shipped change
  // to only one of the two would make a fresh install look customized.
  @Test
  void marketplaceConsumerStartsWithItsDefaultLayout() throws IOException {
    Document layout = readSeed("personaMarketplaceConsumer.json");
    Document defaultLayout = readSeed("personaDefaultMarketplaceConsumer.json");

    assertEquals("persona.MarketplaceConsumer", layout.getFullyQualifiedName());
    assertEquals("personaDefault.MarketplaceConsumer", defaultLayout.getFullyQualifiedName());
    assertEquals(defaultLayout.getData(), layout.getData());
  }

  private static Document readSeed(String fileName) throws IOException {
    String json =
        CommonUtil.getResourceAsStream(
            PrebuiltPersonaLayoutSeedTest.class.getClassLoader(), DOCS_PATH + fileName);
    return JsonUtils.readValue(json, Document.class);
  }
}
