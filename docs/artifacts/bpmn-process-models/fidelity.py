"""Compare round-tripped BPMN files against the MIWG references, element by element.

Usage: python3 -I fidelity.py <reference-dir> <label>=<dir>[:<suffix>] ...
A file X.bpmn in the reference dir is compared with <dir>/X<suffix>.bpmn.
Losses are counted per file and per element name, so an element a tool adds never offsets one it drops.
Element counts go by name only, so an element that comes back with changed text still counts as kept.
The text checks cover that gap. They compare the name of every BPMN element present in both files,
and the documentation and vendor text values, after collapsing whitespace.
For each tool it prints the BPMN, DI, and vendor totals and every element kind it lost or added, then
how many BPMN element ids survived, which BPMN elements lost their diagram shape, and the text checks.
"""

import collections
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

BPMN = "http://www.omg.org/spec/BPMN/20100524/MODEL"
SHAPE = "{http://www.omg.org/spec/BPMN/20100524/DI}BPMNShape"


def counts(root):
    bpmn, di, vendor = collections.Counter(), collections.Counter(), collections.Counter()
    for el in root.iter():
        if not el.tag.startswith("{"):
            vendor[el.tag] += 1
            continue
        ns, local = el.tag[1:].split("}", 1)
        if ns == BPMN:
            bpmn[local] += 1
        elif "/DI" in ns or "/DC" in ns:
            di[local] += 1
        else:
            vendor[el.tag] += 1
    return bpmn, di, vendor


def bpmn_ids(root):
    return {el.get("id"): el.tag.split("}", 1)[1] for el in root.iter() if el.tag.startswith("{" + BPMN) and el.get("id")}


def text(value):
    return " ".join((value or "").split())


def texts(root):
    names = {el.get("id"): text(el.get("name")) for el in root.iter() if el.tag.startswith("{" + BPMN) and el.get("id") and el.get("name")}
    documentation = collections.Counter(text(el.text) for el in root.iter(f"{{{BPMN}}}documentation") if text(el.text))
    vendor = collections.Counter(text(el.text) for el in root.iter() if not el.tag.startswith("{" + BPMN) and "/DI}" not in el.tag and "/DC}" not in el.tag and text(el.text))
    return names, documentation, vendor


def shaped(root):
    return {el.get("bpmnElement") for el in root.iter(SHAPE)}


def compare(ref_dir, out_dir, suffix):
    parts = ("BPMN", "DI", "vendor")
    total = {part: collections.Counter() for part in parts}
    lost = {part: collections.Counter() for part in parts}
    added = collections.Counter()
    ids_total = ids_kept = files = 0
    unshaped = collections.Counter()
    text_checks = collections.Counter()
    for ref_path in sorted(Path(ref_dir).glob("*.bpmn")):
        out_path = Path(out_dir) / f"{ref_path.stem}{suffix}.bpmn"
        if not out_path.exists():
            continue
        files += 1
        ref, out = ET.parse(ref_path).getroot(), ET.parse(out_path).getroot()
        for part, ref_counts, out_counts in zip(parts, counts(ref), counts(out)):
            for kind, n in ref_counts.items():
                total[part][kind] += n
                lost[part][kind] += max(0, n - out_counts[kind])
            if part == "BPMN":
                for kind, n in out_counts.items():
                    added[kind] += max(0, n - ref_counts[kind])
        ref_ids, out_ids = bpmn_ids(ref), bpmn_ids(out)
        ids_total += len(ref_ids)
        ids_kept += len(ref_ids.keys() & out_ids.keys())
        for element_id in shaped(ref) - shaped(out):
            unshaped[ref_ids.get(element_id, "unknown")] += 1
        (ref_names, ref_docs, ref_vendor), (out_names, out_docs, out_vendor) = texts(ref), texts(out)
        common = ref_names.keys() & out_names.keys()
        text_checks["names compared"] += len(common)
        text_checks["names changed"] += sum(ref_names[i] != out_names[i] for i in common)
        text_checks["documentation texts"] += sum(ref_docs.values())
        text_checks["documentation texts lost"] += sum((ref_docs - out_docs).values())
        text_checks["vendor texts"] += sum(ref_vendor.values())
        text_checks["vendor texts lost"] += sum((ref_vendor - out_vendor).values())
    return files, total, lost, added, (ids_kept, ids_total), unshaped, text_checks


def by_kind(lost, total):
    return ", ".join(f"{k} {n}/{total[k]}" for k, n in lost.most_common() if n) or "none"


def main():
    ref_dir = sys.argv[1]
    for spec in sys.argv[2:]:
        label, rest = spec.split("=", 1)
        out_dir, _, suffix = rest.partition(":")
        files, total, lost, added, (ids_kept, ids_total), unshaped, text_checks = compare(ref_dir, out_dir, suffix)
        print(f"{label}: {files} files")
        for part in total:
            print(f"  {part} lost {sum(lost[part].values())}/{sum(total[part].values())}")
            print(f"    by kind: {by_kind(lost[part], total[part])}")
        print("  BPMN added by kind: " + (", ".join(f"{k} +{n}" for k, n in added.most_common() if n) or "none"))
        print(f"  BPMN ids kept {ids_kept}/{ids_total}")
        print("  shapes dropped by element kind: " + (", ".join(f"{k} {n}" for k, n in unshaped.most_common()) or "none"))
        print(f"  names changed {text_checks['names changed']}/{text_checks['names compared']}")
        print(f"  documentation texts lost {text_checks['documentation texts lost']}/{text_checks['documentation texts']}")
        print(f"  vendor texts lost {text_checks['vendor texts lost']}/{text_checks['vendor texts']}")


if __name__ == "__main__":
    main()
