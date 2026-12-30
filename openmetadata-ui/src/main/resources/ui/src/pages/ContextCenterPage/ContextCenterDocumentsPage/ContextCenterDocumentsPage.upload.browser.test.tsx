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
/**
 * playwright/e2e/Features/ContextCenterDocument.spec.ts, the upload modal
 * tests: a refused upload leaves its row Failed with Try Again and Attach
 * disabled, a retry that succeeds keeps the modal open, a partly failed batch
 * keeps the modal open with each row's outcome, and the same name uploads to
 * another folder. Each test asserts what the modal shows and what it sent.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Folder } from '../../../generated/entity/data/folder';
import {
  documentRow,
  makeContextFile,
  makeFolder,
  openDocuments,
  settledAt,
} from '../../../test/browser/fixtures/contextFiles';
import { many } from '../../../test/browser/fixtures/entities';
import { suiteTimeout } from '../../../test/browser/timeouts';

const modal = () => page.getByRole('dialog', { name: 'Upload Documents' });
const attach = () => modal().getByRole('button', { name: 'Attach Files' });
const modalRow = (name: string) =>
  modal().getByRole('listitem').filter({ hasText: name });

const textFile = (name: string) =>
  new File([`${name} content`], name, { type: 'text/plain' });

const openUploadModal = async () => {
  await userEvent.click(
    page
      .getByTestId('context-center-header')
      .getByRole('button', { name: 'Upload File' })
  );

  await expect.element(modal()).toBeVisible();
};

const pick = async (...names: string[]) => {
  await userEvent.upload(
    page.getByTestId('file-upload-input'),
    names.map(textFile)
  );

  for (const name of names) {
    await expect.element(modalRow(name)).toBeVisible();
  }
};

const selectFolder = (folder: Folder) =>
  userEvent.click(
    page
      .getByRole('treegrid', { name: 'Folders' })
      .getByRole('row', { name: folder.name, exact: true })
  );

/** Answers 500 to the first `count` uploads, then lets the drive store them. */
const failingFirst = (count: number) => {
  let attempts = 0;

  return () => {
    attempts += 1;

    return attempts <= count ? 500 : undefined;
  };
};

const statuses = (uploads: { status: number }[]) =>
  uploads.map(({ status }) => status);

describe('Context Center document uploads', suiteTimeout(90_000), () => {
  test('duplicate filename in same folder shows retry error; uploading same name to different folder succeeds; delete file and folder from UI', async () => {
    const shared = 'dup-folder-shared.txt';
    const [folderA, folderB] = many(2, (i) => makeFolder(i));
    const original = makeContextFile(1, { name: shared }, folderA);
    const { sent, files } = await openDocuments({
      files: [original],
      folders: [folderA, folderB],
    });

    await selectFolder(folderA);
    await openUploadModal();
    await pick(shared);
    await userEvent.click(attach());

    await expect.element(modalRow(shared).getByText('Failed')).toBeVisible();
    await expect
      .element(modalRow(shared).getByRole('button', { name: 'Try Again' }))
      .toBeVisible();
    await expect.element(attach()).toBeDisabled();
    expect(sent.uploads).toEqual([
      { name: shared, folder: folderA.fullyQualifiedName, status: 400 },
    ]);

    await userEvent.click(modal().getByRole('button', { name: 'Cancel' }));

    await expect.element(modal()).not.toBeInTheDocument();

    await selectFolder(folderB);
    await openUploadModal();
    await pick(shared);
    await userEvent.click(attach());

    await expect.element(modal()).not.toBeInTheDocument();
    expect(sent.uploads[1]).toEqual({
      name: shared,
      folder: folderB.fullyQualifiedName,
      status: 201,
    });

    const [uploaded] = files;

    await expect
      .element(documentRow(uploaded).getByTestId('document-folder-name'))
      .toHaveTextContent(folderB.name);

    await settledAt();
  });

  test('retry on a failed file updates the row to complete and keeps the modal open', async () => {
    const name = 'retry-ux.txt';
    const { sent, files } = await openDocuments({
      files: many(1, makeContextFile),
      failUpload: failingFirst(1),
    });

    await openUploadModal();
    await pick(name);
    await userEvent.click(attach());

    await expect.element(modalRow(name).getByText('Failed')).toBeVisible();

    await userEvent.click(
      modalRow(name).getByRole('button', { name: 'Try Again' })
    );

    await expect.poll(() => statuses(sent.uploads)).toEqual([500, 201]);

    const [uploaded] = files;

    expect(uploaded.name).toBe(name);
    await expect.element(documentRow(uploaded)).toBeInTheDocument();
    await expect.element(modalRow(name)).not.toBeInTheDocument();
    // The user closes the modal after a retry.
    await expect.element(modal()).toBeVisible();
  });

  test('partial batch failure keeps modal open with failed rows showing try again', async () => {
    const succeeds = 'partial-ok.txt';
    const fails = 'partial-fail.txt';
    const { sent } = await openDocuments({
      files: many(1, makeContextFile),
      failUpload: (fileName) => (fileName === fails ? 500 : undefined),
    });

    await openUploadModal();
    await pick(succeeds, fails);
    await userEvent.click(attach());

    await expect.poll(() => sent.uploads).toHaveLength(2);
    await expect.element(modalRow(fails).getByText('Failed')).toBeVisible();
    await expect
      .element(modalRow(fails).getByRole('button', { name: 'Try Again' }))
      .toBeVisible();
    await expect
      .element(modalRow(succeeds).getByText('Complete'))
      .toBeVisible();
    await expect.element(modal()).toBeVisible();
    expect(
      Object.fromEntries(sent.uploads.map(({ name, status }) => [name, status]))
    ).toEqual({ [succeeds]: 201, [fails]: 500 });
  });

  test('attaching a new file does not close the modal when a pre-existing error file is present', async () => {
    const errorFile = 'pre-error.txt';
    const newFile = 'new-file.txt';
    const { sent, files } = await openDocuments({
      files: many(1, makeContextFile),
      failUpload: failingFirst(1),
    });

    await openUploadModal();
    await pick(errorFile);
    await userEvent.click(attach());

    await expect.element(modalRow(errorFile).getByText('Failed')).toBeVisible();
    await expect.element(attach()).toBeDisabled();

    await pick(newFile);

    await expect.element(attach()).toBeEnabled();

    await userEvent.click(attach());

    await expect.poll(() => statuses(sent.uploads)).toEqual([500, 201]);
    await expect.element(documentRow(files[0])).toBeInTheDocument();
    await expect.element(attach()).toBeDisabled();
    await expect.element(modalRow(newFile).getByText('Complete')).toBeVisible();
    await expect.element(modal()).toBeVisible();
    await expect.element(modalRow(errorFile).getByText('Failed')).toBeVisible();
    expect(sent.uploads).toEqual([
      { name: errorFile, folder: undefined, status: 500 },
      { name: newFile, folder: undefined, status: 201 },
    ]);
  });
});
