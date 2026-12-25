package org.openmetadata.service.lineage.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.ChangeDAO.Change;

/** Which changes a cache hears of, also those that commit late. */
class LineageChangeReaderTest {
  private static final Duration LIFE = Duration.ofMinutes(10);

  private final Log log = new Log();
  private final Heard heard = new Heard();
  private final AtomicLong clock = new AtomicLong(1);
  private final LineageChangeReader reader =
      new LineageChangeReader(log, heard, LIFE, clock::incrementAndGet);

  @BeforeEach
  void startAtTheEndOfTheLog() {
    log.commit(1, 11);
    reader.catchUp();
    heard.forget();
  }

  @Test
  void aChange_isHeardOnce() {
    log.commit(2, 22);

    reader.catchUp();
    reader.catchUp();

    assertEquals(List.of(Set.of(22)), heard.changes);
  }

  @Test
  void aChangeThatCommitsBehindALaterOne_isHeardWhenItDoes() {
    log.commit(3, 33);
    reader.catchUp();
    log.commit(2, 22);
    reader.catchUp();

    assertEquals(List.of(Set.of(33), Set.of(22)), heard.changes);
    assertEquals(0, reader.gaps());
  }

  @Test
  void aChangeUnderWayWhenTheReaderStarted_isHeardToo() {
    final Log busy = new Log();
    busy.commit(7, 77);
    final LineageChangeReader started =
        new LineageChangeReader(busy, heard, LIFE, clock::incrementAndGet);
    started.catchUp();
    heard.forget();

    busy.commit(6, 66);
    started.catchUp();

    assertEquals(List.of(Set.of(66)), heard.changes);
  }

  @Test
  void anIdThatWasRolledBack_isForgottenOnceNoEntryCanBeThatOld() {
    log.commit(3, 33);
    reader.catchUp();
    assertEquals(1, reader.gaps());

    clock.addAndGet(LIFE.toNanos());
    reader.catchUp();

    assertEquals(0, reader.gaps());
  }

  @Test
  void moreChangesThanAreWorthNaming_dropEverythingOnce() {
    for (int id = 2; id <= LineageChangeReader.MAX_CHANGES + 3; id++) {
      log.commit(id, id);
    }

    reader.catchUp();
    reader.catchUp();

    assertEquals(List.of(), heard.changes);
    assertEquals(1, heard.fresh);
  }

  /** The change log of a database whose transactions commit in any order. */
  private static final class Log implements LineageChangeReader.Changes {
    private final Map<Long, Integer> rows = new TreeMap<>();

    void commit(final long id, final int node) {
      rows.put(id, node);
    }

    @Override
    public long last() {
      return rows.keySet().stream().mapToLong(Long::longValue).max().orElse(0);
    }

    @Override
    public List<Change> after(final long last, final int limit) {
      return changes(rows.keySet().stream().filter(id -> id > last).limit(limit).toList());
    }

    @Override
    public List<Change> find(final List<Long> ids) {
      return changes(ids.stream().filter(rows::containsKey).toList());
    }

    private List<Change> changes(final List<Long> ids) {
      return ids.stream().map(id -> new Change(id, rows.get(id))).toList();
    }
  }

  private static final class Heard implements LineageChangeReader.Listener {
    private final List<Set<Integer>> changes = new ArrayList<>();
    private int fresh;

    void forget() {
      changes.clear();
      fresh = 0;
    }

    @Override
    public void changed(final Set<Integer> nodeKeys) {
      changes.add(nodeKeys);
    }

    @Override
    public void everythingMayHaveChanged() {
      fresh++;
    }
  }
}
