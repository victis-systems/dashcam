#!/usr/bin/env python3
"""Reads a uiautomator dump on stdin and prints the centre "x y" of the first view whose text
starts with (or, with --contains, contains) the given plain text. Prints nothing if there is none."""
import re, sys
want = sys.argv[1]
contains = "--contains" in sys.argv[2:]
for m in re.finditer(r'<node [^>]*>', sys.stdin.read()):
    n = m.group(0)
    t = re.search(r' text="([^"]*)"', n)
    if not t:
        continue
    text = t.group(1).replace("&#10;", "\n").replace("&apos;", "'").replace("&amp;", "&")
    if (want in text) if contains else text.startswith(want):
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        x1, y1, x2, y2 = map(int, b.groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
