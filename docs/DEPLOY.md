# Deploying SeatRush (live URL)

## Which route? (free options first)

| Option | Cost | Always on? | Effort | Catch |
|---|---|---|---|---|
| **A. Your laptop + a free tunnel** (Cloudflare quick tunnel) | Free, no account | Only while your PC is on and the tunnel runs | ~5 min | Random URL each run; quick tunnels may not stream live updates (the UI then falls back to refreshing every 10-15 s) |
| **B. Oracle Cloud "Always Free" VM** | Free forever | Yes | ~45 min | Needs a credit/debit card for identity check (not charged); popular regions often say "out of capacity" - retry later or try another region |
| **C. Student credits** (Azure for Students / DigitalOcean via GitHub Student Pack) | Free while credits last | Yes | ~30 min | Credit runs out after a few months; confirm the current offer with your college email |
| D. Paid small VM | ~US$10-25/month | Yes | ~30 min | Costs money |

Recommendation: use **A** for presentation day (zero cost, zero signup) and **B or C** if you need it online all the time.
Options B-D all follow the "server" steps below; only the machine you rent differs.

## Option A - run on your laptop and share a public link

1. In `.env` set a real demo password and hide the one-click logins (the site will be public!):
   ```
   DEMO_PASSWORD=<something strong>
   SHOW_DEMO_LOGINS=false
   ```
2. Recreate the database so the demo accounts get that password, then start:
   ```bash
   docker compose down -v
   docker compose up -d --build
   ```
3. Install `cloudflared` (https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/downloads/) and run:
   ```bash
   cloudflared tunnel --url http://localhost:3000
   ```
   It prints a `https://<random-words>.trycloudflare.com` address. Anyone with the link can use your app while this window stays open.
4. Stop sharing: close the tunnel window (Ctrl+C). Only the web app (port 3000) is exposed, never the database or API ports.

## Option B - Oracle Cloud Always Free VM (details)
Create an account at oracle.com/cloud/free, then Compute -> Instances -> Create instance: image **Ubuntu 22.04**, shape
**VM.Standard.A1.Flex** (Ampere ARM) with 2 OCPU / 12 GB RAM (the free allowance is up to 4 OCPU / 24 GB in total).
Download the SSH key it offers. In the instance's subnet **Security List**, add ingress rules for TCP **80** and **443**,
and on the VM also open them in the OS firewall:
```bash
sudo iptables -I INPUT -p tcp --dport 80 -j ACCEPT && sudo iptables -I INPUT -p tcp --dport 443 -j ACCEPT
```
The images used here (PostgreSQL, Redis, Kafka, Caddy, Temurin JDK/JRE, Maven, Node, nginx) are published for ARM as well
as Intel, so the stack should run unchanged - this has not been tested on an ARM machine yet. Then continue with "Server steps" below.

# Server steps (options B, C, D)

The whole stack (PostgreSQL, Redis, Kafka, API, web app, HTTPS proxy) runs on **one Linux VM** with Docker.
Kafka and the JVM make it too heavy for free "app platform" tiers, so a small VM is the realistic option.

## What you need
| Item | Notes |
|---|---|
| A Linux VM | Ubuntu 22.04/24.04, **at least 4 GB RAM**, 2 vCPU, 20 GB disk (AWS EC2 `t3.medium`, DigitalOcean 4 GB droplet, Azure `B2s`, Hetzner CX22, etc.) |
| Ports open | **80 and 443** (plus 22 for SSH) in the provider's firewall / security group |
| A hostname | Own domain (A record → server IP) **or** no domain: use `<server-ip>.sslip.io` (free, resolves to the IP, gets a real HTTPS certificate) |

Students: the GitHub Student Developer Pack gives free credits on DigitalOcean and Azure — check eligibility with your college email.
Expected cost otherwise: roughly US$10–25 per month; delete the VM after the presentation to stop charges.

## 1. Prepare the server (once)
SSH in, then:
```bash
curl -fsSL https://get.docker.com | sh
sudo usermod -aG docker $USER && newgrp docker
docker compose version          # should print v2.x
```

## 2. Get the code onto the server
The GitHub repo is private. Either:
- **Clone with a personal access token** (GitHub → Settings → Developer settings → Fine-grained token, read-only access to this repo):
  ```bash
  git clone https://github.com/paras-gd/seatrush-ticketing.git
  # username: paras-gd   password: <the token>
  ```
- or copy from your PC: `scp -r "java project" user@SERVER_IP:~/seatrush` (exclude `.env`, `node_modules`, `target`).

## 3. Configure secrets
```bash
cd seatrush-ticketing
cp .env.example .env
nano .env
```
Set at least:
```
POSTGRES_PASSWORD=<long random>          # openssl rand -hex 16
JWT_SECRET=<long random>                 # openssl rand -hex 48
DEMO_PASSWORD=<strong password you will share with your instructor>
DOMAIN=203.0.113.10.sslip.io             # your domain, or <server-ip>.sslip.io
```
Leave `ALLOW_ORGANISER_SIGNUP=false`. The compose file refuses to start if a required secret is missing.

## 4. Start
```bash
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```
First build takes 5–10 minutes. Then open `https://<DOMAIN>`. Caddy fetches the HTTPS certificate on first request
(give it ~30 seconds; DNS must already point at the server).

Check health: `docker compose -f docker-compose.yml -f docker-compose.prod.yml ps` — all six services should be `Up`.

Log in as `admin@demo.com`, `organiser@demo.com`, `user@demo.com` or `buyer@demo.com` with the `DEMO_PASSWORD` you set.
(One-click demo logins are hidden in production.)

## Everyday operations
```bash
alias dc='docker compose -f docker-compose.yml -f docker-compose.prod.yml'
dc logs -f backend                       # live backend logs
git pull && dc up -d --build             # deploy a new version
dc restart backend                       # restart one service
dc down                                  # stop (data is kept); add -v to ALSO delete all data
```
Data lives in Docker volumes (`pgdata`, `caddy_data`). Back up the database with:
```bash
dc exec -T postgres pg_dump -U ticketing ticketing > backup.sql
```

## Security checklist (already applied by `docker-compose.prod.yml`)
- Only ports 80/443 are public; PostgreSQL, Redis, Kafka and the API are not reachable from outside.
- HTTPS with automatic certificate renewal; strong secrets required; demo one-click logins hidden; organiser self-signup off.
- Rate limiting (per user, and per IP on login/register) and CORS restricted to your domain.
- Do **not** run the load-test scripts against the public URL — they register hundreds of fake users and will trip rate limits.

## Troubleshooting
| Symptom | Fix |
|---|---|
| Browser says certificate error | DNS not pointing at the server yet, or ports 80/443 blocked by the cloud firewall. `dc logs caddy` shows the reason. |
| `required variable ... is missing` | A secret is empty in `.env`. |
| Backend keeps restarting | `dc logs backend`; usually too little RAM — use a 4 GB server. |
| Site loads but live seat updates stop | Something between you and the server is buffering streams (corporate proxy); reload the page. |
