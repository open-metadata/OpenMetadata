package org.openmetadata.service.events.consumer.runtime.port;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.Interest.Authors;
import org.openmetadata.service.events.consumer.api.LogEvent;

/**
 * What every {@link LogReader} promises: the scan reads no JSON and starts at its offset, a read
 * hands out only its interest in offset order, leaves bots out for people-only, stops at its rows
 * and bytes but always hands out one event, and never reads past its upper bound.
 */
public abstract class LogReaderContract {
  protected String tables;
  protected String topics;
  protected long head;

  protected abstract LogReader log();

  /** Stores an event; returns its offset. */
  protected abstract long append(String entityType, String author, String json);

  /** The name of a user who is a bot. */
  protected abstract String aBot();

  @BeforeEach
  void newTypes() {
    String run = UUID.randomUUID().toString().substring(0, 8);
    tables = "tbl" + run;
    topics = "tpc" + run;
    head = log().newestOffset();
  }

  @Test
  void aReadHandsOutOnlyItsTypesInOffsetOrder() {
    long first = append(tables, "alice", "{}");
    append(topics, "alice", "{}");
    long third = append(tables, "alice", "{}");
    List<LogEvent> events = log().read(types(tables), head, Long.MAX_VALUE, 100, 1_000_000);
    assertEquals(List.of(first, third), offsets(events));
  }

  @Test
  void aReadOfSeveralTypesMergesThemInOffsetOrder() {
    long first = append(tables, "alice", "{}");
    long second = append(topics, "alice", "{}");
    long third = append(tables, "alice", "{}");
    List<LogEvent> events =
        log()
            .read(
                new Interest.Types(Set.of(tables, topics), Authors.ANYONE),
                head,
                Long.MAX_VALUE,
                100,
                1_000_000);
    assertEquals(List.of(first, second, third), offsets(events));
  }

  @Test
  void peopleOnlyLeavesBotsChangesOut() {
    append(tables, aBot(), "{}");
    long person = append(tables, "alice", "{}");
    List<LogEvent> events =
        log()
            .read(
                new Interest.Types(Set.of(tables), Authors.PEOPLE_ONLY),
                head,
                Long.MAX_VALUE,
                100,
                1_000_000);
    assertEquals(List.of(person), offsets(events));
  }

  // Three events of about 2 kB each: two rows stop the read at two, and ten bytes at the one it
  // always hands out.
  @ParameterizedTest(name = "a read of {0} rows and {1} bytes hands out {2}")
  @CsvSource({"2, 1000000, 2", "100, 10, 1"})
  void aReadStopsAtItsRowsOrBytesButAlwaysHandsOutOne(int rows, long bytes, int handedOut) {
    String large = "{\"pad\":\"" + "x".repeat(2000) + "\"}";
    List<Long> appended =
        List.of(
            append(tables, "alice", large),
            append(tables, "alice", large),
            append(tables, "alice", large));
    assertEquals(
        appended.subList(0, handedOut),
        offsets(log().read(types(tables), head, Long.MAX_VALUE, rows, bytes)));
  }

  @Test
  void aReadNeverPassesItsUpperBound() {
    long first = append(tables, "alice", "{}");
    append(tables, "alice", "{}");
    assertEquals(List.of(first), offsets(log().read(types(tables), head, first, 100, 1_000_000)));
  }

  // A page of one row: other writers' events between two appends cannot push the row out.
  @Test
  void theScanStartsAtItsOffset() {
    long first = append(tables, "alice", "{}");
    assertEquals(List.of(first), scannedOffsets(log().scan(first, 1)));
  }

  @Test
  void theScanCarriesEachRowsType() {
    long first = append(tables, "alice", "{}");
    assertEquals(tables, log().scan(first, 1).rows().getFirst().entityType());
  }

  @Test
  void theScanCarriesEachRowsSize() {
    long event = append(tables, "alice", "{\"a\":1}");
    long bytes = log().scan(event, 1).rows().getFirst().bytes();
    assertTrue(bytes > 0, "the scanned size of a stored event was " + bytes);
  }

  @Test
  void aScanPageStartsWithTheRowItWasAskedFrom() {
    long first = append(tables, "alice", "{}");
    ScanPage page = log().scan(first, 1);
    assertTrue(
        page.startsWith(first, page.rows().getFirst().writtenAt()),
        "the page does not start with the row and time it was scanned from");
  }

  // Other writers may store events after this one on a shared table, so the newest offset is at
  // least the one stored last here.
  @Test
  void theNewestOffsetIsAtLeastTheLastStored() {
    long last = append(tables, "alice", "{}");
    long newest = log().newestOffset();
    assertTrue(newest >= last, "the newest offset " + newest + " is below " + last);
  }

  @Test
  void theOldestOffsetIsAtMostTheLastStored() {
    long last = append(tables, "alice", "{}");
    long oldest = log().oldestOffset();
    assertTrue(oldest <= last, "the oldest offset " + oldest + " is past " + last);
  }

  @Test
  void nothingReadsNothing() {
    append(tables, "alice", "{}");
    assertEquals(
        List.of(),
        offsets(log().read(new Interest.Nothing(), head, Long.MAX_VALUE, 100, 1_000_000)));
  }

  protected Interest types(String type) {
    return new Interest.Types(Set.of(type), Authors.ANYONE);
  }

  private static List<Long> offsets(List<LogEvent> events) {
    return events.stream().map(LogEvent::offset).toList();
  }

  private static List<Long> scannedOffsets(ScanPage page) {
    return page.rows().stream().map(ScanPage.ScannedRow::offset).toList();
  }
}
