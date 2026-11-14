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

import { DragEvent, ReactNode, useState } from 'react';

interface FileDropTargetProps {
  children: ReactNode;
  className?: string;
  /** without it the area takes no drops */
  onDropFile?: (file: File) => void;
}

const FileDropTarget = ({
  children,
  className,
  onDropFile,
}: FileDropTargetProps) => {
  const [isOver, setIsOver] = useState(false);
  const handleDrop = (event: DragEvent) => {
    const file = event.dataTransfer.files.item(0);
    event.preventDefault();
    setIsOver(false);
    if (file) {
      onDropFile?.(file);
    }
  };

  return onDropFile ? (
    <div
      className={`${className ?? ''} ${
        isOver
          ? 'tw:outline-2 tw:-outline-offset-2 tw:outline-dashed tw:outline-utility-brand-400'
          : ''
      }`}
      role="presentation"
      onDragLeave={() => setIsOver(false)}
      onDragOver={(event) => {
        event.preventDefault();
        setIsOver(event.dataTransfer.types.includes('Files'));
      }}
      onDrop={handleDrop}
      onDropCapture={() => setIsOver(false)}>
      {children}
    </div>
  ) : (
    <div className={className}>{children}</div>
  );
};

export default FileDropTarget;
