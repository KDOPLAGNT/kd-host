"""Runs on a real Android system: starts the panel and boots an actual Paper server."""
import json, os, subprocess, sys, time, urllib.request

os.chdir("/data/local/tmp/kd")
env = dict(os.environ, KD_TOKEN="t", KD_DATA="/data/local/tmp/kd/data", PORT="8127", KD_RAM_MB="1024")
print(subprocess.run([env["KD_JAVA"], "-version"], capture_output=True, text=True).stderr)
panel = subprocess.Popen([sys.executable, "panel/server.py"], env=env)
time.sleep(5)


def call(path, body=None):
    headers = {"Cookie": "kd=t", "X-KD": "1"}
    data = None if body is None else json.dumps(body).encode()
    try:
        with urllib.request.urlopen(urllib.request.Request("http://127.0.0.1:8127/api/" + path, data, headers), timeout=300) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        raise SystemExit(f"{path}: {e.read().decode()}")


version = next(v for v in call("versions?software=paper") if "-" not in v)
print("paper", version)
sid = call("create", {"software": "paper", "version": version, "eula": True, "name": "ci"})["id"]
call("start", {"id": sid})
ok = False
for _ in range(120):
    time.sleep(5)
    state = call("console?id=" + sid)
    ok = any("Done (" in line for line in state["lines"])
    if ok or not state["running"]:
        break
print("\n".join(state["lines"][-40:]))
if ok:
    call("stop", {"id": sid})
panel.terminate()
print("SERVER-BOOTED" if ok else "SERVER-FAILED")
