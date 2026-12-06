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
import type { AsyncDuckDB } from '@duckdb/duckdb-wasm';
import { parse } from 'papaparse';
import { normalizeCsvLineBreaks } from './CSVPureUtils';
import {
  CsvUploadExpectations,
  decodeCsvBytes,
  detectCsvDelimiter,
  duckDbColumnsOption,
  exceedsCsvColumnLimit,
  MAX_CSV_COLUMNS,
  normalizeCsvUpload,
  NormalizedCsvUpload,
  widestCsvRecord,
} from './CsvUpload.utils';

export interface CsvRows {
  rows: string[][];
  delimiter: string;
}

// Same dialect handling as the server's reader: the delimiter is sniffed, quotes are doubled,
// ragged rows are padded, and every value is text.
const READ_OPTIONS =
  "header=false, all_varchar=true, null_padding=true, strict_mode=false, parallel=false, quote='\"', escape='\"'";

const HEAD_CHARS = 64 * 1024;

// A DuckDB that has not started or answered by then is given up on and the file is read with
// papaparse instead: a worker that dies leaves its promises pending rather than rejected.
const DUCKDB_START_TIMEOUT_MS = 15_000;
const DUCKDB_READ_TIMEOUT_MS = 60_000;

let duckDbPromise: Promise<AsyncDuckDB> | undefined;

/** Rejects when the worker reports an error or `timeoutMs` passes; `stop` clears the timer. */
const failureOf = (worker: Worker, timeoutMs: number) => {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const failed = new Promise<never>((_resolve, reject) => {
    worker.addEventListener(
      'error',
      (event) => reject(new Error(event.message || 'DuckDB worker failed')),
      { once: true }
    );
    timer = setTimeout(
      () => reject(new Error('DuckDB did not answer in time')),
      timeoutMs
    );
  });

  return { failed, stop: () => clearTimeout(timer) };
};

const withTimeout = async <T>(
  work: Promise<T>,
  worker: Worker,
  timeoutMs: number
): Promise<T> => {
  const { failed, stop } = failureOf(worker, timeoutMs);
  try {
    return await Promise.race([work, failed]);
  } finally {
    stop();
  }
};

let duckDbWorker: Worker | undefined;

// DuckDB runs in a worker, so a large file is parsed without freezing the page. The module and
// its 30 MB wasm load on first use, only on the import page. The worker is started as a module:
// the dev server rewrites the classic script it ships into one that imports polyfills, and the
// shipped script runs unchanged either way.
const startDuckDb = async (): Promise<AsyncDuckDB> => {
  const [duckdb, wasm, workerUrl] = await Promise.all([
    import('@duckdb/duckdb-wasm'),
    import('@duckdb/duckdb-wasm/dist/duckdb-eh.wasm?url'),
    import('@duckdb/duckdb-wasm/dist/duckdb-browser-eh.worker.js?url'),
  ]);
  const worker = new Worker(workerUrl.default, { type: 'module' });
  duckDbWorker = worker;
  const db = new duckdb.AsyncDuckDB(new duckdb.VoidLogger(), worker);
  try {
    await withTimeout(
      db.instantiate(wasm.default),
      worker,
      DUCKDB_START_TIMEOUT_MS
    );
  } catch (error) {
    worker.terminate();

    throw error;
  }

  return db;
};

// A failed start is kept, so later uploads fall back at once instead of waiting again.
const getDuckDb = (): Promise<AsyncDuckDB> => {
  duckDbPromise ??= startDuckDb();

  return duckDbPromise;
};

const readWithDuckDb = async (
  db: AsyncDuckDB,
  text: string,
  delimiter: string
): Promise<CsvRows> => {
  const fileName = `upload-${Date.now()}.csv`;
  await db.registerFileText(fileName, text);
  const connection = await db.connect();
  try {
    const columns = duckDbColumnsOption(widestCsvRecord(text, delimiter));
    const table = await connection.query(
      `SELECT * FROM read_csv('${fileName}', ${READ_OPTIONS}, delim='${delimiter}'${columns})`
    );
    const vectors = table.schema.fields.map((_field, index) =>
      table.getChildAt(index)
    );
    const rows = Array.from({ length: table.numRows }, (_row, rowIndex) =>
      vectors.map((vector) => String(vector?.get(rowIndex) ?? ''))
    );

    return { rows, delimiter };
  } finally {
    await connection.close();
    await db.dropFile(fileName);
  }
};

// For browsers or policies that cannot run WebAssembly (a CSP without 'wasm-unsafe-eval').
const readWithPapaparse = (text: string, delimiter: string): CsvRows => {
  const result = parse<string[]>(text, { delimiter, skipEmptyLines: false });

  return { rows: result.data, delimiter };
};

export const readCsvRows = async (text: string): Promise<CsvRows> => {
  const delimiter = detectCsvDelimiter(text.slice(0, HEAD_CHARS));
  if (exceedsCsvColumnLimit(text, delimiter)) {
    throw new Error(`A record has more than ${MAX_CSV_COLUMNS} values`);
  }
  try {
    const db = await getDuckDb();

    return await withTimeout(
      readWithDuckDb(db, text, delimiter),
      duckDbWorker as Worker,
      DUCKDB_READ_TIMEOUT_MS
    );
  } catch {
    return readWithPapaparse(text, delimiter);
  }
};

/** Reads an uploaded file in whatever encoding and delimiter it came in, ready to send. */
export const prepareCsvUpload = async (
  file: Blob,
  expectations: CsvUploadExpectations
): Promise<NormalizedCsvUpload> => {
  const { text, encoding } = decodeCsvBytes(await file.arrayBuffer());
  const { rows, delimiter } = await readCsvRows(text);

  return normalizeCsvUpload(rows, expectations, { delimiter, encoding });
};

export interface PreparedCsvUpload {
  content: string;
  rowCount: number;
  // Absent when the browser could not read the file; it is then sent as read.
  upload?: NormalizedCsvUpload;
}

const countDataRows = (content: string) =>
  content.split(/\r\n|\n|\r/).filter((line, index) => index > 0 && line.trim())
    .length;

/**
 * The CSV every import page sends: read and normalized in the browser when possible, else the text
 * as the file reader returned it. The server reads it the same way in either case.
 */
export const readCsvUpload = async (
  text: string,
  file: Blob | undefined,
  expectations: CsvUploadExpectations
): Promise<PreparedCsvUpload> => {
  try {
    const upload = await prepareCsvUpload(
      file ?? new Blob([text]),
      expectations
    );

    return { content: upload.csv, rowCount: upload.rowCount, upload };
  } catch {
    const content = normalizeCsvLineBreaks(text);

    return { content, rowCount: countDataRows(content) };
  }
};
