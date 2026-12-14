"""Modular mitmproxy patch system for the eKool Android app (7.6.8).

Controlled by patches/config.json (re-read on every request, no restart needed):

  premium             - sets roles[].mKoolActivated=true in POST /legacy/person
  ads_block           - returns 204 for known ad/mediation hosts
  journal_from_feed   - synthesizes /legacy/gradesheet, /consolidated, /grades
                        and /absences90Days from the real /legacy/feed data
  timetable_redirect  - rewrites role.timetableUrl to our local parsed
                        Untis timetable page (timetable_base)

Only eKool and ad hosts are TLS-intercepted; all other hosts are tunneled
untouched via mitmproxy --ignore-hosts (see patchctl.sh).
"""

from __future__ import annotations

import calendar
import datetime
import html
import json
import re
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

from mitmproxy import http

BASE_DIR = Path(__file__).resolve().parent
CONFIG_PATH = BASE_DIR / "config.json"
LOG_PATH = Path("/tmp/opencode/mkool-patches.log")

API_HOST = "api-v2.ekool.eu"
FEED_CACHE_SECONDS = 30
_timetable_cache_seconds = 120
_feed_cache: dict[str, tuple[float, list[dict], dict[str, int]]] = {}
_role_timetable_urls: dict[str, str] = {}
_untis_cache: dict[str, tuple[float, dict]] = {}
_full_feed_cache: dict[str, tuple[float, list[dict]]] = {}
_student_info: dict[str, dict] = {}
_auth_token: str = ""
STATE_PATH = BASE_DIR / ".state.json"
CLIENT_TOKEN_PATH = BASE_DIR.parent / "client" / ".data" / "tokens.json"
CLIENT_ARCHIVE_PATH = BASE_DIR.parent / "client" / ".data" / "journal-archive.json"


def _load_state() -> None:
    try:
        saved = json.loads(STATE_PATH.read_text(encoding="utf-8"))
        students = saved.get("students") if isinstance(saved, dict) else None
        if isinstance(students, dict):
            for key, value in students.items():
                if isinstance(value, dict):
                    _student_info[str(key)] = value
    except (OSError, ValueError):
        pass


def _save_state() -> None:
    try:
        STATE_PATH.write_text(json.dumps({"students": _student_info}, ensure_ascii=False, indent=2), encoding="utf-8")
    except OSError:
        pass


def _load_fallback_token() -> str:
    try:
        data = json.loads(CLIENT_TOKEN_PATH.read_text(encoding="utf-8"))
        token = data.get("access_token")
        expires = data.get("expires_at")
        if token and (not expires or float(expires) > time.time() * 1000):
            return str(token)
    except (OSError, ValueError, TypeError):
        pass
    return ""


def current_auth() -> str:
    global _auth_token
    if not _auth_token:
        _auth_token = _load_fallback_token()
    return _auth_token


_load_state()

AD_HOST_PARTS = (
    "doubleclick.net",
    "googlesyndication.com",
    "googleadservices.com",
    "admob.com",
    "applovin.com",
    "inmobi.com",
    "unityads.unity3d.com",
    "chartboost.com",
    "vungle.com",
    "mopub.com",
    "mediation.goog",
    "amazon-adsystem.com",
    "criteo.com",
    "appnext.com",
    "fyber.com",
    "ironsrc.com",
    "supersonicads.com",
    "tapjoy.com",
)


def log(message: str) -> None:
    try:
        LOG_PATH.parent.mkdir(parents=True, exist_ok=True)
        with LOG_PATH.open("a", encoding="utf-8") as fh:
            fh.write(f"{time.strftime('%H:%M:%S')} {message}\n")
    except OSError:
        pass


def load_config() -> dict:
    defaults = {
        "premium": True,
        "ads_block": True,
        "journal_from_feed": True,
        "timetable_native": True,
        "timetable_redirect": True,
        "timetable_base": "http://127.0.0.1:8787",
        "timetable_class": "9B",
        "timetable_url": "https://laagna.tln.edu.ee/oppetoo/tunniplaan/",
        "weekly_report_analog": True,
        "absences_from_notes": True,
        "app_version": "7.6.8",
    }
    try:
        defaults.update(json.loads(CONFIG_PATH.read_text(encoding="utf-8")))
    except (OSError, ValueError):
        pass
    return defaults


def is_ad_host(host: str) -> bool:
    lowered = host.lower()
    return any(part in lowered for part in AD_HOST_PARTS)


def request(flow: http.HTTPFlow) -> None:
    global _auth_token
    config = load_config()
    host = flow.request.pretty_host
    if host == API_HOST:
        auth = _auth_header(flow)
        if auth:
            _auth_token = auth
    if config.get("ads_block") and is_ad_host(host):
        log(f"ads blocked: {flow.request.method} {host}{flow.request.path}")
        flow.response = http.Response.make(
            204,
            b"",
            {
                "Content-Type": "text/plain",
                "Access-Control-Allow-Origin": "*",
                "Cache-Control": "no-store",
            },
        )


def _auth_header(flow: http.HTTPFlow) -> str:
    return flow.request.headers.get("authorization", "") or flow.request.headers.get("Authorization", "")


def upstream_json(url: str, method: str, auth: str, payload: dict | None = None) -> object | None:
    data = None
    headers = {
        "Accept": "application/json",
        "Authorization": auth,
        "User-Agent": "okhttp/4.12.1",
    }
    if payload is not None:
        data = json.dumps(payload).encode("utf-8")
        headers["Content-Type"] = "application/json"
    request_obj = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(request_obj, timeout=25) as response:
            raw = response.read().decode("utf-8", errors="replace")
        return json.loads(raw)
    except (urllib.error.URLError, ValueError, TimeoutError) as error:
        log(f"upstream fetch failed {url}: {error}")
        return None


def fetch_feed(flow: http.HTTPFlow, role_id: str, config: dict) -> list[dict]:
    now = time.time()
    cached = _feed_cache.get(role_id)
    if cached and now - cached[0] < FEED_CACHE_SECONDS:
        return cached[1]
    auth = _auth_header(flow)
    version = config.get("app_version", "7.6.8")
    feed = upstream_json(
        f"https://api-v2.ekool.eu/legacy/feed/{role_id}",
        "POST",
        auth,
        {"version": version},
    )
    grades: list[dict] = []
    if isinstance(feed, list):
        grades = [item for item in feed if isinstance(item, dict) and item.get("itemType") == 1]
    semester_map: dict[str, int] = {}
    semesters = upstream_json(
        f"https://api-v2.ekool.eu/students/{role_id}/semesters",
        "GET",
        auth,
    )
    if isinstance(semesters, dict) and isinstance(semesters.get("data"), list):
        for semester in semesters["data"]:
            if isinstance(semester, dict) and semester.get("name") and semester.get("id") is not None:
                semester_map[str(semester["name"])] = semester["id"]
    _feed_cache[role_id] = (now, grades, semester_map)
    log(f"feed fetched role={role_id}: {len(grades)} grades, semesters={semester_map}")
    return grades


def enrich_grades(flow: http.HTTPFlow, role_id: str, config: dict) -> list[dict]:
    grades = fetch_feed(flow, role_id, config)
    cached = _feed_cache.get(role_id)
    semester_map = cached[2] if cached else {}
    result: list[dict] = []
    for index, raw in enumerate(grades):
        item = dict(raw)
        subject_name = item.get("subjectName") or "Muu"
        subject_id = item.get("subjectId")
        if subject_id is None:
            subject_id = 900000000 + (abs(hash(subject_name)) % 100000) + index
        item["subjectId"] = subject_id
        item["subjectName"] = subject_name
        if item.get("termId") is None and item.get("termName") in semester_map:
            item["termId"] = semester_map[item["termName"]]
        if not item.get("createdDate"):
            item["createdDate"] = item.get("lastModified") or item.get("lessonDate")
        if not item.get("createdDateTime"):
            item["createdDateTime"] = item.get("lastModified") or item.get("lessonDate")
        result.append(item)
    return result


def build_subjects(grades: list[dict]) -> list[dict]:
    subjects: dict[tuple, dict] = {}
    for grade in grades:
        key = (grade.get("subjectId"), grade.get("subjectName"))
        if key not in subjects:
            subject_id, subject_name = key
            subjects[key] = {
                "subjectId": subject_id,
                "subjectName": subject_name,
                "courses": [
                    {
                        "journalId": subject_id,
                        "id": subject_id,
                        "name": subject_name,
                        "courseName": subject_name,
                    }
                ],
            }
    return list(subjects.values())


def send_json(flow: http.HTTPFlow, payload: object, reason: str) -> None:
    text = json.dumps(payload, ensure_ascii=False)
    flow.response.status_code = 200
    flow.response.reason = "OK"
    flow.response.headers["content-type"] = "application/json; charset=utf-8"
    flow.response.headers.pop("content-length", None)
    flow.response.set_text(text)
    log(f"patched response ({reason}): {flow.request.path}")


def patch_person(flow: http.HTTPFlow, config: dict) -> None:
    response = flow.response
    if not response or response.status_code != 200:
        return
    try:
        payload = json.loads(response.get_text(strict=False))
    except ValueError:
        return

    changed = 0

    def patch_roles(node: object) -> None:
        nonlocal changed
        if isinstance(node, dict):
            roles = node.get("roles")
            if isinstance(roles, list):
                for role in roles:
                    if isinstance(role, dict):
                        sid = role.get("studentId")
                        if sid is not None:
                            full_name = " ".join(
                                part for part in [role.get("firstName"), role.get("lastName")] if part
                            )
                            _student_info[str(sid)] = {
                                "id": str(sid),
                                "name": full_name or str(role.get("studentName") or ""),
                                "school": str(role.get("schoolName") or ""),
                            }
                            _save_state()
                        if role.get("mKoolActivated") is not True:
                            role["mKoolActivated"] = True
                            changed += 1
                        if config.get("timetable_redirect") and role.get("timetableUrl"):
                            original = str(role["timetableUrl"])
                            if original.startswith("http://127.0.0.1:") and "url=" in original:
                                query = urllib.parse.parse_qs(urllib.parse.urlparse(original).query)
                                original = (query.get("url") or [original])[0]
                            if role.get("studentId") is not None:
                                _role_timetable_urls[str(role["studentId"])] = original
                            base = str(config.get("timetable_base", "http://127.0.0.1:8787")).rstrip("/")
                            klass = str(config.get("timetable_class", "9B"))
                            role["timetableUrl"] = (
                                f"{base}/tt.html?klass={urllib.parse.quote(klass)}"
                                f"&url={urllib.parse.quote(original, safe='')}"
                            )
                            changed += 1
                if node.get("premium") is False:
                    node["premium"] = True
                    changed += 1
                ad_data = node.get("adData")
                if isinstance(ad_data, dict) and isinstance(ad_data.get("hasPremium"), list):
                    ad_data["hasPremium"] = ["true"]
            for value in node.values():
                patch_roles(value)
        elif isinstance(node, list):
            for value in node:
                patch_roles(value)

    patch_roles(payload)
    if changed:
        response.headers["content-type"] = "application/json; charset=utf-8"
        response.headers.pop("content-length", None)
        response.set_text(json.dumps(payload, ensure_ascii=False))
        log(f"person patched: premium+timetableUrl changes={changed}")


def parse_short_date(value: object) -> datetime.date | None:
    if not value:
        return None
    match = re.match(r"^(\d{2})\.(\d{2})\.(\d{4})", str(value))
    if not match:
        return None
    day, month, year = (int(part) for part in match.groups())
    try:
        return datetime.date(year, month, day)
    except ValueError:
        return None


def build_absence_entries(role_id: str, config: dict) -> list[dict]:
    feed = fetch_full_feed(role_id, config)
    notes: dict[str, dict] = {}
    for item in feed:
        if not isinstance(item, dict) or item.get("itemType") != 6:
            continue
        note_id = str(item.get("id") or "")
        if not note_id:
            continue
        seq = item.get("orderSeq") or 0
        existing = notes.get(note_id)
        if existing is not None and (existing.get("_seq") or 0) > seq:
            continue
        copy = dict(item)
        copy["_seq"] = seq
        notes[note_id] = copy
    entries: list[dict] = []
    for note_id, note in notes.items():
        reason = str(note.get("textContent") or "Отсутствие").strip() or "Отсутствие"
        author = str(note.get("authorName") or "")
        start_text = note.get("startDate") or note.get("lastModified")
        end_text = note.get("endDate") or start_text
        start_date = parse_short_date(start_text)
        end_date = parse_short_date(end_text)
        order_seq = note.get("orderSeq")
        if not isinstance(order_seq, (int, float)) or order_seq <= 0:
            anchor = start_date or datetime.date.today()
            order_seq = calendar.timegm((anchor.year, anchor.month, anchor.day, 12, 0, 0)) * 1000
        try:
            numeric_id = int(note_id)
        except ValueError:
            numeric_id = abs(hash(note_id)) % 1000000000
        entry = {
            "id": numeric_id,
            "orderSeq": order_seq,
            "createdTimestamp": None,
            "subjectName": reason,
            "reason": reason,
            "teacherName": author,
            "authorName": author,
            "details": {"teacherName": author, "reason": reason},
            "status": note.get("status", 1),
            "startDate": start_date.strftime("%d.%m.%Y") if start_date else str(start_text or ""),
            "endDate": end_date.strftime("%d.%m.%Y") if end_date else str(end_text or ""),
            "textContent": reason,
        }
        entries.append(entry)
    entries.sort(key=lambda item: item.get("orderSeq") or 0, reverse=True)
    return entries


def patch_absences_details(flow: http.HTTPFlow, role_id: str, absence_id: str, config: dict) -> None:
    entries = build_absence_entries(role_id, config)
    found = next((entry for entry in entries if str(entry.get("id")) == str(absence_id)), None)
    if found is None:
        payload = {
            "id": absence_id,
            "subjectName": "Отсутствие",
            "reason": "",
            "teacherName": "",
            "authorName": "",
            "status": 1,
            "textContent": "",
        }
    else:
        payload = dict(found)
        payload["subjectName"] = found.get("subjectName") or "Отсутствие"
        payload["authorName"] = found.get("teacherName") or found.get("authorName") or ""
        payload["textContent"] = found.get("reason") or ""
    send_json(flow, payload, f"absence details id={absence_id}")


def patch_journal(flow: http.HTTPFlow, config: dict) -> bool:
    if not config.get("journal_from_feed"):
        return False
    host = flow.request.pretty_host
    path = flow.request.path.split("?", 1)[0]
    if host != API_HOST or flow.request.method != "POST":
        return False
    response = flow.response
    if response is None:
        return False
    body_text = response.get_text(strict=False)
    is_blocked = response.status_code != 200 or "Subscription is not valid" in body_text
    if not is_blocked:
        return False

    match_subjects = re.match(r"^/legacy/gradesheet/(\d+)$", path)
    match_consolidated = re.match(r"^/legacy/gradesheet/(\d+)/consolidated/([^/]+)$", path)
    match_grade = re.match(r"^/legacy/grades/(\d+)/(\d+)$", path)
    match_absences = re.match(r"^/legacy/absences90Days/(\d+)$", path)
    match_absence_details = re.match(r"^/legacy/lessonEventByAbsence/(\d+)/([^/]+)$", path)

    if match_absences:
        role_id = match_absences.group(1)
        if config.get("absences_from_notes", True):
            entries = build_absence_entries(role_id, config)
            send_json(flow, entries, f"absences from notes={len(entries)}")
        else:
            send_json(flow, [], "absences empty")
        return True

    if match_absence_details:
        patch_absences_details(flow, match_absence_details.group(1), match_absence_details.group(2), config)
        return True

    if match_subjects:
        role_id = match_subjects.group(1)
        grades = enrich_grades(flow, role_id, config)
        subjects = build_subjects(grades)
        send_json(flow, {"subjectsList": subjects}, f"gradesheet subjects={len(subjects)}")
        return True

    if match_consolidated:
        role_id = match_consolidated.group(1)
        journal_id = match_consolidated.group(2)
        grades = enrich_grades(flow, role_id, config)
        selected = [
            grade for grade in grades
            if str(grade.get("subjectId")) == str(journal_id)
            or str(grade.get("journalId")) == str(journal_id)
        ]
        send_json(flow, selected, f"consolidated grades={len(selected)}")
        return True

    if match_grade:
        role_id = match_grade.group(1)
        grade_id = match_grade.group(2)
        grades = enrich_grades(flow, role_id, config)
        found = next((grade for grade in grades if str(grade.get("id")) == str(grade_id)), None)
        payload = dict(found) if found else {"id": grade_id, "subjectName": "Muu"}
        details = upstream_json(
            f"https://api-v2.ekool.eu/legacy/feeditem/{role_id}/{grade_id}",
            "POST",
            _auth_header(flow),
            {"version": config.get("app_version", "7.6.8"), "itemType": 1},
        )
        if isinstance(details, dict):
            db_grade = details.get("dbGrade")
            if isinstance(db_grade, dict):
                for key, value in db_grade.items():
                    if value is not None:
                        payload[key] = value
                if found and found.get("lastModified"):
                    payload["lastModified"] = found["lastModified"]
            payload["previousEvents"] = details.get("previousEvents", [])
            payload["statistics"] = details.get("statistics")
        send_json(flow, payload, f"grade details id={grade_id}")
        return True
    return False


def fetch_untis_timetable(config: dict) -> dict | None:
    base = str(config.get("timetable_base", "http://127.0.0.1:8787")).rstrip("/")
    klass = str(config.get("timetable_class", "9B"))
    source = str(config.get("timetable_url", ""))
    cache_key = f"{source}|{klass}"
    now = time.time()
    cached = _untis_cache.get(cache_key)
    if cached and now - cached[0] < _timetable_cache_seconds:
        return cached[1]
    url = f"{base}/api/external-timetable?url={urllib.parse.quote(source, safe='')}&klass={urllib.parse.quote(klass)}"
    try:
        with urllib.request.urlopen(url, timeout=40) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
    except (urllib.error.URLError, ValueError, TimeoutError) as error:
        log(f"external timetable fetch failed: {error}")
        return None
    if not payload.get("ok"):
        log(f"external timetable error: {payload.get('error')}")
        return None
    _untis_cache[cache_key] = (now, payload)
    return payload


def parse_untis_date(value: str) -> datetime.date | None:
    match = re.match(r"^(\d{2})\.(\d{2})\.(\d{4})$", value)
    if not match:
        return None
    day, month, year = (int(part) for part in match.groups())
    try:
        return datetime.date(year, month, day)
    except ValueError:
        return None


def split_time_range(value: str) -> tuple[str, str, str, str] | None:
    match = re.match(r"^\s*(\d{1,2}):(\d{2})\s*-\s*(\d{1,2}):(\d{2})\s*$", value or "")
    if not match:
        return None
    return match.group(1), match.group(2), match.group(3), match.group(4)


def build_schedule_events(config: dict, start: datetime.date, end: datetime.date) -> list[dict]:
    data = fetch_untis_timetable(config)
    if not data:
        return []
    days = data.get("days") or []
    lessons = data.get("lessons") or []
    cells = data.get("cells") or []
    cells_by_day: dict[int, list[dict]] = {}
    for cell in cells:
        cells_by_day.setdefault(int(cell.get("day", -1)), []).append(cell)
    class_level = None
    class_match = re.search(r"\d+", str(data.get("className") or ""))
    if class_match:
        class_level = int(class_match.group(0))
    events: list[dict] = []
    current = start
    while current <= end:
        weekday = current.weekday()
        if weekday < len(days):
            timestamp = calendar.timegm((current.year, current.month, current.day, 0, 0, 0)) * 1000
            date_key = current.strftime("%Y%m%d")
            for cell in cells_by_day.get(weekday, []):
                entries = cell.get("entries") or []
                if not entries:
                    continue
                span = max(1, int(cell.get("span") or 1))
                start_lesson = int(cell.get("lesson") or 0)
                for offset in range(span):
                    lesson_index = start_lesson + offset
                    if lesson_index >= len(lessons):
                        continue
                    time_parts = split_time_range(lessons[lesson_index].get("time") or "")
                    if not time_parts:
                        continue
                    begin_hour, begin_min, end_hour, end_min = time_parts
                    lesson_number = lesson_index + 1
                    for entry_index, entry in enumerate(entries):
                        event_id = int(f"88{date_key}{lesson_number:02d}{entry_index}")
                        events.append({
                            "id": event_id,
                            "name": entry.get("subject") or "",
                            "teacher": entry.get("teacher") or "",
                            "room": entry.get("room") or "",
                            "beginHour": begin_hour,
                            "beginHourMinutes": begin_min,
                            "endHour": end_hour,
                            "endHourMinutes": end_min,
                            "date": weekday + 1,
                            "lessonNumber": lesson_number,
                            "parallelName": None,
                            "classLevel": class_level,
                            "timestamp": timestamp,
                        })
        current += datetime.timedelta(days=1)
    return events


def patch_timetable(flow: http.HTTPFlow, config: dict) -> bool:
    if not config.get("timetable_native"):
        return False
    host = flow.request.pretty_host
    path = flow.request.path.split("?", 1)[0]
    if host != API_HOST or flow.request.method != "POST":
        return False
    match = re.match(r"^/legacy/timetable/(\d+)/(\d{2}\.\d{2}\.\d{4})/(\d{2}\.\d{2}\.\d{4})$", path)
    if not match:
        return False
    role_id, start_text, end_text = match.groups()
    response = flow.response
    if response is None:
        return False
    if response.status_code == 200:
        try:
            existing = json.loads(response.get_text(strict=False))
            if isinstance(existing, dict) and existing.get("eventList"):
                return False
        except ValueError:
            pass
    if role_id in _role_timetable_urls and not config.get("timetable_url"):
        pass
    if not fetch_untis_timetable(config):
        return False
    start = parse_untis_date(start_text)
    end = parse_untis_date(end_text)
    if not start or not end:
        return False
    events = build_schedule_events(config, start, end)
    week_no = start.isocalendar()[1]
    send_json(flow, {"eventList": events, "weekNo": week_no}, f"timetable events={len(events)} week={week_no}")
    return True


GRADE_LABELS_RU = {
    1: "Урок",
    2: "Триместр",
    3: "Экзамен",
    4: "Годовая",
    5: "Задание",
    6: "Поведение",
    7: "Прилежание",
    8: "Поведение (триместр)",
    9: "Прилежание (триместр)",
    10: "Поведение (год)",
    11: "Прилежание (год)",
    12: "Выпускная",
    13: "Поведение (итог)",
    14: "Прилежание (итог)",
    15: "Курс",
    16: "Прочее",
    17: "Госэкзамен",
    18: "Экзамен за триместр",
}
WEEKDAY_SHORT_RU = ["Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс"]


def fetch_full_feed(role_id: str, config: dict) -> list[dict]:
    now = time.time()
    cached = _full_feed_cache.get(role_id)
    if cached and now - cached[0] < FEED_CACHE_SECONDS:
        return cached[1]
    auth = current_auth()
    if not auth:
        return []
    feed = upstream_json(
        f"https://api-v2.ekool.eu/legacy/feed/{role_id}",
        "POST",
        auth,
        {"version": config.get("app_version", "7.6.8")},
    )
    items = feed if isinstance(feed, list) else []
    _full_feed_cache[role_id] = (now, items)
    return items


def parse_ekool_dt(value: object) -> datetime.datetime | None:
    if not value:
        return None
    match = re.match(r"^(\d{2})\.(\d{2})\.(\d{4})(?:\s+(\d{2}):(\d{2}))?", str(value))
    if not match:
        return None
    day, month, year, hour, minute = match.groups()
    try:
        return datetime.datetime(int(year), int(month), int(day), int(hour or 0), int(minute or 0))
    except ValueError:
        return None


def fetch_tasks(role_id: str, start: datetime.date, end: datetime.date, config: dict) -> list[dict]:
    auth = current_auth()
    if not auth:
        return []
    url = (
        f"https://api-v2.ekool.eu/legacy/todolist/{role_id}/"
        f"{start.strftime('%d.%m.%Y')}/{end.strftime('%d.%m.%Y')}"
    )
    payload = upstream_json(url, "POST", auth, {"version": config.get("app_version", "7.6.8")})
    if isinstance(payload, dict) and isinstance(payload.get("eventList"), list):
        return payload["eventList"]
    return []


def grade_label_ru(grade: dict) -> str:
    if grade.get("gradeTypeId") == 5 and (grade.get("test") or grade.get("isTest")):
        return "Контрольная"
    return GRADE_LABELS_RU.get(grade.get("gradeTypeId"), "Оценка")


def grade_badge_class(abbr: object) -> str:
    value = str(abbr or "").strip()
    if re.match(r"^[1-5]$", value):
        return f"g{value}"
    return "gx"


def week_report_css() -> str:
    return """
    :root { color-scheme: dark; }
    * { box-sizing: border-box; }
    html, body { margin: 0; min-height: 100%; background: #000; }
    body { color: #E7E9EC; font: 15px/1.45 "Inter", "Segoe UI", system-ui, -apple-system, sans-serif; padding: 18px 14px 40px; }
    .wrap { max-width: 760px; margin: 0 auto; }
    header { display: flex; align-items: flex-start; gap: 12px; margin-bottom: 16px; }
    .eyebrow { color: #7FA7C9; font-size: 11px; font-weight: 700; letter-spacing: .12em; text-transform: uppercase; margin-bottom: 4px; }
    h1 { margin: 0; font-size: 24px; font-weight: 750; letter-spacing: -.025em; line-height: 1.15; }
    .sub { color: #8F969E; font-size: 13px; margin-top: 4px; }
    .tiles { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; margin-bottom: 14px; }
    .tile { background: #0C0C0C; border: 1px solid #1A1A1A; border-radius: 13px; padding: 11px 12px; min-width: 0; }
    .tile .v { font-size: 22px; font-weight: 750; letter-spacing: -.02em; line-height: 1.1; }
    .tile .l { color: #8F969E; font-size: 11px; margin-top: 3px; }
    .card { background: #0C0C0C; border: 1px solid #1A1A1A; border-radius: 15px; padding: 14px 15px; margin-bottom: 12px; }
    h2 { margin: 0 0 10px; font-size: 16px; font-weight: 700; letter-spacing: -.01em; }
    .row { display: flex; align-items: flex-start; gap: 11px; padding: 10px 0; border-top: 1px solid #161616; }
    .row:first-of-type { border-top: 0; padding-top: 2px; }
    .row:last-child { padding-bottom: 0; }
    .badge { flex: 0 0 auto; width: 38px; height: 38px; border-radius: 10px; display: grid; place-items: center; font-weight: 750; font-size: 17px; border: 1px solid transparent; }
    .badge.g5 { background: #10241A; color: #84C79A; border-color: #1C3A26; }
    .badge.g4 { background: #0F2234; color: #6BB4FF; border-color: #1B3D5C; }
    .badge.g3 { background: #2E2410; color: #E0B15E; border-color: #4D3B18; }
    .badge.g2, .badge.g1 { background: #2A1714; color: #E08A7C; border-color: #4E2923; }
    .badge.gx { background: #141414; color: #9AA1A8; border-color: #252525; font-size: 13px; }
    .main { flex: 1; min-width: 0; }
    .title { font-weight: 650; font-size: 14px; overflow-wrap: anywhere; }
    .title-line { display: flex; flex-wrap: wrap; align-items: baseline; gap: 5px 9px; }
    .type { color: #8F969E; font-size: 12px; }
    .meta { color: #8F969E; font-size: 12px; margin-top: 3px; overflow-wrap: anywhere; }
    .note { color: #B9C0C7; font-size: 13px; margin-top: 4px; white-space: pre-line; overflow-wrap: anywhere; }
    .pill { display: inline-block; font-size: 10px; font-weight: 700; letter-spacing: .02em; border-radius: 99px; padding: 2px 7px; background: #10241A; color: #84C79A; border: 1px solid #1C3A26; }
    .pill.gray { background: #141414; color: #9AA1A8; border-color: #252525; }
    .pill.amber { background: #2E2410; color: #E0B15E; border-color: #4D3B18; }
    .task-box { flex: 0 0 auto; width: 20px; height: 20px; margin-top: 2px; border-radius: 6px; border: 1px solid #2B2B2B; display: grid; place-items: center; font-size: 12px; color: #84C79A; }
    .task-box.done { background: #10241A; border-color: #1C3A26; }
    .day { margin-top: 10px; }
    .day:first-of-type { margin-top: 0; }
    .day-title { font-size: 12px; font-weight: 700; color: #B9C0C7; letter-spacing: .03em; margin-bottom: 4px; }
    .lesson { display: flex; gap: 8px; align-items: baseline; padding: 4px 0; border-top: 1px dashed #191919; font-size: 13px; }
    .lesson:first-of-type { border-top: 0; }
    .lesson .num { flex: 0 0 22px; color: #7D848B; font-size: 12px; }
    .lesson .who { color: #A7AEB5; overflow-wrap: anywhere; }
    .lesson .time { margin-left: auto; flex: 0 0 auto; color: #8F969E; font-size: 12px; white-space: nowrap; }
    .empty { color: #8F969E; font-size: 13px; }
    footer { color: #666D74; font-size: 11px; text-align: center; margin-top: 18px; }
    @media (max-width: 560px) { .tiles { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
    """


def build_weekly_report_html(config: dict, week_start: datetime.date | None = None) -> str:
    today = datetime.date.today()
    base_date = week_start or today
    monday = base_date - datetime.timedelta(days=base_date.weekday())
    friday = monday + datetime.timedelta(days=4)
    current_monday = today - datetime.timedelta(days=today.weekday())
    report_is_current = monday == current_monday
    role_id = next(iter(_student_info), "")
    if not role_id:
        try:
            archive = json.loads(CLIENT_ARCHIVE_PATH.read_text(encoding="utf-8"))
            if isinstance(archive, dict) and archive:
                role_id = str(next(iter(archive)))
        except (OSError, ValueError):
            pass
    info = _student_info.get(role_id, {"name": "Ученик", "school": ""})

    feed_items = fetch_full_feed(role_id, config) if role_id else []
    grades: list[dict] = []
    other_events: list[dict] = []
    for item in feed_items:
        if not isinstance(item, dict):
            continue
        item_type = item.get("itemType")
        if item_type == 1:
            dt = parse_ekool_dt(item.get("lastModified"))
            if dt and monday <= dt.date() <= friday:
                grades.append(item)
        elif item_type != 12:
            dt = parse_ekool_dt(item.get("lastModified") or item.get("modified"))
            if dt and monday <= dt.date() <= friday:
                other_events.append(item)
    grades.sort(key=lambda g: parse_ekool_dt(g.get("lastModified")) or datetime.datetime.min, reverse=True)
    other_events.sort(key=lambda e: parse_ekool_dt(e.get("lastModified") or e.get("modified")) or datetime.datetime.min, reverse=True)

    numeric = [int(str(g.get("abbr")).strip()) for g in grades if re.match(r"^[1-5]$", str(g.get("abbr") or "").strip())]
    avg_text = f"{sum(numeric) / len(numeric):.2f}" if numeric else "—"
    test_count = sum(1 for g in grades if g.get("test") or g.get("isTest"))

    tasks = fetch_tasks(role_id, monday, friday, config) if role_id else []
    tasks.sort(key=lambda t: t.get("orderTimestampLong") or 0)

    parts: list[str] = []
    add = parts.append
    add("<!doctype html><html lang=\"ru\"><head><meta charset=\"utf-8\" />")
    add("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\" />")
    add("<title>Nädalaraport</title><style>")
    add(week_report_css())
    add("</style></head><body><div class=\"wrap\">")
    add("<header><div><div class=\"eyebrow\">Nädalaraport · недельный отчёт</div>")
    add(f"<h1>{html.escape(info.get('name') or 'Ученик')}</h1>")
    subtitle = " · ".join(
        part for part in [
            info.get("school") or "",
            f"{monday.strftime('%d.%m')} – {friday.strftime('%d.%m.%Y')}",
        ] if part
    )
    add(f"<div class=\"sub\">{html.escape(subtitle)}</div></div></header>")

    add("<div class=\"tiles\">")
    add(f"<div class=\"tile\"><div class=\"v\">{html.escape(avg_text)}</div><div class=\"l\">Средний балл</div></div>")
    add(f"<div class=\"tile\"><div class=\"v\">{len(grades)}</div><div class=\"l\">Оценок за неделю</div></div>")
    add(f"<div class=\"tile\"><div class=\"v\">{test_count}</div><div class=\"l\">Контрольных</div></div>")
    add(f"<div class=\"tile\"><div class=\"v\">{len(tasks)}</div><div class=\"l\">Заданий</div></div>")
    add("</div>")

    add("<section class=\"card\"><h2>Оценки за неделю</h2>")
    if grades:
        for grade in grades:
            abbr = str(grade.get("abbr") or "—")
            badge_class = grade_badge_class(abbr)
            title = html.escape(str(grade.get("subjectName") or "Без предмета"))
            type_label = html.escape(grade_label_ru(grade))
            author = html.escape(str(grade.get("authorName") or ""))
            modified = html.escape(str(grade.get("lastModified") or ""))
            pills = []
            if grade.get("amendment"):
                pills.append("<span class=\"pill amber\">исправлено</span>")
            year = parse_ekool_dt(grade.get("lastModified"))
            if year and year.year != today.year:
                pass
            add("<div class=\"row\">")
            add(f"<div class=\"badge {badge_class}\">{html.escape(abbr)}</div>")
            add("<div class=\"main\"><div class=\"title-line\">")
            add(f"<span class=\"title\">{title}</span><span class=\"type\">{type_label}</span>{''.join(pills)}")
            add("</div>")
            meta_bits = [part for part in [modified, author] if part]
            add(f"<div class=\"meta\">{' · '.join(meta_bits)}</div>")
            note = str(grade.get("textContent") or "").strip()
            if note:
                add(f"<div class=\"note\">{html.escape(note)}</div>")
            add("</div></div>")
    else:
        add("<div class=\"empty\">На этой неделе оценок в ленте нет.</div>")
    add("</section>")

    add("<section class=\"card\"><h2>Домашние задания</h2>")
    if tasks:
        for task in tasks:
            title = html.escape(str(task.get("title") or "Задание"))
            subject = html.escape(str(task.get("subjectName") or ""))
            author = html.escape(str(task.get("authorName") or ""))
            deadline = html.escape(str(task.get("deadLine") or ""))
            done = bool(task.get("isDone"))
            type_label = "Контрольная" if task.get("isTest") else ("Оценочное" if task.get("isGraded") else "Задание")
            meta_bits = [part for part in [subject, author, f"срок: {deadline}" if deadline else ""] if part]
            add("<div class=\"row\">")
            add(f"<div class=\"task-box{' done' if done else ''}\">{'✓' if done else ''}</div>")
            add("<div class=\"main\"><div class=\"title-line\">")
            add(f"<span class=\"title\">{title}</span><span class=\"type\">{html.escape(type_label)}</span>")
            add("</div>")
            add(f"<div class=\"meta\">{' · '.join(meta_bits)}</div>")
            content = html.unescape(re.sub(r"<[^>]+>", " ", str(task.get("content") or "")))
            content = re.sub(r"\s+", " ", content).strip()
            if content:
                add(f"<div class=\"note\">{html.escape(content[:400])}</div>")
            add("</div></div>")
    else:
        add("<div class=\"empty\">Заданий на эту неделю нет.</div>")
    add("</section>")

    add("<section class=\"card\"><h2>Расписание недели</h2>")
    tt = fetch_untis_timetable(config)
    if tt and tt.get("ok"):
        cells = tt.get("cells") or []
        lessons_data = tt.get("lessons") or []
        days = tt.get("days") or []
        cells_by_day: dict[int, list[dict]] = {}
        for cell in cells:
            if cell.get("entries"):
                cells_by_day.setdefault(int(cell.get("day", -1)), []).append(cell)
        rendered_any = False
        for day_index in range(min(len(days), 7)):
            day_cells = sorted(cells_by_day.get(day_index, []), key=lambda c: int(c.get("lesson") or 0))
            if not day_cells:
                continue
            rendered_any = True
            add("<div class=\"day\">")
            add(f"<div class=\"day-title\">{WEEKDAY_SHORT_RU[day_index]}{' · сегодня' if report_is_current and day_index == today.weekday() else ''}</div>")
            for cell in day_cells:
                start_lesson = int(cell.get("lesson") or 0)
                span = max(1, int(cell.get("span") or 1))
                lesson_numbers = f"{start_lesson + 1}" if span == 1 else f"{start_lesson + 1}–{start_lesson + span}"
                start_time = str((lessons_data[start_lesson] if start_lesson < len(lessons_data) else {}).get("time") or "")
                end_index = min(start_lesson + span - 1, len(lessons_data) - 1)
                end_time = str((lessons_data[end_index] if 0 <= end_index < len(lessons_data) else {}).get("time") or "")
                time_text = start_time.split("-")[0] + "–" + end_time.split("-")[-1] if "-" in start_time and "-" in end_time else start_time
                for entry in cell.get("entries") or []:
                    subject = html.escape(str(entry.get("subject") or "—"))
                    who_bits = [part for part in [entry.get("teacher"), entry.get("room")] if part]
                    who = html.escape(" • ".join(str(part) for part in who_bits))
                    add("<div class=\"lesson\">")
                    add(f"<span class=\"num\">{html.escape(lesson_numbers)}</span>")
                    add(f"<span class=\"title\">{subject}</span>")
                    add(f"<span class=\"who\">{who}</span>")
                    add(f"<span class=\"time\">{html.escape(time_text)}</span>")
                    add("</div>")
            add("</div>")
        if not rendered_any:
            add("<div class=\"empty\">В расписании на неделю нет уроков.</div>")
    else:
        add("<div class=\"empty\">Не удалось загрузить внешнее расписание.</div>")
    add("</section>")

    add("<section class=\"card\"><h2>События и объявления</h2>")
    if other_events:
        for event in other_events[:10]:
            title = html.escape(str(event.get("title") or event.get("subjectName") or "Событие"))
            content = str(event.get("content") or "").strip()
            author = html.escape(str(event.get("authorName") or ""))
            modified = html.escape(str(event.get("lastModified") or event.get("modified") or ""))
            meta_bits = [part for part in [modified, author] if part]
            add("<div class=\"row\"><div class=\"main\"><div class=\"title-line\">")
            add(f"<span class=\"title\">{title}</span></div>")
            add(f"<div class=\"meta\">{' · '.join(meta_bits)}</div>")
            if content:
                clean = re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]+>", " ", content))).strip()
                add(f"<div class=\"note\">{html.escape(clean[:400])}</div>")
            add("</div></div>")
    else:
        add("<div class=\"empty\">Событий и объявлений за неделю нет.</div>")
    add("</section>")

    add("<footer>mKool · собственный аналог Nädalaraport · данные eKool</footer>")
    add("</div></body></html>")
    return "".join(parts)


def resolve_report_week(flow: http.HTTPFlow, config: dict) -> datetime.date | None:
    role_id = next(iter(_student_info), "")
    if not role_id:
        try:
            archive = json.loads(CLIENT_ARCHIVE_PATH.read_text(encoding="utf-8"))
            if isinstance(archive, dict) and archive:
                role_id = str(next(iter(archive)))
        except (OSError, ValueError):
            pass
    feed_items = fetch_full_feed(role_id, config) if role_id else []
    request_path = flow.request.path.split("?", 1)[0]
    report_date: datetime.date | None = None
    fallback_date: datetime.date | None = None
    reports: list[tuple[datetime.datetime, dict]] = []
    for item in feed_items:
        if not isinstance(item, dict) or item.get("itemType") != 12:
            continue
        dt = parse_ekool_dt(item.get("modified") or item.get("lastModified"))
        if not dt:
            order_seq = item.get("orderSeq")
            if isinstance(order_seq, (int, float)) and order_seq > 0:
                dt = datetime.datetime.utcfromtimestamp(order_seq / 1000)
        if dt:
            reports.append((dt, item))
    for dt, item in sorted(reports, key=lambda pair: pair[0], reverse=True):
        if fallback_date is None:
            fallback_date = dt.date()
        metadata = item.get("metadata") if isinstance(item.get("metadata"), dict) else {}
        link = str(metadata.get("link") or item.get("link") or "")
        if link:
            link_path = urllib.parse.urlparse(link).path
            if link_path == request_path:
                report_date = dt.date()
                break
    return report_date or fallback_date


def patch_weekly_report(flow: http.HTTPFlow, config: dict) -> bool:
    if not config.get("weekly_report_analog"):
        return False
    host = flow.request.pretty_host.lower()
    if host != "weekly-reports.ekool.eu" and not host.endswith(".weekly-reports.ekool.eu"):
        return False
    response = flow.response
    if response is None:
        return False
    try:
        week_start = resolve_report_week(flow, config)
        body = build_weekly_report_html(config, week_start)
    except Exception as error:  # noqa: BLE001
        log(f"weekly report failed: {error}")
        return False
    response.status_code = 200
    response.reason = "OK"
    response.headers["content-type"] = "text/html; charset=utf-8"
    response.headers["cache-control"] = "no-store"
    response.headers.pop("content-length", None)
    response.set_text(body)
    log(f"weekly report analog served: {flow.request.path[:70]}")
    return True


def response(flow: http.HTTPFlow) -> None:
    config = load_config()
    host = flow.request.pretty_host
    if flow.response is None:
        return
    if patch_weekly_report(flow, config):
        return
    if host != API_HOST:
        return
    path = flow.request.path.split("?", 1)[0]
    if path == "/legacy/person":
        if config.get("premium") or config.get("timetable_redirect"):
            patch_person(flow, config)
        return
    if patch_journal(flow, config):
        return
    patch_timetable(flow, config)
