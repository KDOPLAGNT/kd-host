# KD Host
- `web/`: control website for Vercel (accounts, server assignments, status, remote start/stop).
- `app/`: Android app that downloads assigned servers and runs them on that phone.
- `panel/`: the panel the app runs (also usable on a Linux server).

## Website setup (Vercel)
1. Import this repo and set Root Directory to `web`.
2. Storage: add Upstash Redis (free) and connect it to the project.
3. Environment variable `ADMIN_SETUP_CODE`: any secret text. Redeploy.
4. Open the site, create the `kdoplagnt` admin, then add users and servers.

## App
Actions tab > latest run > Artifacts > KD-Host-APK (arm64 phones). In the app open
"অনলাইন অ্যাকাউন্ট" and enter the website address, user name and password.
