#!/usr/bin/env python3
"""KD Host web panel. Only the Python standard library is needed."""
import hashlib, hmac, json, os, re, secrets, shutil, subprocess, sys, threading, time, zipfile
from collections import deque
from http import HTTPStatus
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

import agent
import software

HERE = os.path.dirname(os.path.abspath(__file__))
DATA = os.environ.get("KD_DATA", os.path.join(HERE, "data"))
SERVERS = os.path.join(DATA, "servers")
BACKUPS = os.path.join(DATA, "backups")
USERS = os.path.join(DATA, "users.json")
JAVA = os.environ.get("KD_JAVA", "java")
RAM_MB = int(os.environ.get("KD_RAM_MB", "1024"))        # per server
MAX_RUNNING = int(os.environ.get("KD_MAX_RUNNING", "2"))  # whole machine
PER_USER = int(os.environ.get("KD_PER_USER", "1"))
DISK_MB = int(os.environ.get("KD_DISK_MB", "4096"))       # per server, uploads and backups
MAX_USERS = int(os.environ.get("KD_MAX_USERS", "50"))
TEXT = re.compile(r"(?i).*\.(txt|properties|yml|yaml|json|toml|conf|cfg|log)$")

lock = threading.RLock()
sessions, running, failures = {}, {}, {}
setup_code = secrets.token_hex(4)


class Bad(Exception):
    def __init__(self, message, status=400):
        super().__init__(message)
        self.status = status


def load(path, default):
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except FileNotFoundError:
        return default


def save(path, value):
    with open(path + ".tmp", "w", encoding="utf-8") as f:
        json.dump(value, f, ensure_ascii=False)
    os.replace(path + ".tmp", path)


def digest(password, salt):
    return hashlib.pbkdf2_hmac("sha256", password.encode(), bytes.fromhex(salt), 200_000).hex()


def folder(sid):
    return os.path.join(SERVERS, sid)


def meta(sid):
    return load(os.path.join(folder(sid), "kdhost.json"), None) if re.fullmatch(r"[0-9a-f]{8}", sid) else None


def inside(base, relative):
    """Resolves a user supplied path and refuses anything outside the server folder."""
    path = os.path.realpath(os.path.join(base, relative.lstrip("/")))
    root = os.path.realpath(base)
    if path != root and not path.startswith(root + os.sep):
        raise Bad("Path not allowed", 403)
    if os.path.basename(path) == "kdhost.json":
        raise Bad("This file cannot be changed", 403)
    return path


def used_mb(sid):
    total = 0
    for base in (folder(sid), os.path.join(BACKUPS, sid)):
        for root, _, files in os.walk(base):
            total += sum(os.lstat(os.path.join(root, f)).st_size for f in files)
    return total // 1048576


def alive(sid):
    r = running.get(sid)
    return bool(r) and r["process"].poll() is None


def pump(process, log):
    for line in process.stdout:
        log["count"] += 1
        log["lines"].append(line.rstrip("\n"))
    log["lines"].append(f"[KD Host] Server stopped (code {process.wait()})")
    log["count"] += 1


def start(sid):
    with lock:
        info = meta(sid)
        if alive(sid):
            return
        if sum(alive(s) for s in running) >= MAX_RUNNING:
            raise Bad("Another server is already running. Stop it first.")
        if not info.get("eula") and info["software"] != "velocity":
            raise Bad("Accept the Minecraft EULA first")
        ram = min(info.get("ram", RAM_MB), int(os.environ.get("KD_MAX_RAM", "8192")))
        command = [JAVA, "-Xms128M", f"-Xmx{ram}M", f"-Djava.io.tmpdir={folder(sid)}", "-jar", "server.jar"]
        if info["software"] != "velocity":
            command.append("nogui")
        try:
            process = subprocess.Popen(command, cwd=folder(sid), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                       stderr=subprocess.STDOUT, text=True, errors="replace", bufsize=1,
                                       env=dict({k: v for k, v in os.environ.items() if k in ("PATH", "LD_LIBRARY_PATH")}, HOME=folder(sid)))
        except FileNotFoundError:
            raise Bad("Java is missing")
        log = running[sid] = {"process": process, "lines": deque(maxlen=500), "count": 0}
        threading.Thread(target=pump, args=(process, log), daemon=True).start()


def send(sid, command):
    if not alive(sid):
        raise Bad("Server is not running")
    process = running[sid]["process"]
    process.stdin.write(command.replace("\n", " ") + "\n")
    process.stdin.flush()


def stop(sid, force=False):
    if not alive(sid):
        return
    process = running[sid]["process"]
    if not force:
        send(sid, "end" if meta(sid)["software"] == "velocity" else "stop")
        try:
            process.wait(30)
            return
        except subprocess.TimeoutExpired:
            pass
    process.kill()
    process.wait()


def backup(sid):
    target = os.path.join(BACKUPS, sid)
    os.makedirs(target, exist_ok=True)
    old = sorted(f for f in os.listdir(target) if f.endswith(".zip"))
    for name in old[:max(0, len(old) - 2)]:  # keep three
        os.remove(os.path.join(target, name))
    if used_mb(sid) * 2 > DISK_MB:
        raise Bad("Not enough space for a backup")
    name = time.strftime("%Y%m%d-%H%M%S") + ".zip"
    if alive(sid):
        send(sid, "save-all")
        time.sleep(3)
    with zipfile.ZipFile(os.path.join(target, name), "w", zipfile.ZIP_DEFLATED) as z:
        for root, _, files in os.walk(folder(sid)):
            for f in files:
                path = os.path.join(root, f)
                if not os.path.islink(path) and f != "session.lock":
                    z.write(path, os.path.relpath(path, folder(sid)))
    return name


def restore(sid, name):
    if alive(sid):
        raise Bad("Stop the server first")
    source = os.path.join(BACKUPS, sid, os.path.basename(name))
    if not os.path.isfile(source):
        raise Bad("Backup not found", 404)
    with zipfile.ZipFile(source) as z:
        fresh = folder(sid) + ".new"
        shutil.rmtree(fresh, ignore_errors=True)
        z.extractall(fresh)  # extractall drops absolute and ".." parts
    shutil.rmtree(folder(sid))
    os.rename(fresh, folder(sid))


def scheduler():
    """Runs each server's timed restart, backup or command."""
    last = {}
    while True:
        time.sleep(30)
        for sid in list(os.listdir(SERVERS)):
            try:
                plan = (meta(sid) or {}).get("schedule")
                if not plan or not alive(sid):
                    last.pop(sid, None)
                    continue
                if time.time() - last.setdefault(sid, time.time()) < plan["hours"] * 3600:
                    continue
                last[sid] = time.time()
                if plan["task"] == "restart":
                    stop(sid)
                    start(sid)
                elif plan["task"] == "backup":
                    backup(sid)
                else:
                    send(sid, plan["command"])
            except Exception as e:
                print("schedule", sid, e)


def create(user, body):
    kind, version = body.get("software"), str(body.get("version", ""))
    name = str(body.get("name", "")).strip()[:32] or "My Server"
    if kind not in software.NAMES or not re.fullmatch(r"[\w.\-]{1,32}", version):
        raise Bad("Bad software or version")
    if kind != "velocity" and body.get("eula") is not True:
        raise Bad("Accept the Minecraft EULA")
    with lock:
        existing = [meta(s) for s in os.listdir(SERVERS)]
        existing = [m for m in existing if m]
        if not user["admin"] and sum(m["owner"] == user["name"] for m in existing) >= PER_USER:
            raise Bad(f"Limit: {PER_USER} server(s) per account")
        port = next(p for p in range(25565, 26000) if p not in {m["port"] for m in existing})
        sid = secrets.token_hex(4)
        os.makedirs(folder(sid))
        info = {"id": sid, "owner": user["name"], "name": name, "software": kind, "version": version,
                "port": port, "eula": kind != "velocity"}
        save(os.path.join(folder(sid), "kdhost.json"), info)
    try:
        software.download(software.jar_url(kind, version), os.path.join(folder(sid), "server.jar"))
    except Exception:
        shutil.rmtree(folder(sid), ignore_errors=True)
        raise
    if kind != "velocity":
        with open(os.path.join(folder(sid), "eula.txt"), "w") as f:
            f.write("eula=true\n")
        with open(os.path.join(folder(sid), "server.properties"), "w", encoding="utf-8") as f:
            f.write(f"server-port={port}\nmotd={name}\nmax-players=20\n")
    return info


def account(body, register):
    name, password = str(body.get("name", "")).strip().lower(), str(body.get("password", ""))
    with lock:
        users = load(USERS, {})
        if register:
            if not re.fullmatch(r"[a-z0-9_]{3,20}", name) or not 8 <= len(password) <= 128:
                raise Bad("User name: 3-20 of a-z, 0-9, _. Password: 8 or more.")
            if name in users:
                raise Bad("That name is taken")
            if len(users) >= MAX_USERS:
                raise Bad("Sign-up is closed")
            if not users and body.get("code") != setup_code:
                raise Bad("Enter the setup code from the terminal for the admin account")
            salt = secrets.token_hex(16)
            users[name] = {"salt": salt, "hash": digest(password, salt), "admin": not users}
            save(USERS, users)
        recent = [t for t in failures.get(name, []) if time.time() - t < 600]
        if len(recent) >= 8:
            raise Bad("Too many wrong tries. Wait 10 minutes.", 429)
        user = users.get(name)
        if not user or len(password) > 128 or not hmac.compare_digest(user["hash"], digest(password, user["salt"])):
            failures[name] = recent + [time.time()]
            raise Bad("Wrong name or password", 401)
        token = secrets.token_urlsafe(32)
        sessions[token] = name
        return token


def api(user, action, query, body, raw):
    if action == "me":
        return {"name": user["name"], "admin": user["admin"]}
    if action == "servers":
        found = [m for m in (meta(s) for s in sorted(os.listdir(SERVERS))) if m]
        return [dict(m, running=alive(m["id"])) for m in found if user["admin"] or m["owner"] == user["name"]]
    if action == "versions":
        kind = query.get("software")
        if kind not in software.NAMES:
            raise Bad("Unknown software")
        return software.versions(kind)
    if action == "create":
        return create(user, body)

    sid = str(query.get("id") or body.get("id", ""))
    info = meta(sid)
    if not info or not (user["admin"] or info["owner"] == user["name"]):
        raise Bad("Server not found", 404)
    base, kind = folder(sid), info["software"]

    if action == "console":
        r = running.get(sid)
        return {"running": alive(sid), "count": r["count"] if r else 0, "lines": list(r["lines"]) if r else [],
                "port": info["port"], "schedule": info.get("schedule")}
    if action == "files":
        path = inside(base, query.get("path", ""))
        return sorted(({"name": e.name, "dir": e.is_dir(), "size": e.stat(follow_symlinks=False).st_size}
                       for e in os.scandir(path) if e.name != "kdhost.json"),
                      key=lambda e: (not e["dir"], e["name"].lower()))
    if action == "read":
        path = inside(base, query.get("path", ""))
        if not TEXT.match(path) or os.path.getsize(path) > 500_000:
            raise Bad("This file cannot be edited")
        with open(path, encoding="utf-8", errors="replace") as f:
            return {"text": f.read()}
    if action == "backups":
        target = os.path.join(BACKUPS, sid)
        return sorted((f for f in os.listdir(target) if f.endswith(".zip")), reverse=True) if os.path.isdir(target) else []
    if action == "search":
        if kind not in software.LOADERS:
            raise Bad("This software has no plugins")
        return software.search(kind, info["version"], query.get("q", ""))

    if body is None or not query.get("post"):
        raise Bad("POST required", 405)
    if action == "start":
        start(sid)
    elif action == "stop":
        stop(sid)
    elif action == "kill":
        stop(sid, force=True)
    elif action == "restart":
        stop(sid)
        start(sid)
    elif action == "command":
        send(sid, str(body.get("command", ""))[:500])
    elif action == "write":
        path = inside(base, str(body.get("path", "")))
        if not TEXT.match(path):
            raise Bad("Only text files can be saved")
        with open(path, "w", encoding="utf-8") as f:
            f.write(str(body.get("text", "")))
    elif action == "remove":
        path = inside(base, str(body.get("path", "")))
        if path == os.path.realpath(base):
            raise Bad("The whole folder cannot be deleted")
        shutil.rmtree(path) if os.path.isdir(path) else os.remove(path)
    elif action == "upload":
        # Jars are programs that run on the host, so only the owner of the machine may upload them.
        name = os.path.basename(query.get("name", ""))
        if not name or (not user["admin"] and not (TEXT.match(name) or name.lower().endswith((".dat", ".mca", ".png")))):
            raise Bad("Only the admin can upload this file type", 403)
        if used_mb(sid) + len(raw) // 1048576 > DISK_MB:
            raise Bad("Out of space")
        with open(inside(base, os.path.join(query.get("path", ""), name)), "wb") as f:
            f.write(raw)
    elif action == "install":
        if kind not in software.LOADERS:
            raise Bad("This software has no plugins")
        if used_mb(sid) >= DISK_MB:
            raise Bad("Out of space")
        target = inside(base, "mods" if kind == "fabric" else "plugins")
        return {"files": software.install(kind, info["version"], str(body.get("project", "")), target)}
    elif action == "backup":
        return {"name": backup(sid)}
    elif action == "restore":
        restore(sid, str(body.get("name", "")))
    elif action == "schedule":
        task, hours = body.get("task"), int(body.get("hours") or 0)
        if task in ("restart", "backup", "command") and 1 <= hours <= 168:
            info["schedule"] = {"task": task, "hours": hours, "command": str(body.get("command", ""))[:200]}
        else:
            info.pop("schedule", None)
        save(os.path.join(base, "kdhost.json"), info)
    elif action == "delete":
        stop(sid, force=True)
        shutil.rmtree(base)
        shutil.rmtree(os.path.join(BACKUPS, sid), ignore_errors=True)
        running.pop(sid, None)
    else:
        raise Bad("Unknown action", 404)
    return {}


class Handler(BaseHTTPRequestHandler):
    timeout = 60

    def reply(self, status, body, kind="application/json", cookie=None):
        data = body if isinstance(body, bytes) else json.dumps(body, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", kind + "; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Cache-Control", "no-store")
        if cookie is not None:
            self.send_header("Set-Cookie", f"kd={cookie}; HttpOnly; SameSite=Strict; Path=/; Max-Age={604800 if cookie else 0}")
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if urlparse(self.path).path == "/":
            with open(os.path.join(HERE, "index.html"), "rb") as f:
                return self.reply(200, f.read(), "text/html")
        self.handle_api(False)

    def do_POST(self):
        self.handle_api(True)

    def handle_api(self, post):
        url = urlparse(self.path)
        query = {k: v[0] for k, v in parse_qs(url.query).items()}
        query.pop("post", None)
        action = url.path.removeprefix("/api/")
        cookie = SimpleCookie(self.headers.get("Cookie", "")).get("kd")
        token = cookie.value if cookie else ""
        try:
            body, raw = {}, b""
            if post:
                # A custom header cannot be sent cross-site without permission, which blocks forged requests.
                if self.headers.get("X-KD") != "1":
                    raise Bad("Request refused", 403)
                query["post"] = True
                length = int(self.headers.get("Content-Length") or 0)
                signed_in = token in sessions
                if length < 0 or length > (100 * 1048576 if signed_in and action == "upload" else 1048576):
                    raise Bad("File too large", 413)
                raw = self.rfile.read(length)
                if action != "upload":
                    body = json.loads(raw or b"{}")
                    if not isinstance(body, dict):
                        raise Bad("Bad request")
                if action in ("login", "register"):
                    return self.reply(200, {}, cookie=account(body, action == "register"))
                if action == "logout":
                    sessions.pop(token, None)
                    return self.reply(200, {}, cookie="")
            if action == "first":
                return self.reply(200, {"first": not load(USERS, {})})
            # the Android app signs in with a token that only it and this process know
            app_token = os.environ.get("KD_TOKEN")
            if app_token and hmac.compare_digest(token.encode(), app_token.encode()):
                user = {"name": "phone", "admin": True}
                if action == "online":
                    return self.reply(200, agent.connect(body) if post else agent.state())
                return self.reply(200, api(user, action, query, body, raw))
            name = sessions.get(token)
            if not name:
                raise Bad("Log in", 401)
            user = dict(load(USERS, {})[name], name=name)
            self.reply(200, api(user, action, query, body, raw))
        except Bad as e:
            self.reply(e.status, {"error": str(e)})
        except ValueError as e:
            self.reply(400, {"error": str(e)})
        except Exception as e:
            print("error", action, repr(e))
            self.reply(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": "Something went wrong"})

    def log_message(self, *args):
        pass


def main():
    os.makedirs(SERVERS, exist_ok=True)
    os.makedirs(BACKUPS, exist_ok=True)
    port = int(os.environ.get("PORT", "8080"))
    httpd = ThreadingHTTPServer((os.environ.get("KD_BIND", "127.0.0.1"), port), Handler)
    threading.Thread(target=scheduler, daemon=True).start()
    agent.begin(sys.modules[__name__])
    print(f"KD Host: http://127.0.0.1:{port}")
    if not load(USERS, {}):
        print("Admin setup code:", setup_code, flush=True)
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        for sid in list(running):
            stop(sid)


if __name__ == "__main__":
    main()
