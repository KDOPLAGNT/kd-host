import os, shutil, sys, time
sys.dont_write_bytecode = True
sys.path.insert(0, "panel")
os.environ.update(KD_DATA="/tmp/kdt/phone", PORT="8793", KD_TOKEN="apptoken")
shutil.rmtree("/tmp/kdt/phone", ignore_errors=True)
import agent, server, software
software.jar_url = lambda k, v: "x"
software.download = lambda u, t: shutil.copy("/tmp/kdt/server.jar", t)
agent.time.sleep = lambda s, real=time.sleep: real(1)
os.makedirs("/tmp/kdt/phone")
server.save("/tmp/kdt/phone/agent.json", {"url": "http://127.0.0.1:8792", "name": "friend", "token": ""})
def login():
    agent.host = server
    agent.connect({"url": "http://127.0.0.1:8792", "name": "friend", "password": "password1"})
login()
server.main()
