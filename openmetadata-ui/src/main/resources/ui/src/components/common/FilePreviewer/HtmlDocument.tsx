/*
 *  Copyright 2024 Collate.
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

import parse from 'html-react-parser';
import { FC } from 'react';

interface HtmlDocumentProps {
  /** From `toDocumentHtml`, which makes it safe. */
  html: string;
  /** A page is white paper in both themes; a text is part of the screen it is on. */
  variant: 'page' | 'text';
}

const BLOCKS = [
  'tw:wrap-anywhere tw:[&_:is(ul,ol)]:my-1 tw:[&_:is(ul,ol)]:pl-6 tw:[&_ul]:list-disc tw:[&_ol]:list-decimal tw:[&_li]:my-1',
  'tw:[&_li:has(>input)]:-ml-6 tw:[&_li:has(>input)]:list-none tw:[&_input]:mr-2 tw:[&_input]:align-middle',
  'tw:[&_table]:my-3 tw:[&_table]:w-full tw:[&_table]:border-collapse tw:[&_:is(td,th)]:border tw:[&_:is(td,th)]:px-3 tw:[&_:is(td,th)]:py-2',
  'tw:[&_:is(td,th)]:text-left tw:[&_:is(td,th)]:align-top tw:[&_th]:font-medium tw:[&_:is(td,th)>p]:m-0',
  'tw:[&_pre]:my-3 tw:[&_pre]:overflow-x-auto tw:[&_pre]:rounded-lg tw:[&_pre]:p-3 tw:[&_code]:font-mono tw:[&_code]:text-[.9em]',
  'tw:[&_blockquote]:my-2 tw:[&_blockquote]:border-l-3 tw:[&_blockquote]:pl-4 tw:[&_img]:max-w-full tw:[&_a]:underline tw:[&_hr]:my-4',
  'tw:[&_:is(h3,h4,h5,h6)]:mt-4 tw:[&_:is(h3,h4,h5,h6)]:mb-1 tw:[&_:is(h1,h2,h3,h4,h5,h6)]:font-semibold tw:[&_p]:mb-2 tw:[&_h1]:font-bold',
].join(' ');

const VARIANTS = {
  page: [
    'tw:min-h-[620px] tw:rounded-sm tw:bg-white tw:px-14 tw:pt-[52px] tw:pb-15 tw:text-[14px]/[1.65] tw:text-gray-900 tw:shadow-[0_2px_14px_rgba(0,0,0,.35)]', // style-guard-allow: paper is white in both themes
    'tw:[&_h1]:mb-3.5 tw:[&_h1]:text-[23px]/[1.3] tw:[&_h1]:tracking-[-0.01em] tw:[&_h2]:mt-5 tw:[&_h2]:mb-1.5 tw:[&_h2]:text-[16px]',
    'tw:[&_:is(td,th,blockquote)]:border-[#d5d7da] tw:[&_:is(th,pre)]:bg-[#fafafa]', // style-guard-allow: paper is white in both themes
  ].join(' '),
  text: [
    'tw:px-1.5 tw:py-1 tw:text-[15px]/[1.65] tw:text-secondary tw:[&_:is(h1,h2,h3,h4,h5,h6)]:text-primary',
    'tw:[&_h1]:mb-3 tw:[&_h1]:text-[26px]/[1.3] tw:[&_h1]:tracking-[-0.015em] tw:[&_h2]:mt-5 tw:[&_h2]:mb-1.5 tw:[&_h2]:text-[18px]',
    'tw:[&_:is(td,th,blockquote)]:border-secondary tw:[&_:is(th,pre)]:bg-secondary',
  ].join(' '),
};

/** A file that was read as HTML. The shared rich text viewer is an editor, which drops what it has no block for. */
const HtmlDocument: FC<HtmlDocumentProps> = ({ html, variant }) => (
  <div className={`${BLOCKS} ${VARIANTS[variant]}`}>{parse(html)}</div>
);

export default HtmlDocument;
