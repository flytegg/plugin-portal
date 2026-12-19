#!/usr/bin/env python3
"""List Adventure members that the plugin JAR references but a given Adventure version lacks.

Paper, Folia and Velocity give plugins their own Adventure, so one JAR must link against
several versions (Paper 26.x ships Adventure 5). Usage:

  scripts/check-adventure-abi.py <plugin.jar> <version> [<version> ...]

Downloads the Adventure modules for each version from Maven Central into .cache/adventure,
then checks every net.kyori field/method reference (name + descriptor), following
superclasses and interfaces. Exits 1 if any reference is missing.
"""
import os, re, subprocess, sys, tempfile, urllib.request, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CACHE = os.path.join(ROOT, ".cache", "adventure")
MODULES = ["adventure-api", "adventure-key", "adventure-text-minimessage",
           "adventure-text-serializer-plain", "adventure-text-serializer-commons"]
JAVAP = os.environ.get("JAVAP", "javap")
# The chat JSON serializer runs only on Spigot (SpigotChat), where plugin.yml pins its version.
IGNORED = ("net/kyori/adventure/text/serializer/gson/", "net/kyori/adventure/text/serializer/json/", "net/kyori/option/")
# The JAR has had about 70 references since 4.0; far fewer means the scan broke, not that the code changed.
MIN_REFERENCES = 40
REF = re.compile(r"// (Field|Method|InterfaceMethod) (net/kyori/[\w/$]+)\.([\w<>$]+):(\S+)")


def fetch(version):
    jars = []
    for module in MODULES:
        path = os.path.join(CACHE, f"{module}-{version}.jar")
        if not os.path.exists(path):
            os.makedirs(CACHE, exist_ok=True)
            url = f"https://repo.maven.apache.org/maven2/net/kyori/{module}/{version}/{module}-{version}.jar"
            try:
                urllib.request.urlretrieve(url, path)
            except Exception:
                continue  # Module did not exist in this version.
        jars.append(path)
    return jars


def references(plugin_jar):
    refs = set()
    with tempfile.TemporaryDirectory() as tmp:
        with zipfile.ZipFile(plugin_jar) as archive:
            names = [n for n in archive.namelist() if n.endswith(".class") and not n.startswith("net/kyori/")]
            archive.extractall(tmp, names)
        files = [os.path.join(tmp, n) for n in names]
        for start in range(0, len(files), 200):
            result = subprocess.run([JAVAP, "-c", "-p", *files[start:start + 200]], capture_output=True, text=True)
            if result.returncode != 0:
                sys.exit(f"javap failed on {os.path.basename(plugin_jar)}: {result.stderr.strip()[:500]}")
            refs.update(ref for ref in REF.findall(result.stdout) if not ref[1].startswith(IGNORED))
    return refs


class Classpath:
    def __init__(self, jars):
        self.jars, self.cache = jars, {}

    def members(self, cls):
        if cls in self.cache:
            return self.cache[cls]
        name = cls.replace("/", ".")
        out = subprocess.run([JAVAP, "-p", "-s", "-cp", os.pathsep.join(self.jars), name],
                             capture_output=True, text=True).stdout
        if not out:
            self.cache[cls] = None
            return None
        header = next((line for line in out.splitlines() if " class " in line or " interface " in line), "")
        supers = re.findall(r"net\.kyori\.[\w.$]+", header.split("{")[0])[1:]
        members, lines = set(), out.splitlines()
        for i, line in enumerate(lines):
            if line.strip().startswith("descriptor:"):
                sig = lines[i - 1].strip().rstrip(";")
                member = sig.split("(")[0].split()[-1]
                if member == name:
                    member = "<init>"
                members.add((member.split(".")[-1], line.split(":", 1)[1].strip()))
        self.cache[cls] = (members, [s.replace(".", "/") for s in supers])
        return self.cache[cls]

    OBJECT = {("toString", "()Ljava/lang/String;"), ("hashCode", "()I"), ("equals", "(Ljava/lang/Object;)Z")}

    def has(self, cls, member, desc, seen=None):
        if (member, desc) in self.OBJECT:
            return True
        seen = seen or set()
        if cls in seen:
            return False
        seen.add(cls)
        found = self.members(cls)
        if found is None:
            return False
        members, supers = found
        if (member, desc) in members:
            return True
        return any(self.has(s, member, desc, seen) for s in supers)


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    refs = references(sys.argv[1])
    print(f"{len(refs)} Adventure references in {os.path.basename(sys.argv[1])}")
    if len(refs) < MIN_REFERENCES:
        print(f"Expected at least {MIN_REFERENCES} references; the scan found too few to trust.")
        return 1
    failed = False
    for version in sys.argv[2:]:
        classpath = Classpath(fetch(version))
        missing = sorted({(cls, member, desc) for kind, cls, member, desc in refs
                          if not classpath.has(cls, member, desc)})
        print(f"\nAdventure {version}: {len(missing)} missing")
        for cls, member, desc in missing:
            print(f"  {cls.replace('/', '.')}#{member} {desc}")
        failed |= bool(missing)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
