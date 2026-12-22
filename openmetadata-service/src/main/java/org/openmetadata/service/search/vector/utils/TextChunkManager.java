package org.openmetadata.service.search.vector.utils;

import java.lang.Character.UnicodeScript;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public final class TextChunkManager {
  private static final int MAX_UNITS_PER_CHUNK = 380;
  private static final int MAX_BLOB_LENGTH = 600;
  // ASCII belongs to none of the unspaced scripts, so it can skip the script lookup.
  private static final int MAX_ASCII_CODE_POINT = 0x7F;
  private static final Set<UnicodeScript> UNSPACED_SCRIPTS =
      EnumSet.of(
          UnicodeScript.HAN,
          UnicodeScript.HIRAGANA,
          UnicodeScript.KATAKANA,
          UnicodeScript.THAI,
          UnicodeScript.LAO,
          UnicodeScript.KHMER,
          UnicodeScript.MYANMAR);

  private TextChunkManager() {}

  public static List<String> chunk(String text) {
    return chunk(text, null);
  }

  /** Omits source characters from the output while keeping the original index chunk boundaries. */
  public static List<String> chunk(String text, BitSet omissions) {
    return text == null || text.isBlank() ? List.of("") : chunkRuns(text, omissions, true);
  }

  /** Compares the current chunks with the previous word-based rules for fingerprint reuse. */
  public static boolean hasChangedChunks(String text) {
    return text != null
        && containsUnspacedScript(text, 0, text.length())
        && !chunkRuns(text, null, false).equals(chunk(text));
  }

  private static List<String> chunkRuns(String text, BitSet omissions, boolean useGraphemeUnits) {
    final String trimmed = text.trim();
    final boolean hasOmissions = omissions != null && !omissions.isEmpty();
    final ChunkBuilder builder = new ChunkBuilder(hasOmissions ? omissions : null);
    int nextRun = hasOmissions ? text.indexOf(trimmed) : 0;
    for (String run : trimmed.split("\\s+")) {
      final int start = hasOmissions ? text.indexOf(run, nextRun) : 0;
      nextRun = start + run.length();
      builder.appendRun(run, start, useGraphemeUnits);
    }
    return builder.finish();
  }

  private static boolean containsUnspacedScript(String text, int start, int end) {
    boolean found = false;
    for (int index = start; index < end && !found; ) {
      final int codePoint = text.codePointAt(index);
      found = isUnspacedScript(codePoint);
      index += Character.charCount(codePoint);
    }
    return found;
  }

  private static boolean isUnspacedScript(int codePoint) {
    return codePoint > MAX_ASCII_CODE_POINT
        && UNSPACED_SCRIPTS.contains(UnicodeScript.of(codePoint));
  }

  private static final class ChunkBuilder {
    private final List<String> chunks = new ArrayList<>();
    private final StringBuilder current = new StringBuilder();
    private final BitSet omissions;
    private BreakIterator graphemes;
    private boolean needsRunSeparator;
    private int units;

    private ChunkBuilder(BitSet omissions) {
      this.omissions = omissions;
    }

    private void appendRun(String run, int start, boolean useGraphemeUnits) {
      needsRunSeparator = true;
      if (useGraphemeUnits && containsUnspacedScript(run, 0, run.length())) {
        appendGraphemeUnits(run, start);
      } else if (run.length() < MAX_BLOB_LENGTH) {
        appendUnit(run, start, 0, run.length());
      }
    }

    private void appendGraphemeUnits(String run, int start) {
      final BreakIterator iterator = graphemesOf(run);
      int otherGroupStart = 0;
      for (int left = iterator.first(), right = iterator.next();
          right != BreakIterator.DONE;
          left = right, right = iterator.next()) {
        if (containsUnspacedScript(run, left, right)) {
          appendOtherGroup(run, start, otherGroupStart, left);
          appendUnit(run, start, left, right);
          otherGroupStart = right;
        }
      }
      appendOtherGroup(run, start, otherGroupStart, run.length());
    }

    private BreakIterator graphemesOf(String run) {
      if (graphemes == null) {
        graphemes = BreakIterator.getCharacterInstance(Locale.ROOT);
      }
      graphemes.setText(run);
      return graphemes;
    }

    private void appendOtherGroup(String run, int start, int left, int right) {
      if (left < right && right - left < MAX_BLOB_LENGTH) {
        appendUnit(run, start, left, right);
      }
    }

    private void appendUnit(String run, int start, int left, int right) {
      if (units == MAX_UNITS_PER_CHUNK) {
        closeChunk();
      }
      if (omissions == null) {
        appendRetained(run, left, right);
      } else {
        appendWithOmissions(run, start, left, right);
      }
      units++;
    }

    private void appendWithOmissions(String run, int start, int left, int right) {
      int retainedStart = left;
      for (int index = left; index < right; index++) {
        if (omissions.get(start + index)) {
          appendRetained(run, retainedStart, index);
          retainedStart = index + 1;
        }
      }
      appendRetained(run, retainedStart, right);
    }

    private void appendRetained(String run, int left, int right) {
      if (left < right) {
        if (needsRunSeparator && !current.isEmpty()) {
          current.append(' ');
        }
        current.append(run, left, right);
        needsRunSeparator = false;
      }
    }

    private void closeChunk() {
      chunks.add(current.toString().trim());
      current.setLength(0);
      units = 0;
    }

    private List<String> finish() {
      if (units > 0) {
        closeChunk();
      }
      return chunks.isEmpty() ? List.of("") : List.copyOf(chunks);
    }
  }

  public static String computeFingerprint(String text) {
    if (text == null || text.isEmpty()) {
      return "";
    }
    try {
      MessageDigest md = MessageDigest.getInstance("MD5");
      byte[] hash = md.digest(text.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash);
    } catch (NoSuchAlgorithmException e) {
      LOG.error("MD5 algorithm not available", e);
      return String.valueOf(text.hashCode());
    }
  }

  public static String buildSearchableText(
      String name,
      String displayName,
      String description,
      String fullyQualifiedName,
      List<String> tags,
      List<String> columnNames) {
    StringBuilder sb = new StringBuilder();
    appendField(sb, name);
    appendField(sb, displayName);
    appendField(sb, description);
    appendField(sb, fullyQualifiedName);
    if (tags != null) {
      for (String tag : tags) {
        appendField(sb, tag);
      }
    }
    if (columnNames != null) {
      for (String col : columnNames) {
        appendField(sb, col);
      }
    }
    return sb.toString().trim();
  }

  private static void appendField(StringBuilder sb, String field) {
    if (field != null && !field.isEmpty()) {
      if (!sb.isEmpty()) {
        sb.append(" ");
      }
      sb.append(field);
    }
  }
}
