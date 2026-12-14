package org.openmetadata.it.alerts.runtime;

import org.junit.jupiter.api.Tag;
import org.openmetadata.it.util.ScratchSchema;

/** The two-server tests with both servers connected straight to the test's copy. */
@Tag("multi-node")
class TwoServerConsumerIT extends TwoServerConsumerTests {

  @Override
  RuntimeNode.Connection connect(ScratchSchema copy) {
    return new RuntimeNode.Connection(copy.url(), copy.user(), copy.password());
  }
}
