/*
 *  Copyright 2022 Collate.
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

import { HTMLAttributes } from 'react';
import {
  BlockEditorProps,
  ExtensionOptions,
} from '../../BlockEditor/BlockEditor.interface';

export type TextVariant = 'white' | 'black';

export interface PreviewerProp {
  markdown?: string;
  maxLength?: number;
  className?: string;
  enableSeeMoreVariant?: boolean;
  showReadMoreBtn?: boolean;
  isDescriptionExpanded?: boolean;
  textVariant?: TextVariant;
  reducePreviewLineClass?: string;
  maxLineLength?: string;
  clampByLines?: boolean;
  extensionOptions?: ExtensionOptions;
  /** Match the toggle to the description's font size. */
  readMoreSize?: 'xs' | 'sm';
}

export type PreviewStyle = 'tab' | 'vertical';

export type EditorType = 'markdown' | 'wysiwyg';

export interface RichTextEditorProp extends HTMLAttributes<HTMLDivElement> {
  variant?: BlockEditorProps['variant'];
  autofocus?: boolean;
  initialValue?: string;
  readonly?: boolean;
  onFocus?: () => void;
  onTextChange?: (value: string) => void;
  placeHolder?: string;
  extensionOptions?: ExtensionOptions;
  showMenu?: boolean;
}

export interface EditorContentRef {
  getEditorContent: () => string;
  clearEditorContent: () => void;
  setEditorContent: (content: string) => void;
}
