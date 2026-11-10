"""Share of outline bytes spent on element ids, and the median id length, over a directory of BPMN files.

Usage: python3 -I id_share.py <dir-with-.bpmn-files>
"""

import json
import statistics
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).parent))
import outline as prototype

ID_KEYS = {"id", "from", "to", "attachedTo"}


def id_values(node):
    if isinstance(node, dict):
        for key, value in node.items():
            if key in ID_KEYS and isinstance(value, str):
                yield value
            else:
                yield from id_values(value)
    elif isinstance(node, list):
        for value in node:
            yield from id_values(value)


def main():
    total = id_bytes = 0
    lengths = []
    for path in sorted(Path(sys.argv[1]).glob("*.bpmn")):
        out = prototype.outline(ET.fromstring(path.read_bytes()))
        total += len(json.dumps(out, separators=(",", ":")).encode())
        ids = list(id_values(out))
        id_bytes += sum(len(json.dumps(i)) for i in ids)
        lengths += [len(i) for i in ids]
    print(f"outline bytes={total} id bytes={id_bytes} share={id_bytes / total:.0%} medianIdLength={statistics.median(lengths)}")


if __name__ == "__main__":
    main()
