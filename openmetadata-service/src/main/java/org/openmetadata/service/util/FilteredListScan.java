package org.openmetadata.service.util;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import org.openmetadata.schema.utils.ResultList;

/**
 * Fills one page of a listing whose rows are checked one at a time for the caller. Rows the caller
 * may not read are dropped and replaced from the pages that follow. Every limit of that scan, and
 * what happens at it, is set here.
 *
 * <p>A page that holds a readable row reads at most {@link #MAX_PAGE_READS} pages and {@link
 * #MAX_ROWS_SCANNED} rows, then comes back short. A page that holds none keeps reading {@link
 * #ROWS_PER_READ_FOR_A_FIRST_ROW} rows at a time, so that no cursor has to stand on a row left
 * out, up to {@link #MAX_ROWS_SCANNED_FOR_A_FIRST_ROW} rows; there the paging ends, with what was
 * found and no onward cursor. The budget of a page that holds a row starts at the read that found
 * its first one.
 */
public final class FilteredListScan {
  /** Pages read to fill one page, the first included. */
  public static final int MAX_PAGE_READS = 5;

  /** Rows scanned for one page before it comes back short. */
  public static final int MAX_ROWS_SCANNED = 1000;

  /** Rows scanned for a page that has no readable row; the cap of the MCP tool as well. */
  public static final int MAX_ROWS_SCANNED_FOR_A_FIRST_ROW = 10_000;

  /** Rows read at a time while a page has no readable row. */
  public static final int ROWS_PER_READ_FOR_A_FIRST_ROW = 200;

  private FilteredListScan() {}

  /** Reads the next {@code size} rows after (or, going back, before) {@code cursor}. */
  @FunctionalInterface
  public interface Reader<T> {
    ResultList<T> read(int size, String cursor);
  }

  /**
   * The readable rows found, in listing order, possibly more than a page, and the cursor the last
   * read offered; null when the listing or the scan has ended.
   */
  public record Scan<T>(List<T> kept, String onward) {}

  public static <T> Scan<T> scan(
      boolean backward,
      int limit,
      ResultList<T> firstRead,
      UnaryOperator<List<T>> readable,
      Reader<T> reader) {
    final Progress<T> progress = new Progress<>(backward);
    ResultList<T> read = firstRead;
    while (read != null) {
      progress.add(read, readable.apply(read.getData()));
      read =
          progress.goesOn(limit)
              ? reader.read(progress.nextReadSize(limit), progress.onward)
              : null;
    }
    return new Scan<>(progress.kept, progress.onward);
  }

  /** What the scan has read so far; the budget restarts at the read that finds a readable row. */
  private static final class Progress<T> {
    private final boolean backward;
    private final List<T> kept = new ArrayList<>();
    private String onward;
    private int reads;
    private int scanned;

    Progress(final boolean backward) {
      this.backward = backward;
    }

    void add(final ResultList<T> read, final List<T> found) {
      if (kept.isEmpty() && !found.isEmpty()) {
        reads = 0;
        scanned = 0;
      }
      kept.addAll(backward ? 0 : kept.size(), found);
      reads++;
      scanned += read.getData().size();
      onward =
          endsListing(read)
              ? null
              : backward ? read.getPaging().getBefore() : read.getPaging().getAfter();
    }

    private boolean endsListing(final ResultList<T> read) {
      return read.getData().isEmpty()
          || (kept.isEmpty() && scanned >= MAX_ROWS_SCANNED_FOR_A_FIRST_ROW);
    }

    boolean goesOn(final int limit) {
      return onward != null && (kept.isEmpty() || !isFull(kept.size(), limit, reads, scanned));
    }

    int nextReadSize(final int limit) {
      return kept.isEmpty() ? readSize(limit, scanned) : limit;
    }
  }

  private static boolean isFull(
      final int kept, final int limit, final int reads, final int scanned) {
    return kept >= limit || reads >= MAX_PAGE_READS || scanned >= MAX_ROWS_SCANNED;
  }

  /** A batch for a page with no readable row, cut so the scan ends exactly at its cap. */
  private static int readSize(final int limit, final int scanned) {
    return Math.min(
        Math.max(limit, ROWS_PER_READ_FOR_A_FIRST_ROW), MAX_ROWS_SCANNED_FOR_A_FIRST_ROW - scanned);
  }
}
