#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""
With an explicit base path, LocalReader serves paths taken from the files it reads
(LookML `include`s in a cloned repo, entries in an extracted PowerBI file). Those
must not reach outside the base path through an absolute path, `..` or a symlink.
Without one, it reads the absolute paths a user configured (dbt, datalake).
"""

import pytest

from metadata.readers.file.base import ReadException
from metadata.readers.file.local import LocalReader


@pytest.fixture(name="repo")
def repo_fixture(tmp_path):
    repo = tmp_path / "repo"
    (repo / "views").mkdir(parents=True)
    (repo / "views" / "orders.view.lkml").write_text("view: orders {}")
    (tmp_path / "secret.view.lkml").write_text("outside")
    return repo


def test_reads_a_file_inside_the_base_path(repo):
    assert LocalReader(repo).read("views/orders.view.lkml") == "view: orders {}"


def test_accepts_a_string_base_path(repo):
    assert LocalReader(str(repo)).read("views/orders.view.lkml") == "view: orders {}"


@pytest.mark.parametrize("escape", ["../secret.view.lkml", "views/../../secret.view.lkml"])
def test_rejects_relative_traversal(repo, escape):
    with pytest.raises(ReadException):
        LocalReader(repo).read(escape)


def test_rejects_absolute_path_outside_base(repo, tmp_path):
    with pytest.raises(ReadException):
        LocalReader(repo).read(str(tmp_path / "secret.view.lkml"))


def test_rejects_symlink_pointing_outside_base(repo, tmp_path):
    (repo / "views" / "link.view.lkml").symlink_to(tmp_path / "secret.view.lkml")

    with pytest.raises(ReadException):
        LocalReader(repo).read("views/link.view.lkml")


def test_without_base_path_reads_configured_absolute_paths(tmp_path):
    (tmp_path / "manifest.json").write_text("outside")

    assert LocalReader().read(str(tmp_path / "manifest.json")) == "outside"
