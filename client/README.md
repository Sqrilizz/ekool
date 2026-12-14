# mKool Lite

A small local eKool client built on the recovered API.
No dependencies: Node.js 20+ (tested on 26), built-in `http`, `fetch`, `crypto`.

## Run

```bash
cd client
node server.mjs
```

Open <http://127.0.0.1:8787>.

The server binds only to `127.0.0.1` and stores tokens in
`client/.data/tokens.json` (mode `600`). Do not commit `client/.data/`.

## Sign in

1. Click "Open login page" — `login.ekool.eu` opens with PKCE.
2. Sign in to your eKool account.
3. The browser tries to open `ekool://auth?code=...` and shows an error.
   This is expected: copy the **entire URL from the address bar**.
4. Paste it into "Callback URL or code" and click "Finish sign-in".

If the browser does not show the URL, copy only the `code` value from the
address bar — the client accepts it too.

## Features

- `POST /legacy/person` — profile and roles, student selection.
- **Journal (alternative to Päevik)**: grades from the eKool feed — average,
  5–1 distribution, filters by subject and period, subject/date views,
  grade details via `/feeditem/{student}/{id}`, local archive in
  `client/.data/journal-archive.json`.
- **Timetable (external Untis)**: if a role has `timetableUrl`, the server's
  `GET /api/external-timetable` finds the Untis iframe, class page and
  parses the HTML table into JSON: days, lessons with time, subjects,
  teachers, rooms, colours and double lessons.
- **Grade calculator**: current grades manually or from the journal, target
  term grade, average threshold (5→4.5, 4→3.5, 3→2.5, 2→1.5) and remaining
  assignments. Calculates the minimum number of fives and the grades needed.
- Feed, homework (range and pagination), internal timetable/lessons.
- Grades: subjects → courses → consolidated journal.
- Theme: light / dark / OLED (true black).
- Absences and lesson-level details.
- School events with details.
- Consents.
- Push settings: JSON read/write.
- Premium card: `mKoolActivated` per role, local override flag,
  `POST /legacy/disable-advertisements`, grade statistics request.
- API console for any endpoint with the current token.
- Export loaded data to JSON.

## Premium

Premium status comes from `roles[].mKoolActivated` in `POST /legacy/person`
and is checked client-side only. `client/` does not show paywall placeholders
and lets you call any endpoint directly. The "Client override" toggle only
changes the local UI flag; it does not change the account server-side. If
the server enforces Premium (e.g. grade analytics), the request still returns
the real server response.

## How it works

- OAuth 2.0 Authorization Code + PKCE, `client_id` and `scope=mkool-api`
  from the app's `BuildConfig`.
- Access token is refreshed via `refresh_token` on expiry or HTTP 401.
- Legacy methods go to `https://api-v2.ekool.eu/legacy`; profile/events/consents
  to `https://api-v2.ekool.eu`.
- `POST /person` computes an MD5 checksum using the same scheme as the app.

## Journal and server limits

`/legacy/gradesheet/{studentId}` and `/legacy/absences90Days/{studentId}`
return `HTTP 467 Subscription is not valid!` for this school account.
Grades are still available in the feed (`POST /legacy/feed/{studentId}`,
`itemType: 1`): subject, mark, type, teacher, date, test flag, comment/points.
The feed covers roughly the last 30 days; the client saves loaded grades to
the local archive so the journal accumulates history over time.

## Limitations

- Unofficial app; the API may change.
- Messenger (WebSocket), file upload and payments are not implemented.
- Some request bodies were recovered statically and may need extra fields;
  use the API console and raw response output for those.
- Tokens grant access to the eKool account: never expose the server publicly
  or share `client/.data/tokens.json`.
