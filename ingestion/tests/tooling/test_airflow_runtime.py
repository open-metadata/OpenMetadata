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


"""Verify ownership against a composed uv resolution."""

import pytest
from scripts.airflow_runtime import Pin, check_resolution

APPROVED = "a" * 64
UNAPPROVED = "b" * 64


def selection(version="1.0", digest=APPROVED):
    return [{"name": "library", "version": version, "wheels": [{"hashes": {"sha256": digest}}]}]


def test_sdk_pin_wins_over_airflow_pin():
    sdk = {"library": Pin("1.0", {APPROVED})}
    airflow = {"library": Pin("2.0", {UNAPPROVED})}

    assert check_resolution(selection(), sdk, airflow) == {}


@pytest.mark.parametrize(
    ("approved", "resolved", "error"),
    [
        ({}, selection(), "missing pin"),
        ({"library": Pin("2.0", {APPROVED})}, selection(), "pinned to 2.0"),
        ({"library": Pin("1.0", {APPROVED})}, selection(digest=UNAPPROVED), "unapproved archive hash"),
        ({"library": Pin("1.0", {APPROVED})}, [{"name": "library", "version": "1.0"}], "unapproved archive hash"),
        (
            {"library": Pin("1.0", {APPROVED})},
            [{**selection()[0], "sdist": {"url": "https://example.com/library-1.0.tar.gz"}}],
            "unapproved archive hash",
        ),
    ],
)
def test_invalid_resolution_fails(approved, resolved, error):
    with pytest.raises(ValueError, match=error):
        check_resolution(resolved, {}, approved)
