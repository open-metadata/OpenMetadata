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
import type { Entry, FileEntry } from '@zip.js/zip.js';
import { ENTITY_NAME_REGEX } from '../../../constants/regex.constants';
import type { AISkillFile } from '../../../generated/entity/ai/aiSkill';

const MANIFEST = 'SKILL.md';
const MAX_FILES = 32;
const MAX_INSTRUCTION_LENGTH = 65536;
const MAX_CONTENT_LENGTH = 16384;
const MAX_FILE_BYTES = 65536;
const MAX_ARCHIVE_BYTES = 3 * 1024 * 1024;

export class SkillPackageError extends Error {
  constructor(
    readonly key: string,
    readonly values?: Record<string, string | number>
  ) {
    super(key);
  }
}

const invalidEntry = (path: string) =>
  new SkillPackageError('message.skill-package-entry', { path });
const invalidManifest = () =>
  new SkillPackageError('message.skill-package-manifest');

function fileKind(path: string): string {
  const directory = path.split('/')[0].toLowerCase();
  switch (directory) {
    case 'scripts':
    case 'script':
      return 'Script';
    case 'templates':
    case 'template':
      return 'Template';
    case 'data':
    case 'assets':
      return 'Data';
    default:
      return 'Reference';
  }
}

interface SkillMetadata {
  name?: string;
  displayName?: string;
  description?: string;
  license?: string;
  runtime?: string;
  trigger?: string;
  allowedTools?: string[];
}

const TEXT_LIMITS = {
  name: 256,
  displayName: Infinity,
  description: Infinity,
  license: 256,
  runtime: 256,
  trigger: 2048,
};

function readAllowedTools(value: unknown): string[] | undefined {
  if (value === undefined) {
    return undefined;
  }
  const tools: unknown =
    typeof value === 'string'
      ? value.match(/(?:[^\s,()]|\([^()]*\)|[()])+/g) ?? []
      : value;
  const validTool = (tool: unknown): tool is string =>
    typeof tool === 'string' &&
    !!tool.trim() &&
    tool.length <= 256 &&
    !/[\r\n]/.test(tool);
  if (!Array.isArray(tools) || tools.length > 128 || !tools.every(validTool)) {
    throw invalidManifest();
  }
  if (new Set(tools).size !== tools.length) {
    throw invalidManifest();
  }

  return tools;
}

function catalogMetadata(fields: Record<string, unknown>): SkillMetadata {
  const metadata: SkillMetadata = {
    allowedTools: readAllowedTools(
      fields['allowed-tools'] ?? fields.allowedTools
    ),
  };
  for (const key of Object.keys(TEXT_LIMITS) as (keyof typeof TEXT_LIMITS)[]) {
    const value = fields[key];
    if (value !== undefined) {
      if (typeof value !== 'string' || value.length > TEXT_LIMITS[key]) {
        throw invalidManifest();
      }
      metadata[key] = value;
    }
  }
  if (
    metadata.name !== undefined &&
    (!metadata.name.trim() || !ENTITY_NAME_REGEX.test(metadata.name))
  ) {
    throw invalidManifest();
  }

  return metadata;
}

async function readMetadata(instructions: string): Promise<SkillMetadata> {
  const manifest = instructions.replace(/^\uFEFF/, '');
  if (!/^---[ \t]*\r?\n/.test(manifest)) {
    return {};
  }
  const header = /^---[ \t]*\r?\n([\s\S]*?)^---[ \t]*\r?$/m.exec(manifest);
  if (!header) {
    throw invalidManifest();
  }
  const { FAILSAFE_SCHEMA, load } = await import('js-yaml');
  const yaml: unknown =
    load(header[1], {
      schema: FAILSAFE_SCHEMA,
      maxAliases: 0,
      maxDepth: 20,
    }) ?? {};
  if (typeof yaml !== 'object' || yaml === null || Array.isArray(yaml)) {
    throw invalidManifest();
  }

  return catalogMetadata(yaml as Record<string, unknown>);
}

function checkedEntryPath(entry: Entry) {
  const path = entry.directory
    ? entry.filename.replace(/\/$/, '')
    : entry.filename;
  const portablePath =
    /^(?:[a-zA-Z0-9_-][a-zA-Z0-9._-]*\/)*[a-zA-Z0-9_-][a-zA-Z0-9._-]*$/;
  if (path.length > 255 || !portablePath.test(path)) {
    throw invalidEntry(path);
  }
  const unsupported =
    entry.encrypted ||
    entry.symlink ||
    ![0, 8].includes(entry.compressionMethod);
  if (unsupported || (entry.directory && entry.uncompressedSize !== 0)) {
    throw invalidEntry(path);
  }

  return path;
}

type PackagePath = 'file' | 'directory' | 'parent';

function recordPath(entry: Entry, paths: Map<string, PackagePath>) {
  const original = checkedEntryPath(entry);
  if (original !== MANIFEST && /(?:^|\/)skill\.md$/i.test(original)) {
    throw invalidManifest();
  }
  const path = original.toLowerCase();
  const previous = paths.get(path);
  if (previous && !(entry.directory && previous === 'parent')) {
    throw invalidEntry(entry.filename);
  }
  paths.set(path, entry.directory ? 'directory' : 'file');
  for (
    let slash = path.indexOf('/');
    slash !== -1;
    slash = path.indexOf('/', slash + 1)
  ) {
    const parent = path.slice(0, slash);
    if (paths.get(parent) === 'file') {
      throw invalidEntry(entry.filename);
    }
    if (!paths.has(parent)) {
      paths.set(parent, 'parent');
    }
  }
}

async function readText(entry: FileEntry, signal?: AbortSignal) {
  const root = entry.filename === MANIFEST;
  const maxLength = root ? MAX_INSTRUCTION_LENGTH : MAX_CONTENT_LENGTH;
  const maxBytes = root ? MAX_INSTRUCTION_LENGTH * 4 : MAX_FILE_BYTES;
  // zip.js enforces this declared output size while inflating each entry.
  if (entry.uncompressedSize > maxBytes) {
    throw new SkillPackageError('message.file-size-exceeded', {
      size: maxBytes / 1024 + ' KiB',
    });
  }
  const { Uint8ArrayWriter } = await import(
    '@zip.js/zip.js/lib/zip-core-native.js'
  );
  const bytes = await entry.getData(new Uint8ArrayWriter(), { signal });
  if (bytes.length !== entry.uncompressedSize) {
    throw invalidEntry(entry.filename);
  }
  const invalidText = new SkillPackageError('message.skill-package-text', {
    path: entry.filename,
  });
  if (bytes.some((byte) => byte < 32 && ![9, 10, 13].includes(byte))) {
    throw invalidText;
  }
  let content: string;
  try {
    content = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(
      bytes
    );
  } catch {
    throw invalidText;
  }
  if (content.length > maxLength) {
    throw new SkillPackageError('message.entity-size-in-between', {
      entity: entry.filename,
      min: 0,
      max: maxLength,
    });
  }

  return content;
}

export async function readSkillPackage(file: File, signal?: AbortSignal) {
  if (!/\.(zip|skill)$/i.test(file.name)) {
    throw new SkillPackageError('message.invalid-file-format', {
      formats: '.zip, .skill',
    });
  }
  if (file.size > MAX_ARCHIVE_BYTES) {
    throw new SkillPackageError('message.file-size-exceeded', {
      size: '3 MiB',
    });
  }
  signal?.throwIfAborted();
  const { ZipReader, BlobReader } = await import(
    '@zip.js/zip.js/lib/zip-core-native.js'
  );
  const reader = new ZipReader(new BlobReader(file), {
    strictness: 'strict',
    checkSignature: true,
    checkOverlappingEntry: true,
    useWebWorkers: false,
  });
  const files: AISkillFile[] = [];
  const paths = new Map<string, PackagePath>();
  let instructions = '';
  let entries = 0;
  try {
    for await (const entry of reader.getEntriesGenerator()) {
      signal?.throwIfAborted();
      if (++entries > 256) {
        throw new SkillPackageError('message.invalid-file');
      }
      recordPath(entry, paths);
      if (entry.directory) {
        continue;
      }
      const path = entry.filename;
      if (path !== MANIFEST && files.length >= MAX_FILES) {
        throw new SkillPackageError('message.skill-package-file-count', {
          count: MAX_FILES,
        });
      }
      const content = await readText(entry, signal);
      if (path === MANIFEST) {
        instructions = content;
      } else {
        files.push({
          path,
          kind: fileKind(path),
          content,
          sizeBytes: entry.uncompressedSize,
        });
      }
    }
    if (!instructions.trim()) {
      throw invalidManifest();
    }
    try {
      return {
        instructions,
        files,
        metadata: await readMetadata(instructions),
      };
    } catch {
      throw invalidManifest();
    }
  } finally {
    await reader.close();
  }
}
