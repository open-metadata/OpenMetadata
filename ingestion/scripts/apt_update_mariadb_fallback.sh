#!/usr/bin/env bash
#  Copyright 2026 Collate
#  Licensed under the Apache License, Version 2.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  http://www.apache.org/licenses/LICENSE-2.0
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.

# Runs `apt-get update`, pointing the Airflow base's MariaDB apt source at each MariaDB mirror in
# turn until one works. Both mirrors fail on their own: archive.mariadb.org redirects to mirrors
# that send https to http, which apt refuses, and dlm.mariadb.com's CDN has served cached redirects
# to signed storage URLs that had expired (400 ExpiredToken). The source is rewritten in place, so a
# later `apt-get install` uses the mirror that worked. A mirror counts as working only when its
# package index was downloaded: apt-get update exits 0 when a fetch fails for a DNS error or a
# timeout, and only warns. MARIADB_MIRRORS (space separated, {ver} for the MariaDB series)
# overrides the list, for testing.
set -uo pipefail

list=/etc/apt/sources.list.d/mariadb.list
if [ ! -f "$list" ]; then
  exec apt-get -qq update
fi

ver=$(grep -oE '[0-9]+\.[0-9]+/repo/debian' "$list" | head -1 | cut -d/ -f1)
mirrors=(
  "https://dlm.mariadb.com/repo/mariadb-server/${ver}/repo/debian"
  "https://archive.mariadb.org/mariadb-${ver}/repo/debian"
)
if [ -n "${MARIADB_MIRRORS:-}" ]; then
  read -r -a mirrors <<< "${MARIADB_MIRRORS//\{ver\}/$ver}"
fi

for mirror in "${mirrors[@]}"; do
  sed -i -E "s#https?://[^ ]+/repo/debian/?#${mirror}#" "$list"
  index_prefix=$(echo "${mirror#*://}" | tr '/' '_')
  if apt-get -qq update && compgen -G "/var/lib/apt/lists/${index_prefix}_dists_*_Packages*" > /dev/null; then
    echo "apt-get update succeeded with MariaDB mirror ${mirror}"
    exit 0
  fi
  echo "apt-get update failed with MariaDB mirror ${mirror}" >&2
done
echo "apt-get update failed with every MariaDB mirror: ${mirrors[*]}" >&2
exit 1
