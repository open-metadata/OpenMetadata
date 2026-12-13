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

import {
  Headphones01,
  Image01,
  TextEditorAttachment,
  VideoRecorder,
} from '@openmetadata/ui-core-components/icons';
import { FileType } from '../components/BlockEditor/BlockEditor.interface';

export const getAcceptedFileTypes = (fileType: FileType) => {
  switch (fileType) {
    case FileType.IMAGE:
      return 'image/*';
    case FileType.VIDEO:
      return 'video/*';
    case FileType.AUDIO:
      return 'audio/*';
    case FileType.FILE:
    default:
      return '*/*';
  }
};

/**
 * Get the file type from the mime type
 * @param mimeType The mime type
 * @returns The file type
 */
export const getFileTypeFromMimeType = (mimeType: string) => {
  if (mimeType.startsWith(FileType.IMAGE)) {
    return FileType.IMAGE;
  }

  if (mimeType.startsWith(FileType.VIDEO)) {
    return FileType.VIDEO;
  }

  if (mimeType.startsWith(FileType.AUDIO)) {
    return FileType.AUDIO;
  }

  return FileType.FILE;
};

export const getFileIcon = (fileType: FileType) => {
  switch (fileType) {
    case FileType.IMAGE:
      return Image01;
    case FileType.VIDEO:
      return VideoRecorder;
    case FileType.AUDIO:
      return Headphones01;
    default:
      return TextEditorAttachment;
  }
};
