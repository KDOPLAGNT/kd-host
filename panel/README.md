# KD Host web panel
Run on an Ubuntu/Debian server: `bash run.sh`, then open http://127.0.0.1:8080.
The first account becomes admin and needs the setup code printed in the terminal.
Public https link: `cloudflared tunnel --url http://127.0.0.1:8080`.
Players connect to the server's port; open it in the firewall or tunnel it with playit.gg.

Settings (environment): KD_RAM_MB, KD_MAX_RUNNING, KD_PER_USER, KD_DISK_MB, KD_MAX_USERS.

Warning: servers are not isolated in containers. Plugins run with the panel's rights,
so give the link only to people you trust.
