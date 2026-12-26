#  Copyright 2025 OpenMetadata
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
The bounded memory behind "one warning per problem per run". A leaf module: every module of the package can import it.
"""

# The per-run sets that keep one warning per problem object stop growing at this many keys
# (ADR:2026-12-19-iris-warning-dedup-sets-are-capped-at-1000-keys).
REPORT_CAP = 1000


def first_report(seen: set, key) -> bool:
    """
    Whether a warning for `key` is to be recorded now. Keys are remembered up to REPORT_CAP; past it a key is not
    stored, so a repeat may be reported again, but no warning is lost and the set stays bounded.
    """
    if key in seen:
        return False
    if len(seen) < REPORT_CAP:
        seen.add(key)
    return True
