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
import { parse } from 'papaparse';
import { normalizeCsvLineBreaks } from './CSVPureUtils';
import {
  CsvUploadExpectations,
  decodeCsvBytes,
  detectCsvDelimiter,
  exceedsCsvColumnLimit,
  MAX_CSV_COLUMNS,
  normalizeCsvUpload,
  NormalizedCsvUpload,
} from './CsvUpload.utils';

export interface CsvRows {
  rows: string[][];
  delimiter: string;
}

const HEAD_CHARS = 64 * 1024;

/**
 * The file's records, every value as text, in the delimiter the server would pick: quotes are
 * doubled, and line breaks inside a quoted value stay in it.
 */
export const readCsvRows = async (text: string): Promise<CsvRows> => {
  const delimiter = detectCsvDelimiter(text.slice(0, HEAD_CHARS));
  if (exceedsCsvColumnLimit(text, delimiter)) {
    throw new Error(`A record has more than ${MAX_CSV_COLUMNS} values`);
  }
  const result = parse<string[]>(text, { delimiter, skipEmptyLines: false });
  const quoteError = result.errors.find((error) => error.type === 'Quotes');
  if (quoteError) {
    // A malformed quote is left to the server, which refuses an unclosed one with its reason.
    throw new Error(quoteError.message);
  }

  return { rows: result.data, delimiter };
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
