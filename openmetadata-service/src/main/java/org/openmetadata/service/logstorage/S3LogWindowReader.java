/*
 *  Copyright 2025 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.logstorage;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Objects;
import java.util.UUID;
import org.openmetadata.service.logstorage.S3LogStorage.LogPosition;
import org.openmetadata.service.logstorage.S3LogStorage.LogWindow;
import org.openmetadata.service.logstorage.S3LogStorage.WindowDirection;

/** Pages through an append-only UTF-8 log using exclusive byte boundaries. */
final class S3LogWindowReader {

  private static final int RANGE_SIZE = 64 * 1024;

  private S3LogWindowReader() {}

  static LogWindow read(
      Bytes bytes,
      long size,
      UUID generation,
      WindowDirection direction,
      LogPosition position,
      int limit)
      throws IOException {
    long offset = size;
    if (direction != WindowDirection.TAIL) {
      offset = position.offset();
      if (!Objects.equals(position.generation(), generation) || offset > size) {
        throw new S3LogStorage.StaleLogPositionException();
      }
      if (offset > 0 && offset < size && bytes.read(offset - 1, offset)[0] != '\n') {
        throw new S3LogStorage.StaleLogPositionException();
      }
    }

    return direction == WindowDirection.AFTER
        ? forward(bytes, offset, size, generation, limit)
        : backward(bytes, offset, size, generation, limit);
  }

  private static LogWindow backward(
      Bytes bytes, long end, long size, UUID generation, int remaining) throws IOException {
    Deque<byte[]> parts = new ArrayDeque<>();
    long start = end;
    while (start > 0 && remaining > 0) {
      long blockStart = Math.max(0, start - RANGE_SIZE);
      byte[] block = bytes.read(blockStart, start);
      // A delimiter at the end terminates the last line. Earlier delimiters start a new one.
      int index = block.length - (start == end ? 2 : 1);
      while (index >= 0) {
        if (block[index] == '\n' && --remaining == 0) {
          break;
        }
        index--;
      }
      parts.addFirst(index < 0 ? block : Arrays.copyOfRange(block, index + 1, block.length));
      start = index < 0 ? blockStart : blockStart + index + 1;
    }

    ByteArrayOutputStream content = new ByteArrayOutputStream();
    parts.forEach(content::writeBytes);
    return window(content, start, end, size, generation);
  }

  private static LogWindow forward(
      Bytes bytes, long start, long size, UUID generation, int remaining) throws IOException {
    ByteArrayOutputStream content = new ByteArrayOutputStream();
    long end = start;
    while (end < size && remaining > 0) {
      byte[] block = bytes.read(end, Math.min(end + RANGE_SIZE, size));
      int length = 0;
      while (length < block.length && remaining > 0) {
        if (block[length++] == '\n') {
          remaining--;
        }
      }
      content.write(block, 0, length);
      end += length;
    }
    return window(content, start, end, size, generation);
  }

  private static LogWindow window(
      ByteArrayOutputStream content, long start, long end, long size, UUID generation) {
    return new LogWindow(
        content.toString(StandardCharsets.UTF_8),
        new LogPosition(start, generation),
        new LogPosition(end, generation),
        size);
  }

  @FunctionalInterface
  interface Bytes {
    byte[] read(long start, long end) throws IOException;
  }
}
