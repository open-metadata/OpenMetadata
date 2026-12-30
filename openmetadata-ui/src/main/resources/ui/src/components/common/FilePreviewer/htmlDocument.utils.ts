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

import DOMPurify from 'dompurify';
import { Marked } from 'marked';

const FRONT_MATTER = /^---\r?\n([\s\S]*?)\r?\n---(?:\r?\n|$)/;
const SAFE_LINK_SCHEME = /^(?:https?:|mailto:|#|\.\.?\/|\/[^/\\])/i;
const HAS_SCHEME = /^[a-z][a-z0-9+.-]*:/i;
const SAFE_IMAGE_SRC =
  /^(?:https?:\/\/|data:image\/(?:png|jpe?g|gif|webp);base64,[a-z0-9+/=\s]+$)/i;

const fileMarkdown = new Marked({ gfm: true });

const TEXT_TAGS = [
  ...['h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'p', 'br', 'hr', 'div', 'span', 'a'],
  ...['b', 'strong', 'i', 'em', 'u', 's', 'del', 'ins', 'mark', 'small', 'sub'],
  ...['sup', 'code', 'pre', 'kbd', 'blockquote', 'details', 'summary', 'img'],
  ...['ul', 'ol', 'li', 'dl', 'dt', 'dd', 'input', 'table', 'caption', 'col'],
  ...['colgroup', 'thead', 'tbody', 'tfoot', 'tr', 'th', 'td'],
];
const TEXT_ATTRIBUTES = [
  ...['href', 'src', 'alt', 'title', 'align', 'width', 'height', 'start'],
  ...['colspan', 'rowspan', 'open', 'type', 'checked', 'disabled'],
  ...['target', 'rel', 'referrerpolicy'],
];

const isSafeLinkHref = (href: string): boolean => {
  const trimmed = href.trim();
  if (!trimmed || /^[/\\]{2}/.test(trimmed) || trimmed.startsWith('\\')) {
    return false;
  }
  if (SAFE_LINK_SCHEME.test(trimmed)) {
    return true;
  }

  return !HAS_SCHEME.test(trimmed);
};

/**
 * What a file may show: text, tables and pictures. Anyone may upload one, so it gets no way to
 * style or cover the app, or to ask for input. Not `getSanitizeContent`, which puts entity links
 * back as they were written.
 */
const toSafeHtml = (html: string): string =>
  DOMPurify.sanitize(html, {
    ALLOWED_TAGS: TEXT_TAGS,
    ALLOWED_ATTR: TEXT_ATTRIBUTES,
    ALLOW_DATA_ATTR: false,
    ALLOW_UNKNOWN_PROTOCOLS: false,
  });

/** Safe to show, with links that leave the page someone is reading the file on open. */
export const toDocumentHtml = (html: string): string => {
  const { body } = new DOMParser().parseFromString(
    toSafeHtml(html),
    'text/html'
  );
  // Only read-only boxes of a checklist.
  body.querySelectorAll('input').forEach((input) => {
    if (input.getAttribute('type') !== 'checkbox') {
      input.remove();
    } else {
      input.setAttribute('disabled', '');
    }
  });
  body.querySelectorAll('a').forEach((link) => {
    const href = link.getAttribute('href');
    if (!href || !isSafeLinkHref(href)) {
      link.removeAttribute('href');
      link.removeAttribute('target');
      link.removeAttribute('rel');
    } else {
      link.setAttribute('target', '_blank');
      link.setAttribute('rel', 'noopener noreferrer');
    }
  });
  // Block same-origin credentialed requests (e.g. /api/...) and SVG data URIs in <img>.
  body.querySelectorAll('img').forEach((img) => {
    const src = img.getAttribute('src')?.trim() ?? '';
    if (!SAFE_IMAGE_SRC.test(src)) {
      img.removeAttribute('src');
    } else {
      img.setAttribute('referrerpolicy', 'no-referrer');
    }
  });

  return toSafeHtml(body.innerHTML);
};

/**
 * Strips scripts, event handlers, foreignObject and external references from an SVG so that even
 * if a user opens its blob URL in a new tab on the app's origin, it cannot execute code or
 * trigger network requests.
 */
export const sanitizeSvg = (svg: string): string => {
  const clean = DOMPurify.sanitize(svg, {
    USE_PROFILES: { svg: true, svgFilters: true },
    FORBID_TAGS: ['script', 'foreignObject', 'iframe', 'object', 'embed'],
    ALLOW_DATA_ATTR: false,
    ALLOW_UNKNOWN_PROTOCOLS: false,
  });
  const doc = new DOMParser().parseFromString(clean, 'image/svg+xml');
  if (doc.querySelector('parsererror')) {
    return '';
  }
  // Keep internal #fragment references (e.g. gradients, clipPaths); drop external or unsafe URIs.
  doc.querySelectorAll('[href], [src]').forEach((element) => {
    for (const attr of ['href', 'xlink:href', 'src']) {
      const value = element.getAttribute(attr)?.trim();
      if (value && !value.startsWith('#')) {
        element.removeAttribute(attr);
      }
    }
  });
  doc.querySelectorAll('*').forEach((element) => {
    const xlinkHref = element.getAttributeNS(
      'http://www.w3.org/1999/xlink',
      'href'
    );
    if (xlinkHref && !xlinkHref.trim().startsWith('#')) {
      element.removeAttributeNS('http://www.w3.org/1999/xlink', 'href');
    }
  });

  return new XMLSerializer().serializeToString(doc.documentElement);
};

/**
 * A Markdown file as HTML. It is read as GitHub reads it, unlike a description, where line breaks
 * and underscores mean something else. What a file says about itself at its start stays as written.
 */
export const readMarkdownFile = (text: string): string =>
  toDocumentHtml(
    fileMarkdown.parse(
      text.replace(
        FRONT_MATTER,
        (_match, values: string) => `\`\`\`yaml\n${values}\n\`\`\`\n\n`
      ),
      { async: false }
    ) as string
  );
