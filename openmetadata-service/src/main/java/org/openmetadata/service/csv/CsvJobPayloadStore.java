/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.service.csv;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.openmetadata.service.jobs.JobDAO;

/**
 * Keeps CSV job payloads too large for one row — import uploads and import results — in {@code
 * background_job_payload} as gzip+base64 text split into slices. Any server can read a payload, as
 * with export results, and no single statement comes near the database's packet limit, so the size
 * of an import is bounded by configuration rather than by the jobs table.
 *
 * <p>Both directions stream: a payload is never held in memory as one base64 string.
 */
public final class CsvJobPayloadStore {
  static final int CHUNK_CHARS = 4 * 1024 * 1024;

  private final JobDAO dao;

  public CsvJobPayloadStore(JobDAO dao) {
    this.dao = dao;
  }

  /** Stores {@code content} and returns the id to read it back with. */
  public String write(String content) {
    String payloadId = UUID.randomUUID().toString();
    try (Writer writer =
        new OutputStreamWriter(
            new GZIPOutputStream(Base64.getEncoder().wrap(new ChunkWriter(payloadId))),
            StandardCharsets.UTF_8)) {
      writer.write(content);
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to store CSV job payload", e);
    }
    return payloadId;
  }

  public void copyTo(String payloadId, Path file) throws IOException {
    try (InputStream in = open(payloadId);
        OutputStream out = Files.newOutputStream(file)) {
      in.transferTo(out);
    }
  }

  public String readString(String payloadId) throws IOException {
    String content;
    try (InputStream in = open(payloadId)) {
      content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    return content;
  }

  public void delete(String payloadId) {
    dao.deletePayload(payloadId);
  }

  public int deleteCreatedBefore(long cutoff) {
    return dao.deletePayloadsCreatedBefore(cutoff);
  }

  private InputStream open(String payloadId) throws IOException {
    return new GZIPInputStream(Base64.getDecoder().wrap(new ChunkReader(payloadId)));
  }

  /** Buffers base64 text and writes it a slice at a time. */
  private final class ChunkWriter extends OutputStream {
    private final String payloadId;
    private final byte[] buffer = new byte[CHUNK_CHARS];
    private final long createdAt = System.currentTimeMillis();
    private int length;
    private int chunkIndex;
    private boolean closed;

    private ChunkWriter(String payloadId) {
      this.payloadId = payloadId;
    }

    @Override
    public void write(int b) {
      buffer[length++] = (byte) b;
      if (length == buffer.length) {
        flushChunk();
      }
    }

    @Override
    public void write(byte[] bytes, int offset, int count) {
      int written = 0;
      while (written < count) {
        int copied = Math.min(count - written, buffer.length - length);
        System.arraycopy(bytes, offset + written, buffer, length, copied);
        length += copied;
        written += copied;
        if (length == buffer.length) {
          flushChunk();
        }
      }
    }

    @Override
    public void close() {
      if (!closed) {
        closed = true;
        flushChunk();
      }
    }

    private void flushChunk() {
      if (length > 0) {
        dao.insertPayloadChunk(
            payloadId,
            chunkIndex++,
            createdAt,
            new String(buffer, 0, length, StandardCharsets.US_ASCII));
        length = 0;
      }
    }
  }

  /** Reads the slices back in order, fetching each only when the previous one is used up. */
  private final class ChunkReader extends InputStream {
    private final String payloadId;
    private byte[] current = new byte[0];
    private int position;
    private int nextChunk;
    private boolean exhausted;

    private ChunkReader(String payloadId) {
      this.payloadId = payloadId;
    }

    @Override
    public int read() {
      int value = -1;
      if (ensureAvailable()) {
        value = current[position++] & 0xFF;
      }
      return value;
    }

    @Override
    public int read(byte[] target, int offset, int count) {
      int read = -1;
      if (count == 0) {
        read = 0;
      } else if (ensureAvailable()) {
        read = Math.min(count, current.length - position);
        System.arraycopy(current, position, target, offset, read);
        position += read;
      }
      return read;
    }

    private boolean ensureAvailable() {
      while (!exhausted && position == current.length) {
        String chunk = dao.findPayloadChunk(payloadId, nextChunk++);
        exhausted = chunk == null;
        current = exhausted ? current : chunk.getBytes(StandardCharsets.US_ASCII);
        position = exhausted ? position : 0;
      }
      return position < current.length;
    }
  }
}
