package org.openmetadata.service.events.consumer.runtime.fake;

import java.util.ArrayList;
import java.util.List;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.runtime.port.LogReader;
import org.openmetadata.service.events.consumer.runtime.port.ScanPage;

/** {@link LogReader} over the fake database. */
public final class InMemoryLogReader implements LogReader {
  private final FakeDatabase database;

  public InMemoryLogReader(FakeDatabase database) {
    this.database = database;
  }

  @Override
  public ScanPage scan(long fromInclusive, int maxRows) {
    database.lock.lock();
    try {
      return new ScanPage(
          database.log.stream()
              .filter(event -> event.offset() >= fromInclusive)
              .limit(maxRows)
              .map(
                  event ->
                      new ScanPage.ScannedRow(
                          event.offset(),
                          event.entityType(),
                          event.writtenAt().toEpochMilli(),
                          event.json().length()))
              .toList());
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public List<LogEvent> read(Interest interest, long after, long upTo, int maxRows, long maxBytes) {
    database.lock.lock();
    try {
      List<LogEvent> page = new ArrayList<>();
      long bytes = 0;
      for (LogEvent event : database.log) {
        boolean inWindow = event.offset() > after && event.offset() <= upTo;
        if (inWindow && matches(interest, event) && page.size() < maxRows) {
          bytes += event.json().length();
          if (!page.isEmpty() && bytes > maxBytes) {
            break;
          }
          page.add(event);
        }
      }
      return page;
    } finally {
      database.lock.unlock();
    }
  }

  private boolean matches(Interest interest, LogEvent event) {
    return switch (interest) {
      case Interest.All all -> admits(all.authors(), event);
      case Interest.Types types -> types.entityTypes().contains(event.entityType())
          && admits(types.authors(), event);
      case Interest.Nothing nothing -> false;
    };
  }

  private boolean admits(Interest.Authors authors, LogEvent event) {
    return authors == Interest.Authors.ANYONE || !database.bots.contains(event.author());
  }

  @Override
  public long oldestOffset() {
    database.lock.lock();
    try {
      return database.log.isEmpty() ? 0 : database.log.getFirst().offset();
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public long newestOffset() {
    database.lock.lock();
    try {
      return database.log.isEmpty() ? 0 : database.log.getLast().offset();
    } finally {
      database.lock.unlock();
    }
  }

  @Override
  public long databaseNow() {
    return database.now();
  }
}
