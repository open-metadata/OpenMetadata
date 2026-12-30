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

import { Typography } from '@openmetadata/ui-core-components';
import { TFunction } from 'i18next';
import * as pdfjsLib from 'pdfjs-dist';
import PdfWorker from 'pdfjs-dist/build/pdf.worker.min.mjs?url';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { MAX_PDF_CANVAS_DIMENSION } from './FilePreviewer.constants';
import { PreviewRendererProps } from './FilePreviewer.types';

pdfjsLib.GlobalWorkerOptions.workerSrc = PdfWorker;

const MAX_PDF_PREVIEW_PAGES = 50;

const isRenderingCancelledError = (error: unknown): boolean =>
  error instanceof pdfjsLib.RenderingCancelledException;

/** CSS pixels for each point of the page. */
const PAGE_SCALE = 1.3;
/** Beyond this a sharper screen shows no difference, and a page only takes more memory. */
const MAX_PIXEL_RATIO = 2;

/** An empty canvas as big as the page will be. It gets narrower with the space there is. */
const createPageCanvas = (
  page: pdfjsLib.PDFPageProxy,
  compact?: boolean
): HTMLCanvasElement => {
  const { width, height } = page.getViewport({ scale: PAGE_SCALE });
  const canvas = document.createElement('canvas');
  canvas.className = compact
    ? 'tw:mx-auto tw:max-w-full tw:h-auto'
    : 'tw:mx-auto tw:mb-4 tw:block tw:h-auto tw:max-w-full tw:shadow-xs';
  canvas.style.width = `${width}px`;
  canvas.style.aspectRatio = `${width} / ${height}`;

  return canvas;
};

const drawPage = async (
  page: pdfjsLib.PDFPageProxy,
  canvas: HTMLCanvasElement
): Promise<void> => {
  const pixelRatio = Math.min(window.devicePixelRatio || 1, MAX_PIXEL_RATIO);
  const rawViewport = page.getViewport({ scale: PAGE_SCALE * pixelRatio });
  const maxDim = Math.max(rawViewport.width, rawViewport.height);
  const clampScale =
    maxDim > MAX_PDF_CANVAS_DIMENSION ? MAX_PDF_CANVAS_DIMENSION / maxDim : 1;
  const viewport =
    clampScale < 1
      ? page.getViewport({ scale: PAGE_SCALE * pixelRatio * clampScale })
      : rawViewport;
  canvas.width = viewport.width;
  canvas.height = viewport.height;
  const canvasContext = canvas.getContext('2d');
  if (canvasContext) {
    await page.render({ canvasContext, viewport }).promise;
  }
};

// Full view caps the render at MAX pages and notes the truncation; the compact
// miniature only ever shows the first page, so it needs no notice.
const maybeAppendPageLimitNotice = (
  doc: pdfjsLib.PDFDocumentProxy,
  container: HTMLDivElement,
  compact: boolean | undefined,
  t: TFunction
): void => {
  if (compact || doc.numPages <= MAX_PDF_PREVIEW_PAGES) {
    return;
  }
  const notice = document.createElement('div');
  notice.className = 'tw:text-center tw:text-sm tw:text-secondary tw:p-4';
  notice.textContent = t('message.file-preview-pdf-page-limit', {
    count: MAX_PDF_PREVIEW_PAGES,
  });
  container.appendChild(notice);
};

const PdfRenderer = ({ compact, content }: PreviewRendererProps) => {
  const containerRef = useRef<HTMLDivElement>(null);
  const { t } = useTranslation();
  const [hasError, setHasError] = useState(false);

  useEffect(() => {
    let cancelled = false;
    let destroyed = false;
    let doc: pdfjsLib.PDFDocumentProxy | undefined;
    let observer: IntersectionObserver | undefined;
    const container = containerRef.current;

    // Guards against destroying twice: cleanup may run before `doc` exists
    // (document still loading), in which case it is a no-op here and the
    // in-flight `renderPdf` call destroys it once loading finishes instead.
    const destroyDoc = () => {
      if (destroyed || !doc) {
        return;
      }
      destroyed = true;
      doc.destroy();
    };

    const showError = (error: unknown) => {
      // A cancellation (unmount mid-render, or pdf.js aborting `page.render`
      // when `doc.destroy()` runs concurrently) is expected teardown, not a
      // failure — surface only genuine parse/render errors.
      if (!cancelled && !isRenderingCancelledError(error)) {
        setHasError(true);
      }
    };

    const renderPdf = async () => {
      const data = await content.arrayBuffer();
      // isEvalSupported: false and disableAutoFetch: true are load-bearing —
      // untrusted PDFs must not execute embedded JS or fetch external resources.
      doc = await pdfjsLib.getDocument({
        data,
        disableAutoFetch: true,
        isEvalSupported: false,
      }).promise;
      if (cancelled) {
        // The consumer navigated away/unmounted while the document was still
        // loading — nothing destroyed it yet, so do it now to free the worker.
        destroyDoc();

        return;
      }
      if (!container) {
        return;
      }
      container.replaceChildren();
      const pages = new Map<Element, pdfjsLib.PDFPageProxy>();
      const draw = (canvas: Element | null) => {
        const page = canvas && pages.get(canvas);
        if (page) {
          pages.delete(canvas);
          drawPage(page, canvas as HTMLCanvasElement).catch(showError);
        }
      };
      // Pages are drawn as they are reached: fifty sharp ones at once take too much memory.
      observer = new IntersectionObserver((entries) =>
        entries
          .filter(({ isIntersecting }) => isIntersecting)
          .forEach(({ target }) => {
            draw(target);
            draw(target.nextElementSibling);
          })
      );
      const pagesToRender = compact
        ? 1
        : Math.min(doc.numPages, MAX_PDF_PREVIEW_PAGES);
      for (let pageNo = 1; pageNo <= pagesToRender; pageNo++) {
        const page = await doc.getPage(pageNo);
        if (cancelled || !container) {
          return;
        }
        const canvas = createPageCanvas(page, compact);
        pages.set(canvas, page);
        container.appendChild(canvas);
        observer.observe(canvas);
      }
      maybeAppendPageLimitNotice(doc, container, compact, t);
    };

    renderPdf().catch(showError);

    return () => {
      cancelled = true;
      observer?.disconnect();
      destroyDoc();
    };
  }, [compact, content, t]);

  if (hasError) {
    return (
      <div data-testid="pdf-preview-error">
        <Typography className="tw:p-8 tw:text-center" color="secondary">
          {t('message.file-preview-render-failed')}
        </Typography>
      </div>
    );
  }

  return <div className={compact ? '' : 'tw:p-4'} ref={containerRef} />;
};

export default PdfRenderer;
