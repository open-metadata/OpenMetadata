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
 * The text of a Word document as an article, which nobody has saved yet.
 */
export interface ImportedArticle {
    /**
     * Text of the document as HTML.
     */
    content: string;
    /**
     * How many pictures were left out.
     */
    omittedPictures: number;
    /**
     * Title the document gives itself. Absent when it has none.
     */
    title?: string;
}
