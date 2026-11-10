"""Write the hostile BPMN documents that Appendix A.3 and A.5 parse.

Usage: python3 -I payloads.py <empty-output-dir>
The three listener payloads ask for http://127.0.0.1:18766/, and www/ holds the files that listener serves.
"""

import sys
from pathlib import Path

LISTENER = "http://127.0.0.1:18766"
ROOT = 'xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="http://example.com/t" id="d"'
SECRET = "TOP-SECRET-MARKER"


def document(doctype, documentation, children='<startEvent id="s"/>', prolog='<?xml version="1.0"?>'):
    head = "\n".join(part for part in (prolog, doctype) if part)
    return (
        f'{head}\n<definitions {ROOT}><process id="p" isExecutable="false">'
        f"<documentation>{documentation}</documentation>{children}</process></definitions>"
    )


def main():
    out = Path(sys.argv[1]).resolve()
    (out / "www").mkdir(parents=True)
    (out / "secret.txt").write_text(SECRET + "\n")
    for name in ("param", "dtd"):
        (out / "www" / name).write_text(f'<!ENTITY leak "{SECRET}">\n')
    nested = '<x:n xmlns:x="urn:x">' * 100 + "</x:n>" * 100
    payloads = {
        "xxe": document(f'<!DOCTYPE definitions [ <!ENTITY xxe SYSTEM "file://{out}/secret.txt"> ]>', "&xxe;"),
        "general": document(f'<!DOCTYPE definitions [ <!ENTITY xxe SYSTEM "{LISTENER}/general"> ]>', "&xxe;"),
        "param": document(f'<!DOCTYPE definitions [ <!ENTITY % ext SYSTEM "{LISTENER}/param"> %ext; ]>', "&leak;"),
        "dtd": document(f'<!DOCTYPE definitions SYSTEM "{LISTENER}/dtd">', "&leak;"),
        "laughs": document(
            '<!DOCTYPE definitions [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "' + "&a;" * 10 + '"><!ENTITY c "' + "&b;" * 10 + '">]>',
            "&c;",
        ),
        "stylesheet": document(None, "", prolog=f'<?xml version="1.0"?>\n<?xml-stylesheet type="text/xsl" href="{LISTENER}/xsl"?>'),
        "deep": document(None, "", children=f"<extensionElements>{nested}</extensionElements>"),
        "many": document(None, "", children="".join(f'<task id="t{i}"/>' for i in range(10_001))),
        "duplicate": document(None, "", children='<task id="t"/><task id="t"/>'),
        "foreign": '<project xmlns="urn:other"><task id="t"/></project>',
        "oversized": document(None, "x" * (2 * 1024 * 1024)),
    }
    for name, text in payloads.items():
        (out / f"{name}.bpmn").write_text(text)
    print(f"wrote {len(payloads)} payloads to {out}")


if __name__ == "__main__":
    main()
