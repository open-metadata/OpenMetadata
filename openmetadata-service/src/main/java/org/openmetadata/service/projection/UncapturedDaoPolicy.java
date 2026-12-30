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

package org.openmetadata.service.projection;

import java.lang.reflect.Method;
import java.util.List;
import org.jdbi.v3.sqlobject.Handler;
import org.openmetadata.service.jdbi3.ClassificationTagDAOs.TagUsageDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityExtensionDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.FieldRelationshipDAO;
import org.openmetadata.service.jdbi3.EntityDAO;

/**
 * Holds every DAO outside the captured families to {@link CaptureWritePolicy}, so a new DAO or
 * write is classified before it ships instead of being missed by capture.
 */
final class UncapturedDaoPolicy implements CaptureDecorator {
  /** Their own decorators capture or refuse each of their writes. */
  static final List<Class<?>> CAPTURED_FAMILIES =
      List.of(
          EntityDAO.class,
          EntityRelationshipDAO.class,
          TagUsageDAO.class,
          FieldRelationshipDAO.class,
          EntityExtensionDAO.class);

  @Override
  public Handler decorateHandler(final Handler base, final Class<?> type, final Method method) {
    if (method.isDefault()
        || EntityTouchCapture.covers(method)
        || CAPTURED_FAMILIES.stream().anyMatch(family -> family.isAssignableFrom(type))) {
      return base;
    }
    return CaptureWritePolicy.unsupportedWriteOrRead(base, type, method);
  }
}
