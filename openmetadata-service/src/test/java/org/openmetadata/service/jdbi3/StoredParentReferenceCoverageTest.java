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

import com.google.common.reflect.ClassPath;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * The default {@link EntityRepository#setFieldsInBulk(Fields, List)} refreshes the declared stored
 * parent references; a repository that overrides it has to keep them current on its own path
 * (ADR:2026-11-27-stored-parent-references-are-resolved-on-read). Each such repository is listed
 * here with the test that covers its bulk path, so a new override fails until it is checked.
 */
class StoredParentReferenceCoverageTest {

  private static final String REPOSITORY_PACKAGE = "org.openmetadata.service.jdbi3";

  private static final Map<String, String> BULK_OVERRIDES_COVERED_BY =
      Map.of(
          "TableRepository",
          "schema from the page's loaded schemas, database refreshed: DatabaseHierarchyIT",
          "DatabaseSchemaRepository",
          "batchFetchDatabases re-reads database for every stored row: DatabaseHierarchyIT",
          "QueryRepository",
          "calls super.setFieldsInBulk: StoredParentReferenceIT#queryShowsRenamedService");

  @Test
  void everyBulkOverrideOfADeclaringRepositoryIsCovered() throws IOException {
    assertEquals(
        new TreeSet<>(BULK_OVERRIDES_COVERED_BY.keySet()),
        declaringRepositoriesWithBulkOverride(),
        "A declaring repository overrides setFieldsInBulk: keep its references current, test it, list it");
  }

  private static Set<String> declaringRepositoriesWithBulkOverride() throws IOException {
    final Set<String> repositories = new TreeSet<>();
    // load() does not initialize the class: some repositories read the search client statically.
    for (ClassPath.ClassInfo info :
        ClassPath.from(EntityRepository.class.getClassLoader())
            .getTopLevelClasses(REPOSITORY_PACKAGE)) {
      final Class<?> type = info.load();
      if (EntityRepository.class.isAssignableFrom(type)
          && type != EntityRepository.class
          && declaresBelowEntityRepository(type, "getStoredParentReferences")
          && declaresBelowEntityRepository(type, "setFieldsInBulk", Fields.class, List.class)) {
        repositories.add(type.getSimpleName());
      }
    }
    return repositories;
  }

  private static boolean declaresBelowEntityRepository(
      Class<?> type, String method, Class<?>... parameters) {
    boolean declared = false;
    for (Class<?> current = type;
        current != EntityRepository.class && !declared;
        current = current.getSuperclass()) {
      declared = hasDeclaredMethod(current, method, parameters);
    }
    return declared;
  }

  private static boolean hasDeclaredMethod(Class<?> type, String method, Class<?>... parameters) {
    return Arrays.stream(type.getDeclaredMethods())
        .anyMatch(
            declared ->
                declared.getName().equals(method)
                    && Arrays.equals(declared.getParameterTypes(), parameters));
  }
}
