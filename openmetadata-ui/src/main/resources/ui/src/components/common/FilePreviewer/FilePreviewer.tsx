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

import { lazy, useEffect, useState } from 'react';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import CsvRenderer from './CsvRenderer';
import { SVG_MIME } from './FilePreviewer.constants';
import { FilePreviewerProps, PreviewRendererId } from './FilePreviewer.types';
import { isSvgFile, resolveRenderer } from './FilePreviewer.utils';
import { sanitizeSvg } from './htmlDocument.utils';
import ImageRenderer from './ImageRenderer';
import TextRenderer from './TextRenderer';
import UnsupportedRenderer from './UnsupportedRenderer';

const MarkdownRenderer = withSuspenseFallback(
  lazy(() => import('./MarkdownRenderer'))
);
const PdfRenderer = withSuspenseFallback(lazy(() => import('./PdfRenderer')));
const WordRenderer = withSuspenseFallback(lazy(() => import('./WordRenderer')));

const RENDERERS = {
  [PreviewRendererId.Markdown]: MarkdownRenderer,
  [PreviewRendererId.Text]: TextRenderer,
  [PreviewRendererId.Csv]: CsvRenderer,
  [PreviewRendererId.Pdf]: PdfRenderer,
  [PreviewRendererId.Image]: ImageRenderer,
  [PreviewRendererId.Word]: WordRenderer,
  [PreviewRendererId.Unsupported]: UnsupportedRenderer,
};

const SAFE_RASTER_IMAGE_MIMES = new Set([
  'image/avif',
  'image/bmp',
  'image/gif',
  'image/jpeg',
  'image/png',
  'image/webp',
  'image/x-icon',
]);

const FilePreviewer = ({
  content,
  compact,
  fileExtension,
  fileId,
  fileName,
  fileType,
  mimeType,
}: FilePreviewerProps) => {
  // Create and revoke the object URL in one effect so each mount owns the URL
  // it revokes. A useMemo + separate-cleanup split breaks under React
  // StrictMode's mount→cleanup→remount (the cleanup revokes the URL the
  // remount still points at, leaving a broken blob src).
  const [objectUrl, setObjectUrl] = useState('');

  const rendererId = resolveRenderer({
    fileExtension,
    fileName,
    fileType,
    mimeType,
  });
  const isSvgImage =
    rendererId === PreviewRendererId.Image &&
    isSvgFile({ fileExtension, fileName, mimeType });

  useEffect(() => {
    let active = true;
    let url = '';

    const createSafeUrl = async () => {
      let safeBlob: Blob;
      if (isSvgImage) {
        const sanitized = sanitizeSvg(await content.text());
        safeBlob = new Blob([sanitized], { type: SVG_MIME });
      } else if (
        rendererId === PreviewRendererId.Image &&
        SAFE_RASTER_IMAGE_MIMES.has(content.type.toLowerCase())
      ) {
        safeBlob = content;
      } else {
        // Force a non-executable MIME type so opening a download blob: URL in a new
        // tab can never execute HTML/SVG/XML on the application's origin.
        safeBlob = new Blob([content], { type: 'application/octet-stream' });
      }

      if (!active) {
        return;
      }
      url = URL.createObjectURL(safeBlob);
      setObjectUrl(url);
    };

    createSafeUrl().catch(() => {
      if (active) {
        setObjectUrl('');
      }
    });

    return () => {
      active = false;
      if (url) {
        URL.revokeObjectURL(url);
      }
    };
  }, [content, isSvgImage, rendererId]);

  const Renderer = RENDERERS[rendererId];

  if (!objectUrl) {
    return null;
  }

  return (
    <Renderer
      compact={compact}
      content={content}
      fileId={fileId}
      fileName={fileName}
      objectUrl={objectUrl}
    />
  );
};

export default FilePreviewer;
