# 5-Minute Demo Script

**Before you start:** open Docker Desktop, double-click `run-local.bat`, wait for `Started TicketingApplication`, then open http://localhost:8080. Open a **second browser window**
(or a private window) for the race demo. Demo accounts, all with password `password123`: `user@demo.com`, `buyer@demo.com`,
`organiser@demo.com`, `admin@demo.com`.

## 0:00 — The problem (30 s)
"When a popular ticket sale opens, thousands of people click the same seats in the same second. The hard part is not
selling tickets, it is *never selling the same seat twice* while staying fast."

## 0:30 — Normal booking (60 s)
1. Log in as `user@demo.com`, open **Neon Nights Live**.
2. Click two seats, press **Hold seats** → point at the 5-minute countdown.
3. Press **Pay** → land on **My tickets** with QR codes. Mention the notification.

## 1:30 — The race (60 s) — the key moment
1. Window A (user) and window B (log in as `buyer@demo.com`) both open the same event.
2. In A, select seat **E5** and hold it. In B, watch seat E5 switch to the hatched "held" pattern **live, without refreshing** (Kafka → SSE).
3. In B, try the same seat anyway (open the page fresh and click it quickly before the update, or use Swagger) → "Someone just
   grabbed that seat."
Say: "Under the hood PostgreSQL row locks decide the winner. Even if the application had a bug, the database refuses a second
ticket for a seat (unique constraint)."

## 2:30 — Payment fails safely (30 s)
Hold seats, tick **Test mode: decline this card**, pay → "Payment failed because the card was declined. Your seats were released and you were not charged.". The seats go back to open (white) instantly.
Say: "That's the saga's compensating step, and the customer is never charged."

## 3:00 — Waiting room (45 s)
Open **Championship Final** (virtual queue). Seats are locked until you **Join the queue**; you are admitted in batches.
Say: "Joining goes through Kafka so order is preserved; capacity-limited admission protects the database."

## 3:45 — Organiser view (45 s)
Log in as `organiser@demo.com` → **Organiser**. Show live revenue, sold/held/available chart, recent bookings.
Show **Door check-in**: paste a ticket code → ✔ Valid; paste again → ⚠ Already used.
(Admin → **Audit trail** shows every event that flowed through Kafka.)

## 4:30 — The proof (30 s)
In a terminal: `node loadtest/oversell-test.mjs --users 1000`
Point at: **duplicates: 0**, **double-click mismatch: 0**, **PASS**. Mention 36 JUnit tests and the resilience test where Kafka
is switched off mid-booking and nothing is lost.

## If something goes wrong
- Page empty / errors: check Docker Desktop is running and the `run-local.bat` window still shows the app running (restart it if not).
- Have `docs/TEST-REPORT.md` and a screen recording ready as a backup.
