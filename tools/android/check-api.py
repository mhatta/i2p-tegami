#!/usr/bin/env python3
"""Says which calls in an APK an old Android does not know.

    tools/android/check-api.py app-release-unsigned.apk [minSdk]

The modules in Java are compiled against JDK 17, and no compiler tells when
one uses a method that came to Android years after 8.0: the app then ends
with a NoSuchMethodError where it is called. Lint looks only at the code of the app
itself. This looks at what is in the APK in the end, after D8 has replaced
what it knows how to, and compares it with the list that comes with the Android SDK.

Only java.* and javax.*: what is missing of android.* is behind a check of the
version, which lint sees to. ANDROID_HOME says where the SDK is.
"""

import collections
import glob
import os
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ElementTree
import zipfile

# They are there, but inherited from a class that is not public, so the list has them not.
NOT_LISTED = {
    'java/lang/StringBuilder', 'java/lang/StringBuffer',
}
# In I2P's library, for the certificates of HTTPS servers, which the app never asks (see proguard-rules.pro).
UNUSED = 'javax/naming/'


def number(path):
    return [int(n) for n in re.findall(r'\d+', path)]


class Api:
    def __init__(self, sdk):
        lists = glob.glob(os.path.join(sdk, 'platforms', 'android-*', 'data', 'api-versions.xml'))
        if not lists:
            sys.exit('no list of the API in ' + sdk)
        newest = max(lists, key=lambda p: number(p[len(sdk):]))
        self.classes = {}
        for c in ElementTree.parse(newest).getroot().iter('class'):
            since = self.level(c.get('since'))
            members = {m.get('name'): self.level(m.get('since') or c.get('since')) for m in c if m.tag in ('method', 'field')}
            supers = [(s.get('name'), self.level(s.get('since'))) for s in c if s.tag in ('extends', 'implements')]
            self.classes[c.get('name')] = since, members, supers

    @staticmethod
    def level(text):
        return int((text or '1').split('.')[0])

    def since(self, cls, member):
        """The first Android with it, or None if there is none."""
        if cls not in self.classes:
            return None
        first, members, supers = self.classes[cls]
        found = [max(first, members[member])] if member in members else []
        for s, there in supers:
            inherited = self.since(s, member)
            if inherited is not None:
                found.append(max(first, there, inherited))
        return min(found) if found else None


def calls(sdk, apk):
    """All (caller, class, member) in the code of the APK."""
    tools = sorted(glob.glob(os.path.join(sdk, 'build-tools', '*', 'dexdump')), key=lambda p: number(p[len(sdk):]))
    if not tools:
        sys.exit('no dexdump in ' + sdk)
    with tempfile.TemporaryDirectory() as tmp, zipfile.ZipFile(apk) as z:
        for dex in [n for n in z.namelist() if re.fullmatch(r'classes\d*\.dex', n)]:
            dump = subprocess.Popen([tools[-1], '-d', z.extract(dex, tmp)], stdout=subprocess.PIPE, text=True, errors='replace')
            caller = '?'
            for line in dump.stdout:
                m = re.search(r'\|\[[0-9a-f]+\] (\S+):', line)
                if m:
                    caller = m.group(1)
                    continue
                m = re.search(r'invoke-\S+ .*?, L(javax?/[^;]+);\.([^:]+):(\S+)', line)
                if m:
                    yield caller, m.group(1), m.group(2) + m.group(3)
            if dump.wait():
                sys.exit('dexdump failed on ' + dex)


def main():
    sdk = os.environ.get('ANDROID_HOME') or sys.exit('ANDROID_HOME is not set')
    least = int(sys.argv[2]) if len(sys.argv) > 2 else 26
    api = Api(sdk)
    bad = collections.defaultdict(set)
    seen = 0
    for caller, cls, member in calls(sdk, sys.argv[1]):
        seen += 1
        if cls in NOT_LISTED or cls.startswith(UNUSED):
            continue
        since = api.since(cls, member)
        if since is None or since > least:
            bad[cls + '.' + member, since].add(caller)
    if not seen:
        sys.exit('no calls found: does this still understand what dexdump prints?')
    for (what, since), callers in sorted(bad.items(), key=str):
        print(what, 'is not in Android' if since is None else 'came with API %d' % since)
        for c in sorted(callers)[:5]:
            print('    in', c)
    print('%d calls, %d of them to %d methods that API %d lacks' % (seen, sum(map(len, bad.values())), len(bad), least))
    return 1 if bad else 0


if __name__ == '__main__':
    sys.exit(main())
