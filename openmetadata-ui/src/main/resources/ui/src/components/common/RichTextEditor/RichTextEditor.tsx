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

import {
  forwardRef,
  lazy,
  Suspense,
  useImperativeHandle,
  useRef,
} from 'react';
import {
  EditorContentRef,
  RichTextEditorProp,
} from './RichTextEditor.interface';

// The editor engine (tiptap, its extensions and katex) is ~800 KiB. Loading it
// here, rather than in every module that imports RichTextEditor, keeps it out
// of the static graph of the 50+ screens that only show an editor on edit.
const RichTextEditorBlock = lazy(() => import('./RichTextEditorBlock'));

const RichTextEditor = forwardRef<EditorContentRef, RichTextEditorProp>(
  (props, ref) => {
    const editorRef = useRef<EditorContentRef>(null);

    // Callers may read the ref before the engine chunk has loaded. Nothing can
    // have been typed by then, so the content is still the initial value.
    useImperativeHandle(ref, () => ({
      getEditorContent: () =>
        editorRef.current?.getEditorContent() ?? props.initialValue ?? '',
      clearEditorContent: () => editorRef.current?.clearEditorContent(),
      setEditorContent: (content: string) =>
        editorRef.current?.setEditorContent(content),
    }));

    return (
      <Suspense
        fallback={
          <div
            className={props.className}
            data-testid="editor-loading"
            style={props.style}
          />
        }>
        <RichTextEditorBlock {...props} ref={editorRef} />
      </Suspense>
    );
  }
);

export default RichTextEditor;
