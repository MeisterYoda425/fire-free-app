"""Fetches Media3 ExoPlayer and its runtime dependencies (no Gradle) into libs/: jars for javac + d8.
Run: python -I libs/fetch.py  (prints the resolved list with SHA-1; compile-only annotation jars go to libs/compile/)."""
import hashlib, io, os, re, sys, urllib.request, zipfile, xml.etree.ElementTree as ET
HERE = os.path.dirname(os.path.abspath(__file__))
REPOS = ["https://dl.google.com/android/maven2/", "https://repo1.maven.org/maven2/"]
ROOTS = [("androidx.media3", "media3-exoplayer", "1.11.1"), ("androidx.media3", "media3-exoplayer-hls", "1.11.1")]
# annotations only: needed by javac at most, never dexed
COMPILE_ONLY = re.compile(r"checker|errorprone|jspecify|j2objc|annotation-experimental|kotlin|listenablefuture|jsr305|animal-sniffer")
NS = {"m": "http://maven.apache.org/POM/4.0.0"}

def get(path):
    for r in REPOS:
        try:
            with urllib.request.urlopen(r + path, timeout=30) as f: return f.read()
        except Exception: pass
    return None

def pom(g, a, v):
    b = get(f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}.pom")
    return ET.fromstring(b) if b else None

def props(p, root):
    d = {"project.version": root.findtext("m:version", namespaces=NS) or root.findtext("m:parent/m:version", namespaces=NS)}
    for e in root.findall("m:properties/*", NS): d[e.tag.split("}")[1]] = e.text
    return d

def deps(g, a, v):
    root = pom(g, a, v)
    if root is None: return [], None
    pk = root.findtext("m:packaging", namespaces=NS) or "jar"
    pr = props(None, root)
    out = []
    for d in root.findall("m:dependencies/m:dependency", NS):
        sc = d.findtext("m:scope", namespaces=NS) or "compile"
        if sc not in ("compile", "runtime") or (d.findtext("m:optional", namespaces=NS) == "true"): continue
        dv = d.findtext("m:version", namespaces=NS) or ""
        dv = re.sub(r"\$\{([^}]+)\}", lambda m: pr.get(m[1], m[0]), dv).strip("[]").split(",")[0]
        out.append((d.findtext("m:groupId", namespaces=NS), d.findtext("m:artifactId", namespaces=NS), dv))
    return out, pk

seen, order = {}, []
def walk(g, a, v):
    k = (g, a)
    if k in seen:
        return
    ds, pk = deps(g, a, v)
    seen[k] = (v, pk)
    order.append(k)
    for d in ds: walk(*d)
for r in ROOTS: walk(*r)

os.makedirs(os.path.join(HERE, "compile"), exist_ok=True)
for (g, a) in order:
    v, pk = seen[(g, a)]
    if a == "guava" and not v.endswith("android"): print("WARN guava flavor", v)
    base = f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}"
    b = get(base + ".aar") if pk == "aar" else get(base + ".jar")
    if b is None: b = get(base + ".jar") or get(base + ".aar")
    if b is None: print("MISSING", g, a, v); continue
    note = ""
    if b[:2] == b"PK" and pk == "aar":
        z = zipfile.ZipFile(io.BytesIO(b))
        res = [n for n in z.namelist() if n.startswith("res/") and not n.endswith("/")]
        man = z.read("AndroidManifest.xml").decode("utf-8", "replace") if "AndroidManifest.xml" in z.namelist() else ""
        ms = re.search(r'minSdkVersion="(\d+)"', man)
        note = f" aar res={len(res)} minSdk={ms[1] if ms else '?'}"
        jar = z.read("classes.jar") if "classes.jar" in z.namelist() else None
    else:
        jar = b
    dest = os.path.join(HERE, "compile" if COMPILE_ONLY.search(a) else "", f"{a}-{v}.jar")
    if jar: open(dest, "wb").write(jar)
    print(f"{g}:{a}:{v} sha1={hashlib.sha1(b).hexdigest()[:12]}{note}{' (compile-only)' if COMPILE_ONLY.search(a) else ''}")
