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

package org.openmetadata.service.governance.workflows;

import java.util.Optional;
import java.util.function.Supplier;
import org.openmetadata.service.jdbi3.UnitOfWork;

/** Joins the unit the test opened, or opens one for the call as UnitOfWork.run does. */
final class FakeUnits implements Units {
  UnitOfWork open;
  int opened;

  @Override
  public Optional<UnitOfWork> current() {
    return Optional.ofNullable(open);
  }

  @Override
  public <T> T run(Supplier<T> body) {
    T result;
    if (open == null) {
      opened++;
      open = RecordingRows.unitHolding();
      try {
        result = body.get();
      } finally {
        open = null;
      }
    } else {
      result = body.get();
    }
    return result;
  }
}
