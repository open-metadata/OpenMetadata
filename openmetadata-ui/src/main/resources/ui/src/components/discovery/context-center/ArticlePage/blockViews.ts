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

import type { NodeViewRendererProps } from '@tiptap/core';
import CodeBlock from '@tiptap/extension-code-block';
import { Table, TableOptions, TableView } from '@tiptap/extension-table';
import type { Node as DocumentNode } from '@tiptap/pm/model';
import { TextSelection } from '@tiptap/pm/state';
import { addColumnAfter, addRowAfter } from '@tiptap/pm/tables';
import type { EditorView, NodeView } from '@tiptap/pm/view';
import { ReactNodeViewRenderer } from '@tiptap/react';
import { TFunction } from 'i18next';
import {
  AgentNote,
  RuleBlock,
  RuleLevel,
  ToggleBlock,
  VerifiedQuery,
} from '../../../BlockEditor/Extensions/ArticleBlocks/ArticleBlocks';
import { Callout } from '../../../BlockEditor/Extensions/Callout/Callout';
import FileNode from '../../../BlockEditor/Extensions/File/FileNode';
import ArticleFileView from './ArticleFileView';
import {
  ARTICLE_BLOCK,
  ARTICLE_BUTTON,
  ARTICLE_FRAME,
  ARTICLE_TAG,
} from './ArticlePage.styles';
import { createIcon } from './icon.utils';

const NOTE_PATH = 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 11v5M12 8h.01';
const AGENT_PATH = 'M12 3l2 6.5L20.5 12 14 14.5 12 21l-2-6.5L3.5 12 10 9.5z';
const NOT_EDITABLE = 'false';
const CHECK_PATH = 'M20 6 9 17l-5-5';
const ADD_PATH = 'M12 5v14M5 12h14';
const OPEN_PATH = 'M8 5l8 7-8 7z';

const NEXT_LEVEL: Record<RuleLevel, RuleLevel> = {
  must: 'should',
  should: 'never',
  never: 'must',
};
const CALLOUT_NOTE = 'note';
const CALLOUT_WARNING = 'warning';

const createElement = <Tag extends keyof HTMLElementTagNameMap>(
  tag: Tag,
  className: string
): HTMLElementTagNameMap[Tag] => {
  const element = document.createElement(tag);
  element.className = className;

  return element;
};

/** A new row or column goes after the last one, wherever the cursor is. */
const selectLastCell = (view: EditorView, body: HTMLElement) => {
  const lastCell = body.lastElementChild?.lastElementChild;
  const position = lastCell ? view.posAtDOM(lastCell, 0) : 0;
  view.dispatch(
    view.state.tr.setSelection(
      TextSelection.near(view.state.doc.resolve(position))
    )
  );

  return view.state;
};

/** A control inside a block. It is not text, so the cursor never goes into it. */
const createControl = (
  label: string,
  className: string,
  press: (control: HTMLElement) => void
) => {
  const button = createElement('button', className);
  button.type = 'button';
  button.contentEditable = NOT_EDITABLE;
  button.ariaLabel = label;
  button.addEventListener('mousedown', (event) => event.preventDefault());
  button.addEventListener('click', () => press(button));

  return button;
};

const setAttribute = (
  { editor, getPos }: NodeViewRendererProps,
  name: string,
  value: string
) => {
  const position = getPos();
  if (editor.isEditable && position !== undefined) {
    editor.view.dispatch(
      editor.state.tr.setNodeAttribute(position, name, value)
    );
  }
};

/** Draws a block once and then only repeats what depends on its attributes. */
const createView = (
  dom: HTMLElement,
  contentDOM: HTMLElement,
  node: DocumentNode,
  show: (node: DocumentNode) => void
): NodeView => {
  show(node);

  return {
    dom,
    contentDOM,
    update: (next) => {
      const isSame = next.type === node.type;
      if (isSame) {
        show(next);
      }

      return isSame;
    },
    // Only the text is the editor's; the block's own parts and looks change without it.
    ignoreMutation: ({ type, target }) =>
      type !== 'selection' &&
      (type === 'attributes' && target === contentDOM
        ? true
        : !contentDOM.contains(target)),
  };
};

const createRuleView = (props: NodeViewRendererProps, t: TFunction) => {
  let level: RuleLevel = props.node.attrs.level;
  const dom = createElement('div', ARTICLE_BLOCK.rule);
  const contentDOM = createElement('div', ARTICLE_BLOCK.content);
  const control = createControl(t('label.change-level'), '', () =>
    setAttribute(props, 'level', NEXT_LEVEL[level])
  );
  dom.append(control, contentDOM);

  return createView(dom, contentDOM, props.node, ({ attrs }) => {
    level = attrs.level;
    control.className = ARTICLE_BLOCK.ruleLevel[level];
    control.textContent = t(`label.${level}`);
  });
};

const createAgentView = ({ node }: NodeViewRendererProps, t: TFunction) => {
  const dom = createElement('div', ARTICLE_BLOCK.agents);
  const heading = createElement('div', ARTICLE_BLOCK.agentsHeading);
  heading.contentEditable = NOT_EDITABLE;
  heading.append(createIcon(AGENT_PATH, 15), t('label.for-agents'));
  const contentDOM = createElement('div', ARTICLE_BLOCK.content);
  dom.append(heading, contentDOM);

  return createView(dom, contentDOM, node, () => undefined);
};

const createCalloutView = (props: NodeViewRendererProps, t: TFunction) => {
  let isWarning = false;
  const dom = createElement('div', '');
  const contentDOM = createElement('div', ARTICLE_BLOCK.calloutContent);
  const control = createControl(
    t('label.switch-note-warning'),
    ARTICLE_BLOCK.calloutIcon,
    () =>
      setAttribute(
        props,
        'calloutType',
        isWarning ? CALLOUT_NOTE : CALLOUT_WARNING
      )
  );
  control.append(createIcon(NOTE_PATH, 19));
  dom.append(control, contentDOM);

  return createView(dom, contentDOM, props.node, ({ attrs }) => {
    isWarning = attrs.calloutType === CALLOUT_WARNING;
    dom.className = isWarning
      ? ARTICLE_BLOCK.calloutWarning
      : ARTICLE_BLOCK.calloutNote;
  });
};

const showToggle = (
  control: HTMLElement,
  content: HTMLElement,
  isOpen: boolean
) => {
  control.setAttribute('aria-expanded', String(isOpen));
  control.className = isOpen
    ? ARTICLE_BLOCK.toggleOpenIcon
    : ARTICLE_BLOCK.toggleIcon;
  content.className = isOpen
    ? ARTICLE_BLOCK.toggleContent
    : ARTICLE_BLOCK.toggleClosedContent;
};

const createToggleView = ({ node }: NodeViewRendererProps, t: TFunction) => {
  // One with nothing folded in it yet is open to be written in; the others wait for a reader.
  let isOpen = node.firstChild?.textContent === node.textContent;
  const dom = createElement('div', ARTICLE_BLOCK.toggle);
  const contentDOM = createElement('div', '');
  const control = createControl(t('label.open-or-close'), '', (button) => {
    isOpen = !isOpen;
    showToggle(button, contentDOM, isOpen);
  });
  control.append(createIcon(OPEN_PATH, 15));
  showToggle(control, contentDOM, isOpen);
  dom.append(control, contentDOM);

  return createView(dom, contentDOM, node, () => undefined);
};

const createCodeView = ({ node }: NodeViewRendererProps) => {
  const dom = createElement('div', ARTICLE_BLOCK.code);
  const language = createElement('div', ARTICLE_BLOCK.codeLanguage);
  language.contentEditable = NOT_EDITABLE;
  const contentDOM = createElement('div', ARTICLE_BLOCK.codeText);
  dom.append(language, contentDOM);

  return createView(dom, contentDOM, node, ({ attrs }) => {
    language.textContent = attrs.language ?? 'text';
  });
};

const createQueryView = (props: NodeViewRendererProps, t: TFunction) => {
  const dom = createElement('div', ARTICLE_FRAME.query);
  const row = createElement('div', ARTICLE_FRAME.queryRow);
  row.contentEditable = NOT_EDITABLE;
  const tag = createElement('span', ARTICLE_TAG.approved);
  tag.append(createIcon(CHECK_PATH, 13), t('label.verified-title'));
  const question = createElement('input', ARTICLE_FRAME.question);
  question.ariaLabel = t('label.question');
  question.placeholder = t('message.the-question-this-answers');
  question.addEventListener('beforeinput', (event) => {
    const { mode } = props.editor.view.dom.dataset;
    if (mode && mode !== 'editing') {
      event.preventDefault();
    }
  });
  question.addEventListener('input', () =>
    setAttribute(props, 'question', question.value)
  );
  row.append(tag, question);
  const contentDOM = createElement('div', ARTICLE_FRAME.sql);
  contentDOM.ariaLabel = t('label.sql-uppercase');
  dom.append(row, contentDOM);
  const view = createView(dom, contentDOM, props.node, ({ attrs }) => {
    if (question.value !== attrs.question) {
      question.value = attrs.question;
    }
    question.readOnly = !props.editor.isEditable;
  });

  // Keys pressed in the question are its own, not the article's.
  return { ...view, stopEvent: ({ target }: Event) => target === question };
};

/** The table of the shared editor with a frame of its own, and controls to make it bigger. */
const createTableView = (t: TFunction): NonNullable<TableOptions['View']> =>
  class ArticleTableView extends TableView {
    constructor(
      node: DocumentNode,
      cellMinWidth: number,
      view?: EditorView,
      attributes: Record<string, unknown> = {}
    ) {
      super(node, cellMinWidth, view, attributes);
      const frame = this.dom;
      const controls = createElement('div', ARTICLE_BLOCK.tableControls);
      controls.contentEditable = NOT_EDITABLE;
      const add = (label: string, command: typeof addRowAfter) => {
        const button = createControl(label, ARTICLE_BUTTON.quietSmall, () => {
          if (view) {
            command(selectLastCell(view, this.contentDOM), view.dispatch);
          }
        });
        button.append(createIcon(ADD_PATH, 15), label);
        controls.append(button);
      };
      add(t('label.row'), addRowAfter);
      add(t('label.column'), addColumnAfter);
      this.dom = createElement('div', ARTICLE_BLOCK.table);
      this.dom.append(frame, controls);
    }
  };

/** The blocks of the shared editor as the article page draws them; what they store is the same. */
export const getArticleBlocks = (t: TFunction) => [
  RuleBlock.extend({
    addNodeView: () => (props) => createRuleView(props, t),
  }),
  AgentNote.extend({
    addNodeView: () => (props) => createAgentView(props, t),
  }),
  ToggleBlock.extend({
    addNodeView: () => (props) => createToggleView(props, t),
  }),
  Callout.extend({
    addNodeView: () => (props) => createCalloutView(props, t),
  }),
  CodeBlock.extend({ addNodeView: () => createCodeView }),
  VerifiedQuery.extend({
    addNodeView: () => (props) => createQueryView(props, t),
  }),
  FileNode.extend({
    addNodeView: () => ReactNodeViewRenderer(ArticleFileView),
  }),
  Table.configure({ resizable: true, View: createTableView(t) }),
];
