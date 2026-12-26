# tap.py dump.xml label [top|mid|bottom]: centre of the widest node with that label, optionally in one screen band.
import re, sys, xml.etree.ElementTree as ET
band = {"top": (0, 350), "mid": (350, 2100), "bottom": (2100, 9999), None: (0, 9999)}[sys.argv[3] if len(sys.argv) > 3 else None]
best = None
for n in ET.parse(sys.argv[1]).iter("node"):
    want = sys.argv[2].lower()
    if want in ((n.get("content-desc") or "").lower(), (n.get("text") or "").lower()):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
        y = (y1 + y2) // 2
        if band[0] <= y < band[1] and (best is None or x2 - x1 > best[0]):
            best = (x2 - x1, (x1 + x2) // 2, y)
if best is None:
    sys.exit(1)
print(best[1], best[2])
