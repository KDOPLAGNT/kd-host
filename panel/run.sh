#!/usr/bin/env bash
# Ubuntu/Debian server: installs Java if missing, then starts the panel.
# For a public https link also install cloudflared and run: cloudflared tunnel --url http://127.0.0.1:8080
set -e
cd "$(dirname "$0")"
command -v java >/dev/null || { sudo apt-get update && sudo apt-get install -y openjdk-25-jre-headless; }
exec python3 server.py
