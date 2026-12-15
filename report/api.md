# eKool API, auth and data model reference (Android 7.6.8)

Static analysis of the 7.6.8 Android bundle/bytecode plus live read-only
verification against a real school account on 2026-12-15.

Sources:
- `decompile/bundle.hasm` (Hermes bytecode disassembly, 52 MB)
- `decompile/chunks/dataapi.hasm`
- `work/decoded/**/BuildConfig.smali`
- `client/server.mjs` (independent implementation)
- live responses recorded in `/tmp/opencode/probes` during analysis (not committed)

No access tokens, passwords or personal response contents are stored here.

Legend:
- **live** — endpoint/method verified against the real server.
- **static** — recovered from bytecode, request body may need extra fields.

## 1. Hosts and build configuration

All values below are embedded in the APK (`eu.ekool.app.BuildConfig`) or in the
JS `DEFAULT_CONFIG` for region `EE`.

| Config key | Value | Purpose |
|---|---|---|
| `ROOT_URL` | `https://ekool.eu` | marketing / web root |
| `API_URL` | `https://api-v2.ekool.eu` | main API (`dataApiWithoutLegacy`) |
| `LEGACY_API_URL` | `https://api-v2.ekool.eu/legacy` | legacy API (`dataApi`) |
| `MAIN_API_URL` | `https://postikana.ekool.eu/rest/json` | legacy v1 API |
| `AUTH_API_URL` | `https://login.ekool.eu` | OAuth 2.0 / PKCE |
| `ANALYTICS_URL` | `https://analytics.ekool.eu` | grade statistics (`402` without Premium) |
| `REACTIONS_API_URL` | `https://api.ekool.eu/v1` | reactions / feedback |
| `MESSAGING_URL` / `MESSAGING_API_URL` | `https://messaging.ekool.eu` | messaging WebView app |
| `MESSAGING_BACKEND_URL` | `https://messaging-api.ekool.eu` | messaging REST (`Authorization-2`) |
| `MESSAGING_WS_URL` | `wss://wsm.ekool.eu/mkool` | messenger WebSocket |
| `SCHOOL_EVENTS_URL` | `https://events.ekool.eu` | school events |
| `COURSE_CHOICES_URL` / `COURSE_URL` | `https://individual-choices.ekool.eu` | course choices WebView |
| `COURSE_CHOICES_URL_NEW` | `https://school.ekool.eu/course-choices` | new course choices WebView |
| `PROFILE_URL` | `https://profile.ekool.eu` | profile web |
| `PROFILE_URL_NEW` | `https://web.ekool.eu/main/profile` | new profile web |
| `CONTACT_URL` | `https://contact.ekool.eu` | contact form |
| `IMAGES_RES_URL` | `https://files.ekool.eu` | images/files CDN |
| `POSTHOG_HOST` | `https://t.ekool.eu` | PostHog proxy host (analytics/session replay) |
| `DEFAULT_REGION` / `DEFAULT_NAME` | `EE` / `Estonia` | default region |
| `VERSION_NAME` / `VERSION_CODE` | `7.6.8` / `409580` | app version |
| `AES_KEY` / `CONSENT_KEY` | `MOeCHd0Hj1rL7pv4D9HSaHf3iaowfCyy` | MMKV / consent encryption key |
| `AUTH_CLIENT_ID` | `MZoKgrWNvkjeV2DNnDxAB16pJXmqPG5a` | legacy OAuth client |
| `AUTH_CLIENT_ID_PKCE` | `qgXNWQ0Zd7y16kDp5J8zavwjEJMY5OV2` | mobile PKCE client (`scope=mkool-api`) |
| `AUTH_CLIENT_SECRET` | `KG9ne4JYxzTmFn46w03byfYPBn2uSnMbza7VWlnf` | secret embedded in app |
| Intercom | app id `p8pszrzz`, Android key `android_sdk-52d45d3c...` | support chat |
| PostHog | key `phc_tTryCivNKJDSDPGjHQLQpUqjN2bLuEmccSVmafkicKRS` | analytics key |
| `DATA_VALIDATION_ENFORCEMENT_ENABLED` | `true` | rollout flag (string) |
| `DATA_VALIDATION_ENFORCEMENT_ROLLOUT_IDS` | `0,1,2,3,4,5,6,7,8,9` | rollout ids |

Other hosts referenced by the JS bundle:
- `https://files.ekool.eu` — file/image CDN (`/attachments/` paths are WebView/bridge, not API v2).
- `https://t.ekool.eu` — PostHog ingestion (`/batch/`, `/flags/?v=2`, `/api/surveys/?token=...`, `/i/v1/*` OTLP logs/metrics/traces).
- `https://events.ekool.eu` — school events web.
- `https://buy.itunes.apple.com/...` — iOS subscription management (not used on Android).
- `fcm.googleapis.com` — Firebase Cloud Messaging.
- `clients3.google.com/generate_204` — network reachability check.

## 2. Request envelopes and checksum

Most requests:

```json
{ "version": "7.6.8" }
```

or `commonBody`:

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

Checksum (`evaluateChecksum` in `bundle.hasm`):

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
`commonBodyMinimal` (`{version}`) is used by most legacy methods.
Observed live: `POST /legacy/person` and legacy read endpoints accept
`{"version":"7.6.8"}`; `commonBody` is still used by the app for `/person`,
`/logout` and certain legacy writes.

Response envelopes:

- API v2 (`api-v2.ekool.eu` and `{...}` endpoints): `{ "status": true, "meta": ..., "data": ... }`.
- Legacy endpoints: sometimes raw data (`feed` is an array; `todolist`/`timetable`/`lessons` return `{eventList, weekNo, ...}`; `gradesheet` returns `{subjectsList: [...]}`; `consolidated`/`grades` return objects/arrays).
- Errors: `{ "status": false, "errors": [ { "code": 401, "message": "..." } ] }` or Laravel-style validation `{ "errors": [ { "field": "direction", "message": ["The selected direction is invalid."] } ] }`.

Observed error codes:
- `401` unauthorized / expired token.
- `402` analytics grade statistics (Premium/HTML paywall).
- `403` consents for minors (`not-18`).
- `467` `Subscription is not valid!` for `/legacy/gradesheet/{id}`,
  `/legacy/absences90Days/{id}`, `/legacy/grades/{id}/{gradeId}` on a non-Premium school account.
- `404` wrong base/path (e.g. `/legacy/mobile-payments/products` does not exist; use API base).

## 3. Authentication and session

### 3.1 OAuth 2.0 Authorization Code + PKCE

Native constants:
- `auth_api_url = https://login.ekool.eu`
- `auth_client_id_pkce = qgXNWQ0Zd7y16kDp5J8zavwjEJMY5OV2`
- `redirect_uri = ekool://auth`
- `scope = mkool-api`
- `state = 123` (fixed in app; use random in a new client)
- PKCE `S256`; verifier stored in SecureStore key `pkceVerifier`.

Authorize URL (built by `AuthService.authUrl`):

```
GET https://login.ekool.eu/oauth/authorize?
  client_id=qgXNWQ0Zd7y16kDp5J8zavwjEJMY5OV2&
  redirect_uri=ekool://auth&
  code_challenge=<base64url(sha256(verifier))>&
  response_type=code&
  scope=mkool-api&
  code_challenge_method=S256&
  state=123#/<lang2>/mobile
```

`<lang2>` is the first two characters of the app language (`et`, `en`, `ru`, ...).
The AuthApi also knows a web callback URL: `https://login.ekool.eu/callback?code=<code>`.
Deep link handler accepts `ekool://auth?code=...` (intent-filter in AndroidManifest).

Token exchange:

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

Token response fields: `access_token`, `refresh_token`, `expires_in`,
`token_type`, `scope`.
Native stores:
- access token: `KeychainService.saveAccessToken` → SecureStore key `access`
  plus `AppStore.setAccessToken`
- refresh token: SecureStore key `refresh`
- expiry: MMKV `access_token_expires_at_ms` via `StorageService.saveAccessTokenExpiryFromExpiresIn`
- `verification` → SecureStore key `verification` (if returned)
- `consumed_auth_code` in MMKV prevents code replay.

### 3.2 Refresh and 401 retry

`HttpClient` wraps axios with `baseURL`, 30 s timeout, `Accept: application/json`,
and an auth header key (default `Authorization`; for messaging backend it is
`Authorization-2`). On request it adds `Bearer <accessToken>`.

On HTTP 401 from an authenticated request (`refreshAuthTokenAndRetry`):
1. Calls `refreshAccessTokenSingleFlight` (single in-flight promise).
2. Reads `refresh_token` (`getRefreshToken`); if missing returns `{ok:false,status:401}`.
3. Sends to `<auth_api_url>/oauth/token`:

```
POST https://login.ekool.eu/oauth/token
Accept: application/json
Content-Type: application/x-www-form-urlencoded

grant_type=refresh_token
&client_id=qgXNWQ0Zd7y16kDp5J8zavwjEJMY5OV2
&refresh_token=<refresh_token>
```

4. Retries up to 3 attempts for network/5xx; stops on HTTP 400/401.
5. Saves new `access_token`, `refresh_token` (if returned), `expires_in` and retries original request once.

`AuthService.logout()` calls `forceLogout()` and the DataApi `logout` method
(`POST /legacy/logout`) to invalidate server session; local tokens are cleared.

### 3.3 Storage keys (from `StorageService` / `KeychainService`)

SecureStore: `access`, `refresh`, `pkceVerifier`, `verification`.
MMKV keys observed in JS:
`app_region`, `app_language`, `dark_mode`, `dark_mode_manually_toggled`,
`announcement_calendar`, `announcement_feed`, `data_verification`,
`first_launch`, `is_calendar_list_view`, `grades_filter_data`,
`grades_sort_data`, `selected_student`, `showing_ads`,
`last_activity_ping_at_ms`, `access_token_expires_at_ms`,
`consumed_auth_code`, `notification_*`, `trial_modal_timestamp`,
`welcome_selected_country`, `app_review_data`, `absence`, `grades`,
`messages`, `notices`, `region_config`, `region_staging_config`, `app_region`.

### 3.4 Context identifiers

- `role.studentId` → most `/legacy/.../{id}` paths (`/feed`, `/todolist`,
  `/timetable`, `/lessons`, `/gradesheet`, `/absences90Days`, `/grades`).
- `role.myRoleId` → `context_role_id` query for `/user/me`.
- `role.personId` → `/users/{id}/consents`, analytics user id.
- `role.schoolId` → `/schools/{id}/events`, consents `school_id`.
- `person.id` (from `/legacy/person`) → messenger WebSocket `user_id`.
- `role.personId`/`role.studentId` naming differs between web and mobile; always
  check the actual response from `POST /legacy/person`.

## 4. Identity / profile models

### POST /legacy/person (live)

Request: `commonBody` or `{version}`. Response (top-level keys live):
`id`, `name1`, `name2`, `profileImgFn`, `premium`,
`premiumPackageType`, `expirationDate`, `recurring`, `adData`, `roles`,
`hide_ads`, `trial_available`, `email_verified_at`, `langCode`.

Role object keys (live):
`allowedPersonId`, `curriculumTypeId`, `firstName`, `gender`, `isMe`,
`lastName`, `mKoolActivated`, `myRoleId`, `newAbsences`, `newFeedEvents`,
`newGrades`, `newNotificationsAmount`, `newTodos`, `personId`, `schoolId`,
`schoolName`, `studentId`, `timetableUrl`, `userProfileImgFn`.

Notes:
- `mKoolActivated` is the client-side Family Premium flag; `premium` and
  `adData.hasPremium` are also used by the client. Server-side checks remain.
- `timetableUrl` points to the school's external timetable page (Untis/HTML).
- The app supports multiple roles (parent/student) and multiple children; select
  one by `selectedStudentId` and keep `myRoleId` for user/me.

### GET /user/me?platform=mob&context_role_id={roleId} (live, base `api`)

Response wrapper `{status, meta, data}`; `data` keys:
`id`, `firstname`, `lastname`, `lang_code`, `profile_picture`, `school_id`,
`group_id`, `country` (dict), `support_chat_id`, `banner_v3_seen`,
`banner_class_teacher_v3_seen`, `last_v3_banner_seen`,
`last_class_teacher_v3_banner_seen`, `journal_block_hidden`,
`email_verified_at`, `intercom_jwt`.

### GET /user/profile (live, base `api`)

`data` keys: `address`, `birth_day`, `country`, `diet`, `email`, `firstname`,
`gender`, `id`, `id_code`, `lang_code`, `lastname`, `person_verified_at`,
`phone`, `profile_migration_notice_shown`, `profile_picture`,
`support_chat_id`, `uses_2fa`, `wishes_ekool_news`.

### GET/POST /user/push-settings (live, base `api`)

GET response: `{status, meta, data: {data: [{id, name, enabled}], code, success}}`.
Observed names: `FEED` (1), `ABSENCE` (2), `TODO` (3), `NOTICE` (4),
`MESSAGE` (5), `EVENT` (6), `GRADE` (7).
POST body: object with updated settings (static; mirror same structure).

### GET /students/{studentId}/semesters (live, base `api`)

`{status, meta, data: [{end_date, id, is_term_having_final_exam, name,
percentage_of_grade, start_date}]}`.

## 5. Feed, tasks, lessons, timetable

### POST /legacy/feed/{studentId} (live)

Request `{version}`. Response is a JSON array of mixed items sorted by
`orderSeq` descending. Observed item types in one real feed: `1, 5, 6, 12, 14, 20`.

Common fields: `id`, `orderSeq`, `itemType`, `actionType`, `hot`, `lastModified`.

| itemType | Meaning | Observed fields |
|---|---|---|
| `1` | grade / graded event | `gradeTypeId`, `gradeTypeAdditionalDesc`, `abbr`, `amendment`, `authorName`, `test`, `lessonDate`, `subjectName`, `subjectId`, `termName`, `termId`, `textContent`, `hasStatistics`, `gradeInPoints`, `maxPoints`, `published`, `createdDateTime`, `createdTimestamp`, `studyYearId`, `journalEventName`, `journalEventDescription`, `fileName`, `statistics` |
| `5` | school notice / message | `authorName`, `title`, `content` |
| `6` | absence note | `status`, `textContent`, `startDate`, `endDate`, `authorName` |
| `12` | system notification (`notification_type: weekly_report_promotion`) | `modified`, `eventTime`, `title`, `content`, `link`, `image`, `school_id`, `school_name`, `locale`, `metadata` (`dict`), string `id` |
| `14` | school event notification (`notification_type: school_event`) | same as 12, `link`/`image` nullable, `metadata` dict |
| `20` | feed ad slot metadata | `unit` (e.g. AdMob `/.../mkool_feed_1_2`), `size` (e.g. `[600, 500]`) |

Observed grade `gradeTypeId` values: `1, 2, 5, 8, 9, 16, 17`.
Observed `abbr` values: `2, 3, 4, 5, H, R`.
`hasStatistics=true` on many grades but `statistics` is `null` without
Premium/analytics access.

### POST /legacy/feeditem/{studentId}/{itemId} (live)

Request: `{version, itemType}`. Response envelope:
`{lastEvent: <feed item>, dbGrade: <item or null>, previousEvents: [...], statistics: <object|null>}`.
For grade items `lastEvent` and `dbGrade` contain the grade fields listed above.
For types 5/6 `dbGrade` is `null`.
Live probes for types 12/14/20 returned 404/400 (feeditem details not backed).

### POST /legacy/todolist/{studentId}/{startDate}/{endDate} (live)

Dates `DD.MM.YYYY`. Request `{version}`. Response:
`{eventList: [...], startDate, endDate, weekNo, orderTimestampLong}`.
Task item keys (live):
`id`, `institutionId`, `todoRolePersonId`, `title`, `content`, `subjectName`,
`authorName`, `typeId`, `isDone`, `isGraded`, `isTest`, `isHot`,
`orderTimestampLong`, `deadLine`, `added`, `commentIsPublic`,
`allowStudentSubmission`, `teacherAttachments`, `studentAttachments`, `comments`.
Attachment item: `{fileName, sha, size, url}`.

### POST /legacy/lessons/{studentId}/{startDate}/{endDate} (live)

Request `{version}`. Response `{startDate, endDate, weekNo, eventList, orderTimestampLong}`.
Lesson event keys: `id`, `courseName`, `subjectName`, `name`, `authorName`,
`eventDate` (ms timestamp), `lessonNumber`, `events` (list), `lesson_type:
{id, name}`, `attachments` (list, same attachment shape).
Observed `lesson_type.name`: `regular_lesson`; JS localization also defines:
`e_lesson`, `distance_learning`, `guest_lesson`, `hybrid_lesson`,
`independent_study`, `outdoor_lesson`, `practical_lesson`, `project_lesson`,
`regular_lesson`.

### POST /legacy/timetable/{studentId}/{startDate}/{endDate} (live wrapper, empty data)

Request `{version}`. Response `{eventList: [...], weekNo}`.
On the verified student account the raw server returns an empty `eventList`;
the school timetable is actually external (`role.timetableUrl`, Untis HTML). The
app's `Kalender → Tunniplaan` screen is populated by our in-APK Untis parser
(see `patches/android/TimetableNative.java`) and the weekly report analogue.

### Paginated calendar endpoints (static bodies, live validation)

- `POST /legacy/paginated/todolist/{studentId}`
- `POST /legacy/paginated/lessons/{studentId}`
- `POST /legacy/paginated/timetable/{studentId}`

Body shape: `{version, direction, page, per_page}`; the server validates
`direction` (`400 The selected direction is invalid.` for guessed values,
valid enums are chosen by the app UI). Responses return `{data, ...}` /
list wrappers depending on endpoint.

Other task endpoints (static, bodies built in `DataService`):
- `POST /legacy/todoChange/{studentId}/{todoId}` — `{version, studentId, todoId, todo, ...}` (toggle/change state)
- `POST /legacy/todoroleperson` — `{version, todoInstitutionId, recipientRoleId, todoPriorityId}`
- `POST /legacy/addNewPersonalTask` — `{version, personId, todoPerson: {name, content, deadline}, todoPriority: {id}, isDone}`
- `POST /legacy/updatePersonalTask/{id}` — `{version, todoPerson: {name, content}, todoPriority, isDone}`
- `POST /legacy/removePersonalTask/{id}`
- `POST /legacy/saveStudentComments/{...}` — `{version, personId, comments, commentIsPublic}`
- `POST /legacy/todoRolePersonEkoolFile/{...}` — multipart upload
- `POST /legacy/removeAttachment/{...}/{...}`

## 6. Grades, absences, statistics

### Gradesheet / grades (live: 467, static response shapes)

- `POST /legacy/gradesheet/{studentId}` → `{subjectsList: [{subjectId, subjectName, courses: [{journalId, id, name, courseName}]}]}`.
- `POST /legacy/gradesheet/{studentId}/consolidated/{journalId}` → array of grade objects for that subject.
- `POST /legacy/grades/{studentId}/{gradeId}` → grade details object.
- `POST /legacy/grades/{...}/{...}` returned `467 Subscription is not valid!` on the verified account.

Grade object fields (from feed itemType 1 + feeditem dbGrade):
`id`, `itemType`, `orderSeq`, `lastModified`, `actionType`, `hot`,
`gradeTypeId`, `gradeTypeAdditionalDesc`, `abbr`, `amendment`,
`authorName`, `test`, `lessonDate`, `subjectName`, `subjectId`, `termName`,
`termId`, `textContent`, `hasStatistics`, `gradeInPoints`, `maxPoints`,
`published`, `createdDateTime`, `createdTimestamp`, `studyYearId`,
`journalEventName`, `journalEventDescription`, `fileName`, `statistics`.

Grade type localization keys (from i18n):
`Lesson`/`Test`/`Exam`/`Course`/`Term`/`Annual`/`TermExam`/`StateExam`/
`Graduation`/`OtherAggr`/`Assessment`/`Behaviour*`/`Diligence*`.
Numeric `gradeTypeId` values observed live: `1, 2, 5, 8, 9, 16, 17`.

Fallback when `gradesheet`/`grades` are blocked: build subjects and grades from
`POST /legacy/feed/{studentId}` (`itemType == 1`), use `feeditem` for details.
This is what the in-APK native interceptor and `client/` do.

### Absences (live: 467, static shapes)

- `POST /legacy/absences90Days/{studentId}` → array of absence entries.
- `POST /legacy/lessonEventByAbsence/{studentId}/{absenceId}` → detail object.
- `POST /legacy/gradesheet` and `/absences90Days` both returned `467` on the verified account.
- `POST /legacy/absenceNoticeSend` — `{version, studentId, ...}` (create absence note; static).

Absence entry fields used by the app:
`id`, `orderSeq`, `createdTimestamp`, `subjectName`, `reason`, `teacherName`,
`authorName`, `details:{teacherName, reason}`, `status`, `startDate`, `endDate`,
`textContent`.
Fallback: absence notes from feed `itemType == 6` (`textContent`, `startDate`,
`endDate`, `authorName`, `status`).

### Grade analytics (live: 402)

- `GET https://analytics.ekool.eu/user/{personId}/class/{studentId}/grade/{gradeId}/details`
  (arguments statically recovered from `DataApi.getGradeStatistics`).
- Raw response: HTTP 402 HTML paywall
  "Hinnete statistika nägemiseks aktiveerige palun Perepakett."
- Paywalled by the server; client-side Premium spoof does not unlock it.

## 7. Events, consents, payments, ads, premium

### Events (base `api`, live)

- `GET /schools/{schoolId}/events?filter=published&limit={n}`
  Response `{status, meta: {current_page, last_page, total}, data: [event]}`.
- `GET /schools/{schoolId}/events/{eventId}`
  Event keys: `id`, `title`, `description`, `start_date`, `end_date`,
  `location`, `fee`, `image`, `institution_id`, `school_name`, `status`,
  `is_public`, `can_edit`, `creator_person_id`, `created_at`, `updated_at`,
  `deleted_at`, `max_participants`, `seats_left`,
  `registration_required`, `registration_expiration_date`,
  `parent_children_registration`, `study_year_id`, `target_users`, `audience`,
  `target_user` (detail adds `audience`, `target_user`).
- `POST /schools/{schoolId}/events/{eventId}/registered-users/{userId}`
- `DELETE /schools/{schoolId}/events/{eventId}/registered-users/{userId}`

### Consents (base `api`, live)

- `GET /users/{personId}/consents?school_id={schoolId}`
  Live response for a minor account: HTTP 403 `{status:false, errors:[{code:403,
  message:"not-18"}]}`; adult/eligible accounts receive consent arrays.
- `POST /users/{personId}/consents/{consentId}/mobile?school_id={schoolId}`
  body `{data: ...}`.

### Premium / payments / ads (base `api` or `legacy` as noted)

- `POST /legacy/premiumPackages` (legacy) — static; live legacy returned 404 for
  `GET /premiumPackages`, so use POST.
- `GET https://api-v2.ekool.eu/mobile-payments/products?device=android` (live)
  → `{status, meta, data: {features: [...], products: [{product_id, name,
  descriprion, price_id, price:{unit_amount,currency,monthly,yearly},
  recurring_interval}], trial:{available,duration}}}`.
  Observed features: `absence_patrol`, `grade_patrol`,
  `upcomming_test_notification`, `weekly_report`, `grade_statistics`,
  `add_free`. Products: `premium_monthly_w_trial`, `premium_yearly_w_trial`.
- `POST /legacy/mobile-payments/validate` — `{product_id, receipt, device}`.
- `POST /legacy/family` — `{version, ...}`.
- `POST /legacy/disable-advertisements` — `{version, disable_advertisements: true/false}`.
- `POST /legacy/push` / `POST /legacy/push` (setPushSetting/updatePushConfig) — FCM/push config payload.
- `POST /legacy/activity` — `{platform: "mobile"}` (activity ping).
- `POST /legacy/logout` — logout/invalidate session.

### Ad SDK / analytics hosts

- Google Mobile Ads units: Android app id `eu.ekool.app`, feed banners
  `mkool_feed_1_2`, `mkool_feed_2_2`, test example units `/6499/example/...`.
- `react-native-google-mobile-ads`; mediation hosts listed in `patches/addon.py`.
- PostHog: `https://t.ekool.eu` with `/batch/`, `/flags/?v=2`,
  `/api/surveys/?token=...`, `/i/v1/{logs,metrics,traces}` and session replay
  (enabled in BuildConfig).
- Intercom app id `p8pszrzz`, Android key in BuildConfig; `contact.ekool.eu`.

## 8. Messaging and WebSockets (live verified)

### REST

- Host: `https://messaging-api.ekool.eu`
- Auth header for `MessagingApi`: **`Authorization-2: Bearer <access_token>`**
  (not `Authorization`; from `new HttpClient(url, authConfig, 'Authorization-2')`).
- `GET /api/v2/users/me/unread` (live 200):
  `{"data":{"unread_count":127},"success":true}`.

### WebSocket

- URL: `wss://wsm.ekool.eu/mkool` (from `MESSAGING_WS_URL`).
- Connection opened by `MessagingService.openSocketConnection()` after person loads.
- On open, `registerSocketConnection(person.id)` sends JSON:

```json
{
  "api": "register",
  "user_id": "<person.id>",
  "access_token2": "Bearer <access_token>"
}
```

Live server responds `["OK"]`. The app retries send every 3 s while socket is open
(if initial send occurs before readyState OPEN).
- App pings every 60 s: `{"api":"ping"}` → server replies `["pong"]`.
- Incoming message actions parsed client-side:
  - `newMessage` with `data.author_user_id` → increments unread count if author != current person
  - `messageRead` with `data.count` → decrements unread count (min 0)
  - `readAll` → unread count = 0
- Close: manual close code `4000`; unexpected close clears socket and reconnects after 30 s.

### Messaging WebView

The actual chat UI is a React Native WebView pointing at
`https://messaging.ekool.eu/#/?token2=<access_token>&locale=<appLang>`
(optionally `&theme=dark` when dark mode is enabled; base URL from
`messaging_url`). Native app handles attachments/links via WebView bridge and
unread counter via REST/WS above.

## 9. Reactions and course choices

### Reactions (base `https://api.ekool.eu/v1`, static + strings)

`ReactionApi` methods (called for lessons and tasks):
- `GET /users/{userId}/classes/{classId}/{lessons|tasks}/reactions?filter_groups[{group}][{kind}_ids][]=<id>&...&page={page}`
- `POST /users/{userId}/classes/{classId}/{lessons|tasks}/{targetId}/reactions`
  body `{reaction_type_id}` (add feedback/reaction)
- `DELETE /users/{userId}/classes/{classId}/{lessons|tasks}/{targetId}/reactions/{reactionId}`
- Uses standard `Authorization: Bearer` auth.

### Course choices WebViews

- Old: `https://individual-choices.ekool.eu`
- New: `https://school.ekool.eu/course-choices`
- URL built with `?standalone=true&token=<access_token>&lang=<appLang>&context_role_id=<roleId>` (+ `&theme=dark`).

## 10. Complete endpoint inventory (generated from DataApi)

DataApi methods (44 total, in array order; first is `getPerson`, then indices
1..43 as listed):

| # | Method key | HTTP | Base | Path (with params) | Payload / query |
|---|---|---|---|---|---|
| 0 | `getPerson` | POST | legacy | `/person` | `commonBody` |
| 1 | `setPushSetting` | POST | legacy | `/push` | payload |
| 2 | `getFeed` | POST | legacy | `/feed/{roleId}` | `{version}` |
| 3 | `getFeedItem` | POST | legacy | `/feeditem/{roleId}/{itemId}` | `{version, itemType}` |
| 4 | `getTasks` | POST | legacy | `/todolist/{roleId}/{start}/{end}` | `{version}` |
| 5 | `getTasksPaginated` | POST | legacy | `/paginated/todolist/{roleId}` | `{version, direction, page, per_page}` |
| 6 | `getLessons` | POST | legacy | `/lessons/{roleId}/{start}/{end}` | `{version}` |
| 7 | `getLessonsPaginated` | POST | legacy | `/paginated/lessons/{roleId}` | `{version, direction, page, per_page}` |
| 8 | `getTimetable` | POST | legacy | `/timetable/{roleId}/{start}/{end}` | `{version}` |
| 9 | `getTimetablePaginated` | POST | legacy | `/paginated/timetable/{roleId}` | `{version, direction, page, per_page}` |
| 10 | `updateTaskState` | POST | legacy | `/todoChange/{roleId}/{todoId}` | `{version, studentId, todoId, todo, ...}` |
| 11 | `addTaskRolePerson` | POST | legacy | `/todoroleperson` | `{version, todoInstitutionId, recipientRoleId, todoPriorityId}` |
| 12 | `saveTaskComment` | POST | legacy | `/saveStudentComments/{...}` | `{version, personId, comments, commentIsPublic}` |
| 13 | `uploadFile` | POST | legacy | `/todoRolePersonEkoolFile/{...}` | multipart file |
| 14 | `removeFile` | POST | legacy | `/removeAttachment/{...}/{...}` | — |
| 15 | `createPersonalTask` | POST | legacy | `/addNewPersonalTask` | `{version, personId, todoPerson, todoPriority, isDone}` |
| 16 | `updatePersonalTask` | POST | legacy | `/updatePersonalTask/{id}` | `{version, todoPerson, todoPriority, isDone}` |
| 17 | `removePersonalTask` | POST | legacy | `/removePersonalTask/{id}` | — |
| 18 | `getGradeSubjects` | POST | legacy | `/gradesheet/{roleId}` | `{version}` |
| 19 | `getGradesByJournal` | POST | legacy | `/gradesheet/{roleId}/consolidated/{journalId}` | `{version}` |
| 20 | `getGradeDetails` | POST | legacy | `/grades/{roleId}/{gradeId}` | `{version}` |
| 21 | `getGradeStatistics` | GET | analytics | `/user/{personId}/class/{studentId}/grade/{gradeId}/details` | — |
| 22 | `getSemesters` | GET | api | `/students/{roleId}/semesters` | — |
| 23 | `getAbsences` | POST | legacy | `/absences90Days/{roleId}` | `{version}` |
| 24 | `getAbsenceDetails` | POST | legacy | `/lessonEventByAbsence/{roleId}/{absenceId}` | `{version}` |
| 25 | `sendAbsenceNote` | POST | legacy | `/absenceNoticeSend` | `{version, studentId, ...}` |
| 26 | `getPremiumPackages` | POST | legacy | `/premiumPackages` | `{version, ...}` |
| 27 | `getPremiumPackagesNew` | GET | api | `/mobile-payments/products?device={device}` | — |
| 28 | `getFamily` | POST | legacy | `/family` | `{version, ...}` |
| 29 | `validatePurchase` | POST | legacy | `/mobile-payments/validate` | `{product_id, receipt, device}` |
| 30 | `updatePushConfig` | POST | legacy | `/push` | payload |
| 31 | `logout` | POST | legacy | `/logout` | `commonBody` / `{}` |
| 32 | `disableAdvertisements` | POST | legacy | `/disable-advertisements` | `{version, disable_advertisements}` |
| 33 | `getEventDetails` | GET | api | `/schools/{schoolId}/events/{eventId}` | — |
| 34 | `registerForEvent` | POST | api | `/schools/{schoolId}/events/{eventId}/registered-users/{userId}` | — |
| 35 | `unregisterForEvent` | DELETE | api | `/schools/{schoolId}/events/{eventId}/registered-users/{userId}` | — |
| 36 | `getAllEvents` | GET | api | `/schools/{schoolId}/events?filter=published&limit={n}` | — |
| 37 | `getUserMe` | GET | api | `/user/me?platform=mob&context_role_id={roleId}` | — |
| 38 | `pingActivity` | POST | legacy | `/activity` | `{platform:"mobile"}` |
| 39 | `getProfileData` | GET | api | `/user/profile` | — |
| 40 | `getPushSettingsData` | GET | api | `/user/push-settings` | — |
| 41 | `updatePushSettingsData` | POST | api | `/user/push-settings` | settings object |
| 42 | `getAllConsents` | GET | api | `/users/{personId}/consents?school_id={schoolId}` | — |
| 43 | `updateConsentResponse` | POST | api | `/users/{personId}/consents/{consentId}/mobile?school_id={schoolId}` | `{data: ...}` |

Non-DataApi services:
- `MessagingApi`: `GET https://messaging-api.ekool.eu/api/v2/users/me/unread` (`Authorization-2`).
- `ReactionApi`: reactions endpoints on `https://api.ekool.eu/v1` (section 9).
- `AuthApi`: `POST https://login.ekool.eu/oauth/token`.
- `GET https://analytics.ekool.eu/...` (402 without Premium).
- WebSockets: `wss://wsm.ekool.eu/mkool`; WebView URLs (section 8, 9).

## 11. Rewrite blueprint (for a clean native client)

Minimum state needed for a rewrite:
- `ConfigStore`: active region config (hosts/client ids from BuildConfig/DEFAULT_CONFIG),
  auth tokens, selected role/student, language, dark mode.
- `Person`: `id`, roles[], `premium`, `adData`; select role with `studentId`,
  `myRoleId`, `personId`, `schoolId`.
- `AuthService`: PKCE authorize + callback listener for `ekool://auth`,
  token exchange, refresh single-flight, logout.
- `HttpClient`: base URL switch (`legacy` = `/legacy`, `api` = root,
  `analytics`, `messaging`), `Authorization` (or `Authorization-2` for
  messaging), JSON body, common checksum, 401 refresh-and-retry once.
- Repositories/screens:
  - Feed (`/feed`) + details (`/feeditem`) — cards by `itemType`.
  - Journal: gradesheet/consolidated/grades with feed fallback; calculator is
    local math over grade numbers.
  - Absences: absences90Days/lessonEventByAbsence with feed type 6 fallback.
  - Calendar: tasks/todolist + lessons + timetable (external Untis parser when
    school has no timetable events).
  - Events & consents (`/schools`, `/users/.../consents`).
  - Account: user/me, profile, push-settings, premium/packages, family,
    disable-ads, logout.
  - Messages: WebView (`messaging.ekool.eu/#/?token2=...&locale=...`) + unread
    REST + WS register/ping/actions.
  - Reactions: `api.ekool.eu/v1` endpoints.
- Storage: SecureStore-equivalent encrypted prefs for tokens/PKCE; local cache
  for grade archive, timetable, offline views.

Server-side limits to remember:
- Grade analytics (`402`) and full gradebook/absences (`467`) depend on the
  account/server subscription; a rewrite must either require a real Family
  Premium subscription or use the feed fallback (same as current mod/client).
- Messaging chat UI/data is currently a WebView app; only unread count and WS
  notifications are easy native endpoints until the messaging REST/WS message
  schema is fully captured at runtime.
