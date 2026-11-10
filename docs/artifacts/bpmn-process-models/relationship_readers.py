"""Print every Java statement that names a Relationship constant, joined onto one line.

Usage: python3 -I relationship_readers.py <java-source-root> <CONSTANT> [<CONSTANT> ...]
Read the output to confirm that each reader names the entity type on the far side of the
relationship, so rows from a new entity type cannot leak into its results.
"""

import re
import sys
from pathlib import Path


def statement_around(text, start, end):
    begin = max(text.rfind(";", 0, start), text.rfind("{", 0, start), text.rfind("}", 0, start)) + 1
    return " ".join(text[begin:text.find(";", end)].split())


def main():
    root, constants = Path(sys.argv[1]), sys.argv[2:]
    for constant in constants:
        for path in sorted(root.rglob("*.java")):
            text = path.read_text(encoding="utf-8")
            for match in re.finditer(rf"Relationship\.{constant}\b", text):
                line = text.count("\n", 0, match.start()) + 1
                print(f"{constant} {path.name}:{line}: {statement_around(text, match.start(), match.end())[:240]}")


if __name__ == "__main__":
    main()
