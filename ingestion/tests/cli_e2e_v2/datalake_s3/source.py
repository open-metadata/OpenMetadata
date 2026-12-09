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
"""Owned S3 prefixes in the configured test bucket.

The bucket is shared, so each test owns one fresh prefix (`cli-e2e-v2/<uuid>/`) and the workflow
is scoped to it through the connection's `prefix`. Cleanup deletes exactly the objects listed
under that prefix, on success and on failure; nothing else in the bucket is read or changed.
"""

from __future__ import annotations

import logging
import re
import uuid
from contextlib import ExitStack, contextmanager
from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Any

import boto3

from ..server import Env
from .baseline import build_files

if TYPE_CHECKING:
    from collections.abc import Iterator

logger = logging.getLogger(__name__)

BUCKET_ENV = "E2E_DATALAKE_S3_BUCKET"
REGION_ENV = "E2E_DATALAKE_S3_REGION"
ROOT = "cli-e2e-v2/"
_OWNED_PREFIX = re.compile(r"^cli-e2e-v2/[0-9a-f]{32}/$")


@dataclass(frozen=True)
class DatalakeBucket:
    name: str
    region: str
    s3: Any = field(repr=False)


@contextmanager
def datalake_bucket() -> Iterator[DatalakeBucket]:
    """Open an S3 client for the test bucket and prove it is reachable."""
    region = Env(REGION_ENV).get()
    name = Env(BUCKET_ENV).get()
    # Credentials come from the default AWS chain, exactly as the CLI's securityConfig resolves them.
    s3 = boto3.Session(region_name=region).client("s3")
    s3.head_bucket(Bucket=name)
    logger.info("Datalake S3 E2E bucket ready; region=%s", region)
    yield DatalakeBucket(name, region, s3)


def _require_owned(prefix: str) -> str:
    if not _OWNED_PREFIX.match(prefix):
        raise ValueError(f"{prefix!r} is not a suite-owned prefix")
    return prefix


def _delete_prefix(bucket: DatalakeBucket, prefix: str) -> None:
    _require_owned(prefix)
    for page in bucket.s3.get_paginator("list_objects_v2").paginate(Bucket=bucket.name, Prefix=prefix):
        keys = [{"Key": item["Key"]} for item in page.get("Contents", [])]
        if keys:
            bucket.s3.delete_objects(Bucket=bucket.name, Delete={"Objects": keys, "Quiet": True})


@dataclass
class DatalakeSource:
    bucket: DatalakeBucket
    prefix: str
    _closed: bool = field(default=False, init=False, repr=False)

    def require_active(self) -> None:
        if self._closed:
            raise ValueError("Datalake source has already been closed")

    def key(self, name: str) -> str:
        """The object key, which is also the table name OpenMetadata files the object under."""
        if not name or name.startswith("/"):
            raise ValueError(f"Invalid relative key {name!r}")
        return f"{_require_owned(self.prefix)}{name}"

    def put(self, name: str, body: bytes) -> None:
        self.require_active()
        self.bucket.s3.put_object(Bucket=self.bucket.name, Key=self.key(name), Body=body)

    def delete(self, name: str) -> None:
        self.require_active()
        self.bucket.s3.delete_object(Bucket=self.bucket.name, Key=self.key(name))


@contextmanager
def fresh_datalake_source(bucket: DatalakeBucket) -> Iterator[DatalakeSource]:
    """Upload the baseline files under a fresh prefix; remove the prefix on success and on failure."""
    source = DatalakeSource(bucket, f"{ROOT}{uuid.uuid4().hex}/")
    try:
        with ExitStack() as cleanup:
            cleanup.callback(_delete_prefix, bucket, source.prefix)
            for name, body in build_files().items():
                source.put(name, body)
            logger.info("Owned Datalake prefix=%s", source.prefix)
            yield source
    finally:
        source._closed = True
