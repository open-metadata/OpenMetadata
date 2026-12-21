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
    List<T> kept = new ArrayList<>();
    ResultList<T> read = firstRead;
    String onward;
    int reads = 0;
    int scanned = 0;
    boolean going;
    do {
      List<T> found = readable.apply(read.getData());
      if (kept.isEmpty() && !found.isEmpty()) {
        reads = 0;
        scanned = 0;
      }
      kept.addAll(backward ? 0 : kept.size(), found);
      reads++;
      scanned += read.getData().size();
      onward = backward ? read.getPaging().getBefore() : read.getPaging().getAfter();
      boolean ended =
          read.getData().isEmpty()
              || (kept.isEmpty() && scanned >= MAX_ROWS_SCANNED_FOR_A_FIRST_ROW);
      onward = ended ? null : onward;
      going = onward != null && (kept.isEmpty() || !isFull(kept.size(), limit, reads, scanned));
      if (going) {
        read = reader.read(kept.isEmpty() ? readSize(limit, scanned) : limit, onward);
      }
    } while (going);
    return new Scan<>(kept, onward);
  }

  private static boolean isFull(int kept, int limit, int reads, int scanned) {
    return kept >= limit || reads >= MAX_PAGE_READS || scanned >= MAX_ROWS_SCANNED;
  }

  /** A batch for a page with no readable row, cut so the scan ends exactly at its cap. */
  private static int readSize(int limit, int scanned) {
    return Math.min(
        Math.max(limit, ROWS_PER_READ_FOR_A_FIRST_ROW), MAX_ROWS_SCANNED_FOR_A_FIRST_ROW - scanned);
  }
}
