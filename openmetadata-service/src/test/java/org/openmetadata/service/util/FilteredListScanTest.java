package org.openmetadata.service.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.ResultList;

class FilteredListScanTest {
  private static final int LIMIT = 15;

  /** A listing of {@code rows} integers, read by cursor "n" meaning the rows after n. */
  private static final class Listing {
    final int rows;
    final List<Integer> sizes = new ArrayList<>();
    int scanned;

    Listing(final int rows) {
      this.rows = rows;
    }

    ResultList<Integer> read(final int size, final String cursor) {
      final int from = cursor == null ? 0 : Integer.parseInt(decoded(cursor));
      final int to = Math.min(rows, from + size);
      final List<Integer> data = new ArrayList<>();
      for (int i = from; i < to; i++) {
        data.add(i);
      }
      sizes.add(size);
      scanned += data.size();
      return new ResultList<>(data, null, to < rows ? String.valueOf(to) : null, rows);
    }
  }

  /** {@code ResultList} offers its cursors base64 encoded. */
  private static String decoded(final String cursor) {
    return new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
  }

  private static FilteredListScan.Scan<Integer> scan(
      final Listing listing, final IntPredicate readable) {
    return FilteredListScan.scan(
        false,
        LIMIT,
        listing.read(LIMIT, null),
        rows -> rows.stream().filter(readable::test).toList(),
        listing::read);
  }

  @Test
  void aListingOfUnreadableRowsLongerThanTheCapEndsWithNoOnwardCursor() {
    final Listing listing = new Listing(5 * FilteredListScan.MAX_ROWS_SCANNED_FOR_A_FIRST_ROW);

    final FilteredListScan.Scan<Integer> result = scan(listing, row -> false);

    assertTrue(result.kept().isEmpty());
    assertNull(result.onward());
    assertEquals(FilteredListScan.MAX_ROWS_SCANNED_FOR_A_FIRST_ROW, listing.scanned);
  }

  @Test
  void aPageWithNoReadableRowReadsInLargeBatchesAfterTheFirstRead() {
    final Listing listing = new Listing(1_000);

    scan(listing, row -> false);

    assertEquals(LIMIT, listing.sizes.getFirst());
    listing.sizes.stream()
        .skip(1)
        .forEach(size -> assertEquals(FilteredListScan.ROWS_PER_READ_FOR_A_FIRST_ROW, size));
  }

  @Test
  void aReadableRowBeyondTheOldBudgetButWithinTheCapIsFound() {
    final Listing listing = new Listing(50_000);

    final FilteredListScan.Scan<Integer> result = scan(listing, row -> row == 4_321);

    assertEquals(List.of(4_321), result.kept());
    assertEquals(
        "4475",
        decoded(result.onward()),
        "the batch holding the first row, then the rest of the small budget at the page size");
  }

  @Test
  void aPageWithReadableRowsKeepsTheSmallBudget() {
    final Listing listing = new Listing(50_000);

    final FilteredListScan.Scan<Integer> result = scan(listing, row -> row % 1_000 == 0);

    assertEquals(1, result.kept().size());
    assertTrue(listing.scanned <= FilteredListScan.MAX_ROWS_SCANNED + LIMIT, "" + listing.scanned);
  }

  @Test
  void theSmallBudgetStartsAtTheReadThatFindsTheFirstReadableRow() {
    final Listing listing = new Listing(50_000);

    scan(listing, row -> row == 4_321 || (row > 4_321 && row % 20 == 0));

    assertEquals(
        LIMIT,
        listing.sizes.getLast(),
        "once a row is found the page goes on reading at its own size");
  }

  @Test
  void aReadThatReturnsNoRowsEndsTheScan() {
    final ResultList<Integer> first = new ResultList<>(List.of(), null, "7", 10);

    final FilteredListScan.Scan<Integer> result =
        FilteredListScan.scan(
            false,
            LIMIT,
            first,
            rows -> rows,
            (size, cursor) -> new ResultList<>(List.of(), null, "7", 10));

    assertTrue(result.kept().isEmpty());
    assertNull(result.onward());
  }
}
