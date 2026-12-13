#!/usr/bin/env python3
"""Static (NOT compile) check: every `import app.sharehop.*` must resolve to a declaration in the source tree,
and every `package` must match its directory. Android/Compose/Hilt symbols are not checked."""
import os, re, sys
root = sys.argv[1]
decl = {}   # package -> set(names)
files = []
for r, _, fs in os.walk(root):
    if '/build/' in r + '/': continue
    for f in fs:
        if f.endswith('.kt'):
            files.append(os.path.join(r, f))
pk = re.compile(r'^package\s+([\w.]+)', re.M)
top = re.compile(r'^(?:@\w+(?:\([^)]*\))?\s+)*(?:(?:public|internal|private|data|sealed|enum|abstract|open|inline|value|annotation|fun|const|suspend)\s+)*(?:class|interface|object|typealias|fun|val|var)\s+(?:<[^>]*>\s*)?(?:[\w.<>?, ]+\.)?(\w+)', re.M)
for f in files:
    s = open(f).read(); m = pk.search(s)
    if not m: print("NO PACKAGE", f); continue
    decl.setdefault(m.group(1), set()).update(top.findall(s))
bad = 0
for f in files:
    s = open(f).read()
    pkg = pk.search(s).group(1)
    rel = os.path.relpath(os.path.dirname(f), root).replace(os.sep, '/')
    # main/test/androidTest layout: kotlin/ or java/ directory then package path
    tail = re.split(r'/(?:kotlin|java)/', '/' + rel + '/', 1)
    if len(tail) == 2 and tail[1].strip('/').replace('/', '.') != pkg:
        print("PACKAGE/DIR MISMATCH", f, pkg); bad += 1
    for imp in re.findall(r'^import\s+(app\.sharehop\.[\w.]+)(?:\s+as\s+\w+)?$', s, re.M):
        parts = imp.split('.'); ok = False
        for i in range(len(parts) - 1, 1, -1):
            if parts[i] in decl.get('.'.join(parts[:i]), ()): ok = True; break
        if not ok: print("UNRESOLVED IMPORT", os.path.relpath(f, root), imp); bad += 1
print("files:", len(files), "problems:", bad); sys.exit(1 if bad else 0)
