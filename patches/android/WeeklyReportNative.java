package eu.ekool.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class WeeklyReportNative {
    private static final String[] WEEKDAYS_RU = {"Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс"};

    private WeeklyReportNative() {
    }

    public static String buildHtml(String requestPath) {
        try {
            return buildHtmlInternal(requestPath);
        } catch (Throwable error) {
            return buildErrorPage(error.getMessage() == null ? error.toString() : error.getMessage());
        }
    }

    private static String buildErrorPage(String error) {
        return "<!doctype html><html lang=\"ru\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>Nädalaraport</title><style>body{background:#000;color:#E7E9EC;font:15px/1.45 sans-serif;padding:24px}"
                + ".card{background:#0C0C0C;border:1px solid #1A1A1A;border-radius:14px;padding:16px}"
                + ".muted{color:#8F969E;font-size:13px;margin-top:8px}</style></head><body>"
                + "<div class=\"card\"><b>Не удалось построить недельный отчёт</b>"
                + "<div class=\"muted\">" + esc(error == null ? "Неизвестная ошибка" : error) + "</div></div></body></html>";
    }

    private static String buildHtmlInternal(String requestPath) {
        JSONArray feed = NativePatch.reportFeed();
        Calendar reportCalendar = resolveReportCalendar(feed, requestPath);
        Calendar today = Calendar.getInstance();
        int todayWeekday = (today.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        Calendar monday = (Calendar) reportCalendar.clone();
        int weekday = (monday.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        monday.add(Calendar.DAY_OF_MONTH, -weekday);
        monday.set(Calendar.HOUR_OF_DAY, 0);
        monday.set(Calendar.MINUTE, 0);
        monday.set(Calendar.SECOND, 0);
        monday.set(Calendar.MILLISECOND, 0);
        Calendar friday = (Calendar) monday.clone();
        friday.add(Calendar.DAY_OF_MONTH, 4);
        friday.set(Calendar.HOUR_OF_DAY, 23);
        friday.set(Calendar.MINUTE, 59);
        friday.set(Calendar.SECOND, 59);
        Calendar currentMonday = (Calendar) today.clone();
        currentMonday.add(Calendar.DAY_OF_MONTH, -todayWeekday);
        currentMonday.set(Calendar.HOUR_OF_DAY, 0);
        currentMonday.set(Calendar.MINUTE, 0);
        currentMonday.set(Calendar.SECOND, 0);
        currentMonday.set(Calendar.MILLISECOND, 0);
        boolean reportIsCurrent = sameDay(monday, currentMonday);

        List<JSONObject> grades = new ArrayList<JSONObject>();
        List<JSONObject> otherEvents = new ArrayList<JSONObject>();
        for (int i = 0; i < feed.length(); i++) {
            JSONObject item = feed.optJSONObject(i);
            if (item == null) {
                continue;
            }
            int itemType = item.optInt("itemType", -1);
            Calendar dt = parseDate(item.optString("lastModified", item.optString("modified", "")));
            if (itemType == 1) {
                if (dt != null && inRange(dt, monday, friday)) {
                    grades.add(item);
                }
            } else if (itemType != 12) {
                Calendar evDt = parseDate(item.optString("lastModified", item.optString("modified", "")));
                if (evDt != null && inRange(evDt, monday, friday)) {
                    otherEvents.add(item);
                }
            }
        }
        Collections.sort(grades, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                return Long.compare(parseDateMillis(b.optString("lastModified", "")),
                        parseDateMillis(a.optString("lastModified", "")));
            }
        });
        Collections.sort(otherEvents, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                return Long.compare(parseDateMillis(b.optString("lastModified", b.optString("modified", ""))),
                        parseDateMillis(a.optString("lastModified", a.optString("modified", ""))));
            }
        });

        List<Integer> numeric = new ArrayList<Integer>();
        int testCount = 0;
        for (JSONObject grade : grades) {
            String abbr = grade.optString("abbr", "").trim();
            if (abbr.matches("^[1-5]$")) {
                numeric.add(Integer.parseInt(abbr));
            }
            if (grade.optBoolean("test", false) || grade.optBoolean("isTest", false)) {
                testCount++;
            }
        }
        String avgText = "—";
        if (!numeric.isEmpty()) {
            int sum = 0;
            for (int value : numeric) {
                sum += value;
            }
            avgText = String.format(Locale.US, "%.2f", (double) sum / numeric.size());
        }

        String startStr = formatShortDate(monday);
        String endStr = formatShortDate(friday);
        JSONArray tasks = NativePatch.reportTasks(startStr, endStr);
        List<JSONObject> taskList = new ArrayList<JSONObject>();
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject task = tasks.optJSONObject(i);
            if (task != null) {
                taskList.add(task);
            }
        }
        Collections.sort(taskList, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                return Long.compare(a.optLong("orderTimestampLong", 0L), b.optLong("orderTimestampLong", 0L));
            }
        });

        StringBuilder sb = new StringBuilder(32768);
        sb.append("<!doctype html><html lang=\"ru\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">")
                .append("<title>Nädalaraport</title><style>").append(css()).append("</style></head><body><div class=\"wrap\">");
        sb.append("<header><div><div class=\"eyebrow\">Nädalaraport · недельный отчёт</div>");
        sb.append("<h1>").append(esc(NativePatch.reportStudentName())).append("</h1>");
        String school = NativePatch.reportStudentSchool();
        String subtitle = (school.length() > 0 ? school + " · " : "")
                + formatDayMonth(monday) + " – " + formatFullDate(friday);
        sb.append("<div class=\"sub\">").append(esc(subtitle)).append("</div></div></header>");

        sb.append("<div class=\"tiles\">");
        sb.append(tile(avgText, "Средний балл"));
        sb.append(tile(String.valueOf(grades.size()), "Оценок за неделю"));
        sb.append(tile(String.valueOf(testCount), "Контрольных"));
        sb.append(tile(String.valueOf(taskList.size()), "Заданий"));
        sb.append("</div>");

        sb.append("<section class=\"card\"><h2>Оценки за неделю</h2>");
        if (grades.isEmpty()) {
            sb.append("<div class=\"empty\">На этой неделе оценок в ленте нет.</div>");
        } else {
            for (JSONObject grade : grades) {
                String abbr = grade.optString("abbr", "—");
                String subject = grade.optString("subjectName", "Без предмета");
                String typeLabel = gradeLabel(grade);
                String author = grade.optString("authorName", "");
                String modified = grade.optString("lastModified", "");
                sb.append("<div class=\"row\">")
                        .append("<div class=\"badge ").append(badgeClass(abbr)).append("\">").append(esc(abbr)).append("</div>")
                        .append("<div class=\"main\"><div class=\"title-line\">")
                        .append("<span class=\"title\">").append(esc(subject)).append("</span>")
                        .append("<span class=\"type\">").append(esc(typeLabel)).append("</span>");
                if (grade.optBoolean("amendment", false)) {
                    sb.append("<span class=\"pill amber\">исправлено</span>");
                }
                sb.append("</div><div class=\"meta\">").append(esc(joinNonEmpty(" · ", modified, author))).append("</div>");
                String note = grade.optString("textContent", "").trim();
                if (note.length() > 0) {
                    sb.append("<div class=\"note\">").append(esc(limit(note, 600))).append("</div>");
                }
                sb.append("</div></div>");
            }
        }
        sb.append("</section>");

        sb.append("<section class=\"card\"><h2>Домашние задания</h2>");
        if (taskList.isEmpty()) {
            sb.append("<div class=\"empty\">Заданий на эту неделю нет.</div>");
        } else {
            for (JSONObject task : taskList) {
                String title = task.optString("title", "Задание");
                if (title.trim().length() == 0) {
                    title = "Задание";
                }
                boolean done = task.optBoolean("isDone", false);
                String typeLabel = task.optBoolean("isTest", false) ? "Контрольная"
                        : (task.optBoolean("isGraded", false) ? "Оценочное" : "Задание");
                String deadline = task.optString("deadLine", "");
                String meta = joinNonEmpty(" · ", task.optString("subjectName", ""),
                        task.optString("authorName", ""), deadline.length() > 0 ? "срок: " + deadline : "");
                String content = cleanHtmlText(task.optString("content", ""));
                sb.append("<div class=\"row\"><div class=\"task-box").append(done ? " done" : "").append("\">")
                        .append(done ? "✓" : "").append("</div>")
                        .append("<div class=\"main\"><div class=\"title-line\"><span class=\"title\">")
                        .append(esc(title)).append("</span><span class=\"type\">").append(esc(typeLabel))
                        .append("</span></div><div class=\"meta\">").append(esc(meta)).append("</div>");
                if (content.length() > 0) {
                    sb.append("<div class=\"note\">").append(esc(limit(content, 400))).append("</div>");
                }
                sb.append("</div></div>");
            }
        }
        sb.append("</section>");

        sb.append("<section class=\"card\"><h2>Расписание недели</h2>");
        JSONObject tt = NativePatch.reportTimetable();
        if (tt != null && tt.optBoolean("ok", false)) {
            JSONArray cells = tt.optJSONArray("cells");
            JSONArray lessons = tt.optJSONArray("lessons");
            JSONArray days = tt.optJSONArray("days");
            boolean rendered = false;
            int dayCount = days == null ? 0 : Math.min(days.length(), 7);
            for (int dayIndex = 0; dayIndex < dayCount; dayIndex++) {
                List<JSONObject> dayCells = new ArrayList<JSONObject>();
                if (cells != null) {
                    for (int i = 0; i < cells.length(); i++) {
                        JSONObject cell = cells.optJSONObject(i);
                        if (cell == null || cell.optInt("day", -1) != dayIndex) {
                            continue;
                        }
                        JSONArray entries = cell.optJSONArray("entries");
                        if (entries != null && entries.length() > 0) {
                            dayCells.add(cell);
                        }
                    }
                }
                if (dayCells.isEmpty()) {
                    continue;
                }
                rendered = true;
                Collections.sort(dayCells, new Comparator<JSONObject>() {
                    @Override
                    public int compare(JSONObject a, JSONObject b) {
                        return a.optInt("lesson", 0) - b.optInt("lesson", 0);
                    }
                });
                sb.append("<div class=\"day\"><div class=\"day-title\">").append(WEEKDAYS_RU[dayIndex]);
                if (reportIsCurrent && dayIndex == todayWeekday) {
                    sb.append(" · сегодня");
                }
                sb.append("</div>");
                for (JSONObject cell : dayCells) {
                    int startLesson = cell.optInt("lesson", 0);
                    int span = Math.max(1, cell.optInt("span", 1));
                    String lessonNumbers = span == 1 ? String.valueOf(startLesson + 1)
                            : (startLesson + 1) + "–" + (startLesson + span);
                    String startTime = lessonTime(lessons, startLesson);
                    String endTime = lessonTime(lessons, Math.min(startLesson + span - 1,
                            lessons == null ? startLesson : Math.max(0, lessons.length() - 1)));
                    String timeText = timeRange(startTime, endTime);
                    JSONArray entries = cell.optJSONArray("entries");
                    for (int ei = 0; entries != null && ei < entries.length(); ei++) {
                        JSONObject entry = entries.optJSONObject(ei);
                        if (entry == null) {
                            continue;
                        }
                        String subject = entry.optString("subject", "—");
                        String who = joinNonEmpty(" • ", entry.optString("teacher", ""), entry.optString("room", ""));
                        sb.append("<div class=\"lesson\"><span class=\"num\">").append(esc(lessonNumbers))
                                .append("</span><span class=\"title\">").append(esc(subject))
                                .append("</span><span class=\"who\">").append(esc(who))
                                .append("</span><span class=\"time\">").append(esc(timeText)).append("</span></div>");
                    }
                }
                sb.append("</div>");
            }
            if (!rendered) {
                sb.append("<div class=\"empty\">В расписании на неделю нет уроков.</div>");
            }
        } else {
            sb.append("<div class=\"empty\">Не удалось загрузить внешнее расписание.</div>");
        }
        sb.append("</section>");

        sb.append("<section class=\"card\"><h2>События и объявления</h2>");
        if (otherEvents.isEmpty()) {
            sb.append("<div class=\"empty\">Событий и объявлений за неделю нет.</div>");
        } else {
            int shown = 0;
            for (JSONObject event : otherEvents) {
                if (shown++ >= 10) {
                    break;
                }
                String title = event.optString("title", event.optString("subjectName", "Событие"));
                if (title.trim().length() == 0) {
                    title = "Событие";
                }
                String modified = event.optString("lastModified", event.optString("modified", ""));
                String author = event.optString("authorName", "");
                String content = cleanHtmlText(event.optString("content", ""));
                sb.append("<div class=\"row\"><div class=\"main\"><div class=\"title-line\"><span class=\"title\">")
                        .append(esc(title)).append("</span></div><div class=\"meta\">")
                        .append(esc(joinNonEmpty(" · ", modified, author))).append("</div>");
                if (content.length() > 0) {
                    sb.append("<div class=\"note\">").append(esc(limit(content, 400))).append("</div>");
                }
                sb.append("</div></div>");
            }
        }
        sb.append("</section>");

        sb.append("<footer>mKool · недельный отчёт · данные eKool</footer></div></body></html>");
        return sb.toString();
    }

    private static Calendar resolveReportCalendar(JSONArray feed, String requestPath) {
        Calendar fallback = null;
        List<Object[]> reports = new ArrayList<Object[]>();
        if (feed != null) {
            for (int i = 0; i < feed.length(); i++) {
                JSONObject item = feed.optJSONObject(i);
                if (item == null || item.optInt("itemType", -1) != 12) {
                    continue;
                }
                Calendar dt = parseDate(item.optString("modified", item.optString("lastModified", "")));
                if (dt == null && item.has("orderSeq") && !item.isNull("orderSeq")) {
                    long seq = item.optLong("orderSeq", 0L);
                    if (seq > 0) {
                        dt = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
                        dt.setTimeInMillis(seq);
                    }
                }
                if (dt != null) {
                    reports.add(new Object[]{dt, item});
                    if (fallback == null) {
                        fallback = dt;
                    }
                }
            }
        }
        Collections.sort(reports, new Comparator<Object[]>() {
            @Override
            public int compare(Object[] a, Object[] b) {
                return Long.compare(((Calendar) b[0]).getTimeInMillis(), ((Calendar) a[0]).getTimeInMillis());
            }
        });
        if (reports.isEmpty()) {
            return Calendar.getInstance();
        }
        fallback = (Calendar) reports.get(0)[0];
        if (requestPath != null && requestPath.length() > 0) {
            for (Object[] pair : reports) {
                Calendar dt = (Calendar) pair[0];
                JSONObject item = (JSONObject) pair[1];
                JSONObject metadata = item.optJSONObject("metadata");
                String link = metadata != null ? metadata.optString("link", "") : "";
                if (link.length() == 0) {
                    link = item.optString("link", "");
                }
                if (link.length() == 0) {
                    continue;
                }
                String linkPath = link;
                int cut = linkPath.indexOf('?');
                if (cut >= 0) {
                    linkPath = linkPath.substring(0, cut);
                }
                if (linkPath.endsWith(requestPath)) {
                    return dt;
                }
            }
        }
        return fallback;
    }

    private static Calendar parseDate(String value) {
        if (value == null || value.length() == 0) {
            return null;
        }
        Matcher matcher = Pattern.compile("^(\\d{2})\\.(\\d{2})\\.(\\d{4})(?:\\s+(\\d{2}):(\\d{2}))?")
                .matcher(value.trim());
        if (!matcher.find()) {
            return null;
        }
        try {
            Calendar cal = Calendar.getInstance();
            cal.set(Integer.parseInt(matcher.group(3)),
                    Integer.parseInt(matcher.group(2)) - 1,
                    Integer.parseInt(matcher.group(1)),
                    matcher.group(4) == null ? 0 : Integer.parseInt(matcher.group(4)),
                    matcher.group(5) == null ? 0 : Integer.parseInt(matcher.group(5)),
                    0);
            cal.set(Calendar.MILLISECOND, 0);
            return cal;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long parseDateMillis(String value) {
        Calendar cal = parseDate(value);
        return cal == null ? 0L : cal.getTimeInMillis();
    }

    private static boolean inRange(Calendar value, Calendar start, Calendar end) {
        return !value.before(start) && !value.after(end);
    }

    private static boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
                && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }

    private static String formatShortDate(Calendar cal) {
        return String.format(Locale.US, "%02d.%02d.%04d",
                cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.YEAR));
    }

    private static String formatDayMonth(Calendar cal) {
        return String.format(Locale.US, "%02d.%02d",
                cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1);
    }

    private static String formatFullDate(Calendar cal) {
        return String.format(Locale.US, "%02d.%02d.%04d",
                cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.YEAR));
    }

    private static String lessonTime(JSONArray lessons, int index) {
        if (lessons == null || index < 0 || index >= lessons.length()) {
            return "";
        }
        JSONObject lesson = lessons.optJSONObject(index);
        return lesson == null ? "" : lesson.optString("time", "");
    }

    private static String timeRange(String start, String end) {
        if (start == null || start.length() == 0) {
            return "";
        }
        String a = start.contains("-") ? start.split("-")[0].trim() : start;
        String b = end != null && end.contains("-") ? end.split("-")[end.split("-").length - 1].trim() : "";
        return b.length() > 0 ? a + "–" + b : a;
    }

    private static String gradeLabel(JSONObject grade) {
        int type = grade.optInt("gradeTypeId", -1);
        if (type == 5 && (grade.optBoolean("test", false) || grade.optBoolean("isTest", false))) {
            return "Контрольная";
        }
        switch (type) {
            case 1: return "Урок";
            case 2: return "Триместр";
            case 3: return "Экзамен";
            case 4: return "Годовая";
            case 5: return "Задание";
            case 6: return "Поведение";
            case 7: return "Прилежание";
            case 8: return "Поведение (триместр)";
            case 9: return "Прилежание (триместр)";
            case 10: return "Поведение (год)";
            case 11: return "Прилежание (год)";
            case 12: return "Выпускная";
            case 13: return "Поведение (итог)";
            case 14: return "Прилежание (итог)";
            case 15: return "Курс";
            case 16: return "Прочее";
            case 17: return "Госэкзамен";
            case 18: return "Экзамен за триместр";
            default: return "Оценка";
        }
    }

    private static String badgeClass(String abbr) {
        String value = abbr == null ? "" : abbr.trim();
        if (value.matches("^[1-5]$")) {
            return "g" + value;
        }
        return "gx";
    }

    private static String tile(String value, String label) {
        return "<div class=\"tile\"><div class=\"v\">" + esc(value) + "</div><div class=\"l\">" + esc(label) + "</div></div>";
    }

    private static String joinNonEmpty(String sep, String... values) {
        StringBuilder sb = new StringBuilder();
        for (String value : values) {
            if (value == null || value.trim().length() == 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(sep);
            }
            sb.append(value.trim());
        }
        return sb.toString();
    }

    private static String limit(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String cleanHtmlText(String value) {
        if (value == null) {
            return "";
        }
        String text = value.replaceAll("(?is)<br\\s*/?>", "\n")
                .replaceAll("(?is)<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'");
        return text.replace('\u00a0', ' ').replaceAll("[ \\t]+", " ").replaceAll("\\n\\s*", "\n").trim();
    }

    private static String esc(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static String css() {
        return ":root{color-scheme:dark}*{box-sizing:border-box}html,body{margin:0;min-height:100%;background:#000}"
                + "body{color:#E7E9EC;font:15px/1.45 \"Inter\",\"Segoe UI\",system-ui,-apple-system,sans-serif;padding:18px 14px 40px}"
                + ".wrap{max-width:760px;margin:0 auto}"
                + "header{display:flex;align-items:flex-start;gap:12px;margin-bottom:16px}"
                + ".eyebrow{color:#7FA7C9;font-size:11px;font-weight:700;letter-spacing:.12em;text-transform:uppercase;margin-bottom:4px}"
                + "h1{margin:0;font-size:24px;font-weight:750;letter-spacing:-.025em;line-height:1.15}"
                + ".sub{color:#8F969E;font-size:13px;margin-top:4px}"
                + ".tiles{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:8px;margin-bottom:14px}"
                + ".tile{background:#0C0C0C;border:1px solid #1A1A1A;border-radius:13px;padding:11px 12px;min-width:0}"
                + ".tile .v{font-size:22px;font-weight:750;letter-spacing:-.02em;line-height:1.1}"
                + ".tile .l{color:#8F969E;font-size:11px;margin-top:3px}"
                + ".card{background:#0C0C0C;border:1px solid #1A1A1A;border-radius:15px;padding:14px 15px;margin-bottom:12px}"
                + "h2{margin:0 0 10px;font-size:16px;font-weight:700;letter-spacing:-.01em}"
                + ".row{display:flex;align-items:flex-start;gap:11px;padding:10px 0;border-top:1px solid #161616}"
                + ".row:first-of-type{border-top:0;padding-top:2px}.row:last-child{padding-bottom:0}"
                + ".badge{flex:0 0 auto;width:38px;height:38px;border-radius:10px;display:grid;place-items:center;font-weight:750;font-size:17px;border:1px solid transparent}"
                + ".badge.g5{background:#10241A;color:#84C79A;border-color:#1C3A26}"
                + ".badge.g4{background:#0F2234;color:#6BB4FF;border-color:#1B3D5C}"
                + ".badge.g3{background:#2E2410;color:#E0B15E;border-color:#4D3B18}"
                + ".badge.g2,.badge.g1{background:#2A1714;color:#E08A7C;border-color:#4E2923}"
                + ".badge.gx{background:#141414;color:#9AA1A8;border-color:#252525;font-size:13px}"
                + ".main{flex:1;min-width:0}.title{font-weight:650;font-size:14px;overflow-wrap:anywhere}"
                + ".title-line{display:flex;flex-wrap:wrap;align-items:baseline;gap:5px 9px}"
                + ".type{color:#8F969E;font-size:12px}.meta{color:#8F969E;font-size:12px;margin-top:3px;overflow-wrap:anywhere}"
                + ".note{color:#B9C0C7;font-size:13px;margin-top:4px;white-space:pre-line;overflow-wrap:anywhere}"
                + ".pill{display:inline-block;font-size:10px;font-weight:700;letter-spacing:.02em;border-radius:99px;padding:2px 7px}"
                + ".pill.amber{background:#2E2410;color:#E0B15E;border:1px solid #4D3B18}"
                + ".task-box{flex:0 0 auto;width:20px;height:20px;margin-top:2px;border-radius:6px;border:1px solid #2B2B2B;display:grid;place-items:center;font-size:12px;color:#84C79A}"
                + ".task-box.done{background:#10241A;border-color:#1C3A26}"
                + ".day{margin-top:10px}.day:first-of-type{margin-top:0}"
                + ".day-title{font-size:12px;font-weight:700;color:#B9C0C7;letter-spacing:.03em;margin-bottom:4px}"
                + ".lesson{display:flex;gap:8px;align-items:baseline;padding:4px 0;border-top:1px dashed #191919;font-size:13px}"
                + ".lesson:first-of-type{border-top:0}.lesson .num{flex:0 0 22px;color:#7D848B;font-size:12px}"
                + ".lesson .who{color:#A7AEB5;overflow-wrap:anywhere}.lesson .time{margin-left:auto;flex:0 0 auto;color:#8F969E;font-size:12px;white-space:nowrap}"
                + ".empty{color:#8F969E;font-size:13px}footer{color:#666D74;font-size:11px;text-align:center;margin-top:18px}"
                + "@media(max-width:560px){.tiles{grid-template-columns:repeat(2,minmax(0,1fr))}}";
    }
}
