#!/usr/bin/env python3
"""Static check of the Android resources (no SDK needed):
 - every XML file is well-formed
 - every @type/name reference in XML points at something that exists
 - every R.type.name used in the Java code exists
Run from the repo root:  python3 tools/check_resources.py
"""
import re, sys, glob, os
import xml.etree.ElementTree as ET

RES = 'app/src/main/res'
defined = {}   # type -> set(names)

def add(t, n): defined.setdefault(t, set()).add(n)

errors = []
# files => drawable/layout/mipmap/color/xml names
for d in glob.glob(RES + '/*'):
    base = os.path.basename(d)
    t = base.split('-')[0]
    if t in ('drawable', 'layout', 'mipmap', 'color', 'xml', 'anim', 'menu'):
        for f in glob.glob(d + '/*'):
            add(t, os.path.splitext(os.path.basename(f))[0])
            if f.endswith('.xml'):
                try: ET.parse(f)
                except Exception as e: errors.append(f'XML not well-formed: {f}: {e}')
# values
for f in glob.glob(RES + '/values*/*.xml'):
    try: root = ET.parse(f).getroot()
    except Exception as e: errors.append(f'XML not well-formed: {f}: {e}'); continue
    for el in root:
        n = el.get('name')
        if not n: continue
        tag = el.tag
        if tag in ('color', 'string', 'dimen', 'integer', 'bool'): add(tag, n)
        elif tag == 'style': add('style', n); add('style', n.replace('.', '_'))
        elif tag == 'attr': add('attr', n)
# ids declared in layouts
ids = set()
for f in glob.glob(RES + '/layout*/*.xml'):
    txt = open(f, encoding='utf-8').read()
    ids |= set(re.findall(r'@\+id/([A-Za-z0-9_]+)', txt))
defined['id'] = ids
framework_ok = {'id': {'progress', 'background', 'secondaryProgress', 'content'}}

# references in XML
for f in glob.glob(RES + '/**/*.xml', recursive=True) + ['app/src/main/AndroidManifest.xml']:
    txt = open(f, encoding='utf-8').read()
    for m in re.finditer(r'@(\+?)(android:)?([a-z]+)/([A-Za-z0-9_.]+)', txt):
        plus, fw, t, n = m.groups()
        if fw: continue
        if t == 'id':
            if not plus and n not in ids and n not in framework_ok['id']:
                errors.append(f'{f}: @id/{n} is never declared')
            continue
        if t in ('style',) and n in defined.get('style', set()): continue
        if n not in defined.get(t, set()):
            errors.append(f'{f}: @{t}/{n} does not exist')
    for m in re.finditer(r'\?attr/([A-Za-z0-9_]+)', txt): pass

# R.x.y in Java
for f in glob.glob('app/src/main/java/**/*.java', recursive=True):
    txt = open(f, encoding='utf-8').read()
    for m in re.finditer(r'\bR\.([a-z]+)\.([A-Za-z0-9_]+)', txt):
        t, n = m.groups()
        if t in ('layout','drawable','mipmap','string','color','id','style','xml'):
            if n not in defined.get(t, set()):
                errors.append(f'{f}: R.{t}.{n} does not exist')

# ids used in Java that exist but with wrong type are impossible to detect here; report summary
print('resources:', {k: len(v) for k, v in sorted(defined.items())})
if errors:
    print('\n'.join(sorted(set(errors)))); print(f'{len(set(errors))} PROBLEM(S)')
    print('Hint: a file you do not recognise in this list may be LEFT OVER from an older version '
          '(copying a new zip over a repo does not delete files the new version removed). See CHANGES.md, "Stale files".')
    sys.exit(1)
print('ALL OK')
