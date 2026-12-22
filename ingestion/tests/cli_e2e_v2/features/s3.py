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
"""S3 cleanup shared by the AWS suites."""

from __future__ import annotations

from typing import Any


def delete_keys(s3: Any, bucket: str, keys: list[str]) -> None:
    """Delete `keys`; raise if S3 reports any key it did not delete.

    `delete_objects` reports per-key failures in `Errors` instead of raising, so ignoring the response
    would let cleanup look successful while leaving test files behind.
    """
    if not keys:
        return
    response = s3.delete_objects(Bucket=bucket, Delete={"Objects": [{"Key": key} for key in keys], "Quiet": True})
    failed = [f"{error.get('Key')} ({error.get('Code')})" for error in response.get("Errors", [])]
    if failed:
        raise RuntimeError(f"S3 did not delete {len(failed)} object(s) in {bucket}: {', '.join(failed)}")
