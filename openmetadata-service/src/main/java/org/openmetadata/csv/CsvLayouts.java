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

package org.openmetadata.csv;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.type.csv.CsvDocumentation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.util.EntityUtil;

/**
 * Every CSV layout the server documents, by name, with its headers as an export writes them
 * ("name*" for a required one). An import compares an upload's header with them, so a file
 * exported from one entity is not read as another's.
 */
@Slf4j
public final class CsvLayouts {
  private static final Pattern DOCUMENTATION =
      Pattern.compile(".*json/data/([^/]+)/[^/]+CsvDocumentation\\.json$");
  private static volatile Map<String, List<String>> layouts;

  private CsvLayouts() {}

  public static Map<String, List<String>> all() {
    Map<String, List<String>> loaded = layouts;
    if (loaded == null) {
      loaded = load();
      layouts = loaded;
    }
    return loaded;
  }

  // A layout that fails to load is left out: it costs only this check, not the import.
  private static Map<String, List<String>> load() {
    Map<String, List<String>> loaded = new LinkedHashMap<>();
    try {
      for (String resource : EntityUtil.getJsonDataResources(DOCUMENTATION.pattern())) {
        Matcher matcher = DOCUMENTATION.matcher(resource);
        if (matcher.matches()) {
          String json =
              CommonUtil.getResourceAsStream(EntityRepository.class.getClassLoader(), resource);
          CsvDocumentation documentation = JsonUtils.readValue(json, CsvDocumentation.class);
          loaded.put(matcher.group(1), CsvUtil.getHeaders(documentation.getHeaders()));
        }
      }
    } catch (IOException | RuntimeException e) {
      LOG.warn("Could not load the CSV layouts an import compares an upload with", e);
    }
    return Map.copyOf(loaded);
  }
}
