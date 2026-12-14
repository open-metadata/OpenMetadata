package org.openmetadata.service.events.consumer.ledger;

import java.util.List;
import java.util.Map;
import org.openmetadata.service.events.consumer.api.FencedWork;
import org.openmetadata.service.events.consumer.runtime.fake.FakeCommits;

class InMemoryAlertStoreTest extends AlertStoreContract {
  private final InMemoryAlertStore store = new InMemoryAlertStore();

  @Override
  protected AlertStore store() {
    return store;
  }

  @Override
  protected <T> T commit(FencedWork<T> work) throws Exception {
    return FakeCommits.commit(work);
  }

  @Override
  protected List<String> deliveredBy(String alertId) {
    return store.deliveredBy(alertId);
  }

  @Override
  protected Map<String, AlertStore.Failure> failuresOf(String alertId) {
    return store.failuresOf(alertId);
  }
}
