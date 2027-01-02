"""Builds the Java + Python bundle for Android from Termux packages. Usage: runtime.py ARCH OUTPUT"""
import io, os, shutil, subprocess, sys, tarfile, urllib.request

REPO = "https://packages.termux.dev/apt/termux-main/"
PREFIX = "data/data/com.termux/files/usr"
arch, output = sys.argv[1], sys.argv[2]


def fetch(url):
    return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "kd-host-build"}), timeout=120).read()


index = {}
for block in fetch(f"{REPO}dists/stable/main/binary-{arch}/Packages").decode().split("\n\n"):
    fields = dict(line.split(": ", 1) for line in block.splitlines() if ": " in line and not line.startswith(" "))
    if "Package" in fields:
        index[fields["Package"]] = fields

java = next(p for p in ("openjdk-25", "openjdk-21") if p in index)
wanted, queue = [], [java, "python", "ca-certificates"]
while queue:
    name = queue.pop()
    if name in wanted or name not in index:
        continue
    wanted.append(name)
    for part in index[name].get("Depends", "").split(","):
        if part.strip():
            queue.append(part.split("|")[0].split("(")[0].strip())
print("packages:", *sorted(wanted))

work = "/tmp/kd-runtime"
shutil.rmtree(work, ignore_errors=True)
os.makedirs(work)
for name in wanted:
    with open(f"{work}/p.deb", "wb") as f:
        f.write(fetch(REPO + index[name]["Filename"]))
    subprocess.run(["dpkg-deb", "-x", f"{work}/p.deb", f"{work}/root"], check=True)

usr = f"{work}/root/{PREFIX}"
# drop what a server never uses, to save space
for extra in ("include", "share/man", "share/doc", "share/info", "lib/pkgconfig"):
    shutil.rmtree(f"{usr}/{extra}", ignore_errors=True)
for root, dirs, files in os.walk(usr):
    for d in list(dirs):
        if d in ("test", "tests", "idlelib", "tkinter", "ensurepip", "jmods", "demo", "__pycache__", "pydoc_data"):
            shutil.rmtree(os.path.join(root, d), ignore_errors=True)
            dirs.remove(d)
    for f in files:
        if f.endswith(".a") or f == "src.zip":
            os.remove(os.path.join(root, f))
# links that point into Termux's own folder become relative ones
for root, dirs, files in os.walk(usr):
    for name in dirs + files:
        path = os.path.join(root, name)
        if os.path.islink(path) and os.readlink(path).startswith("/" + PREFIX):
            target = usr + os.readlink(path)[len(PREFIX) + 1:]
            os.remove(path)
            os.symlink(os.path.relpath(target, root), path)
os.makedirs(os.path.dirname(output) or ".", exist_ok=True)
with tarfile.open(output, "w:gz", compresslevel=9) as tar:
    tar.add(usr, arcname="usr")
print("size MB:", os.path.getsize(output) // 1048576)
