package org.openmetadata.service.events.consumer.runtime.store;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.jdbi.v3.core.Jdbi;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.runtime.port.LogReader;
import org.openmetadata.service.events.consumer.runtime.port.ScanPage;

/**
 * Reads {@code change_event}: the scan from its covering index, and a read by type as one ordered
 * stream per entity type, merged in memory, because one statement over several types cannot use
 * the per-type index for its order. A read loads JSON only for the events it hands out.
 */
public final class JdbiLogReader implements LogReader {
  private final Jdbi jdbi;

  public JdbiLogReader(Jdbi jdbi) {
    this.jdbi = jdbi;
  }

  @Override
  public ScanPage scan(long fromInclusive, int maxRows) {
    return new ScanPage(
        jdbi.withExtension(ConsumerStoreDao.class, dao -> dao.scan(fromInclusive, maxRows)).stream()
            .map(
                row ->
                    new ScanPage.ScannedRow(
                        row.offset(),
                        row.entityType(),
                        row.eventTime(),
                        row.bytes() == null ? 0 : row.bytes()))
            .toList());
  }

  @Override
  public List<LogEvent> read(Interest interest, long after, long upTo, int maxRows, long maxBytes) {
    List<Long> offsets = withinBudget(sizes(interest, after, upTo, maxRows), maxBytes);
    return offsets.isEmpty()
        ? List.of()
        : jdbi.withExtension(ConsumerStoreDao.class, dao -> dao.events(offsets)).stream()
            .map(
                row ->
                    new LogEvent(
                        row.offset(),
                        row.entityType(),
                        row.eventType(),
                        row.userName(),
                        Instant.ofEpochMilli(row.eventTime()),
                        row.json()))
            .toList();
  }

  private List<ConsumerStoreDao.SizedRecord> sizes(
      Interest interest, long after, long upTo, int maxRows) {
    return switch (interest) {
      case Interest.All all -> jdbi.withExtension(
          ConsumerStoreDao.class,
          dao -> dao.sizesOfAll(after, upTo, authors(all.authors()), maxRows));
      case Interest.Types types -> merged(types, after, upTo, maxRows);
      case Interest.Nothing nothing -> List.of();
    };
  }

  private List<ConsumerStoreDao.SizedRecord> merged(
      Interest.Types types, long after, long upTo, int maxRows) {
    List<ConsumerStoreDao.SizedRecord> all = new ArrayList<>();
    jdbi.useExtension(
        ConsumerStoreDao.class,
        dao ->
            types.entityTypes().stream()
                .sorted()
                .forEach(
                    type ->
                        all.addAll(
                            dao.sizesOfType(
                                type, after, upTo, authors(types.authors()), maxRows))));
    return all.stream()
        .sorted(Comparator.comparingLong(ConsumerStoreDao.SizedRecord::offset))
        .limit(maxRows)
        .toList();
  }

  // A prefix of the events whose sizes add up to at most the budget, and always the first one.
  private static List<Long> withinBudget(List<ConsumerStoreDao.SizedRecord> sizes, long maxBytes) {
    List<Long> offsets = new ArrayList<>();
    long bytes = 0;
    for (ConsumerStoreDao.SizedRecord size : sizes) {
      bytes += size.bytes() == null ? 0 : size.bytes();
      if (!offsets.isEmpty() && bytes > maxBytes) {
        break;
      }
      offsets.add(size.offset());
    }
    return offsets;
  }

  private static String authors(Interest.Authors authors) {
    return authors == Interest.Authors.PEOPLE_ONLY ? ConsumerStoreDao.PEOPLE_ONLY : "";
  }

  @Override
  public long oldestOffset() {
    return jdbi.withExtension(ConsumerStoreDao.class, ConsumerStoreDao::oldestOffset);
  }

  @Override
  public long newestOffset() {
    return jdbi.withExtension(ConsumerStoreDao.class, ConsumerStoreDao::newestOffset);
  }

  @Override
  public long databaseNow() {
    return jdbi.withExtension(ConsumerStoreDao.class, ConsumerStoreDao::databaseNow);
  }
}
