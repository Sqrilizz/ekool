package eu.ekool.app;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class GradeNotifications {
    private static final String[] GRADE_TYPE_RU = {
            "",
            "Урок",
            "Триместр",
            "Экзамен",
            "Годовая",
            "Задание",
            "Поведение",
            "Прилежание",
            "Поведение за триместр",
            "Прилежание за триместр",
            "Поведение за год",
            "Прилежание за год",
            "Выпускная",
            "Поведение (итог)",
            "Прилежание (итог)",
            "Курс",
            "Прочее",
            "Госэкзамен",
            "Экзамен за триместр"
    };

    private GradeNotifications() {
    }

    public static void enhance(Context context, Intent intent) {
        try {
            if (intent == null) {
                return;
            }
            Bundle extras = intent.getExtras();
            if (extras == null) {
                return;
            }
            List<String[]> pairs = new ArrayList<String[]>();
            for (String key : extras.keySet()) {
                flattenValue(key, extras.get(key), pairs, 0);
            }

            String subject = "";
            String grade = "";
            String typeId = "";
            String descr = "";
            String teacher = "";
            String gradeId = "";
            String testFlag = "";
            boolean hasSubjectKey = false;
            boolean hasGradeKey = false;
            boolean hasTypeKey = false;

            for (int i = 0; i < pairs.size(); i++) {
                String rawKey = pairs.get(i)[0];
                String value = pairs.get(i)[1];
                if (rawKey == null || value == null) {
                    continue;
                }
                String key = normalizeKey(rawKey);
                if (subject.length() == 0 && isSubjectKey(key) && isTextValue(value)) {
                    subject = clean(value, 80);
                    hasSubjectKey = true;
                } else if (grade.length() == 0 && isGradeValueKey(key) && isGradeValue(value)) {
                    grade = clean(value, 24);
                    hasGradeKey = true;
                } else if (typeId.length() == 0 && isTypeKey(key) && value.matches("^[0-9]{1,3}$")) {
                    typeId = value;
                    hasTypeKey = true;
                } else if (gradeId.length() == 0 && isGradeIdKey(key) && value.matches("^[0-9]{4,}$")) {
                    gradeId = value;
                } else if (teacher.length() == 0 && isTeacherKey(key) && isTextValue(value)) {
                    teacher = clean(value, 60);
                } else if (descr.length() == 0 && isDescriptionKey(key) && isTextValue(value)
                        && value.length() >= 2 && !value.startsWith("http")) {
                    descr = clean(value, 120);
                }
                if (testFlag.length() == 0 && ("test".equals(key) || "istest".equals(key))
                        && ("true".equalsIgnoreCase(value) || "1".equals(value))) {
                    testFlag = "1";
                }
            }

            boolean gradeLike = hasSubjectKey || hasGradeKey || hasTypeKey || containsGradeWord(pairs);
            if (!gradeLike) {
                return;
            }

            if (subject.length() == 0 || grade.length() == 0 || typeId.length() == 0) {
                JSONObject latest = NativePatch.latestGradeForNotification(gradeId);
                if (latest != null) {
                    if (subject.length() == 0) {
                        subject = latest.optString("subjectName", "");
                    }
                    if (grade.length() == 0) {
                        grade = gradeFromJson(latest);
                    }
                    if (typeId.length() == 0) {
                        int type = latest.optInt("gradeTypeId", -1);
                        if (type > 0) {
                            typeId = String.valueOf(type);
                        }
                    }
                    if (testFlag.length() == 0 && (latest.optBoolean("test", false)
                            || latest.optBoolean("isTest", false))) {
                        testFlag = "1";
                    }
                    if (descr.length() == 0) {
                        descr = firstNonEmpty(
                                latest.optString("journalEventName", ""),
                                latest.optString("journalEventDescription", ""),
                                latest.optString("gradeTypeAdditionalDesc", ""),
                                latest.optString("textContent", ""));
                    }
                    if (teacher.length() == 0) {
                        teacher = firstNonEmpty(latest.optString("authorName", ""));
                    }
                }
            }

            if (subject.length() == 0 && grade.length() == 0) {
                return;
            }

            String title;
            if (subject.length() > 0 && grade.length() > 0) {
                title = "Оценка " + grade + " · " + subject;
            } else if (grade.length() > 0) {
                title = "Оценка " + grade;
            } else {
                title = "Новая оценка · " + subject;
            }

            String typeLabel = gradeTypeLabel(typeId, "1".equals(testFlag));
            String body = typeLabel;
            String extra = descr;
            if (extra.length() == 0) {
                extra = teacher;
            }
            if (extra.length() > 0 && !extra.equalsIgnoreCase(subject)
                    && !extra.equalsIgnoreCase(title) && !extra.equalsIgnoreCase(body)) {
                if (body.length() == 0) {
                    body = clean(extra, 110);
                } else {
                    body = body + " · " + clean(extra, 90);
                }
            }
            if (body.length() == 0) {
                body = subject.length() > 0 ? "Новая оценка по предмету " + subject : "Новая оценка";
            }

            extras.putString("gcm.n.title", title);
            extras.putString("gcm.n.body", body);
            if (extras.containsKey("gcm.notification.title")) {
                extras.putString("gcm.notification.title", title);
            }
            if (extras.containsKey("gcm.notification.body")) {
                extras.putString("gcm.notification.body", body);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void flattenValue(String key, Object value, List<String[]> out, int depth) {
        if (value == null || depth > 2) {
            return;
        }
        if (value instanceof Bundle) {
            Bundle nested = (Bundle) value;
            for (String childKey : nested.keySet()) {
                flattenValue(key + "." + childKey, nested.get(childKey), out, depth + 1);
            }
            return;
        }
        if (value instanceof String) {
            String text = ((String) value).trim();
            out.add(new String[]{key, text});
            if (depth < 2 && text.length() > 1) {
                try {
                    if (text.startsWith("{")) {
                        flattenJson(new JSONObject(text), key, out, depth + 1);
                    } else if (text.startsWith("[")) {
                        flattenJson(new JSONArray(text), key, out, depth + 1);
                    }
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        out.add(new String[]{key, String.valueOf(value)});
    }

    private static void flattenJson(Object node, String prefix, List<String[]> out, int depth) {
        if (node == null || depth > 3) {
            return;
        }
        try {
            if (node instanceof JSONObject) {
                JSONObject obj = (JSONObject) node;
                java.util.Iterator<String> keys = obj.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    Object value = obj.opt(key);
                    if (value instanceof String || value instanceof Number || value instanceof Boolean) {
                        out.add(new String[]{prefix + "." + key, String.valueOf(value).trim()});
                    } else if (value instanceof JSONObject || value instanceof JSONArray) {
                        flattenJson(value, prefix + "." + key, out, depth + 1);
                    }
                }
            } else if (node instanceof JSONArray) {
                JSONArray arr = (JSONArray) node;
                for (int i = 0; i < arr.length() && i < 10; i++) {
                    Object value = arr.opt(i);
                    if (value instanceof JSONObject || value instanceof JSONArray) {
                        flattenJson(value, prefix, out, depth + 1);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String normalizeKey(String key) {
        String lower = key.toLowerCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c != '_' && c != '-' && c != ' ' && c != '.') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean isSubjectKey(String key) {
        return key.equals("subject") || key.equals("subjectname") || key.equals("aine")
                || key.equals("ainenimi") || key.equals("oppeaine") || key.equals("predmet")
                || key.contains("subjectname") || key.contains("subject") && !key.contains("id");
    }

    private static boolean isGradeValueKey(String key) {
        if (key.equals("abbr") || key.equals("grade") || key.equals("gradevalue")
                || key.equals("gradeabbr") || key.equals("mark") || key.equals("markvalue")
                || key.equals("hinne") || key.equals("tulemus") || key.equals("assessment")) {
            return true;
        }
        return key.contains("grade") && !key.contains("type") && !key.contains("id")
                && !key.contains("date") && !key.contains("point") && !key.contains("name")
                && !key.contains("stat") && !key.contains("count") && !key.contains("setting")
                && !key.contains("text");
    }

    private static boolean isTypeKey(String key) {
        return key.endsWith("gradetypeid") || key.equals("gradetype") || key.equals("typeid")
                || key.endsWith("assessmenttypeid");
    }

    private static boolean isGradeIdKey(String key) {
        return key.endsWith("gradeid") || key.endsWith("itemid") || key.endsWith("feeditemid")
                || key.endsWith("journalid") || key.endsWith("eventid");
    }

    private static boolean isTeacherKey(String key) {
        return key.contains("author") || key.contains("teacher") || key.contains("opetaja");
    }

    private static boolean isDescriptionKey(String key) {
        return key.contains("journaleventname") || key.contains("journaleventdescription")
                || key.contains("gradetypeadditionaldesc") || key.contains("textcontent")
                || key.contains("eventname") || key.contains("description")
                || key.contains("comment") || key.equals("content");
    }

    private static boolean isTextValue(String value) {
        if (value == null) {
            return false;
        }
        String v = value.trim();
        if (v.length() == 0 || v.length() > 200) {
            return false;
        }
        if (v.equalsIgnoreCase("null") || v.equalsIgnoreCase("true") || v.equalsIgnoreCase("false")) {
            return false;
        }
        return !v.matches("^[0-9. ,:/-]+$") && !v.startsWith("http");
    }

    private static boolean isGradeValue(String value) {
        String v = value == null ? "" : value.trim();
        if (v.length() == 0 || v.length() > 12) {
            return false;
        }
        if (v.equalsIgnoreCase("null") || v.equalsIgnoreCase("true") || v.equalsIgnoreCase("false")) {
            return false;
        }
        return !v.startsWith("http") && !v.contains("/");
    }

    private static boolean containsGradeWord(List<String[]> pairs) {
        for (int i = 0; i < pairs.size(); i++) {
            String key = pairs.get(i)[0] == null ? "" : pairs.get(i)[0].toLowerCase(Locale.US);
            String value = pairs.get(i)[1] == null ? "" : pairs.get(i)[1].toLowerCase(Locale.US);
            String norm = normalizeKey(key);
            if (isGradeWord(key, true)) {
                return true;
            }
            boolean titleOrTypeKey = key.contains("title") || norm.endsWith("type")
                    || norm.equals("type") || norm.contains("category") || norm.contains("event");
            if (titleOrTypeKey && value.length() <= 80 && isGradeWord(value, false)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isGradeWord(String text, boolean isKey) {
        if (text.length() == 0) {
            return false;
        }
        if (text.contains("оцен")) {
            return true;
        }
        if (text.contains("hinne") || text.contains("hinde")) {
            return true;
        }
        if (text.contains("grade") && !text.contains("upgrade")) {
            return true;
        }
        return isKey && (text.equals("gradetypeid") || text.equals("gradevalue"));
    }

    private static String gradeTypeLabel(String typeId, boolean test) {
        int id = -1;
        try {
            if (typeId != null && typeId.length() > 0) {
                id = Integer.parseInt(typeId);
            }
        } catch (Throwable ignored) {
        }
        if (id == 5) {
            return test ? "Контрольная работа" : "Задание";
        }
        if (id == 1) {
            return "Оценка за урок";
        }
        if (id == 2) {
            return "Оценка за триместр";
        }
        if (id >= 0 && id < GRADE_TYPE_RU.length) {
            return GRADE_TYPE_RU[id];
        }
        return "";
    }

    private static String gradeFromJson(JSONObject grade) {
        if (grade == null) {
            return "";
        }
        String abbr = grade.optString("abbr", "").trim();
        if (abbr.length() > 0 && !"null".equalsIgnoreCase(abbr)) {
            return abbr;
        }
        return "";
    }

    private static String firstNonEmpty(String... values) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] != null && values[i].trim().length() > 0
                    && !"null".equalsIgnoreCase(values[i].trim())) {
                return values[i].trim();
            }
        }
        return "";
    }

    private static String clean(String value, int max) {
        if (value == null) {
            return "";
        }
        String text = value.replace('\n', ' ').replace('\r', ' ').trim();
        if (text.length() > max) {
            text = text.substring(0, max - 1).trim() + "…";
        }
        return text;
    }
}
