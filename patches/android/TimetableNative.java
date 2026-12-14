package eu.ekool.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TimetableNative {
    private static final String DEFAULT_URL = "https://laagna.tln.edu.ee/oppetoo/tunniplaan/";
    private static final String DEFAULT_CLASS = "9B";
    private static final long CACHE_MS = 120000L;
    private static String cachedKey = "";
    private static JSONObject cachedData;
    private static long cachedAt;

    private TimetableNative() {
    }

    public static JSONObject fetchData(String sourceUrl, String klass) {
        String url = sourceUrl == null || sourceUrl.trim().length() == 0
                ? DEFAULT_URL : sourceUrl.trim();
        String cls = klass == null || klass.trim().length() == 0 ? DEFAULT_CLASS : klass.trim();
        String key = url + "|" + cls;
        long now = System.currentTimeMillis();
        if (cachedData != null && key.equals(cachedKey) && now - cachedAt < CACHE_MS) {
            return cachedData;
        }
        try {
            JSONObject data = fetchNow(url, cls);
            cachedData = data;
            cachedKey = key;
            cachedAt = now;
            return data;
        } catch (Throwable error) {
            JSONObject failed = new JSONObject();
            try {
                failed.put("ok", false);
                failed.put("error", error.getMessage() == null ? error.toString() : error.getMessage());
            } catch (Throwable ignored) {
            }
            return failed;
        }
    }

    private static JSONObject fetchNow(String sourceUrl, String klass) throws Exception {
        URL pageUrl = new URL(sourceUrl);
        String pageHtml = fetchText(pageUrl);
        Matcher iframeMatcher = Pattern.compile(
                "(?is)<iframe[^>]+src\\s*=\\s*[\"']([^\"']+)[\"']").matcher(pageHtml);
        List<String> iframeUrls = new ArrayList<String>();
        while (iframeMatcher.find()) {
            iframeUrls.add(new URL(pageUrl, decodeEntities(iframeMatcher.group(1))).toString());
        }
        if (iframeUrls.isEmpty()) {
            throw new IllegalStateException("Untis iframe not found");
        }
        String chosenHref = null;
        String iframeUrl = null;
        for (String candidateFrame : iframeUrls) {
            String iframeHtml = fetchText(new URL(candidateFrame));
            Matcher linkMatcher = Pattern.compile(
                    "(?is)<a[^>]+href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>")
                    .matcher(iframeHtml);
            while (linkMatcher.find()) {
                String href = decodeEntities(linkMatcher.group(1));
                String label = stripTags(decodeEntities(linkMatcher.group(2)))
                        .replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
                if (label.equalsIgnoreCase(klass)) {
                    chosenHref = new URL(new URL(candidateFrame), href).toString();
                    iframeUrl = candidateFrame;
                    break;
                }
            }
            if (chosenHref != null) {
                break;
            }
        }
        if (chosenHref == null) {
            throw new IllegalStateException("Class " + klass + " not found in Untis");
        }
        String classHtml = fetchText(new URL(chosenHref));
        JSONObject parsed = parseClassPage(classHtml);
        parsed.put("ok", true);
        parsed.put("source", chosenHref);
        if (iframeUrl != null) {
            parsed.put("iframe", iframeUrl);
        }
        return parsed;
    }

    private static String fetchText(URL url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("Accept", "text/html,*/*");
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 mkool-lite");
        int code = conn.getResponseCode();
        java.io.InputStream stream = code >= 200 && code < 400
                ? conn.getInputStream() : conn.getErrorStream();
        if (stream == null) {
            throw new java.io.IOException("HTTP " + code);
        }
        BufferedReader reader = new BufferedReader(new InputStreamReader(stream, "UTF-8"));
        try {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } finally {
            reader.close();
            conn.disconnect();
        }
    }

    static final class Node {
        final String tag;
        final Map<String, String> attrs = new HashMap<String, String>();
        final List<Node> children = new ArrayList<Node>();
        final StringBuilder text = new StringBuilder();

        Node(String tag) {
            this.tag = tag;
        }
    }

    private static final Set<String> VOID_TAGS = new HashSet<String>(Arrays.asList(
            "br", "meta", "link", "img", "input", "hr", "col", "area", "base", "embed", "param", "source", "track", "wbr"));

    private static Node parseHtml(String html) {
        Node root = new Node("#root");
        Deque<Node> stack = new ArrayDeque<Node>();
        stack.push(root);
        int i = 0;
        int len = html.length();
        while (i < len) {
            int lt = html.indexOf('<', i);
            if (lt < 0) {
                stack.peek().text.append(decodeEntities(html.substring(i)));
                break;
            }
            if (lt > i) {
                stack.peek().text.append(decodeEntities(html.substring(i, lt)));
            }
            if (html.startsWith("<!--", lt)) {
                int endComment = html.indexOf("-->", lt + 4);
                i = endComment < 0 ? len : endComment + 3;
                continue;
            }
            int gt = findTagEnd(html, lt + 1);
            if (gt < 0) {
                stack.peek().text.append(decodeEntities(html.substring(lt)));
                break;
            }
            String content = html.substring(lt + 1, gt).trim();
            i = gt + 1;
            if (content.length() == 0 || content.startsWith("!") || content.startsWith("?")) {
                continue;
            }
            if (content.startsWith("/")) {
                String name = content.substring(1).trim().toLowerCase();
                int space = name.indexOf(' ');
                if (space > 0) {
                    name = name.substring(0, space);
                }
                if (name.length() > 0) {
                    closeTag(stack, name);
                }
                continue;
            }
            boolean selfClose = content.endsWith("/");
            if (selfClose) {
                content = content.substring(0, content.length() - 1).trim();
            }
            int space = 0;
            while (space < content.length() && !Character.isWhitespace(content.charAt(space))) {
                space++;
            }
            String name = content.substring(0, space).toLowerCase();
            Node node = new Node(name);
            String attrText = space < content.length() ? content.substring(space) : "";
            Matcher attrMatcher = Pattern.compile(
                    "([a-zA-Z_:][-a-zA-Z0-9_:.]*)\\s*(?:=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+)))?")
                    .matcher(attrText);
            while (attrMatcher.find()) {
                String key = attrMatcher.group(1).toLowerCase();
                String value = attrMatcher.group(2);
                if (value == null) {
                    value = attrMatcher.group(3);
                }
                if (value == null) {
                    value = attrMatcher.group(4);
                }
                node.attrs.put(key, value == null ? "" : decodeEntities(value));
            }
            stack.peek().children.add(node);
            if (!selfClose && !VOID_TAGS.contains(name)) {
                stack.push(node);
            }
        }
        return root;
    }

    private static int findTagEnd(String html, int start) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = start; i < html.length(); i++) {
            char c = html.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == '>' && !inSingle && !inDouble) {
                return i;
            }
        }
        return -1;
    }

    private static void closeTag(Deque<Node> stack, String name) {
        if (stack.size() <= 1) {
            return;
        }
        boolean found = false;
        for (Node node : stack) {
            if (name.equals(node.tag)) {
                found = true;
                break;
            }
        }
        if (!found) {
            return;
        }
        while (stack.size() > 1) {
            Node top = stack.pop();
            if (name.equals(top.tag)) {
                break;
            }
        }
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
    }

    private static String decodeEntities(String value) {
        if (value == null) {
            return "";
        }
        String result = value
                .replaceAll("(?i)&nbsp;", " ")
                .replaceAll("(?i)&amp;", "&")
                .replaceAll("(?i)&lt;", "<")
                .replaceAll("(?i)&gt;", ">")
                .replaceAll("(?i)&quot;", "\"")
                .replaceAll("(?i)&#39;", "'");
        Matcher hex = Pattern.compile("(?i)&#x([0-9a-f]+);").matcher(result);
        StringBuffer sb = new StringBuffer();
        while (hex.find()) {
            try {
                hex.appendReplacement(sb, Matcher.quoteReplacement(
                        new String(Character.toChars(Integer.parseInt(hex.group(1), 16)))));
            } catch (Throwable ignored) {
                hex.appendReplacement(sb, Matcher.quoteReplacement(hex.group(0)));
            }
        }
        hex.appendTail(sb);
        result = sb.toString();
        Matcher dec = Pattern.compile("&#(\\d+);").matcher(result);
        sb = new StringBuffer();
        while (dec.find()) {
            try {
                dec.appendReplacement(sb, Matcher.quoteReplacement(
                        new String(Character.toChars(Integer.parseInt(dec.group(1))))));
            } catch (Throwable ignored) {
                dec.appendReplacement(sb, Matcher.quoteReplacement(dec.group(0)));
            }
        }
        dec.appendTail(sb);
        return sb.toString();
    }

    static String stripTags(String value) {
        return decodeEntities(value.replaceAll("(?is)<[^>]+>", " "));
    }

    private static Node findNode(Node node, String tag) {
        if (node == null) {
            return null;
        }
        if (tag.equals(node.tag)) {
            return node;
        }
        for (Node child : node.children) {
            Node found = findNode(child, tag);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static Node findTableBorder3(Node node) {
        if (node == null) {
            return null;
        }
        if ("table".equals(node.tag) && "3".equals(node.attrs.get("border"))) {
            return node;
        }
        for (Node child : node.children) {
            Node found = findTableBorder3(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static void collectFontTokens(Node node, List<Map<String, Object>> out) {
        if (node == null) {
            return;
        }
        if ("font".equals(node.tag)) {
            String text = normalize(textContent(node));
            if (text.length() > 0) {
                Map<String, Object> token = new HashMap<String, Object>();
                token.put("text", text);
                token.put("color", node.attrs.get("color"));
                token.put("bold", hasDescendantBold(node));
                out.add(token);
            }
            return;
        }
        for (Node child : node.children) {
            collectFontTokens(child, out);
        }
    }

    private static boolean hasDescendantBold(Node node) {
        if (node == null) {
            return false;
        }
        if ("b".equals(node.tag) || "strong".equals(node.tag)) {
            return true;
        }
        for (Node child : node.children) {
            if (hasDescendantBold(child)) {
                return true;
            }
        }
        return false;
    }

    private static String textContent(Node node) {
        if (node == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(node.text);
        for (Node child : node.children) {
            if ("br".equals(child.tag)) {
                sb.append(' ');
            } else {
                sb.append(textContent(child));
            }
        }
        return sb.toString();
    }

    private static int intAttr(Node node, String name, int fallback) {
        String value = node.attrs.get(name);
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static final class Entry {
        String subject = "";
        String teacher = "";
        String room = "";
    }

    private static List<Entry> cellEntries(List<Map<String, Object>> tokens) {
        List<Entry> entries = new ArrayList<Entry>();
        Entry current = null;
        Entry lastEntry = null;
        Pattern roomPattern = Pattern.compile("^[0-9]{2,4}$|^[A-Za-z]?\\d{2,4}[A-Za-z]?$");
        for (Map<String, Object> token : tokens) {
            String text = String.valueOf(token.get("text"));
            boolean bold = Boolean.TRUE.equals(token.get("bold"));
            boolean isRoom = roomPattern.matcher(text).matches();
            if (bold) {
                current = new Entry();
                current.subject = text;
                entries.add(current);
                lastEntry = current;
                continue;
            }
            if (current == null) {
                current = new Entry();
                entries.add(current);
            }
            if (isRoom) {
                if (current.room.length() == 0) {
                    current.room = text;
                } else if (lastEntry != null && lastEntry.room.length() == 0 && lastEntry != current) {
                    lastEntry.room = text;
                } else {
                    current.room = text;
                }
                lastEntry = current;
            } else if (current.teacher.length() == 0) {
                current.teacher = text;
            } else if (current.room.length() == 0) {
                current.room = text;
            } else {
                current = new Entry();
                current.teacher = text;
                entries.add(current);
            }
        }
        List<Entry> result = new ArrayList<Entry>();
        for (Entry entry : entries) {
            if (entry.subject.length() > 0 || entry.teacher.length() > 0 || entry.room.length() > 0) {
                result.add(entry);
            }
        }
        return result;
    }

    private static final class CellRef {
        Node node;
        int r;
        int col;
        int colspan;
        int rowspan;
    }

    private static JSONObject parseClassPage(String html) throws Exception {
        Node root = parseHtml(html);
        Node outer = findTableBorder3(root);
        if (outer == null) {
            throw new IllegalStateException("Timetable table border=3 not found");
        }
        List<Node> rows = new ArrayList<Node>();
        for (Node child : outer.children) {
            if ("tr".equals(child.tag)) {
                rows.add(child);
            }
        }
        List<List<CellRef>> grid = new ArrayList<List<CellRef>>();
        for (int r = 0; r < rows.size(); r++) {
            while (grid.size() <= r) {
                grid.add(new ArrayList<CellRef>());
            }
            int col = 0;
            for (Node child : rows.get(r).children) {
                if (!"td".equals(child.tag) && !"th".equals(child.tag)) {
                    continue;
                }
                while (col < grid.get(r).size() && grid.get(r).get(col) != null) {
                    col++;
                }
                int colspan = Math.max(1, intAttr(child, "colspan", 1));
                int rowspan = Math.max(1, intAttr(child, "rowspan", 1));
                CellRef ref = new CellRef();
                ref.node = child;
                ref.r = r;
                ref.col = col;
                ref.colspan = colspan;
                ref.rowspan = rowspan;
                for (int rr = r; rr < r + rowspan; rr++) {
                    while (grid.size() <= rr) {
                        grid.add(new ArrayList<CellRef>());
                    }
                    for (int cc = col; cc < col + colspan; cc++) {
                        while (grid.get(rr).size() <= cc) {
                            grid.get(rr).add(null);
                        }
                        grid.get(rr).set(cc, ref);
                    }
                }
                col += colspan;
            }
        }

        List<String> days = new ArrayList<String>();
        List<Integer> dayCols = new ArrayList<Integer>();
        if (!rows.isEmpty()) {
            List<Node> headerCells = new ArrayList<Node>();
            for (Node child : rows.get(0).children) {
                if ("td".equals(child.tag) || "th".equals(child.tag)) {
                    headerCells.add(child);
                }
            }
            int colCursor = 1;
            for (int i = 1; i < headerCells.size(); i++) {
                Node cell = headerCells.get(i);
                List<Map<String, Object>> tokens = new ArrayList<Map<String, Object>>();
                collectFontTokens(cell, tokens);
                String name = "";
                for (Map<String, Object> token : tokens) {
                    if (name.length() > 0) {
                        name += " ";
                    }
                    name += String.valueOf(token.get("text"));
                }
                name = normalize(name);
                if (name.length() == 0) {
                    name = normalize(textContent(cell));
                }
                days.add(name);
                dayCols.add(colCursor);
                colCursor += Math.max(1, intAttr(cell, "colspan", 1));
            }
        }

        String[] lessonNumbers = new String[32];
        String[] lessonTimes = new String[32];
        for (int r = 1; r < rows.size(); r++) {
            if (grid.size() <= r || grid.get(r).isEmpty()) {
                continue;
            }
            CellRef first = grid.get(r).get(0);
            if (first == null || first.col != 0 || first.r != r) {
                continue;
            }
            List<Map<String, Object>> tokens = new ArrayList<Map<String, Object>>();
            collectFontTokens(first.node, tokens);
            int lessonIndex = (first.r - 1) / 2;
            if (lessonIndex < 0 || lessonIndex >= lessonNumbers.length) {
                continue;
            }
            if (tokens.size() > 0) {
                lessonNumbers[lessonIndex] = String.valueOf(tokens.get(0).get("text"));
            } else {
                lessonNumbers[lessonIndex] = String.valueOf(lessonIndex + 1);
            }
            lessonTimes[lessonIndex] = tokens.size() > 1 ? String.valueOf(tokens.get(1).get("text")) : "";
        }
        JSONArray lessons = new JSONArray();
        int maxLesson = 0;
        for (int i = 0; i < lessonNumbers.length; i++) {
            if (lessonNumbers[i] != null) {
                maxLesson = i + 1;
            }
        }
        for (int i = 0; i < maxLesson; i++) {
            JSONObject lesson = new JSONObject();
            lesson.put("number", lessonNumbers[i] != null ? lessonNumbers[i] : String.valueOf(i + 1));
            lesson.put("time", lessonTimes[i] != null ? lessonTimes[i] : "");
            lessons.put(lesson);
        }

        JSONArray cells = new JSONArray();
        Set<Node> seenCells = new HashSet<Node>();
        for (int r = 1; r < rows.size(); r++) {
            if (grid.size() <= r) {
                continue;
            }
            List<CellRef> row = grid.get(r);
            for (int col = 0; col < row.size(); col++) {
                CellRef ref = row.get(col);
                if (ref == null || seenCells.contains(ref.node)) {
                    continue;
                }
                seenCells.add(ref.node);
                if (ref.col == 0) {
                    continue;
                }
                if (ref.r != r) {
                    continue;
                }
                int dayIndex = -1;
                for (int i = 0; i < dayCols.size(); i++) {
                    if (dayCols.get(i) == ref.col) {
                        dayIndex = i;
                        break;
                    }
                }
                if (dayIndex < 0) {
                    continue;
                }
                List<Map<String, Object>> tokens = new ArrayList<Map<String, Object>>();
                collectFontTokens(ref.node, tokens);
                int lessonIndex = (ref.r - 1) / 2;
                int span = Math.max(1, Math.round(ref.rowspan / 2.0f));
                JSONObject cell = new JSONObject();
                cell.put("day", dayIndex);
                cell.put("lesson", lessonIndex);
                cell.put("span", span);
                String bg = ref.node.attrs.get("bgcolor");
                if (bg == null || bg.length() == 0) {
                    cell.put("bg", JSONObject.NULL);
                } else {
                    cell.put("bg", bg);
                }
                String color = null;
                for (Map<String, Object> token : tokens) {
                    Object tc = token.get("color");
                    if (tc != null) {
                        color = String.valueOf(tc);
                        break;
                    }
                }
                if (color == null || color.length() == 0) {
                    cell.put("color", JSONObject.NULL);
                } else {
                    cell.put("color", color);
                }
                JSONArray entryArray = new JSONArray();
                for (Entry entry : cellEntries(tokens)) {
                    JSONObject entryObj = new JSONObject();
                    entryObj.put("subject", entry.subject);
                    entryObj.put("teacher", entry.teacher);
                    entryObj.put("room", entry.room);
                    entryArray.put(entryObj);
                }
                cell.put("entries", entryArray);
                cells.put(cell);
            }
        }

        String className = "";
        String curator = "";
        lastClassText = "";
        collectClassNames(root, "6", true);
        className = lastClassText;
        lastClassText = "";
        collectClassNames(root, "4", true);
        curator = lastClassText;
        String allText = normalize(textContent(root));
        Matcher updatedMatcher = Pattern.compile("\\b\\d{2}\\.\\d{2}\\.\\d{4}\\s+\\d{2}:\\d{2}\\b").matcher(allText);
        String updatedAt = updatedMatcher.find() ? updatedMatcher.group(0) : null;

        JSONObject result = new JSONObject();
        result.put("className", className.length() > 0 ? className : JSONObject.NULL);
        result.put("curator", curator.length() > 0 ? curator : JSONObject.NULL);
        result.put("updatedAt", updatedAt != null ? updatedAt : JSONObject.NULL);
        JSONArray daysArray = new JSONArray();
        for (String day : days) {
            daysArray.put(day);
        }
        result.put("days", daysArray);
        result.put("lessons", lessons);
        result.put("cells", cells);
        return result;
    }

    private static String lastClassText = "";

    private static void collectClassNames(Node node, String size, boolean primary) {
        if (node == null) {
            return;
        }
        if ("font".equals(node.tag) && size.equals(node.attrs.get("size"))) {
            String text = normalize(textContent(node));
            if (text.length() > 0) {
                lastClassText = text;
            }
        }
        for (Node child : node.children) {
            collectClassNames(child, size, primary);
        }
    }
}
