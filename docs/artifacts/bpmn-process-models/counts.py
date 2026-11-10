"""Per-file structure counts for a directory of BPMN files.

Usage: python3 -I counts.py <dir-with-.bpmn-files>
Prints the declared encoding, the element count and nesting depth, the share of raw bytes inside
extensionElements, the longest documentation, and the file's length once escaped as a JSON string,
which is how an MCP response carries XML.
"""

import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

BPMN = "{http://www.omg.org/spec/BPMN/20100524/MODEL}"
DECLARATION = re.compile(rb"""^<\?xml[^>]*encoding=["']([^"']+)["']""")
EXTENSION_OPEN = re.compile(rb"<(?:[\w.-]+:)?extensionElements\b")
EXTENSION_CLOSE = re.compile(rb"</(?:[\w.-]+:)?extensionElements\s*>")


def declared_encoding(raw):
    match = DECLARATION.match(raw)
    return match.group(1).decode() if match else None


def extension_bytes(raw):
    total = 0
    for opening in EXTENSION_OPEN.finditer(raw):
        head_end = raw.index(b">", opening.start())
        if raw[head_end - 1 : head_end] == b"/":
            total += head_end + 1 - opening.start()
        else:
            total += EXTENSION_CLOSE.search(raw, head_end).end() - opening.start()
    return total


def depth(element):
    return 1 + max((depth(child) for child in element), default=0)


def main():
    for path in sorted(Path(sys.argv[1]).glob("*.bpmn")):
        raw = path.read_bytes()
        root = ET.fromstring(raw)
        encoding = declared_encoding(raw)
        documentation = max((len(d.text or "") for d in root.iter(f"{BPMN}documentation")), default=0)
        escaped = len(json.dumps(raw.decode(encoding or "utf-8")))
        print(
            f"{path.name:<12} encoding={encoding or 'none':<10} elements={sum(1 for _ in root.iter()):>5} "
            f"depth={depth(root):>2} extensionShare={extension_bytes(raw) / len(raw):4.0%} "
            f"longestDocumentation={documentation:>4} escapedChars={escaped:>7}"
        )


if __name__ == "__main__":
    main()
