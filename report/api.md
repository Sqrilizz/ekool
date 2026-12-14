# eKool API specification (static analysis of 7.6.8)

Sources: `decompile/bundle.hasm`, `decompile/chunks/dataapi.hasm`,
`jadx_out/sources/eu/ekool/app/BuildConfig.java`.
Recovered from bytecode; some request bodies are not verified at runtime.

## 1. Base URLs

| Key | URL | Used for |
|---|---|---|
| `legacy` / `dataApi` | `https://api-v2.ekool.eu/legacy` | feed, homework, timetable, grades, absences, `/person`, `/logout` |
| `api` / `dataApiWithoutLegacy` | `https://api-v2.ekool.eu` | `/user/me`, `/user/profile`, `/user/push-settings`, events, consents, semesters, payments |
| `analytics` | `https://analytics.ekool.eu` | grade analytics |
| `reactions` | `https://api.ekool.eu/v1` | reactions |
| `main` | `https://postikana.ekool.eu/rest/json` | old API |
| auth | `https://login.ekool.eu` | OAuth |

`DataService` creates two `DataApi` instances:
`dataApi = new DataApi(legacy_api_url, ...)`,
`dataApiWithoutLegacy = new DataApi(api_url, ...)`.

## 2. Authorization (OAuth 2.0 + PKCE)

Parameters:
- `client_id` = `qgXNWQ0Zd7y16kDp5J8zavwjEJMY5OV2`
- `redirect_uri` = `ekool://auth`
- `scope` = `mkool-api`
- `code_challenge_method` = `S256`
- `state` is fixed to `123` in the app; a custom client should use random state.

Authorize:
```
GET https://login.ekool.eu/oauth/authorize
  ?client_id=qgXNWQ0Zd7y16kDp5J8zavwjEJMY5OV2
  &redirect_uri=ekool%3A%2F%2Fauth
  &code_challenge=<base64url(sha256(verifier))>
  &response_type=code
  &scope=mkool-api
  &code_challenge_method=S256
  &state=<state>
  #/ru/mobile
```

Code exchange:
```
POST https://login.ekool.eu/oauth/token
Content-Type: application/x-www-form-urlencoded
Accept: application/json

grant_type=authorization_code
&client_id=qgXNWQ0Zd7y16kDp5J8zavwjEJMY5OV2
&code=<code>
&redirect_uri=ekool://auth
&code_verifier=<verifier>
```

Refresh:
```
POST https://login.ekool.eu/oauth/token
Content-Type: application/x-www-form-urlencoded

grant_type=refresh_token
&client_id=qgXNWQ0Zd7y16kDp5J8zavwjEJMY5OV2
&refresh_token=<refresh_token>
```

Token response: `access_token`, `refresh_token`, `expires_in`, `token_type`, `scope`.
The app stores access/refresh in SecureStore and expiry in MMKV; requests use
`Authorization: Bearer <access_token>`. HTTP 401 triggers `refreshAccessTokenSingleFlight`
and one retry.

## 3. Common request bodies

`commonBodyMinimal`:
```json
{ "version": "7.6.8" }
```

`commonBody`:
```json
{
  "version": "7.6.8",
  "personId": 123,
  "userAgent": "Android",
  "localTime": 1797272615834,
  "appType": "MKOOL",
  "checksum": "<md5>"
}
```

`checksum` (`evaluateChecksum`, `bundle.hasm` ~931068):
```
md5(
  (langCode || "") +
  version.split("").reverse().join("") +
  (deviceId || "") +
  (userAgent || "") +
  (pushType || "") +
  version +
  localTime
)
```
For `commonBody` without langCode/deviceId/pushType:
```
md5("8.6.7" + "Android" + "7.6.8" + String(localTime))
```
Android `userAgent` is `"Android"`, `appType` is `"MKOOL"`.

`commonBody` is built in `DataService.commonBody` for `POST /person`,
`/logout` and legacy methods; `commonBodyMinimal` is used by most legacy methods.

Identifiers:
- `/feed/{id}`, `/todolist/{id}`, `/gradesheet/{id}`, `/absences90Days/{id}` use
  `role.studentId` (`appStore.selectedStudentId`);
- `/user/me?...&context_role_id={id}` uses `role.myRoleId`, falling back to `studentId`;
- `/users/{id}/consents` uses `role.personId`;
- `/schools/{id}/events` uses `role.schoolId`.

## 4. Endpoints

### User

| Method | Base | Path | Body / params |
|---|---|---|---|
| POST | legacy | `/person` | `commonBody`; response contains `roles[]` |
| GET | api | `/user/me?platform=mob&context_role_id={roleId}` | — |
| GET | api | `/user/profile` | — |
| GET | api | `/user/push-settings` | — |
| POST | api | `/user/push-settings` | settings object |
| POST | legacy | `/logout` | `commonBody` or `{}` |
| POST | legacy | `/activity` | `{ platform: "mobile" }` |
| POST | legacy | `/push` | push token and settings (FCM) |
| GET | api | `/students/{studentId}/semesters` | — |
| POST | legacy | `/family` | `commonBodyMinimal` |
| POST | legacy | `/disable-advertisements` | `{ version, disable_advertisements: true }` |

### Feed

| Method | Base | Path | Body |
|---|---|---|---|
| POST | legacy | `/feed/{studentId}` | `{ version }` |
| POST | legacy | `/feeditem/{studentId}/{itemId}` | `{ version, itemType }` |

### Homework

| Method | Base | Path | Body |
|---|---|---|---|
| POST | legacy | `/todolist/{studentId}/{startDate}/{endDate}` | `{ version }`; dates `DD.MM.YYYY` |
| POST | legacy | `/paginated/todolist/{studentId}` | `{ version, direction, page, per_page }` |
| POST | legacy | `/todoChange/{...}/{...}` | `{ version, studentId, todoId, todo, ... }` |
| POST | legacy | `/todoroleperson` | `{ version, todoInstitutionId, recipientRoleId, todoPriorityId }` |
| POST | legacy | `/addNewPersonalTask` | `{ version, personId, todoPerson: { name, content, deadline }, todoPriority: { id }, isDone }` |
| POST | legacy | `/updatePersonalTask/{id}` | `{ version, todoPerson: { name, content }, todoPriority, isDone }` |
| POST | legacy | `/saveStudentComments/{...}` | `{ version, personId, comments, commentIsPublic }` |
| POST | legacy | `/todoRolePersonEkoolFile/{...}` | multipart file |
| POST | legacy | `/removeAttachment/{...}/{...}` | — |

### Timetable / lessons

| Method | Base | Path | Body |
|---|---|---|---|
| POST | legacy | `/timetable/{studentId}/{startDate}/{endDate}` | `{ version }`; dates `DD.MM.YYYY` |
| POST | legacy | `/lessons/{studentId}/{startDate}/{endDate}` | `{ version }`; dates `DD.MM.YYYY` |
| POST | legacy | `/paginated/timetable/{studentId}` | `{ version, direction, page, per_page }` |
| POST | legacy | `/paginated/lessons/{studentId}` | `{ version, direction, page, per_page }` |

### Grades

| Method | Base | Path | Body |
|---|---|---|---|
| POST | legacy | `/gradesheet/{studentId}` | `{ version }`; response `data.subjectsList[]`, courses contain `journalId` |
| POST | legacy | `/gradesheet/{studentId}/consolidated/{journalId}` | `{ version }` |
| POST | legacy | `/grades/{studentId}/{gradeId}` | `{ version }` |
| GET | api | `/user/{studentId}/class/{classId}/grade/{gradeId}/details` | — (analytics) |

### Absences

| Method | Base | Path | Body |
|---|---|---|---|
| POST | legacy | `/absences90Days/{studentId}` | `{ version }` |
| POST | legacy | `/lessonEventByAbsence/{studentId}/{absenceId}` | `{ version }` |
| POST | legacy | `/absenceNoticeSend` | `{ version, studentId, ... }` |

### Events and consents

| Method | Base | Path | Body |
|---|---|---|---|
| GET | api | `/schools/{schoolId}/events?filter=published&limit={n}` | — |
| GET | api | `/schools/{schoolId}/events/{eventId}` | — |
| POST | api | `/schools/{schoolId}/events/{eventId}/registered-users/{userId}` | — |
| DELETE | api | `/schools/{schoolId}/events/{eventId}/registered-users/{userId}` | — |
| GET | api | `/users/{personId}/consents?school_id={schoolId}` | — |
| POST | api | `/users/{...}/consents/{...}/mobile?school_id={...}` | `{ data: ... }` |

### Payments / subscription

| Method | Base | Path | Body |
|---|---|---|---|
| POST | legacy | `/premiumPackages` | `{ version, ... }` |
| GET | api | `/mobile-payments/products?device=android` | — |
| POST | legacy | `/mobile-payments/validate` | `{ product_id, receipt, device }` |
| POST | legacy | `/family` | `{ version, ... }` |
| POST | legacy | `/disable-advertisements` | `{ version, disable_advertisements: true/false }` |
| GET | analytics | `/user/{personId}/class/{studentId}/grade/{gradeId}/details` | grade analytics (premium UI) |

### Premium flag

In `POST /legacy/person` every role has `mKoolActivated`.
`setSelectedRole` copies it into `appStore.premiumActivated`; there is no
signature or encryption. Paywalls in the app are client-side checks of
`premiumActivated` (absences tab, grade analytics, Weekly Report, ads).
Paid grade analytics is requested from `analytics.ekool.eu`.
Ads use MMKV key `showing_ads` + `POST /legacy/disable-advertisements`.

The local client (`client/`) has no premium gates; for the patched APK the
modular addon `patches/addon.py` handles this.

## 5. Messaging / WebSocket

- `wss://wsm.ekool.eu/mkool` — messenger WebSocket.
- `https://messaging.ekool.eu`, `https://messaging-api.ekool.eu`.
- The bundle references `MESSAGING_WS_URL`, `messagingUrl`, `messaging_backend_url`.
- The exact WS protocol is not recovered yet; capture it at runtime
  (mitmproxy/Frida).

## 6. Reactions

Base `https://api.ekool.eu/v1`; paths `/reactions`, `/reactions/{...}`.
Same Bearer token; no separate auth.

## 7. Error codes

Unauthorized example:
```json
{"status":false,"errors":[{"code":401,"message":"authorize_failed"}]}
```
HTTP 401: refresh the token and retry the request once.

## 8. Analysis limitations

- Request bodies are reconstructed from `DataService`/`DataApi` object builders;
  the server may require additional fields not visible statically.
- Not verified: WS protocol, exact `push` registration format, multipart uploads,
  payment receipt fields.
- Runtime verification requires a real sign-in; `client/` shows the full server
  response and allows calling any endpoint manually.
