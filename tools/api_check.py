#!/usr/bin/env python3
"""Lists platform classes, methods and fields the app uses that are missing from an older android.jar.

Usage: api_check.py <compiled classes dir> <android.jar of the minimum API level>

Every hit must sit behind a Build.VERSION.SDK_INT check (or be removed).
The real gate is Android Lint (NewApi) in CI; this is the quick local version.
"""
import re, subprocess, sys, os, zipfile

classes_dir, min_jar = sys.argv[1], sys.argv[2]
names = set(zipfile.ZipFile(min_jar).namelist())

def members(cls, cache={}):
    """All method and field names a platform class (and its supertypes) has at the minimum API level."""
    if cls in cache:
        return cache[cls]
    out = set()
    cache[cls] = out
    path = cls.replace('.', '/') + '.class'
    if path not in names:
        return out
    txt = subprocess.run(['javap', '-p', '-cp', min_jar, cls], capture_output=True, text=True).stdout
    for line in txt.splitlines():
        line = line.strip()
        m = re.match(r'.*?([\w$<>]+)\(', line)
        if m:
            out.add(m.group(1).split('.')[-1])
        else:
            m = re.match(r'.*\s([\w$]+);$', line)
            if m:
                out.add(m.group(1))
    head = txt.splitlines()[1] if len(txt.splitlines()) > 1 else ''
    for sup in re.findall(r'(?:extends|implements)\s+([\w.$, ]+?)(?:\s+implements|\s*\{|$)', head):
        for s in sup.split(','):
            s = s.strip()
            if s:
                out |= members(s)
    if not head.strip().startswith(('public interface', 'interface')) or True:
        out |= members('java.lang.Object') if cls != 'java.lang.Object' else set()
    return out

files = []
for d, _, fs in os.walk(classes_dir):
    files += [os.path.join(d, f) for f in fs if f.endswith('.class')]
txt = subprocess.run(['javap', '-c', '-p'] + files, capture_output=True, text=True).stdout

missing = {}
cur = '?'
pat = re.compile(r'//\s+(Method|InterfaceMethod|Field|class)\s+("?\[*L?)?([\w/$]+)(?:\.("?<?[\w$]+>?"?))?')
for line in txt.splitlines():
    m = re.match(r'^(?:public |final |abstract |class |interface |enum )*.*?(?:class|interface|enum)\s+([\w.$]+)', line)
    if line and not line.startswith(' ') and m:
        cur = m.group(1)
    m = pat.search(line)
    if not m:
        continue
    kind, cls, member = m.group(1), m.group(3), m.group(4)
    if not cls.startswith(('android/', 'java/', 'javax/', 'org/', 'dalvik/')):
        continue
    dotted = cls.replace('/', '.')
    if cls + '.class' not in names:
        missing.setdefault(dotted + ' (class)', set()).add(cur)
        continue
    if member:
        member = member.strip('"')
        if member != '<init>' and member not in members(dotted):
            missing.setdefault(dotted + '.' + member, set()).add(cur)

if not missing:
    print('api-check: nothing newer than the minimum API level is used')
else:
    print('api-check: used but missing at the minimum API level (each needs an SDK_INT guard):')
    for k in sorted(missing):
        print('  ' + k + '   <- ' + ', '.join(sorted(missing[k]))[:160])
