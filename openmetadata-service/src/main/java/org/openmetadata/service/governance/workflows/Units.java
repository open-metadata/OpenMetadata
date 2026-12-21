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

/** The units of work the engine's hooks join or open; {@link #OM} on a server. */
interface Units {
  Units OM = new OpenMetadataUnits();

  /** The unit open on this thread, if any. */
  Optional<UnitOfWork> current();

  /** Runs {@code body} in the unit open on this thread, or in a new one. */
  <T> T run(Supplier<T> body);

  final class OpenMetadataUnits implements Units {
    private OpenMetadataUnits() {}

    @Override
    public Optional<UnitOfWork> current() {
      return UnitOfWork.current();
    }

    @Override
    public <T> T run(Supplier<T> body) {
      return UnitOfWork.run(body);
    }
  }
}
