"""Server software downloads and Modrinth add-ons."""
import json, os, urllib.parse, urllib.request

AGENT = "KDHost/0.2 (https://github.com/KDOPLAGNT/kd-host)"
FILL = "https://fill.papermc.io/v3/projects/"
MOJANG = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
PURPUR = "https://api.purpurmc.org/v2/purpur"
FABRIC = "https://meta.fabricmc.net/v2/versions/"
MODRINTH = "https://api.modrinth.com/v2/"
NAMES = ("paper", "purpur", "folia", "vanilla", "fabric", "velocity")
LOADERS = {"paper": ["paper", "spigot", "bukkit"], "purpur": ["purpur", "paper", "spigot", "bukkit"],
           "folia": ["folia"], "fabric": ["fabric"], "velocity": ["velocity"]}
quote = lambda s: urllib.parse.quote(s, safe="")


def fetch(url):
    return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": AGENT}), timeout=60)


def get(url):
    with fetch(url) as r:
        return json.load(r)


def download(url, target):
    part = target + ".part"
    try:
        with fetch(url) as r, open(part, "wb") as f:
            while chunk := r.read(65536):
                f.write(chunk)
        os.replace(part, target)
    finally:
        if os.path.exists(part):
            os.remove(part)


def order(version):
    return [int(p) if p.isdigit() else -1 for p in version.replace("-", ".").split(".")] + [0]


def versions(kind):
    if kind in ("paper", "folia", "velocity"):
        found = [v for group in get(FILL + kind)["versions"].values() for v in group]
        return sorted(found, key=order, reverse=True)
    if kind == "purpur":
        return get(PURPUR)["versions"][::-1]
    if kind == "fabric":
        return [v["version"] for v in get(FABRIC + "game") if v["stable"]]
    return [v["id"] for v in get(MOJANG)["versions"] if v["type"] == "release"]


def jar_url(kind, version):
    v = quote(version)
    if kind in ("paper", "folia", "velocity"):
        builds = get(f"{FILL}{kind}/versions/{v}/builds")
        if not builds:
            raise ValueError("এই ভার্সনের কোনো বিল্ড নেই")
        pick = next((b for b in builds if b["channel"] == "STABLE"), builds[0])
        return pick["downloads"]["server:default"]["url"]
    if kind == "purpur":
        return f"{PURPUR}/{v}/latest/download"
    if kind == "fabric":
        loader = get(FABRIC + "loader")[0]["version"]
        installer = get(FABRIC + "installer")[0]["version"]
        return f"{FABRIC}loader/{v}/{loader}/{installer}/server/jar"
    for entry in get(MOJANG)["versions"]:
        if entry["id"] == version:
            return get(entry["url"])["downloads"]["server"]["url"]
    raise ValueError("ভার্সন পাওয়া যায়নি")


def search(kind, version, query):
    facets = [["categories:" + l for l in LOADERS[kind]]]
    if kind != "velocity":
        facets.append(["versions:" + version])
    url = f"{MODRINTH}search?limit=30&query={quote(query)}&facets={quote(json.dumps(facets))}"
    return [{"id": h["project_id"], "title": h["title"], "about": h["description"]} for h in get(url)["hits"]]


def install(kind, version, project, folder, seen=None):
    """Installs a project and its required dependencies. Returns the file count."""
    seen = set() if seen is None else seen
    if project in seen:
        return 0
    seen.add(project)
    url = f"{MODRINTH}project/{quote(project)}/version?loaders={quote(json.dumps(LOADERS[kind]))}"
    if kind != "velocity":
        url += "&game_versions=" + quote(json.dumps([version]))
    found = get(url)
    if not found:
        raise ValueError("এই ভার্সনের জন্য ফাইল নেই")
    file = next((f for f in found[0]["files"] if f["primary"]), found[0]["files"][0])
    os.makedirs(folder, exist_ok=True)
    download(file["url"], os.path.join(folder, os.path.basename(file["filename"])))
    return 1 + sum(install(kind, version, d["project_id"], folder, seen) for d in found[0]["dependencies"]
                   if d["dependency_type"] == "required" and d["project_id"])
