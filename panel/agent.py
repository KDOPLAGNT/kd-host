"""Links this phone to the website: downloads assigned servers, runs commands, reports status."""
import json, os, shutil, threading, time, urllib.error, urllib.parse, urllib.request

import software

PLAYIT = "https://github.com/playit-cloud/playit-minecraft-plugin/releases/latest/download/playit-minecraft-plugin.jar"
host = None          # the panel module
message = "Waiting"
notes, jobs, waiting = {}, set(), {}


def path():
    return os.path.join(host.DATA, "agent.json")


def post(url, action, body, token=""):
    request = urllib.request.Request(f"{url}/api?action={action}", json.dumps(body).encode(),
                                     {"Content-Type": "application/json", "Authorization": "Bearer " + token,
                                      "User-Agent": software.AGENT})
    try:
        with urllib.request.urlopen(request, timeout=30) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        try:
            raise ValueError(json.load(e)["error"])
        except (KeyError, json.JSONDecodeError):
            raise ValueError(f"Website answered {e.code}")


def connect(body):
    url = str(body.get("url", "")).strip()
    if url and "://" not in url:
        url = "https://" + url
    parts = urllib.parse.urlsplit(url)
    url = f"{parts.scheme}://{parts.netloc}" if url else ""
    if not url:
        if os.path.exists(path()):
            os.remove(path())
        return {}
    if not url.startswith("https://") and not url.startswith("http://127.0.0.1"):
        raise ValueError("The address must start with https://")
    name = str(body.get("name", "")).strip().lower()
    token = post(url, "login", {"name": name, "password": str(body.get("password", ""))})["token"]
    host.save(path(), {"url": url, "name": name, "token": token})
    return {}


def state():
    config = host.load(path(), {}) if os.path.exists(path()) else {}
    return {"name": config.get("name"), "url": config.get("url"), "message": message}


def prepare(spec):
    """Creates the local copy of an assigned server."""
    sid = spec["id"]
    folder = host.folder(sid)
    os.makedirs(folder, exist_ok=True)
    jar = os.path.join(folder, "server.jar")
    if not os.path.exists(jar):
        notes[sid] = "Downloading files…"
        software.download(software.jar_url(spec["software"], spec["version"]), jar)
    old = host.meta(sid)
    used = {m["port"] for m in (host.meta(s) for s in os.listdir(host.SERVERS) if s != sid) if m}
    port = old["port"] if old else next(p for p in range(25565, 26000) if p not in used)
    host.save(os.path.join(folder, "kdhost.json"), dict(spec, owner="phone", port=port, commands=None))
    properties = os.path.join(folder, "server.properties")
    if spec["software"] != "velocity" and not os.path.exists(properties):
        with open(properties, "w", encoding="utf-8") as f:
            f.write(f"server-port={port}\nmotd={spec['name']}\nview-distance=6\nsimulation-distance=4\n")
    if spec.get("eula"):
        with open(os.path.join(folder, "eula.txt"), "w") as f:
            f.write("eula=true\n")


def run(spec, commands):
    sid = spec["id"]
    try:
        prepare(spec)
        if notes.get(sid) == "Downloading files…" or commands:  # keep results visible until the next command
            notes.pop(sid, None)
        for c in commands:
            kind, text = c["type"], c["text"]
            if kind == "start":
                host.start(sid)
            elif kind == "stop":
                host.stop(sid)
            elif kind == "restart":
                host.stop(sid)
                host.start(sid)
            elif kind == "console":
                host.send(sid, text)
            elif spec["software"] in software.LOADERS:
                target = os.path.join(host.folder(sid), "mods" if spec["software"] == "fabric" else "plugins")
                notes[sid] = "Installing…"
                if kind == "playit":
                    os.makedirs(target, exist_ok=True)
                    software.download(PLAYIT, os.path.join(target, "playit-minecraft-plugin.jar"))
                else:
                    software.install(spec["software"], spec["version"], text.strip().lower(), target)
                notes[sid] = "Installed. Press Restart."
    except Exception as e:
        notes[sid] = "Problem: " + str(e)[:150]
    finally:
        jobs.discard(sid)


def report(sid):
    r = host.running.get(sid)
    return {"running": host.alive(sid), "note": notes.get(sid), "lines": list(r["lines"])[-30:] if r else [],
            "cpu": os.cpu_count(), "free": round(shutil.disk_usage(host.DATA).free / 1e9, 1), "used": host.used_mb(sid)}


def tick(config, known):
    status = {sid: report(sid) for sid in known if host.meta(sid)}
    for sid in known:
        status.setdefault(sid, {"running": False, "note": notes.get(sid), "lines": [], "cpu": os.cpu_count(),
                                "free": round(shutil.disk_usage(host.DATA).free / 1e9, 1), "used": 0})
    servers = post(config["url"], "agent", {"status": status}, config["token"])
    for sid in known - {s["id"] for s in servers}:  # taken away by the admin: stop it, keep the files
        host.stop(sid)
    for spec in servers:
        queue = waiting.setdefault(spec["id"], [])
        queue.extend(spec.pop("commands", []))
        if spec["id"] not in jobs:
            jobs.add(spec["id"])
            waiting[spec["id"]] = []
            threading.Thread(target=run, args=(spec, queue), daemon=True).start()
    return {s["id"] for s in servers}


def loop():
    global message
    known = set()
    while True:
        try:
            if os.path.exists(path()):
                known = tick(host.load(path(), {}), known)
                message = f"Connected · {len(known)} server(s)"
        except Exception as e:
            message = "No connection: " + str(e)[:100]
        time.sleep(12)


def begin(panel):
    global host
    host = panel
    threading.Thread(target=loop, daemon=True).start()
