# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Order-preserving parallel mapping for metadata table extraction.

Pin ``topology_runner.py:224`` (``_multithread_process_node``) splits
one topology node's entities into ``threads`` chunks and processes
each chunk in a thread pool; ``common_db_source.py:153`` feeds it from
``source_config.threads`` (default 1). The product equivalent is the
per-table extraction inside a connector's ``produce()``: list columns,
DDL, JSON schemas, owners and constraints for one table.

``map_ordered`` runs that per-table step with
``ThreadPoolExecutor.map`` when ``workers > 1`` and falls back to a
plain sequential loop otherwise, so the default ``threads=1`` run is
bit-for-bit the old behavior. Results always come back in input
order, which keeps the yielded record stream deterministic.
"""

from __future__ import annotations

from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
from typing import TypeVar

T = TypeVar("T")
R = TypeVar("R")


def map_ordered(
    items: list[T], func: Callable[[T], R], *, workers: int
) -> list[R]:
    """Apply ``func`` to ``items`` in input order.

    Sequential for ``workers <= 1`` (the pin default of one thread);
    otherwise a thread pool of ``workers``. Callers must make ``func``
    thread-safe: it may only touch the one item's data plus
    read-only shared state and explicitly synchronized stores.
    """
    if workers <= 1:
        return [func(item) for item in items]
    with ThreadPoolExecutor(max_workers=workers) as pool:
        return list(pool.map(func, items))
