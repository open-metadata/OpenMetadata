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
/**
 * A slice of the extracted text of a Context Center file.
 */
export interface ContextFileTextResponse {
    fileId:   string;
    fileName: string;
    /**
     * Zero-based start of the slice, clamped to totalChars, in UTF-16 code units.
     */
    offset: number;
    text:   string;
    /**
     * Length of the extracted text in UTF-16 code units.
     */
    totalChars: number;
}
